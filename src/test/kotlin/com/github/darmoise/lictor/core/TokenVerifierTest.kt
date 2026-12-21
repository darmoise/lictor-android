package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.TokenMinter
import com.github.darmoise.lictor.Vectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenVerifierTest {
    private val key = Vectors.serverKey

    @Test
    fun validVectors() {
        val arr = Vectors.json.getJSONArray("valid")
        assertEquals(2, arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val c = TokenVerifier(key, o.getString("expect_product")).verify(o.getString("token"), o.getString("expect_dev"), o.getLong("now"))
            assertNull("vector ${o.getString("name")}", c.error)
            val expected = o.getJSONObject("payload")
            val p = c.payload!!
            assertEquals(expected.getLong("v"), p.v)
            assertEquals(expected.getString("product"), p.product)
            assertEquals(expected.getString("dev"), p.dev)
            assertEquals(expected.getLong("iat"), p.iat)
            assertEquals(expected.getLong("exp"), p.exp)
        }
    }

    @Test
    fun invalidVectors() {
        val arr = Vectors.json.getJSONArray("invalid")
        assertEquals(14, arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val c = TokenVerifier(key, o.getString("expect_product")).verify(o.getString("token"), o.getString("expect_dev"), o.getLong("now"))
            val expected = o.getString("error").uppercase()
            assertEquals("vector ${o.getString("name")}", expected, c.error?.name)
        }
    }

    @Test
    fun emptyStringAndEmptySegments() {
        val v = TokenVerifier(key, "premium")
        for (t in listOf("", ".", "a.", ".a")) {
            assertEquals("'$t'", TokenError.MALFORMED, v.verify(t, "dev", 1).error)
        }
    }

    @Test
    fun emptyPayloadAndBrokenJsonAfterValidSignatureAreMalformed() {
        val minter = TokenMinter.vectorKey()
        val v = TokenVerifier(minter.publicKey, "premium")
        assertEquals(TokenError.MALFORMED, v.verify(minter.sign(ByteArray(0)), "dev", 1).error)
        assertEquals(TokenError.MALFORMED, v.verify(minter.sign("not json".toByteArray()), "dev", 1).error)
        assertEquals(TokenError.MALFORMED, v.verify(minter.sign("[1,2]".toByteArray()), "dev", 1).error)
        assertEquals(TokenError.MALFORMED, v.verify(minter.sign("""{"v":"1","product":"premium"}""".toByteArray()), "dev", 1).error)
    }

    @Test
    fun skippingStepsForTheGracePolicy() {
        val minter = TokenMinter.vectorKey()
        val v = TokenVerifier(minter.publicKey, "premium")
        val token = minter.mint("devA", 100, 200)
        assertEquals(TokenError.EXPIRED, v.verify(token, "devA", 200).error)
        assertTrue(v.check(token, "devA", null).ok)
        assertTrue(v.check(token, null, null).ok)
        assertEquals(TokenError.DEVICE_MISMATCH, v.check(token, "devB", null).error)
        assertTrue(v.verify(token, "devA", 199).ok)
    }

    @Test
    fun orderOfChecksIsStrict() {
        val minter = TokenMinter.vectorKey()
        val v = TokenVerifier(minter.publicKey, "premium")
        // wrong version, product, device and expiry at once: the version is reported
        assertEquals(TokenError.UNSUPPORTED_VERSION, v.verify(minter.mint("x", 1, 2, product = "other", v = 2), "dev", 5).error)
        assertEquals(TokenError.PRODUCT_MISMATCH, v.verify(minter.mint("x", 1, 2, product = "other"), "dev", 5).error)
        assertEquals(TokenError.DEVICE_MISMATCH, v.verify(minter.mint("x", 1, 2), "dev", 5).error)
        assertEquals(TokenError.EXPIRED, v.verify(minter.mint("dev", 1, 2), "dev", 5).error)
    }
}
