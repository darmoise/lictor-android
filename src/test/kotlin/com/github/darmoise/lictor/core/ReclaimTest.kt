package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.LicenseState
import com.github.darmoise.lictor.LictorError
import com.github.darmoise.lictor.RevokedReason
import com.github.darmoise.lictor.errorBody
import com.github.darmoise.lictor.json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.Signature

class ReclaimTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val h by lazy { Harness(tmp.newFolder()) }
    private lateinit var oldToken: String

    @After
    fun noErrors() = h.assertNoInternalErrors()

    private fun revokedDevice(reclaimable: Boolean = true) {
        oldToken = h.token(iat = h.nowSec - 25 * DAY, exp = h.nowSec + 5 * DAY)
        h.store.save(PersistedState(token = oldToken, revokedReason = RevokedReason.DEVICE, revokedReclaimable = reclaimable))
        h.build()
    }

    @Test
    fun success() {
        revokedDevice()
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
        val fresh = h.token()
        h.routes["/v1/reclaim"] = { r ->
            val b = r.body!!
            assertEquals(oldToken, b.getString("token"))
            assertEquals(h.dev, b.getString("device_pubkey"))
            val ts = b.getLong("ts")
            assertEquals(h.nowSec, ts)
            // the proof is a DER signature of the documented message by the device key
            val s = Signature.getInstance("SHA256withECDSA")
            s.initVerify((h.keys.key as com.github.darmoise.lictor.JdkDeviceKey).pair.public)
            s.update("lictor.reclaim.v1.$oldToken.$ts".toByteArray())
            assertTrue(s.verify(Base64Url.decode(b.getString("proof"))))
            json(200, """{"token":"$fresh","kid":"k","replaced_device":true}""")
        }
        assertNull(h.reclaim())
        assertTrue(h.manager.state is LicenseState.Active)
        assertEquals(fresh, h.persisted.token)
        assertNull(h.persisted.revokedReason)
    }

    @Test
    fun retriesOnceWithServerTime() {
        revokedDevice()
        val serverTime = h.nowSec + 4000
        val seen = mutableListOf<Long>()
        val fresh = h.token()
        h.routes["/v1/reclaim"] = { r ->
            val ts = r.body!!.getLong("ts")
            seen += ts
            if (ts == serverTime) json(200, """{"token":"$fresh"}""")
            else json(401, errorBody("invalid_proof", ""","server_time":$serverTime"""))
        }
        assertNull(h.reclaim())
        assertEquals(listOf(h.nowSec, serverTime), seen)
    }

    @Test
    fun secondInvalidProofIsAClockError() {
        revokedDevice()
        h.routes["/v1/reclaim"] = { json(401, errorBody("invalid_proof", ""","server_time":${h.nowSec + 4000}""")) }
        assertEquals(LictorError.CLOCK, h.reclaim())
        assertEquals(2, h.count("/v1/reclaim"))
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
        assertEquals(oldToken, h.persisted.token)
        // the shift lives only in memory and is used by the next attempt
        val seen = mutableListOf<Long>()
        h.routes["/v1/reclaim"] = { r -> seen += r.body!!.getLong("ts"); json(500, "") }
        h.reclaim()
        assertEquals(h.nowSec + 4000, seen.first())
        h.build()
        h.reclaim()
        assertEquals("a new process starts without the shift", h.nowSec, seen.last())
    }

    @Test
    fun notReclaimableStates() {
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim()) // nothing stored
        h.withToken(h.token())
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim()) // not revoked
        revokedDevice(reclaimable = false)
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim())
        h.store.save(PersistedState(revokedReason = RevokedReason.DEVICE, revokedReclaimable = true)) // token missing
        h.build()
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim())
        h.store.save(PersistedState(revokedReason = RevokedReason.LICENSE))
        h.build()
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim())
        assertEquals(0, h.count("/v1/reclaim"))
    }

    @Test
    fun serverAnswers() {
        revokedDevice()
        h.routes["/v1/reclaim"] = { json(429, errorBody("eviction_limit")) }
        assertEquals(LictorError.EVICTION_LIMIT, h.reclaim())
        assertEquals(oldToken, h.persisted.token)
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
        h.routes["/v1/reclaim"] = { json(429, errorBody("rate_limited")) }
        assertEquals(LictorError.RATE_LIMITED, h.reclaim())
        h.routes["/v1/reclaim"] = { json(500, "") }
        assertEquals(LictorError.SERVER, h.reclaim())
        h.offline("/v1/reclaim")
        assertEquals(LictorError.NETWORK, h.reclaim())
        assertEquals(oldToken, h.persisted.token)
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
        h.routes["/v1/reclaim"] = { json(200, """{"token":"junk"}""") }
        assertEquals(LictorError.BAD_RESPONSE, h.reclaim())
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, true), h.manager.state)
    }

    @Test
    fun deviceRevokedForGoodErasesTheToken() {
        revokedDevice()
        h.routes["/v1/reclaim"] = { json(403, errorBody("device_revoked", ""","reclaimable":false""")) }
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim())
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, false), h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun invalidTokenErasesTheToken() {
        revokedDevice()
        h.routes["/v1/reclaim"] = { json(401, errorBody("invalid_token")) }
        assertEquals(LictorError.NOT_RECLAIMABLE, h.reclaim())
        assertEquals(LicenseState.Revoked(RevokedReason.DEVICE, false), h.manager.state)
        assertNull(h.persisted.token)
    }

    @Test
    fun licenseRevoked() {
        revokedDevice()
        h.routes["/v1/reclaim"] = { json(403, errorBody("license_revoked")) }
        assertEquals(LictorError.LICENSE_REVOKED, h.reclaim())
        assertEquals(LicenseState.Revoked(RevokedReason.LICENSE, false), h.manager.state)
        assertNull(h.persisted.token)
    }
}
