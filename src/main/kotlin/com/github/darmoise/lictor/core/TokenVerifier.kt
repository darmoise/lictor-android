package com.github.darmoise.lictor.core

/** The signed token body fields the library uses. */
internal class TokenPayload(val v: Long, val product: String, val dev: String, val iat: Long, val exp: Long)

/** Verification failures; the names match the `error` values of the protocol test vectors. */
internal enum class TokenError { MALFORMED, BAD_SIGNATURE, UNSUPPORTED_VERSION, PRODUCT_MISMATCH, DEVICE_MISMATCH, EXPIRED }

internal class TokenCheck(val payload: TokenPayload?, val error: TokenError?) {
    val ok: Boolean get() = error == null
}

/** Offline verification of license tokens (protocol "Offline verification", strict order). */
internal class TokenVerifier(private val serverPublicKey: ByteArray, private val product: String) {

    /**
     * Runs the checks in protocol order and stops at the first failure.
     * @param expectedDev base64url of this device's public key; null skips step 5
     * @param nowSec current time; null skips step 6 (used for tokens kept in the grace period)
     */
    fun check(token: String, expectedDev: String?, nowSec: Long?): TokenCheck {
        // 1. structure
        val parts = token.split('.')
        if (parts.size != 2 || parts[0].isEmpty()) return fail(TokenError.MALFORMED)
        val rawPayload = Base64Url.decode(parts[0]) ?: return fail(TokenError.MALFORMED)
        val signature = Base64Url.decode(parts[1])
        if (signature == null || signature.size != 64) return fail(TokenError.MALFORMED)
        // 2. signature over the segment exactly as received; the JSON is never re-serialized
        val signed = (SIGNATURE_PREFIX + parts[0]).toByteArray(Charsets.US_ASCII)
        if (!Ed25519.verify(serverPublicKey, signed, signature)) return fail(TokenError.BAD_SIGNATURE)
        val payload = parsePayload(rawPayload) ?: return fail(TokenError.MALFORMED)
        // 3. version
        if (payload.v != Protocol.VERSION.toLong()) return TokenCheck(payload, TokenError.UNSUPPORTED_VERSION)
        // 4. product
        if (payload.product != product) return TokenCheck(payload, TokenError.PRODUCT_MISMATCH)
        // 5. device
        if (expectedDev != null && payload.dev != expectedDev) return TokenCheck(payload, TokenError.DEVICE_MISMATCH)
        // 6. expiry
        if (nowSec != null && payload.exp <= nowSec) return TokenCheck(payload, TokenError.EXPIRED)
        return TokenCheck(payload, null)
    }

    /** Full verification as described by the protocol. */
    fun verify(token: String, expectedDev: String, nowSec: Long): TokenCheck = check(token, expectedDev, nowSec)

    private fun fail(e: TokenError) = TokenCheck(null, e)

    private fun parsePayload(raw: ByteArray): TokenPayload? {
        if (raw.isEmpty()) return null
        val json = parseObject(String(raw, Charsets.UTF_8)) ?: return null
        // A missing or null field behaves like Go's zero value; a field of a wrong type is malformed.
        val v = intField(json, "v") ?: return null
        val iat = intField(json, "iat") ?: return null
        val exp = intField(json, "exp") ?: return null
        val product = stringField(json, "product") ?: return null
        val dev = stringField(json, "dev") ?: return null
        return TokenPayload(v, product, dev, iat, exp)
    }

    private fun intField(json: org.json.JSONObject, key: String): Long? =
        if (!json.hasValue(key)) 0L else json.longOrNull(key)

    private fun stringField(json: org.json.JSONObject, key: String): String? =
        if (!json.hasValue(key)) "" else json.stringOrNull(key)

    internal companion object {
        const val SIGNATURE_PREFIX = "lictor.v1."
    }
}
