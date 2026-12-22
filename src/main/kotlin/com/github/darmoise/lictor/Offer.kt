package com.github.darmoise.lictor

import com.github.darmoise.lictor.core.PriceFormatter
import java.util.Locale

/**
 * The price of the product as the server publishes it, for the buy button. It is informative only: the amount
 * charged is set by the server and shown on the payment page.
 *
 * @property productId the product id on the server
 * @property price a decimal string such as `100.00`
 * @property currency an upper-case ISO 4217 code such as `RUB`
 * @property description the product description set on the server
 */
public class Offer(
    public val productId: String,
    public val price: String,
    public val currency: String,
    public val description: String,
) {
    /**
     * The price for display, for example `100,00 ₽` (Russian) or `$9.99` (English): always two decimals, no
     * thousands separator. Unknown currencies are shown by their code. Never throws.
     */
    public fun formatPrice(locale: Locale = Locale.getDefault()): String = PriceFormatter.format(price, currency, locale)

    override fun equals(other: Any?): Boolean =
        other is Offer && productId == other.productId && price == other.price &&
            currency == other.currency && description == other.description

    override fun hashCode(): Int {
        var h = productId.hashCode()
        h = 31 * h + price.hashCode()
        h = 31 * h + currency.hashCode()
        h = 31 * h + description.hashCode()
        return h
    }

    override fun toString(): String = "Offer(productId=$productId, price=$price, currency=$currency)"
}
