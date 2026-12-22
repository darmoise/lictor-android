package com.github.darmoise.lictor.core

import com.github.darmoise.lictor.FlowKind
import com.github.darmoise.lictor.LictorError
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * A server answer. [status] is 0 for network failures. The error fields come from
 * `{"error":{"code":...},"reclaimable":...,"server_time":...}`; unknown or missing fields are tolerated.
 */
internal class ApiResponse(val status: Int, val json: JSONObject?) {
    val networkFailure: Boolean get() = status == NETWORK_STATUS
    val errorCode: String? = json?.objectOrNull("error")?.stringOrNull("code")
    val reclaimable: Boolean? = json?.booleanOrNull("reclaimable")
    val serverTime: Long? = json?.longOrNull("server_time")

    companion object {
        const val NETWORK_STATUS = 0
    }
}

/** Typed requests of protocol version 1. */
internal class ApiClient(private val http: Http) {

    fun health(): ApiResponse = call { http.get("/v1/health") }

    fun offer(appId: String): ApiResponse = call { http.get("/v1/offer?app_id=" + URLEncoder.encode(appId, "UTF-8")) }

    fun flowStart(appId: String, kind: FlowKind, challenge: String, label: String?): ApiResponse =
        post(
            "/v1/flow/start",
            JSONObject().put("app_id", appId).put("kind", if (kind == FlowKind.BUY) "buy" else "restore")
                .put("challenge", challenge).putLabel(label),
        )

    fun flowClaim(verifier: String, devicePubkey: String, label: String?): ApiResponse =
        post("/v1/flow/claim", JSONObject().put("verifier", verifier).put("device_pubkey", devicePubkey).putLabel(label))

    fun activateCode(code: String, devicePubkey: String, label: String?): ApiResponse =
        post("/v1/activate_code", JSONObject().put("code", code).put("device_pubkey", devicePubkey).putLabel(label))

    fun importRuStore(purchaseRef: String, purchaseId: String, devicePubkey: String, label: String?): ApiResponse =
        post(
            "/v1/import/rustore",
            JSONObject().put("purchase_ref", purchaseRef).put("purchase_id", purchaseId)
                .put("device_pubkey", devicePubkey).putLabel(label),
        )

    fun refresh(token: String, devicePubkey: String): ApiResponse =
        post("/v1/refresh", JSONObject().put("token", token).put("device_pubkey", devicePubkey))

    fun reclaim(token: String, devicePubkey: String, label: String?, ts: Long, proof: String): ApiResponse =
        post(
            "/v1/reclaim",
            JSONObject().put("token", token).put("device_pubkey", devicePubkey).putLabel(label)
                .put("ts", ts).put("proof", proof),
        )

    private fun JSONObject.putLabel(label: String?): JSONObject = if (label.isNullOrEmpty()) this else put("device_label", label)

    private fun post(path: String, body: JSONObject): ApiResponse = call { http.post(path, body.toString()) }

    private inline fun call(request: () -> HttpResult): ApiResponse =
        try {
            val r = request()
            ApiResponse(r.status, parseObject(r.body))
        } catch (e: IOException) {
            ApiResponse(ApiResponse.NETWORK_STATUS, null)
        }

    companion object {
        /** The default mapping of a non-success answer to a library error. */
        fun errorOf(r: ApiResponse): LictorError {
            if (r.networkFailure) return LictorError.NETWORK
            return when (r.status) {
                400 -> if (r.errorCode == "unknown_app") LictorError.UNKNOWN_APP else LictorError.SERVER
                401 -> if (r.errorCode == "invalid_code") LictorError.INVALID_CODE else LictorError.SERVER
                403 -> when (r.errorCode) {
                    "license_revoked" -> LictorError.LICENSE_REVOKED
                    "device_revoked" -> LictorError.DEVICE_REVOKED
                    "purchase_not_verified" -> LictorError.PURCHASE_NOT_VERIFIED
                    else -> LictorError.SERVER
                }
                404 -> if (r.errorCode == "provider_disabled") LictorError.PROVIDER_DISABLED else LictorError.SERVER
                429 -> if (r.errorCode == "eviction_limit") LictorError.EVICTION_LIMIT else LictorError.RATE_LIMITED
                else -> LictorError.SERVER
            }
        }
    }
}
