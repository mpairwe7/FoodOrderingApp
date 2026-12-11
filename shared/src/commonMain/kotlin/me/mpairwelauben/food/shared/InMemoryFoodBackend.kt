package me.mpairwelauben.food.shared

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PlaceResult {
    /**
     * [created] is false when the idempotency key matched an earlier, identical request. That retry gets a new
     * [accessToken], because only hashes are kept, and every token issued for the order keeps working.
     */
    data class Placed(val order: Order, val accessToken: String, val created: Boolean) : PlaceResult
    data class Rejected(val problem: OrderProblem) : PlaceResult
}

sealed interface CancelResult {
    data class Cancelled(val order: Order) : CancelResult

    /** Payment already went through (or the order already ended), so it can't be cancelled from the app. */
    data class TooLate(val order: Order) : CancelResult
    data object NotFound : CancelResult
}

/**
 * The restaurant's state. The Ktor server wraps it in HTTP, and app tests use it as the backend,
 * so both sides run against the same ordering rules.
 *
 * A payment request that isn't approved within [paymentWindowMillis] expires. Every read applies the expiry
 * lazily, so correctness never depends on [expireStalePayments] running on time; the sweeper only makes sure
 * live trackers hear about it.
 *
 * Every change is written to [store] first, under the same lock. If that write fails, nothing changes here and the
 * exception reaches the caller, so a retry with the same idempotency key is safe. A write can also land with its reply
 * lost, so after a failed write the backend reads the store, and takes what it holds when it is ahead of memory.
 * Call [restore] once, before serving.
 * Access tokens and checkout keys are kept only as [hashToken] of them, so reading the store doesn't let anyone act as
 * the customer.
 */
