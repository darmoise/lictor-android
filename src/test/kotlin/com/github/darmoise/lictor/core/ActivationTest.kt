package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.FlowState
import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ActivationTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.newFolder()) }

    @After
    fun noErrors() = h.assertNoInternalErrors()

    @Test
    fun codeIsNormalizedAndActivates() {
        val token = h.token()
        h.routes["/v1/activate_code"] = { r ->
            assertEquals("K7F3Q9XM", r.body!!.getString("code"))
            assertEquals(h.dev, r.body.getString("device_pubkey"))
            assertEquals("Pixel 7", r.body.getString("device_label"))
            json(200, """{"status":"ok","token":"$token","kid":"k","license":{"id":"x"},"email_masked":"u***@example.com","new_field":1}""")
        }
        assertNull(h.activate(" k7f3-q9xm "))
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(token, h.persisted.token)
        assertEquals(1, h.count("/v1/activate_code"))
    }

    @Test
    fun invalidInputFailsWithoutNetwork() {
        for (c in listOf("", "K7F3-Q9X", "K7F3-Q9XU", "K7F3-Q9XMM", "K7F3-Q9X!")) {
            assertEquals(c, LictorError.INVALID_CODE, h.activate(c))
        }
        assertEquals(0, h.http.requests.size)
    }

    @Test
    fun serverErrors() {
        val cases = listOf(
            json(401, errorBody("invalid_code")) to LictorError.INVALID_CODE,
            json(429, errorBody("rate_limited")) to LictorError.RATE_LIMITED,
            json(429, errorBody("eviction_limit")) to LictorError.EVICTION_LIMIT,
            json(403, errorBody("license_revoked")) to LictorError.LICENSE_REVOKED,
            json(400, errorBody("invalid_request")) to LictorError.SERVER,
            json(500, errorBody("internal_error")) to LictorError.SERVER,
            json(503, "<html>") to LictorError.SERVER,
            json(401, "not json") to LictorError.SERVER,
        )
        for ((answer, error) in cases) {
            h.routes["/v1/activate_code"] = { answer }
            assertEquals("${answer.status} ${answer.body}", error, h.activate("K7F3-Q9XM"))
        }
        h.offline("/v1/activate_code")
        assertEquals(LictorError.NETWORK, h.activate("K7F3-Q9XM"))
        assertEquals(LicenseState.NotActivated, h.manager.state)
    }

    @Test
    fun badTokensAreNotStored() {
        val other = TokenMinterHolder.other
        for (t in listOf(other.mint(h.dev, h.nowSec, h.nowSec + DAY), h.token(product = "x"), h.token(dev = "AAAA"), "")) {
            h.routes["/v1/activate_code"] = { json(200, """{"status":"ok","token":"$t"}""") }
            assertEquals(LictorError.BAD_RESPONSE, h.activate("K7F3-Q9XM"))
            assertNull(h.persisted.token)
        }
        h.routes["/v1/activate_code"] = { json(200, """{"status":"ok"}""") }
        assertEquals(LictorError.BAD_RESPONSE, h.activate("K7F3-Q9XM"))
    }

    @Test
    fun activationEndsARunningFlow() {
        h.startBuy()
        h.routes["/v1/activate_code"] = { h.tokenResponse(h.token()) }
        assertNull(h.activate("K7F3-Q9XM"))
        assertNull(h.persisted.verifier)
        assertEquals(FlowState.Idle, h.manager.flow)
        h.foreground()
        assertEquals(0, h.count("/v1/flow/claim"))
    }

    // ---- RuStore import ----

    private val goodRef = "1234567890"
    private val goodId = "0b5e7a52-6a0b-4e0a-9d3c-1c2b3a4d5e6f"

    private fun import(ref: String, id: String) = h.run { h.manager.importRuStore(ref, id, it) }

    @Test
    fun importValidatesInputLocally() {
        val bad = listOf(
            "" to goodId, "abc" to goodId, "123456789012345678901" to goodId, "12 34" to goodId, goodRef to "",
            goodRef to "0b5e7a52-6a0b-4e0a-9d3c-1c2b3a4d5e6", goodRef to "0b5e7a52-6a0b-4e0a-9d3c-1c2b3a4d5e6g",
            goodRef to "0b5e7a526a0b4e0a9d3c1c2b3a4d5e6f", goodRef to "{0b5e7a52-6a0b-4e0a-9d3c-1c2b3a4d5e6f}",
        )
        for ((r, i) in bad) assertEquals("$r $i", LictorError.INVALID_INPUT, import(r, i))
        assertEquals(0, h.http.requests.size)
    }

    @Test
    fun importSendsTrimmedValuesAndLowercasesTheUuid() {
        val token = h.token()
        h.routes["/v1/import/rustore"] = { r ->
            assertEquals(goodRef, r.body!!.getString("purchase_ref"))
            assertEquals(goodId, r.body.getString("purchase_id"))
            assertEquals(h.dev, r.body.getString("device_pubkey"))
            h.tokenResponse(token)
        }
        assertNull(import(" $goodRef ", " ${goodId.uppercase()} "))
        assertTrue(h.manager.state is LicenseState.Active)
    }

    @Test
    fun importErrors() {
        val cases = listOf(
            json(403, errorBody("purchase_not_verified")) to LictorError.PURCHASE_NOT_VERIFIED,
            json(404, errorBody("provider_disabled")) to LictorError.PROVIDER_DISABLED,
            json(502, errorBody("provider_error")) to LictorError.SERVER,
            json(429, errorBody("rate_limited")) to LictorError.RATE_LIMITED,
            json(429, errorBody("eviction_limit")) to LictorError.EVICTION_LIMIT,
            json(403, errorBody("license_revoked")) to LictorError.LICENSE_REVOKED,
        )
        for ((answer, error) in cases) {
            h.routes["/v1/import/rustore"] = { answer }
            assertEquals("${answer.status}", error, import(goodRef, goodId))
        }
        assertEquals(LicenseState.NotActivated, h.manager.state)
    }

    @Test
    fun keyUnavailableBlocksActivation() {
        h.keys.failing = true
        assertEquals(LictorError.KEY_UNAVAILABLE, h.activate("K7F3-Q9XM"))
        assertEquals(LictorError.KEY_UNAVAILABLE, import(goodRef, goodId))
        assertEquals(0, h.http.requests.size)
        assertTrue(FlowKind.values().isNotEmpty())
    }
}
