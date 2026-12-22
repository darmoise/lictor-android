package com.github.darmoise.lictor.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale

/** Formats a server price for display without the platform currency tables. */
internal object PriceFormatter {
    const val NBSP = ' '

    private val SYMBOLS = mapOf(
        "RUB" to "₽",
        "USD" to "$",
        "EUR" to "€",
        "KZT" to "₸",
        "UAH" to "₴",
        "BYN" to "Br",
        "GBP" to "£",
    )
    private val SUFFIX_LANGUAGES = setOf("ru", "uk", "be", "kk")
    private val PRICE_RE = Regex("^[0-9]{1,18}(\\.[0-9]{1,18})?$")

    /**
     * Two decimals, no thousands separator, the decimal separator of [locale]. Suffix style (number, no-break
     * space, symbol or code) for ru, uk, be, kk and for locales with a decimal comma; otherwise the symbol
     * stands before the number without a space, and a currency code before it with a space.
     * An unusable [price] gives the original string and the code.
     */
    fun format(price: String, currency: String, locale: Locale): String {
        val code = currency.trim().uppercase(Locale.ROOT)
        val amount = try {
            if (!PRICE_RE.matches(price)) null else BigDecimal(price).setScale(2, RoundingMode.HALF_UP).toPlainString()
        } catch (e: RuntimeException) {
            null
        }
        if (amount == null) return if (code.isEmpty()) price else "$price $code"
        val separator = try {
            DecimalFormatSymbols.getInstance(locale).decimalSeparator
        } catch (e: RuntimeException) {
            '.'
        }
        val number = amount.replace('.', separator)
        val symbol = SYMBOLS[code] ?: code
        if (symbol.isEmpty()) return number
        val suffix = locale.language in SUFFIX_LANGUAGES || separator == ','
        return when {
            suffix -> "$number$NBSP$symbol"
            symbol == code -> "$symbol $number"
            else -> "$symbol$number"
        }
    }
}
