package me.mpairwelauben.food.shared

import kotlinx.serialization.Serializable

data class CartLine(val itemId: String, val name: String, val unitPrice: Ugx, val quantity: Int) {
    val total: Ugx get() = unitPrice * quantity
}

/** An immutable cart. Every change returns a new cart, so the UI state and the saved copy can't drift. */
data class Cart(val lines: List<CartLine> = emptyList()) {
    val itemCount: Int get() = lines.sumOf { it.quantity }
    val subtotal: Ugx get() = lines.fold(Ugx.ZERO) { sum, line -> sum + line.total }

    fun quantityOf(itemId: String): Int = lines.find { it.itemId == itemId }?.quantity ?: 0

    fun add(item: MenuItem): Cart {
        val current = quantityOf(item.id)
        if (!item.available || current >= MAX_QUANTITY) return this
        val line = CartLine(item.id, item.name, item.price, current + 1)
        return if (current == 0) Cart(lines + line) else Cart(lines.map { if (it.itemId == item.id) line else it })
    }

    fun increase(itemId: String): Cart =
        Cart(lines.map { if (it.itemId == itemId && it.quantity < MAX_QUANTITY) it.copy(quantity = it.quantity + 1) else it })

    /**
     * Puts back a line ordered before. A dish already in the cart keeps the price shown there; one that isn't comes
     * back at the price it was ordered at, and the server prices the order again at checkout.
     */
    fun addLine(line: CartLine): Cart {
        val existing = lines.find { it.itemId == line.itemId } ?: return Cart(lines + line.copy(quantity = line.quantity.coerceAtMost(MAX_QUANTITY)))
        val merged = existing.copy(quantity = (existing.quantity + line.quantity).coerceAtMost(MAX_QUANTITY))
        return Cart(lines.map { if (it.itemId == line.itemId) merged else it })
    }

    /** Takes the server's price and name for each dish it priced. Other lines stay as they are. */
    fun reprice(priced: List<OrderLine>): Cart {
        val byId = priced.associateBy { it.itemId }
        return Cart(lines.map { line -> byId[line.itemId]?.let { line.copy(name = it.name, unitPrice = it.unitPrice) } ?: line })
    }

    fun removeOne(itemId: String): Cart = Cart(
        lines.mapNotNull { line ->
            when {
                line.itemId != itemId -> line
                line.quantity > 1 -> line.copy(quantity = line.quantity - 1)
                else -> null
            }
        },
    )

    companion object {
        const val MAX_QUANTITY = 20
    }
}

@Serializable
data class PriceQuote(val subtotal: Ugx, val delivery: Ugx) {
    val total: Ugx get() = subtotal + delivery
}

object Pricing {
    val DELIVERY_FEE = Ugx(3_000)
    val FREE_DELIVERY_FROM = Ugx(50_000)

    fun quote(subtotal: Ugx) = PriceQuote(subtotal, if (subtotal >= FREE_DELIVERY_FROM) Ugx.ZERO else DELIVERY_FEE)
}
