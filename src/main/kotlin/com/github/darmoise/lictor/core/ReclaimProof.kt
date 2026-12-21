package com.github.darmoise.lictor.core

/** The device-key proof of a reclaim request. */
internal object ReclaimProof {
    private const val PREFIX = "lictor.reclaim.v1."

    /** The signed message: `lictor.reclaim.v1.` + token + `.` + ts (decimal, no sign, no leading zeros). */
    fun message(token: String, ts: Long): ByteArray = "$PREFIX$token.$ts".toByteArray(Charsets.US_ASCII)

    /** Signs the message with the device key (ECDSA P-256 + SHA-256, DER) and encodes it as base64url. */
    fun proof(key: DeviceKey, token: String, ts: Long): String = Base64Url.encode(key.signDer(message(token, ts)))
}
