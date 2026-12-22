package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FakeHttp
import com.github.darmoise.lictor.FakeKeyProvider
import com.github.darmoise.lictor.FakeScheduler
import com.github.darmoise.lictor.FakeUrlOpener
import com.github.darmoise.lictor.FlowState
import com.github.darmoise.lictor.ImmediateNotifier
import com.github.darmoise.lictor.JdkDeviceKey
import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.Lictor
import com.github.darmoise.lictor.Offer
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.Recorded
import com.github.darmoise.lictor.TokenMinter
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.Assert.assertTrue
import java.io.File
import java.io.IOException

internal const val DAY = 86400L

/** A manager wired to fakes with virtual time. [restart] simulates a new process on the same state file. */
internal class Harness(private val dir: File, private val graceDays: Int = 14) {
    val sched = FakeScheduler()
    val http = FakeHttp()
    val keys = FakeKeyProvider()
    val urls = FakeUrlOpener()
    val minter = TokenMinter.vectorKey()
    val errors = mutableListOf<Throwable>()
    val store = StateStore(dir)
    val offerStore = OfferStore(dir)
    val licenseEvents = mutableListOf<LicenseState>()
    val flowEvents = mutableListOf<FlowState>()
    val offerEvents = mutableListOf<Offer?>()
    lateinit var manager: LicenseManager
    lateinit var tracker: ForegroundTracker
    private var randomCounter = 0

    /** Answers by path; tests replace single entries. */
    val routes = mutableMapOf<String, (Recorded) -> com.github.darmoise.lictor.core.HttpResult>(
        "/v1/health" to { json(200, """{"ok":true,"protocol":1}""") },
        "/v1/flow/start" to { json(201, """{"flow_id":"f1","url":"https://license.example.com/f/f1","expires_in":86400}""") },
        "/v1/flow/claim" to { json(200, """{"status":"pending"}""") },
    )

    private val listener = object : Lictor.Listener {
        override fun onLicenseChanged(state: LicenseState) {
            licenseEvents += state
        }

        override fun onFlowChanged(flow: FlowState) {
            flowEvents += flow
        }

        override fun onOfferChanged(offer: Offer?) {
            offerEvents += offer
        }
    }

    init {
        http.handler = { r -> routes[r.path]?.invoke(r) ?: json(404, errorBody("not_found")) }
        build()
    }

    fun build() {
        manager = LicenseManager(
            ManagerSettings("app1", "premium", minter.publicKey, "https://license.example.com", "Pixel 7", graceDays),
            ApiClient(http), keys, sched, urls, store, sched, ImmediateNotifier(),
            randomBytes = { b -> randomCounter++; for (i in b.indices) b[i] = (randomCounter * 31 + i).toByte() },
            onInternalError = { errors += it },
            offerStore = offerStore,
        )
        tracker = ForegroundTracker(sched, manager)
        manager.addListener(listener)
        sched.run()
    }

    val dev: String get() = (keys.key as JdkDeviceKey).dev
    val nowSec: Long get() = sched.nowSec

    /** A token for this device; by default issued 100 s ago with a 30-day life. */
    fun token(iat: Long = nowSec - 100, exp: Long = iat + 30 * DAY, dev: String = this.dev, product: String = "premium"): String =
        minter.mint(dev, iat, exp, product)

    fun tokenResponse(token: String) = json(200, """{"status":"ok","token":"$token","kid":"k"}""")

    /** Puts a token into the state file and restarts the manager. */
    fun withToken(token: String, mutate: (PersistedState) -> PersistedState = { it }): Harness {
        store.save(mutate(store.load().copy(token = token)))
        build()
        return this
    }

    fun foreground() {
        tracker.activityStarted(1)
        sched.run()
    }

    fun background() {
        tracker.activityStopped(1)
        sched.advance(LicensePolicy.BACKGROUND_DEBOUNCE_MS)
    }

    fun run(op: ((LictorError?) -> Unit) -> Unit): LictorError? {
        var done = false
        var error: LictorError? = null
        op {
            done = true
            error = it
        }
        sched.run()
        assertTrue("callback was not called", done)
        return error
    }

    fun startBuy() = run { manager.startFlow(com.github.darmoise.lictor.FlowKind.BUY, it) }
    fun startRestore() = run { manager.startFlow(com.github.darmoise.lictor.FlowKind.RESTORE, it) }
    fun activate(code: String) = run { manager.activateWithCode(code, it) }
    fun reclaim() = run { manager.reclaim(it) }

    val persisted: PersistedState get() = store.load()
    fun count(path: String) = http.count(path)

    fun offline(path: String) {
        routes[path] = { throw IOException("offline") }
    }

    fun assertNoInternalErrors() {
        if (errors.isNotEmpty()) throw AssertionError("internal errors: $errors", errors.first())
    }

    fun refreshAnswer(r: com.github.darmoise.lictor.core.HttpResult) {
        routes["/v1/refresh"] = { r }
    }

    fun refreshOk() = tokenResponse(token()).let { r -> routes["/v1/refresh"] = { r } }

    fun revoked(code: String, reclaimable: Boolean? = null) =
        json(403, errorBody(code, if (reclaimable == null) "" else ""","reclaimable":$reclaimable"""))
}
