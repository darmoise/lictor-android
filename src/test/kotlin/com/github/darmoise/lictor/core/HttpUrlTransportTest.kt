package com.github.darmoise.lictor.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/**
 * The transport is tested against a tiny HTTP/1.1 server on a plain ServerSocket (the JDK's
 * com.sun.net.httpserver is not on the compile classpath of Android unit tests).
 */
class HttpUrlTransportTest {
    private lateinit var server: ServerSocket
    private lateinit var thread: Thread
    private val lastBody = AtomicReference<String>()
    private val lastHeaders = AtomicReference<Map<String, String>>()
    private val port get() = server.localPort

    private class Answer(val status: Int, val body: String, val headers: List<String> = emptyList(), val delayMs: Long = 0)

    private fun answerFor(path: String): Answer = when (path) {
        "/ok" -> Answer(200, """{"ok":true}""")
        "/err" -> Answer(403, """{"error":{"code":"device_revoked","message":"m"},"reclaimable":true,"server_time":1700000000,"extra":[1]}""")
        "/invalid_code" -> Answer(401, """{"error":{"code":"invalid_code","message":"the activation code is invalid or expired"}}""")
        "/invalid_proof" -> Answer(401, """{"error":{"code":"invalid_proof","message":"m"},"server_time":1700000123}""")
        "/boom" -> Answer(500, """{"error":{"code":"internal_error","message":"m"}}""")
        "/redirect" -> Answer(302, "moved", listOf("Location: /ok"))
        "/big" -> Answer(200, "x".repeat(HttpUrlTransport.MAX_RESPONSE_BYTES + 1))
        "/edge" -> Answer(200, "x".repeat(HttpUrlTransport.MAX_RESPONSE_BYTES))
        "/slow" -> Answer(200, "{}", delayMs = 800)
        else -> Answer(404, "")
    }

    @Before
    fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread = Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: IOException) { break }
                Thread { serve(socket) }.also { it.isDaemon = true }.start()
            }
        }.also { it.isDaemon = true; it.start() }
    }

    @After
    fun stop() = server.close()

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    private fun serve(socket: Socket) {
        socket.use {
            try {
                val input = socket.getInputStream()
                val requestLine = readLine(input) ?: return
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                }
                val len = headers["content-length"]?.toInt() ?: 0
                val body = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = input.read(body, read, len - read)
                    if (n < 0) break
                    read += n
                }
                lastBody.set(String(body, Charsets.UTF_8))
                lastHeaders.set(headers)
                val answer = answerFor(requestLine.split(' ')[1])
                if (answer.delayMs > 0) Thread.sleep(answer.delayMs)
                val bytes = answer.body.toByteArray()
                val out = ByteArrayOutputStream()
                out.write(("HTTP/1.1 ${answer.status} X\r\n").toByteArray())
                answer.headers.forEach { out.write("$it\r\n".toByteArray()) }
                out.write("Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(bytes)
                socket.getOutputStream().write(out.toByteArray())
                socket.getOutputStream().flush()
            } catch (e: IOException) {
                // the client went away (timeout tests)
            }
        }
    }

    private fun client(read: Int = 5000) = HttpUrlTransport("http://127.0.0.1:$port/", 2000, read)

    @Test
    fun okAndHeaders() {
        val r = client().post("/ok", """{"a":1}""")
        assertEquals(200, r.status)
        assertEquals("""{"ok":true}""", r.body)
        assertEquals("""{"a":1}""", lastBody.get())
        val h = lastHeaders.get()
        assertEquals("application/json", h["content-type"])
        assertEquals("application/json", h["accept"])
        assertEquals("lictor-android", h["user-agent"])
        assertEquals(200, client().get("/ok").status)
    }

    @Test
    fun errorBodiesAreReturnedAndParsed() {
        val r = client().post("/err", "{}")
        assertEquals(403, r.status)
        val parsed = ApiResponse(r.status, parseObject(r.body))
        assertEquals("device_revoked", parsed.errorCode)
        assertEquals(true, parsed.reclaimable)
        assertEquals(1700000000L, parsed.serverTime)
        val boom = client().post("/boom", "{}")
        assertEquals(500, boom.status)
        assertEquals("internal_error", ApiResponse(boom.status, parseObject(boom.body)).errorCode)
        val missing = client().get("/nothing")
        assertEquals(404, missing.status)
        assertEquals(null, ApiResponse(missing.status, parseObject(missing.body)).errorCode)
    }

    @Test
    fun errorBodyOf401IsKeptForPostRequests() {
        val code = client().post("/invalid_code", """{"code":"X"}""")
        assertEquals(401, code.status)
        val parsed = ApiResponse(code.status, parseObject(code.body))
        assertEquals("invalid_code", parsed.errorCode)
        assertEquals("the activation code is invalid or expired", parsed.json!!.getJSONObject("error").getString("message"))
        val proof = client().post("/invalid_proof", "{}")
        val p = ApiResponse(proof.status, parseObject(proof.body))
        assertEquals("invalid_proof", p.errorCode)
        assertEquals(1700000123L, p.serverTime)
        val revoked = client().post("/err", "{}")
        assertEquals(true, ApiResponse(revoked.status, parseObject(revoked.body)).reclaimable)
    }

    @Test
    fun redirectsAreNotFollowed() {
        assertEquals(302, client().get("/redirect").status)
    }

    @Test
    fun bodyLimit() {
        assertEquals(HttpUrlTransport.MAX_RESPONSE_BYTES, client().get("/edge").body.length)
        try {
            client().get("/big")
            throw AssertionError("no exception")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("too large"))
        }
    }

    @Test
    fun requestBodyLimit() {
        try {
            client().post("/ok", "x".repeat(HttpUrlTransport.MAX_REQUEST_BYTES))
            throw AssertionError("no exception")
        } catch (e: IOException) {
            // expected
        }
    }

    @Test(expected = java.net.SocketTimeoutException::class)
    fun readTimeout() {
        client(read = 200).get("/slow")
    }

    @Test(expected = IOException::class)
    fun connectionRefused() {
        val free = ServerSocket(0).use { it.localPort }
        HttpUrlTransport("http://127.0.0.1:$free", 1000, 1000).get("/ok")
    }
}
