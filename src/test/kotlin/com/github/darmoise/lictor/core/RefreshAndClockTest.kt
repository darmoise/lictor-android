package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.RevokedReason
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.SocketTimeoutException

class RefreshAndClockTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.newFolder()) }

    @After
    fun noErrors() = h.assertNoInternalErrors()

    private fun premium() = h.manager.state.let { it is LicenseState.Active || it is LicenseState.Grace }

    @Test
    fun refreshStartsOnlyInTheLastThird() {
        val iat = h.nowSec - 19 * DAY // 30-day token with 11 days left
        val token = h.token(iat = iat, exp = iat + 30 * DAY)
        h.withToken(token)
        h.refreshOk()
        h.foreground()
        assertEquals(0, h.count("/v1/refresh"))
        h.sched.advance(DAY * 1000 - 1000) // 10 days and one second left
        h.manager.checkNow()
        h.sched.run()
        assertEquals(0, h.count("/v1/refresh"))
        h.sched.advance(1000) // exactly 10 days left
        h.manager.checkNow()
        h.sched.run()
        assertEquals(1, h.count("/v1/refresh"))
        val req = h.http.requests.last { it.path == "/v1/refresh" }.body!!
        assertEquals(token, req.getString("token"))
        assertEquals(h.dev, req.getString("device_pubkey"))
        assertTrue((h.manager.state as LicenseState.Active).expiresAtEpochSec > iat + 30 * DAY)
    }

    @Test
    fun refreshRunsAfterProcessStartToo() {
        val iat = h.nowSec - 25 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        h.refreshOk()
        h.manager.start()
        h.sched.run()
        assertEquals(1, h.count("/v1/refresh"))
    }

    @Test
    fun throttlingActiveDayAndGraceHour() {
        val iat = h.nowSec - 25 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        h.offline("/v1/refresh")
        h.foreground()
        assertEquals(1, h.count("/v1/refresh"))
        h.sched.advance(DAY * 1000 - 1000)
        h.manager.checkNow(); h.sched.run()
        assertEquals("less than a day since the failed attempt", 1, h.count("/v1/refresh"))
        h.sched.advance(1000)
        h.manager.checkNow(); h.sched.run()
        assertEquals(2, h.count("/v1/refresh"))
        // into the grace period: once per hour
        h.sched.advance(10 * DAY * 1000)
        assertTrue(h.manager.state is LicenseState.Grace)
        h.manager.checkNow(); h.sched.run()
        assertEquals(3, h.count("/v1/refresh"))
        h.sched.advance(3599_000)
        h.manager.checkNow(); h.sched.run()
        assertEquals(3, h.count("/v1/refresh"))
        h.sched.advance(1000)
        h.manager.checkNow(); h.sched.run()
        assertEquals(4, h.count("/v1/refresh"))
        assertTrue(premium())
    }

    @Test
    fun failuresNeverChangeTheState() {
        val iat = h.nowSec - 70 * DAY
        val token = h.token(iat = iat, exp = iat + 100 * DAY) // 30 days left, due since 33
        h.withToken(token)
        val expected = h.manager.state
        assertTrue(expected is LicenseState.Active)
        val answers = listOf<() -> com.github.darmoise.lictor.core.HttpResult>(
            { throw SocketTimeoutException("t") },
            { throw IOException("down") },
            { json(500, errorBody("internal_error")) },
            { json(502, errorBody("provider_error")) },
            { json(503, "") },
            { json(401, errorBody("invalid_token")) },
            { json(400, errorBody("invalid_request")) },
            { json(429, errorBody("rate_limited")) },
            { json(403, "{}") },
            { json(200, "garbage") },
            { json(200, """{"token":"junk"}""") },
        )
        for (a in answers) {
            h.routes["/v1/refresh"] = { a() }
            h.sched.advance(DAY * 1000)
            h.manager.checkNow(); h.sched.run()
            assertEquals(expected, h.manager.state)
            assertEquals(token, h.persisted.token)
        }
        assertEquals(answers.size, h.count("/v1/refresh"))
        // the same in the grace period (30 + 14 days from the start, we are at day 11 now)
        h.sched.advance(32 * DAY * 1000)
        assertTrue(h.manager.state is LicenseState.Grace)
        for (a in answers) {
            h.routes["/v1/refresh"] = { a() }
            h.sched.advance(3600_000)
            h.manager.checkNow(); h.sched.run()
            assertTrue(h.manager.state is LicenseState.Grace)
        }
    }

    @Test
    fun expiredTokenIsRenewedByTheServerAndBecomesActiveAgain() {
        val iat = h.nowSec - 60 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        assertEquals(LicenseState.Expired, h.manager.state)
        h.refreshOk()
        h.foreground()
        assertTrue(h.manager.state is LicenseState.Active)
        assertTrue(h.licenseEvents.last() is LicenseState.Active)
    }

    @Test
    fun deviceRevokedReclaimableKeepsTheOldToken() {
        val token = h.token(iat = h.nowSec - 25 * DAY, exp = h.nowSec + 5 * DAY)
        h.withToken(token)
        h.refreshAnswer(h.revoked("device_revoked", true))
        h.foreground()
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
        assertEquals(token, h.persisted.token)
        assertFalse(premium())
        val n = h.count("/v1/refresh")
        h.sched.advance(3 * DAY * 1000)
        h.manager.checkNow(); h.sched.run()
        assertEquals("no automatic refresh while revoked", n, h.count("/v1/refresh"))
        // the marker survives a restart
        h.build()
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
    }

    @Test
    fun deviceRevokedNotReclaimableErasesTheToken() {
        h.withToken(h.token(iat = h.nowSec - 25 * DAY, exp = h.nowSec + 5 * DAY))
        h.refreshAnswer(h.revoked("device_revoked", false))
        h.foreground()
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, false), h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun licenseRevokedErasesTheToken() {
        h.withToken(h.token(iat = h.nowSec - 25 * DAY, exp = h.nowSec + 5 * DAY))
        h.refreshAnswer(h.revoked("license_revoked"))
        h.foreground()
        assertEquals(LicenseState.Revoked(RevokedReason.LICENSE, false), h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun revokedMarkerIsClearedByActivation() {
        h.withToken(h.token(iat = h.nowSec - 25 * DAY, exp = h.nowSec + 5 * DAY))
        h.refreshAnswer(h.revoked("license_revoked"))
        h.foreground()
        h.routes["/v1/activate_code"] = { h.tokenResponse(h.token()) }
        assertNull(h.activate("K7F3-Q9XM"))
        assertTrue(h.manager.state is LicenseState.Active)
    }

    @Test
    fun staleThrottleInTheFutureIsIgnored() {
        val iat = h.nowSec - 25 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY)) { it.copy(lastRefreshAttempt = h.nowSec + 5 * DAY) }
        h.refreshOk()
        h.foreground()
        assertEquals(1, h.count("/v1/refresh"))
    }

    // ---- device clock (policy A) ----

    @Test
    fun clockBehindByMinutesKeepsPremium() {
        h.withToken(h.token(iat = h.nowSec + 20 * 60, exp = h.nowSec + 20 * 60 + 30 * DAY))
        assertTrue(h.manager.state is LicenseState.Active)
        assertTrue(premium())
        assertFalse(h.manager.clockWarning)
    }

    @Test
    fun clockBehindByTwoDaysIsInvalidUntilFixed() {
        val iat = h.nowSec + 2 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        assertEquals(LicenseState.ClockInvalid, h.manager.state)
        assertTrue(h.manager.clockWarning)
        assertFalse(premium())
        // network available: a refresh runs and brings a fresh token
        val fresh = h.token(iat = iat + 5, exp = iat + 5 + 30 * DAY)
        h.routes["/v1/refresh"] = { h.tokenResponse(fresh) }
        h.foreground()
        assertEquals(1, h.count("/v1/refresh"))
        // the token is stored; the clock is still behind, so the state stays invalid
        assertEquals(LicenseState.ClockInvalid, h.manager.state)
        // the user fixes the clock
        h.sched.advance(2 * DAY * 1000)
        assertTrue(h.manager.state is LicenseState.Active)
        assertFalse(h.manager.clockWarning)
    }

    @Test
    fun clockBehindWithoutNetworkNeverGivesPremium() {
        val iat = h.nowSec + 3 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        h.offline("/v1/refresh")
        h.foreground()
        h.sched.advance(DAY * 1000)
        assertEquals("two days behind the issue time", LicenseState.ClockInvalid, h.manager.state)
        assertFalse(premium())
    }

    @Test
    fun clockAheadSetsTheFlagOnReceiptAndItClears() {
        // the device is 60 days ahead of the server time (the token was issued 60 days "ago")
        val serverNow = h.nowSec - 60 * DAY
        val ahead = h.token(iat = serverNow, exp = serverNow + 30 * DAY)
        h.routes["/v1/activate_code"] = { h.tokenResponse(ahead) }
        assertNull(h.activate("K7F3-Q9XM"))
        assertEquals(LicenseState.Expired, h.manager.state)
        assertTrue(h.manager.clockWarning)
        assertTrue(h.persisted.aheadFlag)
        assertFalse(premium())
        // a refresh runs hourly while the flag stands
        val n = h.count("/v1/refresh")
        h.routes["/v1/refresh"] = { json(500, "") }
        h.sched.advance(3600_000)
        h.manager.checkNow(); h.sched.run()
        assertEquals(n + 1, h.count("/v1/refresh"))
        // the clock is fixed, a fresh token arrives
        h.sched.nowMs -= 60 * DAY * 1000
        val fresh = h.token()
        h.routes["/v1/refresh"] = { h.tokenResponse(fresh) }
        h.sched.advance(3600_000)
        h.manager.checkNow(); h.sched.run()
        assertTrue(h.manager.state is LicenseState.Active)
        assertFalse(h.manager.clockWarning)
        assertFalse(h.persisted.aheadFlag)
    }

    @Test
    fun warningChangeNotifiesListeners() {
        h.withToken(h.token(iat = h.nowSec + 2 * DAY, exp = h.nowSec + 32 * DAY))
        h.offline("/v1/refresh")
        h.foreground()
        val before = h.licenseEvents.size
        h.sched.advance(3 * DAY * 1000)
        h.manager.checkNow(); h.sched.run()
        assertTrue(h.licenseEvents.size > before)
        assertTrue(h.licenseEvents.last() is LicenseState.Active)
    }

    @Test
    fun timeDrivenChangesReachListenersOnForeground() {
        h.withToken(h.token(iat = h.nowSec - 100, exp = h.nowSec + 1000))
        h.offline("/v1/refresh")
        h.foreground()
        h.background()
        h.sched.advance(2000_000)
        h.foreground()
        assertTrue(h.licenseEvents.any { it is LicenseState.Grace })
        h.background()
        h.sched.advance(20 * DAY * 1000)
        h.foreground()
        assertEquals(LicenseState.Expired, h.licenseEvents.last())
    }

    @Test
    fun storedTokenForAnotherDeviceIsErased() {
        h.withToken(h.token(dev = "AAAA"))
        assertEquals(LicenseState.NotActivated, h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun storedTokenWithBadSignatureOrProductIsErased() {
        h.withToken(TokenMinterHolder.other.mint(h.dev, h.nowSec, h.nowSec + DAY))
        assertEquals(LicenseState.NotActivated, h.manager.state)
        assertNull(h.persisted.token)
        h.withToken(h.token(product = "x"))
        assertNull(h.persisted.token)
    }

    @Test
    fun signatureIsNotRecomputedWhileTheTokenIsUnchanged() {
        h.withToken(h.token())
        // Reading the state many times must not touch the verifier: it works from the cached payload.
        val start = System.nanoTime()
        repeat(20000) { h.manager.state }
        val ms = (System.nanoTime() - start) / 1e6
        assertTrue("20000 reads took $ms ms", ms < 1000)
    }

    // ---- Keystore trouble at start ----

    @Test
    fun keyUnavailableAtStartKeepsTheTokenAndSkipsNetworkWork() {
        val iat = h.nowSec - 25 * DAY
        val token = h.token(iat = iat, exp = iat + 30 * DAY)
        h.store.save(PersistedState(token = token))
        h.keys.failing = true
        h.build()
        assertTrue("state computed without the dev check", h.manager.state is LicenseState.Active)
        assertEquals(token, h.persisted.token)
        h.refreshOk()
        h.foreground()
        h.manager.checkNow(); h.sched.run()
        assertEquals("no refresh while the dev is unverified", 0, h.count("/v1/refresh"))
        assertEquals(token, h.persisted.token)
        // the key comes back: the dev is verified on the next foreground and the refresh may run
        h.keys.failing = false
        h.manager.checkNow(); h.sched.run()
        assertEquals(1, h.count("/v1/refresh"))
    }

    @Test
    fun keyReplacedWhileUnavailableErasesTheTokenOnceTheKeyIsBack() {
        val token = h.token()
        h.store.save(PersistedState(token = token))
        h.keys.failing = true
        h.build()
        assertTrue(h.manager.state is LicenseState.Active)
        h.keys.key = com.github.darmoise.lictor.JdkDeviceKey() // a different key is created
        h.keys.failing = false
        h.foreground()
        assertEquals(LicenseState.NotActivated, h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun reclaimNeedsAVerifiedDevice() {
        h.store.save(PersistedState(token = h.token(), revokedReason = RevokedReason.DEVICE, revokedReclaimable = true))
        h.keys.failing = true
        h.build()
        assertEquals(LictorError.KEY_UNAVAILABLE, h.reclaim())
        assertEquals(0, h.count("/v1/reclaim"))
    }
}

class KeyMarkerManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun theMarkerIsPersistedAndTheTokenSurvivesAKeyThatIsUnavailable() {
        val h = Harness(tmp.newFolder())
        val token = h.token()
        h.store.save(PersistedState(token = token))
        h.keys.failing = true
        h.build()
        val usage = h.keys.usage!!
        assertTrue(usage.inUse)
        usage.setMissingSince(h.nowSec)
        assertEquals(h.nowSec, h.persisted.keyMissingSince)
        assertEquals(token, h.persisted.token)
        assertTrue(h.manager.state is LicenseState.Active)
        // a later write (for example a refresh attempt) does not lose the marker
        h.manager.checkNow(); h.sched.run()
        h.keys.failing = false
        h.manager.checkNow(); h.sched.run()
        assertEquals(h.nowSec, h.persisted.keyMissingSince)
        usage.setMissingSince(0)
        assertEquals(0L, h.persisted.keyMissingSince)
        h.assertNoInternalErrors()
    }
}
