package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.RevokedReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LicensePolicyTest {
    private val iat = 1_700_000_000L
    private val exp = iat + 30 * 86400
    private val payload = TokenPayload(1, "premium", "dev", iat, exp)
    private val p = PersistedState(token = "t")

    private fun state(now: Long, s: PersistedState = p) = LicensePolicy.state(now, s, payload, 14)

    @Test
    fun activeGraceExpiredBoundaries() {
        assertEquals(LicenseState.Active(exp), state(iat))
        assertEquals(LicenseState.Active(exp), state(exp - 1))
        assertEquals(LicenseState.Grace(exp, exp + 14 * 86400), state(exp))
        assertEquals(LicenseState.Grace(exp, exp + 14 * 86400), state(exp + 14 * 86400 - 1))
        assertEquals(LicenseState.Expired, state(exp + 14 * 86400))
        assertEquals(LicenseState.Expired, LicensePolicy.state(exp, p, payload, 0))
    }

    @Test
    fun clockBehind() {
        assertEquals("20 minutes behind", LicenseState.Active(exp), state(iat - 1200))
        assertEquals("exactly a day behind", LicenseState.Active(exp), state(iat - 86400))
        assertEquals(LicenseState.ClockInvalid, state(iat - 86401))
        assertFalse(LicensePolicy.clockWarning(iat - 86400, p, payload))
        assertTrue(LicensePolicy.clockWarning(iat - 86401, p, payload))
        assertTrue(LicensePolicy.clockWarning(iat, p.copy(aheadFlag = true), payload))
    }

    @Test
    fun noTokenAndRevokedPriority() {
        assertEquals(LicenseState.NotActivated, LicensePolicy.state(iat, PersistedState(), null, 14))
        val revoked = p.copy(revokedReason = RevokedReason.DEVICE, revokedReclaimable = true)
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), state(iat, revoked))
        // revoked wins over the clock check, and no refresh is started because of the clock warning
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), state(iat - 5 * 86400, revoked))
        assertFalse(LicensePolicy.shouldRefresh(iat - 5 * 86400, revoked.copy(aheadFlag = true), payload, 14))
        assertFalse(LicensePolicy.clockWarning(iat, PersistedState(), null))
    }

    private fun due(now: Long, s: PersistedState = p) = LicensePolicy.shouldRefresh(now, s, payload, 14)

    @Test
    fun refreshThresholdIsTheLastThird() {
        assertFalse("11 days left", due(exp - 11 * 86400))
        assertTrue("10 days left", due(exp - 10 * 86400))
        assertTrue(due(exp - 86400))
    }

    @Test
    fun throttling() {
        val now = exp - 5 * 86400
        assertFalse(due(now, p.copy(lastRefreshAttempt = now - 86399)))
        assertTrue(due(now, p.copy(lastRefreshAttempt = now - 86400)))
        // grace and expired: once per hour
        val g = exp + 86400
        assertFalse(due(g, p.copy(lastRefreshAttempt = g - 3599)))
        assertTrue(due(g, p.copy(lastRefreshAttempt = g - 3600)))
        val e = exp + 30 * 86400
        assertFalse(due(e, p.copy(lastRefreshAttempt = e - 10)))
        assertTrue(due(e, p.copy(lastRefreshAttempt = e - 3600)))
        // the last attempt in the future (clock went back): not throttled
        assertTrue(due(now, p.copy(lastRefreshAttempt = now + 100000)))
        assertTrue(due(g, p.copy(lastRefreshAttempt = g + 1)))
    }

    @Test
    fun clockWarningForcesHourlyRefresh() {
        val early = iat + 86400
        assertFalse(due(early))
        assertTrue(due(early, p.copy(aheadFlag = true)))
        assertFalse(due(early, p.copy(aheadFlag = true, lastRefreshAttempt = early - 100)))
        assertTrue(due(early, p.copy(aheadFlag = true, lastRefreshAttempt = early - 3600)))
        // behind by two days: ClockInvalid, refresh is allowed hourly
        val behind = iat - 2 * 86400
        assertTrue(due(behind))
        assertFalse(due(behind, p.copy(lastRefreshAttempt = behind - 60)))
    }

    @Test
    fun noRefreshWithoutToken() {
        assertFalse(LicensePolicy.shouldRefresh(exp, PersistedState(), null, 14))
    }
}
