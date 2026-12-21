package com.github.darmoise.lictor

private const val CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private const val CODE_LENGTH = 8

/**
 * Normalizes an activation code the way the server does: trim, drop spaces and dashes, upper-case,
 * O to 0, I and L to 1. Returns the 8 characters without a dash, or null when the input is not a valid code.
 */
public fun normalizeActivationCode(input: String): String? {
    val sb = StringBuilder(CODE_LENGTH)
    for (raw in input.trim()) {
        if (raw == ' ' || raw == '-') continue
        val c = when (val u = raw.uppercaseChar()) {
            'O' -> '0'
            'I', 'L' -> '1'
            else -> u
        }
        if (CODE_ALPHABET.indexOf(c) < 0 || sb.length == CODE_LENGTH) return null
        sb.append(c)
    }
    return if (sb.length == CODE_LENGTH) sb.toString() else null
}
