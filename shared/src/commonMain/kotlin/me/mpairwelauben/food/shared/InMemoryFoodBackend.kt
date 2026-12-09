package me.mpairwelauben.food.shared

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PlaceResult {
    /** [created] is false when the idempotency key matched an earlier, identical request. */
    data class Placed(val order: Order, val accessToken: String, val created: Boolean) : PlaceResult
    data class Rejected(val problem: OrderProblem) : PlaceResult
}

/**
 * The restaurant's state. The Ktor server wraps it in HTTP, and app tests use it as the backend,
 * so both sides run against the same ordering rules.
 */
class InMemoryFoodBackend(
    private val menu: List<MenuItem> = SampleMenu.items,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val newToken: () -> String,
) {
    private val mutex = Mutex()
    private val menuById = menu.associateBy { it.id }
    private val orders = mutableMapOf<String, Order>()
    private val tokens = mutableMapOf<String, String>() // order id -> access token
    private val checkouts = mutableMapOf<String, Pair<String, String>>() // key -> (request fingerprint, order id)
    private val changes = MutableSharedFlow<Order>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val updates: SharedFlow<Order> = changes.asSharedFlow()
    val subscribers: StateFlow<Int> = changes.subscriptionCount

    fun menu() = MenuResponse(menu, SampleMenu.UPDATED_AT)

    /** The order, but only for the holder of its access token. Unknown id and wrong token look the same. */
    suspend fun order(id: String, accessToken: String?): Order? = mutex.withLock {
        orders[id]?.takeIf { accessToken != null && tokens[id] == accessToken }
    }

    suspend fun place(request: PlaceOrderRequest): PlaceResult = mutex.withLock {
        val fingerprint = request.lines.sortedBy { it.itemId }.joinToString { "${it.itemId}x${it.quantity}" } +
            "|" + (MobileMoneyNumber.parse(request.payerPhone)?.e164 ?: request.payerPhone)

        checkouts[request.idempotencyKey]?.let { (seenFingerprint, orderId) ->
            return@withLock if (seenFingerprint == fingerprint) {
                PlaceResult.Placed(orders.getValue(orderId), tokens.getValue(orderId), created = false)
            } else {
                rejected(OrderProblem.Reason.KEY_REUSED, "This checkout was already used for a different order")
            }
        }

        val payer = MobileMoneyNumber.parse(request.payerPhone)
            ?: return@withLock invalid("Enter an MTN or Airtel Uganda number")
        if (request.lines.isEmpty()) return@withLock invalid("Your cart is empty")
        if (request.lines.distinctBy { it.itemId }.size != request.lines.size) return@withLock invalid("Each item may appear once")

        val lines = request.lines.map { requested ->
            val item = menuById[requested.itemId] ?: return@withLock invalid("An item in your cart is no longer on the menu")
            if (!item.available) return@withLock invalid("${item.name} is sold out")
            if (requested.quantity !in 1..Cart.MAX_QUANTITY) return@withLock invalid("Quantities must be 1 to ${Cart.MAX_QUANTITY}")
            OrderLine(item.id, item.name, requested.quantity, item.price)
        }
        val quote = Pricing.quote(lines.fold(Ugx.ZERO) { sum, line -> sum + line.unitPrice * line.quantity })
        val order = Order(newId(), lines, quote.subtotal, quote.delivery, payer.e164, OrderStatus.AWAITING_PAYMENT, clock())

        val token = newToken()
        orders[order.id] = order
        tokens[order.id] = token
        checkouts[request.idempotencyKey] = fingerprint to order.id
        changes.tryEmit(order)
        PlaceResult.Placed(order, token, created = true)
    }

    /** Moves an order on. Returns null for an unknown order or a jump [OrderFlow] doesn't allow. */
    suspend fun advance(id: String, to: OrderStatus): Order? = mutex.withLock {
        val current = orders[id] ?: return@withLock null
        if (!OrderFlow.canMove(current.status, to)) return@withLock null
        current.copy(status = to, updatedAt = clock(), version = current.version + 1).also {
            orders[id] = it
            changes.tryEmit(it)
        }
    }

    private fun invalid(message: String) = rejected(OrderProblem.Reason.INVALID_ORDER, message)

    private fun rejected(reason: OrderProblem.Reason, message: String) = PlaceResult.Rejected(OrderProblem(reason, message))
}

object SampleMenu {
    const val UPDATED_AT = 1_765_000_000_000L

    val items = listOf(
        MenuItem("rolex", "Rolex", "Chapati rolled with eggs, tomato and cabbage", Ugx(4_000), "Street food"),
        MenuItem("kikomando", "Kikomando", "Chapati pieces with spiced beans", Ugx(5_000), "Street food", available = false),
        MenuItem("samosa", "Beef samosas (3)", "Crisp pastry with spiced beef", Ugx(3_000), "Street food"),
        MenuItem("luwombo", "Chicken luwombo", "Chicken stewed in banana leaves, with matooke", Ugx(25_000), "Mains"),
        MenuItem("matooke", "Matooke and groundnut sauce", "Steamed green bananas, peanut sauce", Ugx(12_000), "Mains"),
        MenuItem("pilau", "Beef pilau", "Spiced rice with tender beef", Ugx(15_000), "Mains"),
        MenuItem("chips-chicken", "Chips and chicken", "Quarter chicken with fries and kachumbari", Ugx(18_000), "Mains"),
        MenuItem("passion", "Fresh passion juice", "Pressed today, no added sugar", Ugx(5_000), "Drinks"),
        MenuItem("tea", "African tea", "Milky spiced tea", Ugx(2_500), "Drinks"),
    )
}
