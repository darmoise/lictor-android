package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.LicenseState

/** Policy constants and the pure state computation. All times are epoch seconds unless noted. */
internal object LicensePolicy {
    /** A refresh is due when `exp - now <= (exp - iat) / REFRESH_DIVISOR`. */
    const val REFRESH_DIVISOR = 3L
    const val REFRESH_THROTTLE_ACTIVE_SEC = 24 * 3600L
    const val REFRESH_THROTTLE_OTHER_SEC = 3600L

    /** The device clock may lag behind `iat` by this much before the state becomes ClockInvalid. */
    const val CLOCK_TOLERANCE_SEC = 86400L

    const val CLAIM_INTERVAL_MS = 2000L
    const val CLAIM_SESSION_MS = 120_000L

    /** A stored verifier older than this is dropped (only when the clock did not go backwards). */
    const val FLOW_MAX_AGE_SEC = 30 * 86400L
    const val BACKGROUND_DEBOUNCE_MS = 1000L

    /** The state at [nowSec]; revocation comes first, then the token and the clock. */
    fun state(nowSec: Long, p: PersistedState, payload: TokenPayload?, graceDays: Int): LicenseState {
        val reason = p.revokedReason
        if (reason != null) return LicenseState.Revoked(reason, p.revokedReclaimable)
        if (p.token == null || payload == null) return LicenseState.NotActivated
        if (nowSec < payload.iat - CLOCK_TOLERANCE_SEC) return LicenseState.ClockInvalid
        if (nowSec < payload.exp) return LicenseState.Active(payload.exp)
        val graceEnds = payload.exp + graceDays * 86400L
        if (nowSec < graceEnds) return LicenseState.Grace(payload.exp, graceEnds)
        return LicenseState.Expired
    }

    /** True when the clock looks wrong: it was far ahead when the token arrived, or is far behind `iat` now. */
    fun clockWarning(nowSec: Long, p: PersistedState, payload: TokenPayload?): Boolean {
        if (p.token == null || payload == null) return false
        return p.aheadFlag || nowSec < payload.iat - CLOCK_TOLERANCE_SEC
    }

    /** Whether a silent refresh should be attempted now. Never while the license or device is revoked. */
    fun shouldRefresh(nowSec: Long, p: PersistedState, payload: TokenPayload?, graceDays: Int): Boolean {
        if (p.revokedReason != null || p.token == null || payload == null) return false
        val warning = clockWarning(nowSec, p, payload)
        val due: Boolean
        val throttle: Long
        when (state(nowSec, p, payload, graceDays)) {
            is LicenseState.Active ->
                if (warning) {
                    due = true
                    throttle = REFRESH_THROTTLE_OTHER_SEC
                } else {
                    due = payload.exp - nowSec <= (payload.exp - payload.iat) / REFRESH_DIVISOR
                    throttle = REFRESH_THROTTLE_ACTIVE_SEC
                }
            is LicenseState.Grace, LicenseState.Expired, LicenseState.ClockInvalid -> {
                due = true
                throttle = REFRESH_THROTTLE_OTHER_SEC
            }
            else -> return false
        }
        if (!due) return false
        // A last attempt in the future means the clock went back: do not throttle.
        val last = p.lastRefreshAttempt
        return last > nowSec || nowSec - last >= throttle
    }
}
