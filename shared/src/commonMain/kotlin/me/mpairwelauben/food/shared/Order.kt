package me.mpairwelauben.food.shared

import kotlinx.serialization.Serializable

@Serializable
enum class OrderStatus {
    AWAITING_PAYMENT, PAID, PREPARING, OUT_FOR_DELIVERY, DELIVERED, PAYMENT_FAILED, PAYMENT_EXPIRED, CANCELLED;

    val isFinal: Boolean get() = this == DELIVERED || this == PAYMENT_FAILED || this == PAYMENT_EXPIRED || this == CANCELLED
}

@Serializable
data class OrderLine(val itemId: String, val name: String, val quantity: Int, val unitPrice: Ugx)

@Serializable
data class Order(
    val id: String,
    val lines: List<OrderLine>,
    val subtotal: Ugx,
    val delivery: Ugx,
    val payer: String,
    val deliveryAddress: String = "",
    val status: OrderStatus,
    val updatedAt: Long,
    /** Goes up by one on every status change, so a stale copy can be recognised and dropped. */
    val version: Int = 0,
    /** When the payment request expires if nobody approves it. It stays set after the order moves on. */
    val payBy: Long? = null,
) {
    val total: Ugx get() = subtotal + delivery
}

/** Which status may follow which. Anything not listed is an illegal jump and is refused. */
object OrderFlow {
    private val next: Map<OrderStatus, Set<OrderStatus>> = mapOf(
        OrderStatus.AWAITING_PAYMENT to setOf(
            OrderStatus.PAID, OrderStatus.PAYMENT_FAILED, OrderStatus.PAYMENT_EXPIRED, OrderStatus.CANCELLED,
        ),
        OrderStatus.PAID to setOf(OrderStatus.PREPARING, OrderStatus.CANCELLED),
        OrderStatus.PREPARING to setOf(OrderStatus.OUT_FOR_DELIVERY),
        OrderStatus.OUT_FOR_DELIVERY to setOf(OrderStatus.DELIVERED),
    )

    /** The happy path, for drawing the progress steps. */
    val steps = listOf(
        OrderStatus.AWAITING_PAYMENT, OrderStatus.PAID, OrderStatus.PREPARING,
        OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED,
    )

    fun canMove(from: OrderStatus, to: OrderStatus): Boolean = to in next[from].orEmpty()
}
