package com.github.darmoise.lictor.core

import java.math.BigInteger

/** Conversion of P-256 public keys to the raw uncompressed point the protocol wants. */
internal object P256Spki {
    // ASN.1 prefix of an X.509 SubjectPublicKeyInfo for an EC P-256 key with an uncompressed point.
    private val PREFIX = byteArrayOf(
        0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
    )
    const val RAW_SIZE = 65

    /**
     * Takes an X.509 SPKI (as returned by PublicKey.getEncoded()) and returns 0x04 || X(32) || Y(32).
     * @throws IllegalArgumentException when the input is not a P-256 uncompressed-point SPKI.
     */
    fun toRawPoint(encoded: ByteArray): ByteArray {
        require(encoded.size == PREFIX.size + RAW_SIZE) { "unexpected SPKI length" }
        for (i in PREFIX.indices) require(encoded[i] == PREFIX[i]) { "unexpected SPKI prefix" }
        require(encoded[PREFIX.size] == 0x04.toByte()) { "not an uncompressed point" }
        return encoded.copyOfRange(PREFIX.size, encoded.size)
    }

    /** Builds 0x04 || X || Y from affine coordinates, left-padding each to 32 bytes. */
    fun fromCoordinates(x: BigInteger, y: BigInteger): ByteArray {
        val out = ByteArray(RAW_SIZE)
        out[0] = 0x04
        put(out, 1, x)
        put(out, 33, y)
        return out
    }

    private fun put(out: ByteArray, off: Int, v: BigInteger) {
        require(v.signum() >= 0) { "negative coordinate" }
        val b = v.toByteArray()
        var start = 0
        while (start < b.size - 1 && b[start] == 0.toByte()) start++
        val len = b.size - start
        require(len <= 32) { "coordinate too long" }
        System.arraycopy(b, start, out, off + 32 - len, len)
    }
}
