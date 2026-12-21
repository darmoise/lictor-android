package com.github.darmoise.lictor.core

import java.math.BigInteger

/** The public half of a key-store entry: the X.509 encoding and, when known, the affine coordinates. */
internal class StoredPublicKey(val encoded: ByteArray, val x: BigInteger?, val y: BigInteger?)

/**
 * A thin view of the platform key store. Every method throws [KeyUnavailableException] on a temporary
 * failure (locked store, unrecoverable key, provider error). Each call must look at a fresh key store
 * instance: the platform answers "no" (null or false) in some failure modes, so a single "no" proves nothing.
 */
internal interface KeyStoreAccess {
    fun containsAlias(): Boolean

    /** The public key of the entry, or null when the entry has no certificate or public key. */
    fun publicKey(): StoredPublicKey?

    /** True when the private key of the entry can be loaded. */
    fun privateKeyReadable(): Boolean

    fun deleteEntry()

    fun generate()
}

/** What the rest of the library knows about the dependence on the device key. */
internal interface KeyUsage {
    /** True when a token, a flow verifier or a revocation marker was bound to the current key. */
    val inUse: Boolean

    /** Epoch seconds of the first observation "the key is missing", 0 when there is none. */
    val missingSince: Long

    /** True when [missingSince] was set by this process (it then needs the delay to count as confirmed). */
    val markerSetByThisProcess: Boolean

    fun nowSec(): Long

    /** Stores the marker; 0 clears it. */
    fun setMissingSince(sec: Long)
}

/**
 * Decides between "the key is missing" and "the key store has trouble".
 *
 * A working key is never deleted because of one negative answer. When nothing depends on the key, a missing key
 * is simply created. When a token, verifier or marker depends on it, the loss must be confirmed twice: the first
 * observation only stores a marker; the key is re-created when a later check (in another process run at least
 * [MIN_GAP_SEC] later, or at least [CONFIRM_AFTER_SEC] later in any run) again finds no public key and no readable private key. Any successful check clears
 * the marker. Until then the result is [KeyUnavailableException].
 */
internal object DeviceKeyResolver {
    /** Minimum time between the marker and a confirmation made by another process run. */
    const val MIN_GAP_SEC = 30 * 60L
    const val CONFIRM_AFTER_SEC = 24 * 3600L

    /** Returns the 65-byte raw public point. */
    fun resolve(access: KeyStoreAccess, usage: KeyUsage?): ByteArray {
        val hasAlias = access.containsAlias()
        val found = if (hasAlias) access.publicKey() else null
        if (found != null) return found(found, usage)

        if (usage == null || !usage.inUse) return recreate(access, hasAlias, usage)

        // Something depends on the key: look again before believing the "no".
        val hasAlias2 = access.containsAlias()
        val found2 = if (hasAlias2) access.publicKey() else null
        if (found2 != null) return found(found2, usage)
        if (access.privateKeyReadable()) {
            clearMarker(usage)
            throw KeyUnavailableException("the private key is readable, the public key is not")
        }
        val since = usage.missingSince
        val now = usage.nowSec()
        if (since == 0L) {
            usage.setMissingSince(now)
            throw KeyUnavailableException("key not found, waiting for confirmation")
        }
        val gap = now - since
        val confirmed = (!usage.markerSetByThisProcess && gap >= MIN_GAP_SEC) || gap >= CONFIRM_AFTER_SEC
        if (!confirmed) throw KeyUnavailableException("key not found, waiting for confirmation")
        return recreate(access, hasAlias || hasAlias2, usage)
    }

    private fun found(key: StoredPublicKey, usage: KeyUsage?): ByteArray {
        val raw = rawPoint(key)
        clearMarker(usage)
        return raw
    }

    private fun recreate(access: KeyStoreAccess, hasAlias: Boolean, usage: KeyUsage?): ByteArray {
        if (hasAlias) access.deleteEntry()
        access.generate()
        val key = access.publicKey() ?: throw KeyUnavailableException("no public key after generation")
        return found(key, usage)
    }

    private fun clearMarker(usage: KeyUsage?) {
        if (usage != null && usage.missingSince != 0L) usage.setMissingSince(0)
    }

    private fun rawPoint(key: StoredPublicKey): ByteArray {
        try {
            return P256Spki.toRawPoint(key.encoded)
        } catch (e: IllegalArgumentException) {
            val x = key.x
            val y = key.y
            if (x == null || y == null) throw KeyUnavailableException("unsupported public key encoding", e)
            try {
                return P256Spki.fromCoordinates(x, y)
            } catch (e2: IllegalArgumentException) {
                throw KeyUnavailableException("unsupported public key", e2)
            }
        }
    }
}
