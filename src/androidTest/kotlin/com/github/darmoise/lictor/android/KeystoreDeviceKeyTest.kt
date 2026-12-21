package com.github.darmoise.lictor.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.darmoise.lictor.core.StateStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.Signature
import java.util.UUID

/** Instrumented checks. NOT verified in the authoring environment: it has no emulator or device. */
@RunWith(AndroidJUnit4::class)
class KeystoreDeviceKeyTest {
    private val alias = "lictor_test_" + UUID.randomUUID()

    @After
    fun cleanUp() {
        val ks = KeyStore.getInstance("AndroidKeyStore").also { it.load(null) }
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }

    @Test
    fun keyIsCreatedOnFirstUseAndStable() {
        val key = KeystoreDeviceKeyProvider(alias).get()
        assertEquals(65, key.publicRaw.size)
        assertEquals(0x04.toByte(), key.publicRaw[0])
        assertArrayEquals(key.publicRaw, KeystoreDeviceKeyProvider(alias).get().publicRaw)
    }

    @Test
    fun derSignatureVerifiesWithThePublicKey() {
        val key = KeystoreDeviceKeyProvider(alias).get()
        val message = "lictor.reclaim.v1.token.1700000000".toByteArray()
        val der = key.signDer(message)
        val ks = KeyStore.getInstance("AndroidKeyStore").also { it.load(null) }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(ks.getCertificate(alias).publicKey)
        verifier.update(message)
        assertTrue(verifier.verify(der))
    }

    @Test
    fun deletingTheAliasGivesANewKey() {
        val first = KeystoreDeviceKeyProvider(alias).get().publicRaw
        val ks = KeyStore.getInstance("AndroidKeyStore").also { it.load(null) }
        ks.deleteEntry(alias)
        val second = KeystoreDeviceKeyProvider(alias).get().publicRaw
        assertNotEquals(first.toList(), second.toList())
    }

    @Test
    fun stateFileLivesInTheNoBackupDirectory() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.noBackupFilesDir, "lictor-test")
        try {
            val store = StateStore(dir)
            assertTrue(store.save(com.github.darmoise.lictor.core.PersistedState(token = "t")))
            assertEquals("t", store.load().token)
            assertTrue(dir.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unhandledSchemeReportsNoBrowser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(AndroidUrlOpener(context).open("lictor-test-scheme://nothing"))
    }
}
