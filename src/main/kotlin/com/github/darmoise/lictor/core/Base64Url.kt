package com.github.darmoise.lictor.core

/**
 * Minimal base64 codecs. java.util.Base64 needs API 26, the library supports API 23.
 */
internal object Base64Url {
    private const val URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val STD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Base64url without padding (RFC 4648 section 5). */
    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i + 2 < data.size) {
            val n = (data[i].toInt() and 0xff shl 16) or (data[i + 1].toInt() and 0xff shl 8) or (data[i + 2].toInt() and 0xff)
            sb.append(URL_ALPHABET[n shr 18 and 63]).append(URL_ALPHABET[n shr 12 and 63])
            sb.append(URL_ALPHABET[n shr 6 and 63]).append(URL_ALPHABET[n and 63])
            i += 3
        }
        when (data.size - i) {
            1 -> {
                val n = data[i].toInt() and 0xff shl 16
                sb.append(URL_ALPHABET[n shr 18 and 63]).append(URL_ALPHABET[n shr 12 and 63])
            }
            2 -> {
                val n = (data[i].toInt() and 0xff shl 16) or (data[i + 1].toInt() and 0xff shl 8)
                sb.append(URL_ALPHABET[n shr 18 and 63]).append(URL_ALPHABET[n shr 12 and 63]).append(URL_ALPHABET[n shr 6 and 63])
            }
        }
        return sb.toString()
    }

    /**
     * Strict base64url decoder: no padding, no whitespace, only the URL alphabet and zero trailing bits
     * (the same rules as Go's base64.RawURLEncoding.Strict()). Returns null on any violation.
     */
    fun decode(s: String): ByteArray? = decode(s, URL_ALPHABET, padded = false)

    /** Standard base64 with padding, used only for the server public key in the configuration. */
    fun decodeStd(s: String): ByteArray? = decode(s, STD_ALPHABET, padded = true)

    private fun decode(input: String, alphabet: String, padded: Boolean): ByteArray? {
        var s = input
        if (padded) {
            if (s.length % 4 != 0) return null
            var pad = 0
            while (pad < 2 && s.length > pad && s[s.length - 1 - pad] == '=') pad++
            s = s.substring(0, s.length - pad)
        }
        if (s.length % 4 == 1) return null
        val out = ByteArray(s.length * 6 / 8)
        var acc = 0
        var bits = 0
        var o = 0
        for (ch in s) {
            val v = alphabet.indexOf(ch)
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[o++] = (acc shr bits and 0xff).toByte()
            }
        }
        // Leftover bits must be zero (strict canonical form).
        if (bits > 0 && (acc and ((1 shl bits) - 1)) != 0) return null
        return out
    }
}
