package com.github.darmoise.lictor

import com.github.darmoise.lictor.core.Base64Url
import com.github.darmoise.lictor.core.Cancellable
import com.github.darmoise.lictor.core.Clock
import com.github.darmoise.lictor.core.DeviceKey
import com.github.darmoise.lictor.core.DeviceKeyProvider
import com.github.darmoise.lictor.core.Http
import com.github.darmoise.lictor.core.HttpResult
import com.github.darmoise.lictor.core.KeyUnavailableException
import com.github.darmoise.lictor.core.Notifier
import com.github.darmoise.lictor.core.P256Spki
import com.github.darmoise.lictor.core.Scheduler
import com.github.darmoise.lictor.core.UrlOpener
import org.json.JSONObject
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.PriorityQueue

internal fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

internal fun readResource(path: String): String =
    (object {}.javaClass.getResourceAsStream(path) ?: error("missing resource $path")).use { String(it.readBytes(), Charsets.UTF_8) }

/** The protocol test vectors copied from the server repository. */
internal object Vectors {
    val json: JSONObject by lazy { JSONObject(readResource("/protocol/test-vectors.json")) }
    val serverKey: ByteArray by lazy { java.util.Base64.getDecoder().decode(json.getString("public_key_base64")) }
}

/** Signs tokens like the server does, with a JDK Ed25519 key. */
internal class TokenMinter(private val privateKey: java.security.PrivateKey, val publicKey: ByteArray) {

    fun mint(dev: String, iat: Long, exp: Long, product: String = "premium", v: Int = 1): String {
        val payload = """{"v":$v,"lid":"0b5e7a52-6a0b-4e0a-9d3c-1c2b3a4d5e6f","product":"$product","dev":"$dev","iat":$iat,"exp":$exp}"""
        return sign(payload.toByteArray(Charsets.UTF_8))
    }

    fun sign(payload: ByteArray): String {
        val seg = Base64Url.encode(payload)
        val s = Signature.getInstance("Ed25519")
        s.initSign(privateKey)
        s.update("lictor.v1.$seg".toByteArray(Charsets.US_ASCII))
        return seg + "." + Base64Url.encode(s.sign())
    }

    companion object {
        /** The server key of the protocol test vectors. */
        fun vectorKey(): TokenMinter {
            val seed = java.util.Base64.getDecoder().decode(Vectors.json.getString("seed_base64"))
            val priv = KeyFactory.getInstance("Ed25519").generatePrivate(PKCS8EncodedKeySpec(hex("302e020100300506032b657004220420") + seed))
            return TokenMinter(priv, Vectors.serverKey)
        }

        fun random(): TokenMinter {
            val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            return TokenMinter(pair.private, pair.public.encoded.copyOfRange(12, 44))
        }
    }
}

/** A P-256 key of the JDK as a [DeviceKey]. */
internal class JdkDeviceKey(val pair: KeyPair = newPair()) : DeviceKey {
    override val publicRaw: ByteArray = pair.public.let { P256Spki.fromCoordinates((it as ECPublicKey).w.affineX, it.w.affineY) }
    val dev: String get() = Base64Url.encode(publicRaw)

    override fun signDer(message: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(pair.private)
        s.update(message)
        return s.sign()
    }

    companion object {
        fun newPair(): KeyPair =
            KeyPairGenerator.getInstance("EC").also { it.initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    }
}

/** A key provider that can fail on demand. */
internal class FakeKeyProvider(var key: DeviceKey = JdkDeviceKey()) : DeviceKeyProvider {
    var failing = false
    var usage: com.github.darmoise.lictor.core.KeyUsage? = null

    override fun attach(usage: com.github.darmoise.lictor.core.KeyUsage) {
        this.usage = usage
    }

    override fun get(): DeviceKey {
        if (failing) throw KeyUnavailableException("test")
        return key
    }
}

/** Virtual time: one object is the worker, the clock and the delayed-task queue. */
internal class FakeScheduler(var nowMs: Long = 1_700_000_000_000L) : Scheduler, Clock {
    private class Task(val at: Long, val seq: Long, val run: Runnable) : Comparable<Task>, Cancellable {
        var cancelled = false
        override fun compareTo(other: Task): Int = if (at != other.at) at.compareTo(other.at) else seq.compareTo(other.seq)
        override fun cancel() {
            cancelled = true
        }
    }

    private val queue = PriorityQueue<Task>()
    private var seq = 0L

    override fun nowMillis(): Long = nowMs

    /** Monotonic time advances with the scheduler only; tests that move [nowMs] (clock changes) do not touch it. */
    var monoMs: Long = 0
        private set

    override fun monotonicMillis(): Long = monoMs

    override fun execute(task: Runnable) {
        queue.add(Task(nowMs, seq++, task))
    }

    override fun schedule(delayMillis: Long, task: Runnable): Cancellable {
        val t = Task(nowMs + delayMillis, seq++, task)
        queue.add(t)
        return t
    }

    /** Runs everything that is due now. */
    fun run() = advance(0)

    fun advance(ms: Long) {
        val target = nowMs + ms
        while (true) {
            val next = queue.peek() ?: break
            if (next.at > target) break
            queue.poll()
            if (next.cancelled) continue
            if (next.at > nowMs) {
                monoMs += next.at - nowMs
                nowMs = next.at
            }
            next.run.run()
        }
        monoMs += target - nowMs
        nowMs = target
    }

    val nowSec: Long get() = nowMs / 1000
}

internal class ImmediateNotifier : Notifier {
    override fun post(task: Runnable) = task.run()
}

internal class FakeUrlOpener : UrlOpener {
    val opened = mutableListOf<String>()
    var result = true

    override fun open(url: String): Boolean {
        opened += url
        return result
    }
}

internal class Recorded(val method: String, val path: String, val body: JSONObject?)

/** A scripted server. [handler] returns the answer or throws [IOException]. */
internal class FakeHttp : Http {
    val requests = mutableListOf<Recorded>()
    var handler: (Recorded) -> HttpResult = { HttpResult(404, """{"error":{"code":"not_found","message":"x"}}""") }

    override fun post(path: String, jsonBody: String): HttpResult = handle(Recorded("POST", path, JSONObject(jsonBody)))

    override fun get(path: String): HttpResult = handle(Recorded("GET", path, null))

    private fun handle(r: Recorded): HttpResult {
        requests += r
        return handler(r)
    }

    fun count(path: String) = requests.count { it.path == path }
}

internal fun json(status: Int, body: String) = HttpResult(status, body)

internal fun errorBody(code: String, extra: String = "") = """{"error":{"code":"$code","message":"m"}$extra}"""