class InMemoryFoodBackend(
    private val menu: List<MenuItem> = SampleMenu.items,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val newToken: () -> String,
    private val hashToken: (String) -> String = { it },
    private val paymentWindowMillis: Long = DEFAULT_PAYMENT_WINDOW_MILLIS,
    private val store: OrderStore = OrderStore.None,
    private val pricing: (Ugx) -> PriceQuote = Pricing::quote,
) {
    private val mutex = Mutex()
    private val menuById = menu.associateBy { it.id }
    private val orders = mutableMapOf<String, Order>()
    private val tokenHashes = mutableMapOf<String, MutableSet<String>>() // order id -> hashes of the tokens issued for it
    private val checkouts = mutableMapOf<String, Pair<String, String>>() // key hash -> (request fingerprint, order id)
    private val live = mutableMapOf<String, MutableStateFlow<Order>>() // order id -> its latest state
    private val maybePlaced = mutableSetOf<String>() // key hashes of checkouts whose insert may have landed unseen

    init {
        require(store == OrderStore.None || hashToken("x") != "x") { "A backend with a store needs a hashToken that hashes" }
    }

    fun menu() = MenuResponse(menu, SampleMenu.UPDATED_AT)

    /** Loads the orders [store] keeps and returns them as stored. */
    suspend fun restore(): List<Order> = mutex.withLock {
        store.load().onEach(::remember).map { it.order }
    }

    /** The order, but only for the holder of its access token. Unknown id and wrong token look the same. */
    suspend fun order(id: String, accessToken: String?): Order? = mutex.withLock {
        if (!holds(id, accessToken)) return@withLock null
        current(id)
    }

    /**
     * The order's latest state, for the holder of its access token, starting with the current one. Each order
     * keeps only its newest state, so a burst of changes to other orders can never push this order's final
     * state out of a shared buffer.
     */
    suspend fun watch(id: String, accessToken: String?): StateFlow<Order>? = mutex.withLock {
        if (!holds(id, accessToken)) return@withLock null
        current(id)
        live.getValue(id).asStateFlow()
    }

    /**
     * Expires every payment request older than the window. It locks for one order at a time, so other requests get in
     * between, and a database that fails every write doesn't hold them up for the whole sweep. Returns the orders that end
     * up expired, which leaves out one the store shows was paid. An order the store can't expire doesn't stop the others;
     * the first such failure is thrown once all were tried.
     */
    suspend fun expireStalePayments(): List<Order> {
        val stale = mutex.withLock { orders.values.filter(::isStale).map { it.id } }
        var failure: Exception? = null
        val expired = stale.mapNotNull { id ->
            // A store call doesn't stop when its caller is cancelled, so a cancelled sweep stops here instead.
            currentCoroutineContext().ensureActive()
            try {
                mutex.withLock { current(id) }?.takeIf { it.status == OrderStatus.PAYMENT_EXPIRED }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = failure ?: e
                null
            }
        }
        failure?.let { throw it }
        return expired
    }

    /** Cancels an order whose payment hasn't been approved yet. */
    suspend fun cancel(id: String, accessToken: String?): CancelResult = mutex.withLock {
        if (!holds(id, accessToken)) return@withLock CancelResult.NotFound
        val order = current(id)!!
        if (order.status != OrderStatus.AWAITING_PAYMENT) return@withLock CancelResult.TooLate(order)
        val moved = move(order, OrderStatus.CANCELLED)
        if (moved.status == OrderStatus.CANCELLED) CancelResult.Cancelled(moved) else CancelResult.TooLate(moved)
    }

    suspend fun place(request: PlaceOrderRequest): PlaceResult = mutex.withLock {
        val keyHash = hashToken(request.idempotencyKey)
        val address = DeliveryAddress.parse(request.deliveryAddress)
        // Stored with each order, so changing the formula needs a data migration. Without one, a retry across the deploy
        // gets 409, the app starts a fresh checkout, and an order whose reply was lost is placed a second time.
        val fingerprint = request.lines.sortedBy { it.itemId }.joinToString { "${it.itemId}x${it.quantity}" } +
            "|" + (MobileMoneyNumber.parse(request.payerPhone)?.e164 ?: request.payerPhone) +
            "|" + (address?.value ?: request.deliveryAddress)

        // Asked before any check below, which could otherwise refuse a checkout that already sent its payment prompt.
        if (keyHash !in checkouts && keyHash in maybePlaced) {
            store.findByCheckout(keyHash)?.let(::remember)
            maybePlaced -= keyHash
        }
        if (keyHash in checkouts) return@withLock replay(keyHash, fingerprint)

        val payer = MobileMoneyNumber.parse(request.payerPhone)
            ?: return@withLock invalid(OrderProblem.Code.PHONE, "Enter an MTN or Airtel Uganda number")
        if (address == null) {
            val message = "Enter a delivery address or landmark of ${DeliveryAddress.MIN_LENGTH} to ${DeliveryAddress.MAX_LENGTH} characters"
            return@withLock invalid(OrderProblem.Code.ADDRESS, message)
        }
        if (request.lines.isEmpty()) return@withLock invalid(OrderProblem.Code.EMPTY_CART, "Your cart is empty")
        if (request.lines.distinctBy { it.itemId }.size != request.lines.size) {
            return@withLock invalid(OrderProblem.Code.DUPLICATE_ITEM, "Each item may appear once")
        }

        val lines = request.lines.map { requested ->
            val item = menuById[requested.itemId]
                ?: return@withLock invalid(OrderProblem.Code.NOT_ON_MENU, "An item in your cart is no longer on the menu", itemId = requested.itemId)
            if (!item.available) return@withLock invalid(OrderProblem.Code.SOLD_OUT, "${item.name} is sold out", itemId = item.id, itemName = item.name)
            if (requested.quantity !in 1..Cart.MAX_QUANTITY) {
                return@withLock invalid(OrderProblem.Code.BAD_QUANTITY, "Quantities must be 1 to ${Cart.MAX_QUANTITY}")
            }
            OrderLine(item.id, item.name, requested.quantity, item.price)
        }
        val quote = pricing(lines.fold(Ugx.ZERO) { sum, line -> sum + line.unitPrice * line.quantity })
        // The customer approves the prompt's amount, so it must be the one they saw. A refusal here sends no prompt.
        if (request.expectedTotal != null && request.expectedTotal != quote.total) {
            return@withLock invalid(OrderProblem.Code.PRICE_CHANGED, "Prices have changed. The total is now ${quote.total.format()}", lines = lines, quote = quote)
        }
        // Anyone can type anyone's number at checkout, so a number gets only a few prompts per payment window.
        // Cancelled and paid orders count too: each one sent a prompt, and cancelling must not buy another.
        // shortcut: scans every order held in memory, keep them indexed by payer once that scan shows up in latency.
        val now = clock()
        val recentPrompts = orders.values.count { it.payer == payer.e164 && (it.payBy ?: 0) > now }
        if (recentPrompts >= MAX_PROMPTS_PER_NUMBER) {
            return@withLock invalid(OrderProblem.Code.TOO_MANY_PROMPTS, "Too many payment requests were sent to this number. Try again in a few minutes")
        }

        val order = Order(
            newId(), lines, quote.subtotal, quote.delivery, payer.e164, address.value, OrderStatus.AWAITING_PAYMENT, now,
            payBy = now + paymentWindowMillis,
        )

        val token = newToken()
        val stored = StoredOrder(order, setOf(hashToken(token)), keyHash, fingerprint)
        try {
            store.insert(stored)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // This insert, or an earlier one for the key whose reply was lost, may have landed.
            maybePlaced += keyHash
            val saved = lookUpAfter(e) { store.findByCheckout(keyHash) }
            maybePlaced -= keyHash
            if (saved == null) throw e
            if (saved.order.id != order.id) {
                remember(saved)
                return@withLock replay(keyHash, fingerprint)
            }
        }
        remember(stored)
        PlaceResult.Placed(order, token, created = true)
    }

    /** Moves an order on. Returns null for an unknown order or a jump [OrderFlow] doesn't allow. */
    suspend fun advance(id: String, to: OrderStatus): Order? = mutex.withLock {
        val current = current(id) ?: return@withLock null
        if (!OrderFlow.canMove(current.status, to)) return@withLock null
        move(current, to).takeIf { it.status == to }
    }

    /** Answers a checkout key seen before. The same request gets its order with a new token, and any other KEY_REUSED. */
    private suspend fun replay(keyHash: String, fingerprint: String): PlaceResult {
        val (seenFingerprint, orderId) = checkouts.getValue(keyHash)
        if (seenFingerprint != fingerprint) {
            val problem = OrderProblem(OrderProblem.Reason.KEY_REUSED, "This checkout was already used for a different order", OrderProblem.Code.KEY_REUSED)
            return PlaceResult.Rejected(problem)
        }
        val order = current(orderId)!!
        val token = newToken()
        val hash = hashToken(token)
        store.addTokenHash(orderId, hash)
        tokenHashes.getValue(orderId) += hash
        return PlaceResult.Placed(order, token, created = false)
    }

    /** The order as it stands now, with an overdue payment request expired first. Call only under [mutex]. */
    private suspend fun current(id: String): Order? {
        val order = orders[id] ?: return null
        return if (isStale(order)) move(order, OrderStatus.PAYMENT_EXPIRED) else order
    }

    private fun holds(id: String, accessToken: String?) =
        accessToken != null && tokenHashes[id]?.contains(hashToken(accessToken)) == true

    private fun isStale(order: Order) =
        order.status == OrderStatus.AWAITING_PAYMENT && clock() - order.updatedAt >= paymentWindowMillis

    /**
     * Writes the move, then shows it. If the write fails but the store holds this move or a later one, as when a
     * reply was lost, returns the stored order, whose status may differ from [to].
     */
    private suspend fun move(order: Order, to: OrderStatus): Order {
        val moved = order.copy(status = to, updatedAt = clock(), version = order.version + 1)
        try {
            store.update(moved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val saved = lookUpAfter(e) { store.find(order.id) }?.takeIf { it.order.version >= moved.version } ?: throw e
            remember(saved)
            return saved.order
        }
        orders[moved.id] = moved
        live.getValue(moved.id).value = moved
        return moved
    }

    /** Runs a [lookup] made after [failure]. If the lookup fails too, [failure] is thrown with the lookup's error attached. */
    private suspend fun <T> lookUpAfter(failure: Exception, lookup: suspend () -> T): T = try {
        lookup()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failure.addSuppressed(e)
        throw failure
    }

    private fun remember(stored: StoredOrder) {
        val order = stored.order
        orders[order.id] = order
        tokenHashes[order.id] = stored.tokenHashes.toMutableSet()
        checkouts[stored.idempotencyKeyHash] = stored.fingerprint to order.id
        // An order already watched keeps its flow, so its trackers see the stored state.
        live.getOrPut(order.id) { MutableStateFlow(order) }.value = order
    }

    private fun invalid(
        code: OrderProblem.Code,
        message: String,
        itemId: String? = null,
        itemName: String? = null,
        lines: List<OrderLine>? = null,
        quote: PriceQuote? = null,
    ) = PlaceResult.Rejected(OrderProblem(OrderProblem.Reason.INVALID_ORDER, message, code, itemName, lines, itemId, quote))

    companion object {
        /** MTN advises capping how long a payment request is chased; five minutes covers a slow USSD approval. */
        const val DEFAULT_PAYMENT_WINDOW_MILLIS = 5 * 60_000L

        /** Room for a retry after a lost reply and a changed cart, and no more. */
        const val MAX_PROMPTS_PER_NUMBER = 3
    }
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
