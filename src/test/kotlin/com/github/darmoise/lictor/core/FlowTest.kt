package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.FlowState
import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.RevokedReason
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest

class FlowTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.newFolder()) }

    @After
    fun noErrors() = h.assertNoInternalErrors()

    private fun claimStatuses(vararg answers: com.github.darmoise.lictor.core.HttpResult) {
        val iterator = answers.iterator()
        var last = answers.last()
        h.routes["/v1/flow/claim"] = { if (iterator.hasNext()) iterator.next().also { r -> last = r } else last }
    }

    @Test
    fun buyHappyPath() {
        assertNull(h.startBuy())
        assertEquals(listOf("https://license.example.com/f/f1"), h.urls.opened)
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)

        val start = h.http.requests.first { it.path == "/v1/flow/start" }.body!!
        assertEquals("app1", start.getString("app_id"))
        assertEquals("buy", start.getString("kind"))
        assertEquals("Pixel 7", start.getString("device_label"))
        val verifier = h.persisted.verifier!!
        val vBytes = Base64Url.decode(verifier)!!
        assertEquals(32, vBytes.size)
        assertEquals(Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(vBytes)), start.getString("challenge"))
        assertEquals(1, h.count("/v1/health"))
        assertEquals(0, h.count("/v1/flow/claim"))

        val token = h.token()
        claimStatuses(json(200, """{"status":"pending"}"""), json(200, """{"status":"pending"}"""), h.tokenResponse(token))
        h.foreground()
        assertEquals(FlowState.InProgress(FlowKind.BUY, true), h.manager.flow)
        assertEquals(1, h.count("/v1/flow/claim"))
        val claim = h.http.requests.last { it.path == "/v1/flow/claim" }.body!!
        assertEquals(verifier, claim.getString("verifier"))
        assertEquals(h.dev, claim.getString("device_pubkey"))
        h.sched.advance(1999)
        assertEquals(1, h.count("/v1/flow/claim"))
        h.sched.advance(1)
        assertEquals(2, h.count("/v1/flow/claim"))
        h.sched.advance(2000)
        assertEquals(3, h.count("/v1/flow/claim"))

        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(FlowState.Idle, h.manager.flow)
        assertNull(h.persisted.verifier)
        assertEquals(token, h.persisted.token)
        h.sched.advance(60_000)
        assertEquals(3, h.count("/v1/flow/claim"))
        assertEquals(
            listOf(FlowState.InProgress(FlowKind.BUY, false), FlowState.InProgress(FlowKind.BUY, true), FlowState.Idle),
            h.flowEvents,
        )
        assertTrue(h.licenseEvents.last() is LicenseState.Active)
    }

    @Test
    fun restoreKindIsSent() {
        assertNull(h.startRestore())
        assertEquals("restore", h.http.requests.first { it.path == "/v1/flow/start" }.body!!.getString("kind"))
        assertEquals(FlowState.InProgress(FlowKind.RESTORE, false), h.manager.flow)
    }

    @Test
    fun failedAndExpiredEraseTheVerifier() {
        for ((status, error) in listOf("failed" to LictorError.FLOW_FAILED, "expired" to LictorError.FLOW_EXPIRED)) {
            h.startBuy()
            claimStatuses(json(200, """{"status":"$status"}"""))
            h.foreground()
            assertEquals(FlowState.Failed(error), h.manager.flow)
            assertNull(h.persisted.verifier)
            val n = h.count("/v1/flow/claim")
            h.sched.advance(10_000)
            assertEquals(n, h.count("/v1/flow/claim"))
            h.background()
            // a new start resets the failure
            h.routes["/v1/flow/claim"] = { json(200, """{"status":"pending"}""") }
            h.startBuy()
            assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
            h.manager.cancelFlow()
            h.sched.run()
        }
    }

    @Test
    fun noNetworkOnStartDoesNotOpenTheBrowser() {
        h.offline("/v1/health")
        assertEquals(LictorError.NETWORK, h.startBuy())
        assertTrue(h.urls.opened.isEmpty())
        h.routes["/v1/health"] = { json(200, """{"ok":true,"protocol":1}""") }
        h.offline("/v1/flow/start")
        assertEquals(LictorError.NETWORK, h.startRestore())
        assertTrue(h.urls.opened.isEmpty())
        assertNull(h.persisted.verifier)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun foreignOrInsecureUrlIsABadResponse() {
        val bad = listOf(
            "http://license.example.com/f/x", "https://evil.example.com/f/x", "https://license.example.com.evil.example.org/f/x",
            "https://license.example.com@evil.example.org/f/x", "https://license.example.com:8443/f/x", "/f/x", "javascript:alert(1)",
        )
        for (url in bad) {
            h.routes["/v1/flow/start"] = { json(201, """{"flow_id":"f","url":"$url","expires_in":1}""") }
            assertEquals(url, LictorError.BAD_RESPONSE, h.startBuy())
        }
        h.routes["/v1/flow/start"] = { json(201, """{"flow_id":"f","expires_in":1}""") }
        assertEquals(LictorError.BAD_RESPONSE, h.startBuy())
        assertTrue(h.urls.opened.isEmpty())
        assertNull(h.persisted.verifier)
        // the same origin written differently is accepted
        h.routes["/v1/flow/start"] = { json(201, """{"flow_id":"f","url":"https://LICENSE.example.com:443/f/x","expires_in":1}""") }
        assertNull(h.startBuy())
    }

    @Test
    fun healthChecks() {
        h.routes["/v1/health"] = { json(200, """{"ok":true,"protocol":2}""") }
        assertEquals(LictorError.UNSUPPORTED_SERVER, h.startBuy())
        assertEquals(0, h.count("/v1/flow/start"))
        assertTrue(h.urls.opened.isEmpty())
        h.routes["/v1/health"] = { json(503, "") }
        assertEquals(LictorError.SERVER, h.startBuy())
        h.routes["/v1/health"] = { json(200, """{"ok":true}""") }
        assertEquals(LictorError.BAD_RESPONSE, h.startBuy())
        h.routes["/v1/health"] = { json(200, """{"ok":true,"protocol":"1"}""") }
        assertEquals(LictorError.BAD_RESPONSE, h.startBuy())
        h.routes["/v1/health"] = { json(200, """{"ok":true,"protocol":1}""") }
        assertNull(h.startBuy())
        assertNull(h.startBuy())
        assertEquals("health is checked once per process", 5, h.count("/v1/health"))
    }

    @Test
    fun startErrors() {
        h.routes["/v1/flow/start"] = { json(400, errorBody("unknown_app")) }
        assertEquals(LictorError.UNKNOWN_APP, h.startBuy())
        h.routes["/v1/flow/start"] = { json(400, errorBody("invalid_request")) }
        assertEquals(LictorError.SERVER, h.startBuy())
        h.routes["/v1/flow/start"] = { json(429, errorBody("rate_limited")) }
        assertEquals(LictorError.RATE_LIMITED, h.startBuy())
        h.routes["/v1/flow/start"] = { json(500, errorBody("internal_error")) }
        assertEquals(LictorError.SERVER, h.startBuy())
        h.routes["/v1/flow/start"] = { json(302, "") }
        assertEquals(LictorError.SERVER, h.startBuy())
        assertTrue(h.urls.opened.isEmpty())
    }

    @Test
    fun noBrowserErasesTheVerifier() {
        h.urls.result = false
        assertEquals(LictorError.NO_BROWSER, h.startBuy())
        assertNull(h.persisted.verifier)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun keyUnavailableOnStart() {
        h.keys.failing = true
        assertEquals(LictorError.KEY_UNAVAILABLE, h.startBuy())
        assertTrue(h.urls.opened.isEmpty())
        assertEquals(0, h.count("/v1/flow/start"))
    }

    @Test
    fun secondStartReplacesTheVerifier() {
        h.startBuy()
        val first = h.persisted.verifier
        h.startBuy()
        assertNotEquals(first, h.persisted.verifier)
    }

    @Test
    fun pollingStopsAfterTwoMinutes() {
        h.startBuy()
        h.foreground()
        h.sched.advance(200_000)
        assertEquals(61, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
        assertNotNull(h.persisted.verifier)
        // the next foreground is a new session
        h.background()
        h.foreground()
        assertEquals(62, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, true), h.manager.flow)
    }

    private fun assertNotNull(v: Any?) = assertTrue(v != null)

    @Test
    fun backgroundStopsPollingWithDebounceAndForegroundResumes() {
        h.startBuy()
        h.foreground()
        h.sched.advance(2000)
        assertEquals(2, h.count("/v1/flow/claim"))
        h.tracker.activityStopped(1)
        h.sched.advance(999)
        h.sched.advance(1) // the debounce ends here, before the next poll is due at 4000
        h.sched.advance(10_000)
        assertEquals(2, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
        h.foreground()
        assertEquals(3, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, true), h.manager.flow)
    }

    @Test
    fun rotationDoesNotInterruptOrRestartTheSession() {
        h.startBuy()
        h.foreground()
        h.sched.advance(100_000)
        assertEquals(51, h.count("/v1/flow/claim"))
        h.tracker.activityStopped(1) // rotation: stop, then start within a second
        h.sched.advance(400)
        h.foreground()
        h.sched.advance(2000)
        assertEquals(FlowState.InProgress(FlowKind.BUY, true), h.manager.flow)
        h.sched.advance(30_000)
        // the 120 s window was not restarted by the rotation
        assertEquals(61, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
    }

    @Test
    fun processRestartWithAStoredVerifier() {
        h.startBuy()
        h.build()
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
        h.routes["/v1/flow/claim"] = { h.tokenResponse(h.token()) }
        h.foreground()
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun verifierIsNotExpiredLocallyOnlyByTheSafetyLimit() {
        h.startBuy()
        h.sched.advance(10 * DAY * 1000)
        h.foreground()
        assertEquals("still polling after 10 days", 1, h.count("/v1/flow/claim"))
        h.background()
        h.sched.advance(21 * DAY * 1000)
        h.foreground()
        assertEquals("30 days passed: dropped without a request", 1, h.count("/v1/flow/claim"))
        assertNull(h.persisted.verifier)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun clockGoingBackDoesNotDropTheVerifier() {
        h.startBuy()
        h.sched.nowMs -= 90 * DAY * 1000
        h.foreground()
        assertNotNull(h.persisted.verifier)
        assertEquals(1, h.count("/v1/flow/claim"))
    }

    @Test
    fun evictionLimitKeepsTheVerifierAndRetriesNextSession() {
        h.startRestore()
        claimStatuses(json(429, errorBody("eviction_limit")))
        h.foreground()
        assertEquals(FlowState.Failed(LictorError.EVICTION_LIMIT), h.manager.flow)
        assertNotNull(h.persisted.verifier)
        h.sched.advance(10_000)
        assertEquals(1, h.count("/v1/flow/claim"))
        h.background()
        h.routes["/v1/flow/claim"] = { h.tokenResponse(h.token()) }
        h.foreground()
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(FlowState.Idle, h.manager.flow)
        assertTrue(h.flowEvents.contains(FlowState.InProgress(FlowKind.RESTORE, true)))
    }

    @Test
    fun licenseRevokedOnClaimDoesNotTouchTheCurrentLicense() {
        val token = h.token()
        h.withToken(token)
        h.startRestore()
        claimStatuses(json(403, errorBody("license_revoked")))
        h.foreground()
        assertEquals(FlowState.Failed(LictorError.LICENSE_REVOKED), h.manager.flow)
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(token, h.persisted.token)
        assertNull(h.persisted.revokedReason)
        assertNull(h.persisted.verifier)
        h.sched.advance(10_000)
        assertEquals(1, h.count("/v1/flow/claim"))
    }

    @Test
    fun windowIsMeasuredWithMonotonicTime() {
        h.startBuy()
        h.foreground()
        h.sched.nowMs += 10 * DAY * 1000 // the wall clock jumps forward
        h.sched.advance(130_000)
        // a wall-clock window would have ended at once; the monotonic one lasts the full two minutes
        assertTrue("claims: ${h.count("/v1/flow/claim")}", h.count("/v1/flow/claim") in 61..63)
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
    }

    @Test
    fun unexpectedFailureEndsTheSessionAndKeepsTheVerifier() {
        h.startBuy()
        h.routes["/v1/flow/claim"] = { throw IllegalStateException("boom") }
        h.foreground()
        assertEquals(1, h.errors.size)
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
        assertNotNull(h.persisted.verifier)
        h.sched.advance(10_000)
        assertEquals(1, h.count("/v1/flow/claim"))
        h.errors.clear()
        h.background()
        h.routes["/v1/flow/claim"] = { h.tokenResponse(h.token()) }
        h.foreground()
        assertTrue(h.manager.state is LicenseState.Active)
    }

    @Test
    fun unexpectedFailureInRefreshStillPublishes() {
        val iat = h.nowSec - 25 * DAY
        h.withToken(h.token(iat = iat, exp = iat + 30 * DAY))
        h.routes["/v1/refresh"] = { throw IllegalStateException("boom") }
        h.sched.nowMs += 6 * DAY * 1000 // into the grace period
        h.foreground()
        assertEquals(1, h.errors.size)
        assertTrue(h.licenseEvents.last() is LicenseState.Grace)
        h.errors.clear()
    }

    @Test
    fun operationsReportServerOnUnexpectedFailure() {
        h.routes["/v1/activate_code"] = { throw IllegalStateException("boom") }
        assertEquals(LictorError.SERVER, h.activate("K7F3-Q9XM"))
        h.errors.clear()
    }

    @Test
    fun rateLimitedStopsUntilNextForeground() {
        h.startBuy()
        claimStatuses(json(429, errorBody("rate_limited")), json(200, """{"status":"pending"}"""))
        h.foreground()
        h.sched.advance(20_000)
        assertEquals(1, h.count("/v1/flow/claim"))
        assertEquals(FlowState.InProgress(FlowKind.BUY, false), h.manager.flow)
        assertNotNull(h.persisted.verifier)
        h.background()
        h.foreground()
        assertEquals(2, h.count("/v1/flow/claim"))
    }

    @Test
    fun lostResponsesAreRetriedAndServerErrorsAreSilent() {
        h.startBuy()
        var n = 0
        val token = h.token()
        h.routes["/v1/flow/claim"] = {
            when (n++) {
                0 -> throw IOException("lost")
                1 -> json(502, errorBody("provider_error"))
                2 -> json(500, "oops")
                else -> h.tokenResponse(token)
            }
        }
        h.foreground()
        h.sched.advance(10_000)
        assertEquals(4, h.count("/v1/flow/claim"))
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun cancelFlowErasesTheVerifierAndStopsPolling() {
        h.startBuy()
        h.foreground()
        h.manager.cancelFlow()
        h.sched.advance(10_000)
        assertEquals(1, h.count("/v1/flow/claim"))
        assertNull(h.persisted.verifier)
        assertEquals(FlowState.Idle, h.manager.flow)
    }

    @Test
    fun badTokenFromClaimIsNotStored() {
        val other = TokenMinterHolder.other
        val tokens = listOf(
            other.mint(h.dev, h.nowSec - 100, h.nowSec + DAY),
            h.token(product = "other"),
            h.token(dev = "AAAA"),
            "garbage",
        )
        for (t in tokens) {
            h.startBuy()
            h.routes["/v1/flow/claim"] = { h.tokenResponse(t) }
            h.foreground()
            assertEquals(LicenseState.NotActivated, h.manager.state)
            assertNull(h.persisted.token)
            assertEquals(FlowState.Failed(LictorError.BAD_RESPONSE), h.manager.flow)
            assertNull(h.persisted.verifier)
            h.background()
        }
    }

    @Test
    fun noClaimWhileTheKeyIsUnavailable() {
        h.startBuy()
        h.keys.failing = true
        h.foreground()
        assertEquals(0, h.count("/v1/flow/claim"))
        h.background()
        h.keys.failing = false
        h.foreground()
        assertEquals(1, h.count("/v1/flow/claim"))
    }
}

internal object TokenMinterHolder {
    val other by lazy { com.github.darmoise.lictor.TokenMinter.random() }
}
