package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.FlowState
import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.Lictor
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.Offer
import com.github.darmoise.lictor.RevokedReason
import com.github.darmoise.lictor.normalizeActivationCode
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

internal class ManagerSettings(
    val appId: String,
    val product: String,
    val serverPublicKey: ByteArray,
    /** Normalized origin of the server, see [Origin]. */
    val origin: String,
    val deviceLabel: String?,
    val graceDays: Int,
)

/**
 * The license automaton: flow, polling, refresh, reclaim and import.
 *
 * Every change of state happens on the single worker of the [Scheduler]; readers on other threads see
 * volatile snapshots. The class has no Android dependencies.
 */
internal class LicenseManager(
    private val settings: ManagerSettings,
    private val api: ApiClient,
    private val keys: DeviceKeyProvider,
    private val clock: Clock,
    private val urls: UrlOpener,
    private val store: StateStore,
    private val scheduler: Scheduler,
    private val notifier: Notifier,
    private val randomBytes: (ByteArray) -> Unit = { java.security.SecureRandom().nextBytes(it) },
    private val onInternalError: (Throwable) -> Unit = {},
    private val offerStore: OfferStore = OfferStore(null),
) : ForegroundTracker.Listener {

    private class Snapshot(val persisted: PersistedState, val payload: TokenPayload?)

    private val verifier = TokenVerifier(settings.serverPublicKey, settings.product)
    private val listeners = CopyOnWriteArrayList<Lictor.Listener>()

    @Volatile private var snap: Snapshot

    /** The latest persisted state, also while [snap] does not exist yet (the key resolver may write the marker). */
    @Volatile private var keyState = PersistedState()
    private var snapReady = false
    private var markerByThisProcess = false

    private val keyUsage = object : KeyUsage {
        override val inUse: Boolean
            get() = keyState.let { it.token != null || it.verifier != null || it.revokedReason != null }
        override val missingSince: Long get() = keyState.keyMissingSince
        override val markerSetByThisProcess: Boolean get() = markerByThisProcess

        override fun nowSec(): Long = this@LicenseManager.nowSec()

        override fun setMissingSince(sec: Long) {
            markerByThisProcess = sec != 0L
            save(keyState.copy(keyMissingSince = sec))
            if (snapReady) snap = Snapshot(keyState, snap.payload)
        }
    }

    @Volatile private var flowState: FlowState

    /** The cached offer; written by the worker only (and once in the constructor). */
    @Volatile private var cachedOffer: StoredOffer?
    private val offerLock = Any()
    private var offerWaiters = ArrayList<((Offer?) -> Unit)?>()
    private var offerQueued = false

    // Worker-only fields.
    private var devVerified = false
    private var healthChecked = false
    private var foreground = false
    private var sessionActive = false
    private var sessionId = 0
    private var sessionStartMs = 0L
    private var sessionTimer: Cancellable? = null
    private var clockShiftSec = 0L
    private var lastState: LicenseState
    private var lastWarning: Boolean
    private var lastFlow: FlowState

    init {
        // Synchronous part: load the file and verify the stored token once.
        keyState = store.load()
        cachedOffer = offerStore.load(settings.appId, settings.origin)
            ?.takeIf { it.offer.productId == settings.product }
        keys.attach(keyUsage)
        var payload: TokenPayload? = null
        val token = keyState.token
        if (token != null) {
            val dev = currentDev()
            val check = verifier.check(token, dev, null)
            if (check.ok) {
                payload = check.payload
                devVerified = dev != null
            } else {
                save(withoutToken(keyState))
                devVerified = true
            }
        } else {
            devVerified = true
        }
        if (keyState.verifier != null && (keyState.flowStartedAt == 0L || stale(keyState.flowStartedAt, nowSec()))) {
            save(clearedFlow(keyState))
        }
        val p = keyState
        snap = Snapshot(p, payload)
        snapReady = true
        val kind = p.flowKind
        flowState = if (p.verifier != null && kind != null) FlowState.InProgress(kind, false) else FlowState.Idle
        lastFlow = flowState
        lastState = currentState()
        lastWarning = currentClockWarning()
    }

    // ---- reading (any thread) ----

    val state: LicenseState get() = currentState()
    val flow: FlowState get() = flowState
    val clockWarning: Boolean get() = currentClockWarning()
    val offer: Offer? get() = cachedOffer?.offer

    fun addListener(l: Lictor.Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Lictor.Listener) {
        listeners.remove(l)
    }

    private fun currentState(): LicenseState {
        val s = snap
        return LicensePolicy.state(nowSec(), s.persisted, s.payload, settings.graceDays)
    }

    private fun currentClockWarning(): Boolean {
        val s = snap
        return LicensePolicy.clockWarning(nowSec(), s.persisted, s.payload)
    }

    private fun nowSec(): Long = clock.nowMillis().let { ms -> if (ms >= 0) ms / 1000 else -((-ms + 999) / 1000) }

    // ---- events ----

    /** Runs the first policy pass after the process started. */
    fun start() {
        post {
            try {
                if (!devVerified) key()
                maybeRefresh()
            } finally {
                publish()
            }
        }
    }

    override fun onForeground() {
        post { handleForeground() }
    }

    override fun onBackground() {
        post {
            foreground = false
            endSession()
            publish()
        }
    }

    /** Same as coming to the foreground; for a library created after the first activity started. */
    fun checkNow() = onForeground()

    private fun handleForeground() {
        foreground = true
        try {
            if (!devVerified) key()
            dropStaleFlow()
            publish()
            startSessionIfNeeded()
            maybeRefresh()
        } catch (e: Exception) {
            onInternalError(e)
        } finally {
            publish()
        }
    }

    // ---- public operations ----

    fun startFlow(kind: FlowKind, callback: ((LictorError?) -> Unit)?) = operation(callback) { doStartFlow(kind) }

    fun cancelFlow() {
        post {
            endSession(updateFlow = false)
            commit(clearedFlow(snap.persisted), snap.payload)
            setFlow(FlowState.Idle)
            publish()
        }
    }

    fun activateWithCode(code: String, callback: ((LictorError?) -> Unit)?) {
        val normalized = normalizeActivationCode(code)
        if (normalized == null) {
            deliver(callback, LictorError.INVALID_CODE)
            return
        }
        operation(callback) {
            activate { pub, label -> api.activateCode(normalized, pub, label) }
        }
    }

    fun importRuStore(invoiceId: String, purchaseId: String, callback: ((LictorError?) -> Unit)?) {
        val ref = invoiceId.trim()
        val id = purchaseId.trim().lowercase()
        if (!INVOICE_RE.matches(ref) || !UUID_RE.matches(id)) {
            deliver(callback, LictorError.INVALID_INPUT)
            return
        }
        operation(callback) {
            activate { pub, label -> api.importRuStore(ref, id, pub, label) }
        }
    }

    fun reclaim(callback: ((LictorError?) -> Unit)?) = operation(callback) { doReclaim() }

    /**
     * Refreshes the offer when the cache is older than 10 minutes. Calls made while a load is queued or
     * running share one request. The callback gets the cached offer, or null when there is none.
     */
    fun loadOffer(callback: ((Offer?) -> Unit)?) {
        val start = synchronized(offerLock) {
            offerWaiters.add(callback)
            val first = !offerQueued
            offerQueued = true
            first
        }
        if (start) post { runOfferLoad() }
    }

    private fun runOfferLoad() {
        try {
            refreshOffer()
        } catch (e: Exception) {
            onInternalError(e)
        } finally {
            val waiters = synchronized(offerLock) {
                val w = offerWaiters
                offerWaiters = ArrayList()
                offerQueued = false
                w
            }
            val result = cachedOffer?.offer
            for (w in waiters) if (w != null) notifier.post { w(result) }
        }
    }

    private fun refreshOffer() {
        val now = nowSec()
        val cached = cachedOffer
        // A fetch time in the future means the clock moved: the cache counts as stale.
        if (cached != null && now >= cached.fetchedAt && now - cached.fetchedAt < OFFER_TTL_SEC) return
        val r = api.offer(settings.appId)
        when {
            r.status == 200 -> {
                val offer = parseOffer(r.json) ?: return
                if (offer.productId != settings.product) {
                    setOffer(null, now)
                } else {
                    setOffer(offer, now)
                }
            }
            r.status == 400 && r.errorCode == "unknown_app" -> setOffer(null, now)
            // Network failures, 5xx, 429, 404 and anything else keep the cache.
        }
    }

    private fun parseOffer(json: org.json.JSONObject?): Offer? {
        if (json == null) return null
        val productId = json.stringOrNull("product_id") ?: return null
        val price = json.stringOrNull("price") ?: return null
        val currency = json.stringOrNull("currency") ?: return null
        val description = json.stringOrNull("description") ?: return null
        if (!OFFER_PRICE_RE.matches(price) || !OFFER_CURRENCY_RE.matches(currency)) return null
        return Offer(productId, price, currency, description)
    }

    /** Replaces the cache (null erases it) and notifies the listeners when the offer itself changed. */
    private fun setOffer(offer: Offer?, now: Long) {
        val before = cachedOffer?.offer
        if (offer == null) {
            if (cachedOffer != null) {
                cachedOffer = null
                offerStore.clear()
            }
        } else {
            val stored = StoredOffer(offer, now, settings.appId, settings.origin)
            cachedOffer = stored
            offerStore.save(stored)
        }
        if (before != offer) {
            notifier.post {
                for (l in listeners) l.onOfferChanged(offer)
            }
        }
    }

    // ---- worker plumbing ----

    private fun post(task: () -> Unit) {
        scheduler.execute {
            try {
                task()
            } catch (e: Exception) {
                onInternalError(e)
            }
        }
    }

    private fun operation(callback: ((LictorError?) -> Unit)?, body: () -> LictorError?) {
        scheduler.execute {
            var result: LictorError?
            try {
                result = body()
            } catch (e: Exception) {
                onInternalError(e)
                result = LictorError.SERVER
            }
            try {
                publish()
            } catch (e: Exception) {
                onInternalError(e)
            }
            deliver(callback, result)
        }
    }

    private fun deliver(callback: ((LictorError?) -> Unit)?, error: LictorError?) {
        if (callback != null) notifier.post { callback(error) }
    }

    /** Notifies the listeners when the state, the clock warning or the flow differ from the last notification. */
    private fun publish() {
        val st = currentState()
        val warning = currentClockWarning()
        if (st != lastState || warning != lastWarning) {
            lastState = st
            lastWarning = warning
            notifier.post {
                for (l in listeners) l.onLicenseChanged(st)
            }
        }
    }

    private fun setFlow(f: FlowState) {
        flowState = f
        if (f != lastFlow) {
            lastFlow = f
            notifier.post {
                for (l in listeners) l.onFlowChanged(f)
            }
        }
    }

    private fun save(p: PersistedState) {
        keyState = p
        store.save(p)
    }

    private fun commit(p: PersistedState, payload: TokenPayload?) {
        save(p)
        snap = Snapshot(p, payload)
    }

    // ---- device key ----

    private fun currentDev(): String? =
        try {
            Base64Url.encode(keys.get().publicRaw)
        } catch (e: KeyUnavailableException) {
            null
        }

    /** The device key, or null while it is unavailable. Re-checks the token against the key once per success. */
    private fun key(): DeviceKey? {
        val k = try {
            keys.get()
        } catch (e: KeyUnavailableException) {
            return null
        }
        if (!devVerified) {
            val s = snap
            val token = s.persisted.token
            if (token != null && !verifier.check(token, Base64Url.encode(k.publicRaw), null).ok) {
                commit(withoutToken(s.persisted), null)
            }
            devVerified = true
        }
        return k
    }

    private fun devOf(k: DeviceKey): String = Base64Url.encode(k.publicRaw)

    private fun label(): String? {
        val s = settings.deviceLabel?.trim() ?: return null
        val cut = if (s.codePointCount(0, s.length) > MAX_LABEL_RUNES) s.substring(0, s.offsetByCodePoints(0, MAX_LABEL_RUNES)) else s
        return cut.trim().ifEmpty { null }
    }

    // ---- token handling ----

    private fun withoutToken(p: PersistedState): PersistedState {
        val device = p.revokedReason == RevokedReason.DEVICE
        return p.copy(
            token = null,
            aheadFlag = false,
            revokedReason = if (device) null else p.revokedReason,
            revokedReclaimable = if (device) false else p.revokedReclaimable,
        )
    }

    private fun clearedFlow(p: PersistedState) = p.copy(verifier = null, flowKind = null, flowStartedAt = 0)

    /**
     * Verifies a token received from the server (steps 1 to 5; the expiry is judged by the policy, so a
     * token that looks expired because of the device clock is still stored) and saves it.
     */
    private fun acceptToken(token: String?, dev: String, clearFlow: Boolean): LictorError? {
        if (token == null) return LictorError.BAD_RESPONSE
        val check = verifier.check(token, dev, null)
        val payload = check.payload
        if (!check.ok || payload == null) return LictorError.BAD_RESPONSE
        val now = nowSec()
        val old = snap.persisted
        val diff = now - payload.iat
        val ahead = if (diff > LicensePolicy.CLOCK_TOLERANCE_SEC) true else if (diff >= -LicensePolicy.CLOCK_TOLERANCE_SEC) false else old.aheadFlag
        var np = old.copy(
            token = token,
            revokedReason = null,
            revokedReclaimable = false,
            lastRefreshAttempt = now,
            aheadFlag = ahead,
        )
        if (clearFlow) np = clearedFlow(np)
        commit(np, payload)
        devVerified = true
        if (clearFlow) {
            endSession(updateFlow = false)
            setFlow(FlowState.Idle)
        }
        return null
    }

    private fun markLicenseRevoked() {
        val p = snap.persisted.copy(
            token = null,
            aheadFlag = false,
            revokedReason = RevokedReason.LICENSE,
            revokedReclaimable = false,
        )
        commit(p, null)
    }

    // ---- flow ----

    private fun ensureHealth(): LictorError? {
        if (healthChecked) return null
        val r = api.health()
        if (r.networkFailure) return LictorError.NETWORK
        if (r.status != 200) return LictorError.SERVER
        val protocol = r.json?.longOrNull("protocol") ?: return LictorError.BAD_RESPONSE
        if (protocol > Protocol.VERSION) return LictorError.UNSUPPORTED_SERVER
        healthChecked = true
        return null
    }

    private fun doStartFlow(kind: FlowKind): LictorError? {
        if (flowState is FlowState.Failed) setFlow(FlowState.Idle)
        if (key() == null) return LictorError.KEY_UNAVAILABLE
        ensureHealth()?.let { return it }
        val verifierBytes = ByteArray(VERIFIER_BYTES)
        randomBytes(verifierBytes)
        val challenge = Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(verifierBytes))
        val r = api.flowStart(settings.appId, kind, challenge, label())
        if (r.status != 201) return ApiClient.errorOf(r)
        val url = r.json?.stringOrNull("url")
        if (url == null || !Origin.isOnOrigin(url, settings.origin)) return LictorError.BAD_RESPONSE
        // The verifier is stored before the browser opens; a new start replaces the previous verifier.
        endSession(updateFlow = false)
        commit(
            snap.persisted.copy(verifier = Base64Url.encode(verifierBytes), flowKind = kind, flowStartedAt = nowSec()),
            snap.payload,
        )
        setFlow(FlowState.InProgress(kind, false))
        if (!urls.open(url)) {
            commit(clearedFlow(snap.persisted), snap.payload)
            setFlow(FlowState.Idle)
            return LictorError.NO_BROWSER
        }
        return null
    }

    /** Drops a verifier older than the safety limit; a clock that went backwards never triggers it. */
    private fun dropStaleFlow() {
        val p = snap.persisted
        if (p.verifier != null && stale(p.flowStartedAt, nowSec())) {
            endSession(updateFlow = false)
            commit(clearedFlow(p), snap.payload)
            setFlow(FlowState.Idle)
        }
    }

    private fun stale(startedAt: Long, now: Long) = now - startedAt > LicensePolicy.FLOW_MAX_AGE_SEC

    private fun startSessionIfNeeded() {
        val p = snap.persisted
        val kind = p.flowKind
        if (sessionActive || p.verifier == null || kind == null) return
        sessionActive = true
        sessionId++
        sessionStartMs = clock.monotonicMillis()
        setFlow(FlowState.InProgress(kind, true))
        tick(sessionId)
    }

    /** Stops the polling session; [updateFlow] false when the caller sets the new flow state itself. */
    private fun endSession(updateFlow: Boolean = true) {
        sessionActive = false
        sessionId++
        sessionTimer?.cancel()
        sessionTimer = null
        val f = flowState
        if (updateFlow && f is FlowState.InProgress && f.polling) setFlow(FlowState.InProgress(f.kind, false))
    }

    private fun tick(id: Int) {
        if (id != sessionId || !sessionActive) return
        val keepGoing = try {
            claimOnce()
        } catch (e: Exception) {
            // An unexpected failure ends the session; the verifier stays for the next one.
            onInternalError(e)
            false
        }
        publish()
        if (id != sessionId || !sessionActive) return
        val elapsed = clock.monotonicMillis() - sessionStartMs
        if (keepGoing && foreground && elapsed + LicensePolicy.CLAIM_INTERVAL_MS <= LicensePolicy.CLAIM_SESSION_MS) {
            sessionTimer = scheduler.schedule(LicensePolicy.CLAIM_INTERVAL_MS) { post { tick(id) } }
        } else {
            endSession()
        }
    }

    /** One claim request. Returns true to keep polling in this session. */
    private fun claimOnce(): Boolean {
        val p = snap.persisted
        val v = p.verifier ?: return false
        val k = key() ?: return false
        val r = api.flowClaim(v, devOf(k), label())
        if (r.networkFailure) return true
        when (r.status) {
            200 -> when (r.json?.stringOrNull("status")) {
                "pending" -> return true
                "ok" -> {
                    if (acceptToken(r.json?.stringOrNull("token"), devOf(k), clearFlow = true) != null) {
                        commit(clearedFlow(snap.persisted), snap.payload)
                        setFlow(FlowState.Failed(LictorError.BAD_RESPONSE))
                    }
                    return false
                }
                "failed" -> return endFlow(LictorError.FLOW_FAILED)
                "expired" -> return endFlow(LictorError.FLOW_EXPIRED)
                else -> return true
            }
            403 -> {
                // The flow may have restored another license: the current token and state stay as they are.
                // Only an explicit refresh answer blocks the current license.
                if (r.errorCode == "license_revoked") return endFlow(LictorError.LICENSE_REVOKED)
                return false
            }
            429 -> {
                // eviction_limit consumes nothing: the verifier stays and the next session tries again.
                if (r.errorCode == "eviction_limit") setFlow(FlowState.Failed(LictorError.EVICTION_LIMIT))
                return false
            }
            else -> return r.status >= 500
        }
    }

    private fun endFlow(error: LictorError): Boolean {
        commit(clearedFlow(snap.persisted), snap.payload)
        setFlow(FlowState.Failed(error))
        return false
    }

    // ---- activation and import ----

    private fun activate(request: (pub: String, label: String?) -> ApiResponse): LictorError? {
        val k = key() ?: return LictorError.KEY_UNAVAILABLE
        val dev = devOf(k)
        val r = request(dev, label())
        if (r.status == 200) return acceptToken(r.json?.stringOrNull("token"), dev, clearFlow = true)
        return ApiClient.errorOf(r)
    }

    // ---- refresh ----

    private fun maybeRefresh() {
        var s = snap
        if (!LicensePolicy.shouldRefresh(nowSec(), s.persisted, s.payload, settings.graceDays)) return
        val k = key() ?: return
        s = snap
        if (!LicensePolicy.shouldRefresh(nowSec(), s.persisted, s.payload, settings.graceDays)) return
        val token = s.persisted.token ?: return
        val dev = devOf(k)
        commit(s.persisted.copy(lastRefreshAttempt = nowSec()), s.payload)
        val r = api.refresh(token, dev)
        when {
            r.status == 200 -> acceptToken(r.json?.stringOrNull("token"), dev, clearFlow = false)
            r.status == 403 && r.errorCode == "device_revoked" -> {
                val reclaimable = r.reclaimable == true
                val cur = snap
                val p = snap.persisted.copy(
                    revokedReason = RevokedReason.DEVICE,
                    revokedReclaimable = reclaimable,
                    token = if (reclaimable) cur.persisted.token else null,
                )
                commit(p, if (reclaimable) cur.payload else null)
            }
            r.status == 403 && r.errorCode == "license_revoked" -> markLicenseRevoked()
            // Timeouts, 5xx, invalid_token, 400 and everything else never block the license.
        }
    }

    // ---- reclaim ----

    private fun doReclaim(): LictorError? {
        if (!reclaimPossible()) return LictorError.NOT_RECLAIMABLE
        val k = key() ?: return LictorError.KEY_UNAVAILABLE
        if (!reclaimPossible()) return LictorError.NOT_RECLAIMABLE
        val token = snap.persisted.token ?: return LictorError.NOT_RECLAIMABLE
        val dev = devOf(k)
        var ts = nowSec() + clockShiftSec
        var retried = false
        while (true) {
            val proof = try {
                ReclaimProof.proof(k, token, ts)
            } catch (e: KeyUnavailableException) {
                return LictorError.KEY_UNAVAILABLE
            }
            val r = api.reclaim(token, dev, label(), ts, proof)
            if (r.status == 200) return acceptToken(r.json?.stringOrNull("token"), dev, clearFlow = true)
            val code = r.errorCode
            when {
                r.status == 401 && code == "invalid_proof" -> {
                    if (retried) return LictorError.CLOCK
                    val serverTime = r.serverTime ?: return LictorError.SERVER
                    retried = true
                    clockShiftSec = serverTime - nowSec()
                    ts = serverTime
                }
                r.status == 401 && code == "invalid_token" -> return giveUpReclaim()
                r.status == 403 && code == "device_revoked" && r.reclaimable == false -> return giveUpReclaim()
                r.status == 403 && code == "license_revoked" -> {
                    markLicenseRevoked()
                    return LictorError.LICENSE_REVOKED
                }
                else -> return ApiClient.errorOf(r)
            }
        }
    }

    private fun reclaimPossible(): Boolean {
        val p = snap.persisted
        return p.revokedReason == RevokedReason.DEVICE && p.revokedReclaimable && p.token != null
    }

    private fun giveUpReclaim(): LictorError {
        commit(snap.persisted.copy(token = null, revokedReason = RevokedReason.DEVICE, revokedReclaimable = false), null)
        return LictorError.NOT_RECLAIMABLE
    }

    private companion object {
        const val VERIFIER_BYTES = 32
        const val MAX_LABEL_RUNES = 32
        const val OFFER_TTL_SEC = 10 * 60L
        val OFFER_PRICE_RE = Regex("^[0-9]{1,9}(\\.[0-9]{1,2})?$")
        val OFFER_CURRENCY_RE = Regex("^[A-Z]{3}$")
        val INVOICE_RE = Regex("^[0-9]{1,20}$")
        val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
