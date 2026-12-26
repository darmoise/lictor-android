package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.Vectors
import com.github.darmoise.lictor.readResource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class ProtocolVersionTest {
    @Test
    fun versionFileVectorsAndConstantAgree() {
        val file = readResource("/protocol/VERSION").trim().toInt()
        assertEquals(file, Vectors.json.getInt("protocol_version"))
        assertEquals(file, Protocol.VERSION)
        assertEquals(1, Protocol.VERSION)
    }
}

class Base64UrlTest {
    @Test
    fun roundTripForAllLengths() {
        val rnd = java.util.Random(7)
        for (len in 0..70) {
            val data = ByteArray(len).also { rnd.nextBytes(it) }
            val enc = Base64Url.encode(data)
            assertEquals(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(data), enc)
            assertArrayEquals(data, Base64Url.decode(enc))
        }
    }

    @Test
    fun strictDecoderRejectsBadInput() {
        assertNull("padding", Base64Url.decode("YQ=="))
        assertNull("std alphabet", Base64Url.decode("a+b/"))
        assertNull("space", Base64Url.decode("YW Jj"))
        assertNull("length 1 mod 4", Base64Url.decode("YWJjZ"))
        assertNull("non-zero trailing bits", Base64Url.decode("YR"))
        assertNull("non-ascii", Base64Url.decode("YWJjé"))
        assertTrue(Base64Url.decode("")!!.isEmpty())
    }

    @Test
    fun standardDecoderNeedsPadding() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), Base64Url.decodeStd("AQIDBA=="))
        assertNull(Base64Url.decodeStd("AQIDBA"))
        assertNull(Base64Url.decodeStd("AQID-A=="))
        assertEquals(32, Base64Url.decodeStd(Vectors.json.getString("public_key_base64"))!!.size)
    }
}

class P256SpkiTest {
    private fun spkiOf(key: java.security.PublicKey) = key.encoded

    @Test
    fun convertsJdkKeysIncludingLeadingZeros() {
        var shortCoordinates = 0
        var checked = 0
        // A zero leading byte shows up in about 1 of 128 keys, so keep generating until the path was exercised
        // (at least 400 keys, at most 20000: the chance of never seeing one is negligible).
        while ((checked < 400 || shortCoordinates == 0) && checked < 20000) {
            checked++
            val pair = com.github.darmoise.lictor.JdkDeviceKey.newPair()
            val w = (pair.public as java.security.interfaces.ECPublicKey).w
            val raw = P256Spki.toRawPoint(spkiOf(pair.public))
            assertEquals(65, raw.size)
            assertEquals(0x04.toByte(), raw[0])
            assertEquals(w.affineX, BigInteger(1, raw.copyOfRange(1, 33)))
            assertEquals(w.affineY, BigInteger(1, raw.copyOfRange(33, 65)))
            assertArrayEquals(raw, P256Spki.fromCoordinates(w.affineX, w.affineY))
            if (w.affineX.bitLength() <= 248 || w.affineY.bitLength() <= 248) shortCoordinates++
        }
        assertTrue("short coordinates seen: $shortCoordinates", shortCoordinates > 0)
    }

    @Test
    fun paddingOfSmallCoordinates() {
        val raw = P256Spki.fromCoordinates(BigInteger.ONE, BigInteger.valueOf(0x1234))
        assertEquals(65, raw.size)
        assertEquals(1.toByte(), raw[32])
        assertEquals(0x12.toByte(), raw[63])
        assertEquals(0x34.toByte(), raw[64])
        assertEquals(0, raw[1].toInt())
    }

    @Test
    fun rejectsBadInput() {
        val spki = com.github.darmoise.lictor.JdkDeviceKey.newPair().public.encoded
        assertEquals(91, spki.size)
        assertEquals(65, P256Spki.toRawPoint(spki).size)
        val bad = listOf(
            spki.copyOf().also { it[10] = (it[10] + 1).toByte() },
            spki.copyOf().also { it[26] = 0x02 },
            spki.copyOf(90),
            spki.copyOf(92),
            ByteArray(0),
        )
        for (b in bad) {
            try {
                P256Spki.toRawPoint(b)
                throw AssertionError("accepted a bad SPKI")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }
}

class ActivationCodeTest {
    @Test
    fun allVectors() {
        val arr = Vectors.json.getJSONArray("activation_codes")
        assertEquals(9, arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val expected = if (o.isNull("normalized")) null else o.getString("normalized")
            assertEquals("input '${o.getString("input")}'", expected, com.github.darmoise.lictor.normalizeActivationCode(o.getString("input")))
        }
    }
}

class OriginTest {
    @Test
    fun matchesTheServerRules() {
        assertEquals("https://license.example.com", Origin.parseBase("https://License.Example.com/"))
        assertEquals("https://license.example.com", Origin.parseBase("https://license.example.com:443"))
        assertEquals("https://license.example.com:8443", Origin.parseBase("https://license.example.com:8443"))
        assertTrue(Origin.isOnOrigin("https://LICENSE.example.com:443/f/abc", "https://license.example.com"))
        assertTrue(!Origin.isOnOrigin("http://license.example.com/f/abc", "https://license.example.com"))
        assertTrue(!Origin.isOnOrigin("https://evil.example.com/f/abc", "https://license.example.com"))
        assertTrue(!Origin.isOnOrigin("https://license.example.com@evil.example.com/f", "https://license.example.com"))
        assertTrue(!Origin.isOnOrigin("https://license.example.com:444/f", "https://license.example.com"))
        assertTrue(!Origin.isOnOrigin("not a url", "https://license.example.com"))
    }
}
