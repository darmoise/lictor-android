package com.github.darmoise.lictor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LictorConfigTest {
    private val key = Vectors.json.getString("public_key_base64")

    private fun config(baseUrl: String = "https://license.example.com", appId: String = "app1", serverKey: String = key) =
        LictorConfig(baseUrl, appId, "premium", serverKey)

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun httpIsRejected() {
        assertRejected { config("http://license.example.com") }
        assertRejected { config("ftp://license.example.com") }
        assertRejected { config("license.example.com") }
        assertRejected { config("") }
    }

    @Test
    fun baseUrlShape() {
        config("https://license.example.com/")
        config("https://license.example.com:8443")
        assertRejected { config("https://license.example.com/api") }
        assertRejected { config("https://license.example.com?x=1") }
        assertRejected { config("https://user@license.example.com") }
        assertRejected { config("https://") }
    }

    @Test
    fun appIdAndKey() {
        assertRejected { config(appId = "") }
        assertRejected { config(appId = "  ") }
        assertRejected { config(serverKey = "") }
        assertRejected { config(serverKey = "AAAA") }
        assertRejected { config(serverKey = "not base64!") }
        // 32 bytes that are not a point on the curve (y = 2)
        val offCurve = java.util.Base64.getEncoder().encodeToString(ByteArray(32).also { it[0] = 2 })
        assertRejected { config(serverKey = offCurve) }
        assertRejected { LictorConfig("https://license.example.com", "app1", "premium", key, gracePeriodDays = -1) }
    }

    @Test
    fun equalityIsByValue() {
        assertEquals(config(), config())
        assertEquals(config("https://license.example.com/").hashCode(), config("https://license.example.com/").hashCode())
        assertNotEquals(config(), config(appId = "app2"))
    }
}
