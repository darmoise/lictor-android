package com.github.darmoise.lictor

import com.github.darmoise.lictor.core.Base64Url
import com.github.darmoise.lictor.core.Ed25519
import com.github.darmoise.lictor.core.Origin

/**
 * Library configuration.
 *
 * @property baseUrl server origin such as `https://license.example.com`, https only, no path
 * @property appId the `app_id` configured on the server
 * @property product the product name inside the token, such as `premium`
 * @property serverPublicKey standard base64 of the 32-byte Ed25519 key from `GET /v1/pubkey`
 * @property deviceLabel text shown on the restore confirmation page; defaults to the device model
 * @property gracePeriodDays days the premium keeps working after the token expired
 * @throws IllegalArgumentException when a value is invalid
 */
public data class LictorConfig(
    public val baseUrl: String,
    public val appId: String,
    public val product: String,
    public val serverPublicKey: String,
    public val deviceLabel: String? = null,
    public val gracePeriodDays: Int = 14,
) {
    internal val origin: String
    internal val publicKeyBytes: ByteArray

    init {
        require(appId.isNotBlank()) { "appId must not be empty" }
        require(product.isNotBlank()) { "product must not be empty" }
        require(gracePeriodDays in 0..3650) { "gracePeriodDays is out of range" }
        origin = Origin.parseBase(baseUrl)
        val key = Base64Url.decodeStd(serverPublicKey)
        require(key != null && key.size == 32) { "serverPublicKey must be standard base64 of 32 bytes" }
        require(Ed25519.isValidPublicKey(key)) { "serverPublicKey is not a valid Ed25519 key" }
        publicKeyBytes = key
    }
}
