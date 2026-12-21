package com.github.darmoise.lictor.core

import org.json.JSONException
import org.json.JSONObject

/**
 * Helpers over org.json with explicit type checks. The platform and the Maven versions of org.json
 * differ in details (duplicate keys, optString on null), so the code never relies on opt* coercions.
 */
internal fun parseObject(text: String): JSONObject? =
    try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }

private fun JSONObject.rawOrNull(key: String): Any? {
    if (!has(key) || isNull(key)) return null
    return get(key)
}

/** The string value, or null when the key is absent, null or not a string. */
internal fun JSONObject.stringOrNull(key: String): String? = rawOrNull(key) as? String

/** The integral number, or null when absent, null or not an integer. */
internal fun JSONObject.longOrNull(key: String): Long? =
    when (val v = rawOrNull(key)) {
        is Int -> v.toLong()
        is Long -> v
        is java.math.BigInteger -> if (v.bitLength() < 64) v.toLong() else null
        else -> null
    }

internal fun JSONObject.booleanOrNull(key: String): Boolean? = rawOrNull(key) as? Boolean

/** True when the key is present and not null, whatever its type. */
internal fun JSONObject.hasValue(key: String): Boolean = rawOrNull(key) != null

internal fun JSONObject.objectOrNull(key: String): JSONObject? = rawOrNull(key) as? JSONObject

/** Quotes and escapes [s] as a JSON string. */
internal fun jsonString(s: String): String = JSONObject.quote(s)
