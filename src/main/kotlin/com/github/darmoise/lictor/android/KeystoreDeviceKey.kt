package com.github.darmoise.lictor.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.github.darmoise.lictor.core.DeviceKey
import com.github.darmoise.lictor.core.DeviceKeyProvider
import com.github.darmoise.lictor.core.KeyUnavailableException
import com.github.darmoise.lictor.core.DeviceKeyResolver
import com.github.darmoise.lictor.core.KeyStoreAccess
import com.github.darmoise.lictor.core.KeyUsage
import com.github.darmoise.lictor.core.StoredPublicKey
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * The device key: ECDSA P-256 in the Android Keystore, not exportable, created on first use.
 * A missing key is created at once only when nothing depends on it. Otherwise the loss must be confirmed twice
 * (see DeviceKeyResolver and docs/integration.md); any other failure is reported as
 * [KeyUnavailableException] and never leads to a new key.
 */
internal class KeystoreDeviceKeyProvider(private val alias: String = ALIAS) : DeviceKeyProvider {
    private var cached: DeviceKey? = null
    private var usage: KeyUsage? = null

    @Synchronized
    override fun attach(usage: KeyUsage) {
        this.usage = usage
    }

    @Synchronized
    override fun get(): DeviceKey {
        cached?.let { return it }
        val key = KeystoreDeviceKey(alias, DeviceKeyResolver.resolve(AndroidKeyStoreAccess(alias), usage))
        cached = key
        return key
    }

    companion object {
        const val ALIAS = "lictor_device_key_v1"
    }
}

private const val PROVIDER = "AndroidKeyStore"

/** The Android implementation of [KeyStoreAccess]; the decisions live in [DeviceKeyResolver]. */
private class AndroidKeyStoreAccess(private val alias: String) : KeyStoreAccess {
    private fun store(): KeyStore = KeyStore.getInstance(PROVIDER).also { it.load(null) }

    private fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (e: GeneralSecurityException) {
            throw KeyUnavailableException("keystore error", e)
        } catch (e: IOException) {
            throw KeyUnavailableException("keystore error", e)
        } catch (e: RuntimeException) {
            throw KeyUnavailableException("keystore error", e)
        }

    override fun containsAlias(): Boolean = guarded { store().containsAlias(alias) }

    override fun publicKey(): StoredPublicKey? = guarded {
        val key = store().getCertificate(alias)?.publicKey ?: return@guarded null
        val w = (key as? ECPublicKey)?.w
        StoredPublicKey(key.encoded, w?.affineX, w?.affineY)
    }

    override fun privateKeyReadable(): Boolean = guarded { store().getKey(alias, null) != null }

    override fun deleteEntry() = guarded { store().deleteEntry(alias) }

    override fun generate() = guarded {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
        generator.initialize(spec)
        generator.generateKeyPair()
        Unit
    }
}

private class KeystoreDeviceKey(private val alias: String, override val publicRaw: ByteArray) : DeviceKey {
    override fun signDer(message: ByteArray): ByteArray {
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            val privateKey = ks.getKey(alias, null) as? PrivateKey ?: throw KeyUnavailableException("no private key")
            val signature = Signature.getInstance("SHA256withECDSA")
            signature.initSign(privateKey)
            signature.update(message)
            return signature.sign()
        } catch (e: GeneralSecurityException) {
            throw KeyUnavailableException("sign failed", e)
        } catch (e: IOException) {
            throw KeyUnavailableException("sign failed", e)
        } catch (e: RuntimeException) {
            throw KeyUnavailableException("sign failed", e)
        }
    }
}
