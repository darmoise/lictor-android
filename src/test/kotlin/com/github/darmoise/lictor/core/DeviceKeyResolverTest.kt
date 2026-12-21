package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.JdkDeviceKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.interfaces.ECPublicKey

class DeviceKeyResolverTest {
    private class Fake : KeyStoreAccess {
        var alias = false
        var key: StoredPublicKey? = null
        var privateReadable = false
        var failOn: String? = null
        val calls = mutableListOf<String>()
        var generated = 0
        var deleted = 0

        private fun maybeFail(op: String) {
            calls += op
            if (failOn == op) throw KeyUnavailableException("temporary")
        }

        override fun containsAlias(): Boolean {
            maybeFail("contains")
            return alias
        }

        override fun publicKey(): StoredPublicKey? {
            maybeFail("publicKey")
            return key
        }

        override fun privateKeyReadable(): Boolean {
            maybeFail("private")
            return privateReadable
        }

        override fun deleteEntry() {
            maybeFail("delete")
            deleted++
            alias = false
            key = null
            privateReadable = false
        }

        override fun generate() {
            maybeFail("generate")
            generated++
            alias = true
            privateReadable = true
            val pub = JdkDeviceKey.newPair().public as ECPublicKey
            key = StoredPublicKey(pub.encoded, pub.w.affineX, pub.w.affineY)
        }
    }

    private class Usage(override var inUse: Boolean = true, var now: Long = 1_000_000) : KeyUsage {
        var since = 0L
        var byThis = false

        override val missingSince get() = since
        override val markerSetByThisProcess get() = byThis
        override fun nowSec() = now

        override fun setMissingSince(sec: Long) {
            since = sec
            byThis = sec != 0L
        }

    }

    private fun unavailable(block: () -> Unit) {
        try {
            block()
            throw AssertionError("no exception")
        } catch (e: KeyUnavailableException) {
            // expected
        }
    }

    @Test
    fun missingAliasWithNothingBoundCreatesAKeyAtOnce() {
        val f = Fake()
        assertEquals(65, DeviceKeyResolver.resolve(f, Usage(inUse = false)).size)
        assertEquals(1, f.generated)
        assertEquals(65, DeviceKeyResolver.resolve(Fake(), null).size)
    }

    @Test
    fun existingKeyIsReusedAndClearsTheMarker() {
        val f = Fake().also { it.generate() }
        val u = Usage().also { it.since = 5 }
        val first = DeviceKeyResolver.resolve(f, u)
        assertArrayEquals(first, DeviceKeyResolver.resolve(f, u))
        assertEquals(1, f.generated)
        assertEquals(0L, u.since)
    }

    @Test
    fun aliasWithoutPublicKeyAndNothingBoundIsRecreated() {
        val f = Fake().also { it.alias = true }
        assertEquals(65, DeviceKeyResolver.resolve(f, Usage(inUse = false)).size)
        assertEquals(1, f.deleted)
        assertEquals(1, f.generated)
    }

    @Test
    fun missingPublicKeyWithAReadablePrivateKeyNeverRecreates() {
        val f = Fake().also { it.alias = true; it.privateReadable = true }
        val u = Usage().also { it.since = 5 }
        unavailable { DeviceKeyResolver.resolve(f, u) }
        assertEquals(0, f.deleted)
        assertEquals(0, f.generated)
        assertEquals("a successful check of the private key clears the marker", 0L, u.since)
    }

    @Test
    fun firstObservationOfAMissingAliasOnlySetsTheMarker() {
        val f = Fake()
        val u = Usage()
        unavailable { DeviceKeyResolver.resolve(f, u) }
        assertEquals(1_000_000L, u.since)
        assertEquals(0, f.deleted)
        assertEquals(0, f.generated)
        // the same process, a bit later: still not confirmed
        u.now += 3600
        unavailable { DeviceKeyResolver.resolve(f, u) }
        assertEquals(0, f.generated)
    }

    @Test
    fun confirmationInAnotherProcessRecreatesTheKey() {
        val f = Fake().also { it.alias = true } // alias without a public key and without a private key
        val u = Usage().also { it.since = 1_000_000 - DeviceKeyResolver.MIN_GAP_SEC; it.byThis = false }
        assertEquals(65, DeviceKeyResolver.resolve(f, u).size)
        assertEquals(1, f.deleted)
        assertEquals(1, f.generated)
        assertEquals(0L, u.since)
    }

    @Test
    fun anotherProcessTooSoonDoesNotRecreate() {
        val f = Fake().also { it.alias = true }
        val u = Usage().also { it.since = 1_000_000 - DeviceKeyResolver.MIN_GAP_SEC + 1; it.byThis = false }
        unavailable { DeviceKeyResolver.resolve(f, u) }
        assertEquals(0, f.deleted)
        assertEquals(0, f.generated)
    }

    @Test
    fun confirmationAfterADayInTheSameProcess() {
        val f = Fake()
        val u = Usage().also { it.since = 1_000_000; it.byThis = true }
        u.now = 1_000_000 + DeviceKeyResolver.CONFIRM_AFTER_SEC - 1
        unavailable { DeviceKeyResolver.resolve(f, u) }
        u.now += 1
        assertEquals(65, DeviceKeyResolver.resolve(f, u).size)
        assertEquals(1, f.generated)
        assertEquals(0, f.deleted)
    }

    @Test
    fun temporaryErrorsNeverRecreateTheKey() {
        for (op in listOf("contains", "publicKey", "private")) {
            val f = Fake().also { it.alias = true } // looks lost, so every probe is reached
            f.failOn = op
            val u = Usage().also { it.since = 999_000 }
            unavailable { DeviceKeyResolver.resolve(f, u) }
            assertEquals(op, 0, f.generated)
            assertEquals(op, 0, f.deleted)
        }
        val ok = Fake().also { it.generate() }
        val before = ok.generated
        ok.failOn = "publicKey"
        unavailable { DeviceKeyResolver.resolve(ok, Usage()) }
        assertEquals(before, ok.generated)
        assertTrue(ok.alias)
    }

    @Test
    fun otherSpkiEncodingFallsBackToCoordinates() {
        val pub = JdkDeviceKey.newPair().public as ECPublicKey
        val f = Fake().also { it.alias = true; it.key = StoredPublicKey(byteArrayOf(1, 2, 3), pub.w.affineX, pub.w.affineY) }
        assertArrayEquals(P256Spki.fromCoordinates(pub.w.affineX, pub.w.affineY), DeviceKeyResolver.resolve(f, Usage()))
        assertEquals(0, f.generated)
        val g = Fake().also { it.alias = true; it.key = StoredPublicKey(byteArrayOf(1, 2, 3), null, null) }
        unavailable { DeviceKeyResolver.resolve(g, Usage()) }
        assertEquals(0, g.generated)
        assertEquals(0, g.deleted)
    }
}
