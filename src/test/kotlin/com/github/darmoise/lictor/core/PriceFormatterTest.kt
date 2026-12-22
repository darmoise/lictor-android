package com.github.darmoise.lictor.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class PriceFormatterTest {
    private val nb = PriceFormatter.NBSP
    private val ru = Locale("ru", "RU")

    private fun f(price: String, currency: String, locale: Locale) = PriceFormatter.format(price, currency, locale)

    @Test
    fun suffixStyleForRussianAndNeighbours() {
        assertEquals("100,00${nb}₽", f("100.00", "RUB", ru))
        assertEquals("100,00${nb}₸", f("100.00", "KZT", Locale("kk", "KZ")))
        assertEquals("100,00${nb}₴", f("100.00", "UAH", Locale("uk", "UA")))
        assertEquals("100,00${nb}Br", f("100.00", "BYN", Locale("be", "BY")))
        assertEquals("100,00${nb}CHF", f("100.00", "CHF", ru))
    }

    @Test
    fun prefixStyleForEnglish() {
        assertEquals("₽100.00", f("100.00", "RUB", Locale.US))
        assertEquals("$9.99", f("9.99", "USD", Locale.US))
        assertEquals("£9.99", f("9.99", "GBP", Locale.UK))
        assertEquals("CHF 9.99", f("9.99", "CHF", Locale.US))
    }

    @Test
    fun decimalCommaLocalesUseSuffixStyle() {
        assertEquals("9,99${nb}€", f("9.99", "EUR", Locale.GERMANY))
        assertEquals("9,99${nb}€", f("9.99", "EUR", Locale.FRANCE))
        assertEquals("9,99${nb}CHF", f("9.99", "CHF", Locale("pl", "PL")))
    }

    @Test
    fun alwaysTwoDecimalsAndNoThousandsSeparator() {
        assertEquals("$5.00", f("5", "USD", Locale.US))
        assertEquals("$0.50", f("0.50", "USD", Locale.US))
        assertEquals("$0.50", f("0.5", "USD", Locale.US))
        assertEquals("$0.00", f("0.00", "USD", Locale.US))
        assertEquals("$1234567.00", f("1234567.00", "USD", Locale.US))
        assertEquals("1234567,00${nb}₽", f("1234567", "RUB", ru))
    }

    @Test
    fun lowerCaseCurrencyIsNormalized() {
        assertEquals("$9.99", f("9.99", "usd", Locale.US))
    }

    @Test
    fun garbageNeverThrows() {
        assertEquals("abc RUB", f("abc", "RUB", ru))
        assertEquals("1e5 USD", f("1e5", "USD", Locale.US))
        assertEquals("-5 USD", f("-5", "USD", Locale.US))
        assertEquals(" USD", f("", "USD", Locale.US))
        assertEquals("x", f("x", "", Locale.US))
        assertEquals("1.${"0".repeat(40)} USD", f("1.${"0".repeat(40)}", "USD", Locale.US))
    }
}
