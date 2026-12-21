package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.hex
import com.github.darmoise.lictor.readResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Random

class Ed25519Test {
    private class Rfc(val name: String, val sk: ByteArray, val pk: ByteArray, val msg: ByteArray, val sig: ByteArray)

    private fun rfcVectors(): List<Rfc> =
        readResource("/rfc8032/ed25519.txt").lines().filter { it.isNotBlank() && !it.startsWith("#") }.map {
            val f = it.split(' ')
            Rfc(f[0], hex(f[1]), hex(f[2]), if (f[3] == "-") ByteArray(0) else hex(f[3]), hex(f[4]))
        }

    @Test
    fun rfc8032Section71() {
        val vectors = rfcVectors()
        assertEquals(5, vectors.size)
        for (v in vectors) {
            assertTrue("accepts ${v.name}", Ed25519.verify(v.pk, v.msg, v.sig))
            // The JDK agrees that the vector is correct (it signs deterministically).
            val priv = KeyFactory.getInstance("Ed25519").generatePrivate(
                java.security.spec.PKCS8EncodedKeySpec(hex("302e020100300506032b657004220420") + v.sk),
            )
            val s = Signature.getInstance("Ed25519")
            s.initSign(priv)
            s.update(v.msg)
            assertTrue("jdk signature of ${v.name}", s.sign().contentEquals(v.sig))
            val bad = v.sig.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }
            assertFalse("rejects corrupted ${v.name}", Ed25519.verify(v.pk, v.msg, bad))
            assertFalse("rejects other message ${v.name}", Ed25519.verify(v.pk, v.msg + 1, v.sig))
        }
    }

    private fun jdkVerify(pub: ByteArray, msg: ByteArray, sig: ByteArray): Boolean =
        try {
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(hex("302a300506032b6570032100") + pub))
            val s = Signature.getInstance("Ed25519")
            s.initVerify(key)
            s.update(msg)
            s.verify(sig)
        } catch (e: Exception) {
            false // an exception of the JDK counts as a rejection
        }

    @Test
    fun differentialAgainstJdk() {
        val rnd = Random(20240101)
        val gen = KeyPairGenerator.getInstance("Ed25519")
        var accepted = 0
        var rejected = 0
        repeat(300) { i ->
            val pair = gen.generateKeyPair()
            val pub = pair.public.encoded.copyOfRange(12, 44)
            val msg = ByteArray(rnd.nextInt(200)).also { rnd.nextBytes(it) }
            val s = Signature.getInstance("Ed25519")
            s.initSign(pair.private)
            s.update(msg)
            val sig = s.sign()

            // Untouched: both must accept, otherwise "both always reject" would pass.
            assertTrue("jdk accepts $i", jdkVerify(pub, msg, sig))
            assertTrue("ours accepts $i", Ed25519.verify(pub, msg, sig))
            accepted++

            val badSig = sig.copyOf().also { val p = rnd.nextInt(64); it[p] = (it[p].toInt() xor (1 shl rnd.nextInt(8))).toByte() }
            val badMsg = if (msg.isEmpty()) byteArrayOf(1) else msg.copyOf().also { it[rnd.nextInt(it.size)] = (it[0].toInt() xor 0x55).toByte() }.let { if (it.contentEquals(msg)) it + 0 else it }
            val badKey = pub.copyOf().also { val p = rnd.nextInt(32); it[p] = (it[p].toInt() xor (1 shl rnd.nextInt(8))).toByte() }
            for ((k, m, g) in listOf(Triple(pub, msg, badSig), Triple(pub, badMsg, sig), Triple(badKey, msg, sig))) {
                val expected = jdkVerify(k, m, g)
                assertEquals("verdict $i", expected, Ed25519.verify(k, m, g))
                if (!expected) rejected++
            }
        }
        assertEquals(300, accepted)
        assertTrue("rejections exercised: $rejected", rejected >= 800)
    }

    @Test
    fun rejectsScalarNotBelowGroupOrder() {
        val v = rfcVectors()[1]
        val l = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
        val s = BigInteger(1, v.sig.copyOfRange(32, 64).reversedArray())
        // S + L encodes the same group element; a strict verifier must still reject it.
        val sPlusL = s.add(l)
        val enc = sPlusL.toByteArray().reversedArray().copyOf(32)
        val forged = v.sig.copyOfRange(0, 32) + enc
        assertTrue(Ed25519.verify(v.pk, v.msg, v.sig))
        assertFalse(Ed25519.verify(v.pk, v.msg, forged))
        assertFalse(jdkVerify(v.pk, v.msg, forged))
        // S == L exactly
        assertFalse(Ed25519.verify(v.pk, v.msg, v.sig.copyOfRange(0, 32) + l.toByteArray().reversedArray().copyOf(32)))
    }

    @Test
    fun rejectsPointsOffTheCurveAndBadSizes() {
        val v = rfcVectors()[0]
        // y = 2 is not on the curve: (y^2 - 1) / (d y^2 + 1) is a non-residue.
        val offCurve = ByteArray(32).also { it[0] = 2 }
        assertFalse(Ed25519.isValidPublicKey(offCurve))
        assertFalse(Ed25519.verify(offCurve, v.msg, v.sig))
        assertTrue(Ed25519.isValidPublicKey(v.pk))
        assertFalse(Ed25519.isValidPublicKey(ByteArray(31)))
        assertFalse(Ed25519.verify(v.pk, v.msg, v.sig.copyOf(63)))
        assertFalse(Ed25519.verify(v.pk.copyOf(33), v.msg, v.sig))
        // y >= p is not canonical
        assertFalse(Ed25519.isValidPublicKey(ByteArray(32) { 0xff.toByte() }.also { it[31] = 0x7f }))
    }

    @Test
    fun verifyTimingOnJvm() {
        val v = rfcVectors()[3]
        repeat(30) { Ed25519.verify(v.pk, v.msg, v.sig) }
        val runs = 200
        val start = System.nanoTime()
        repeat(runs) { assertTrue(Ed25519.verify(v.pk, v.msg, v.sig)) }
        val perVerifyMs = (System.nanoTime() - start) / 1e6 / runs
        // Reported in the build output; the bound only guards against an accidental order-of-magnitude slowdown.
        println("Ed25519.verify on this JVM: %.2f ms".format(perVerifyMs))
        assertTrue("verify took $perVerifyMs ms", perVerifyMs < 100)
    }
}
