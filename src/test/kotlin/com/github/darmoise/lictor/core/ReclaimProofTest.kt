package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.JdkDeviceKey
import com.github.darmoise.lictor.Vectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import kotlin.math.abs

class ReclaimProofTest {
    private fun ecKey(raw: ByteArray): java.security.PublicKey {
        val params = AlgorithmParameters.getInstance("EC").also { it.init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
        val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
    }

    @Test
    fun allVectors() {
        val arr = Vectors.json.getJSONArray("reclaim_proofs")
        assertEquals(10, arr.length())
        var ecdsa = 0
        var ed = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.getString("name")
            val token = o.getString("token")
            val ts = o.getLong("ts")
            val msg = ReclaimProof.message(token, ts)
            assertEquals("message of $name", o.getString("message"), String(msg, Charsets.US_ASCII))
            val pub = Base64Url.decode(o.getString("device_pubkey"))!!
            val proof = Base64Url.decode(o.getString("proof"))!!
            val windowOk = abs(o.getLong("now") - ts) <= 300
            val signatureOk = when (o.getString("algorithm")) {
                "ecdsa-p256" -> {
                    ecdsa++
                    assertEquals(65, pub.size)
                    val s = Signature.getInstance("SHA256withECDSA")
                    s.initVerify(ecKey(pub))
                    s.update(msg)
                    try { s.verify(proof) } catch (e: java.security.SignatureException) { false }
                }
                "ed25519" -> {
                    ed++
                    Ed25519.verify(pub, msg, proof)
                }
                else -> error("unknown algorithm")
            }
            assertEquals("verdict of $name", o.getBoolean("valid"), signatureOk && windowOk)
        }
        assertEquals(5, ecdsa)
        assertEquals(5, ed)
    }

    @Test
    fun signatureOfADeviceKeyVerifiesOnJdkInDerFormat() {
        val key = JdkDeviceKey()
        val token = "abc.def"
        val proof = ReclaimProof.proof(key, token, 1700000100)
        val der = Base64Url.decode(proof)!!
        assertEquals(0x30, der[0].toInt())
        val s = Signature.getInstance("SHA256withECDSA")
        s.initVerify(ecKey(key.publicRaw))
        s.update("lictor.reclaim.v1.abc.def.1700000100".toByteArray())
        assertTrue(s.verify(der))
        assertTrue(proof.none { it == '=' || it == '+' || it == '/' })
    }
}
