package me.mpairwelauben.food.domain

import kotlinx.coroutines.flow.Flow
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx

/** The menu as last saved on the phone. [fetchedAt] is null until the first successful download. */
data class MenuSnapshot(val items: List<MenuItem>, val fetchedAt: Long?)

/** What the payer typed last time, suggested on the next checkout. Stored only on this phone. */
data class CheckoutDetails(val phone: String, val address: String)

/** An order placed from this phone that hasn't finished yet. */
data class ActiveOrder(val id: String, val accessToken: String, val status: OrderStatus)

/** An order placed from this phone, as the phone last saw it. */
data class SavedOrder(
    val id: String,
    val accessToken: String,
    val status: OrderStatus,
    /** Empty for an order saved before the phone kept its lines. */
    val lines: List<OrderLine>,
    val total: Ugx,
    val placedAt: Long,
    /** The server no longer knows this order, so it can't be tracked. */
    val refused: Boolean,
) {
    /** The total less the dishes. Unknown without the lines. */
    val delivery: Ugx? get() = if (lines.isEmpty()) null else Ugx(total.shillings - lines.sumOf { it.unitPrice.shillings * it.quantity })
}

interface MenuRepository {
    val menu: Flow<MenuSnapshot>

    /** Downloads the menu and replaces the saved copy. Returns false when offline; the saved copy stays. */
    suspend fun refresh(): Boolean
}

interface CartRepository {
    val cart: Flow<Cart>
    suspend fun current(): Cart
    suspend fun add(item: MenuItem)
    suspend fun increase(itemId: String)
    suspend fun removeOne(itemId: String)

    /** Ends the checkout that placed an order: empties the cart and replaces its key, both or neither. */
    suspend fun finishCheckout()

    /** Puts the lines of an earlier order back in the cart, on top of whatever is in it. */
    suspend fun addAgain(lines: List<OrderLine>)

    /** Gives the cart's dishes the server's prices and names. */
    suspend fun reprice(lines: List<OrderLine>)

    /** The idempotency key for the checkout in progress. It survives app restarts until [newCheckoutKey]. */
    suspend fun checkoutKey(): String
    suspend fun newCheckoutKey()

    suspend fun savedDetails(): CheckoutDetails
    suspend fun rememberDetails(details: CheckoutDetails)
}

interface OrderRepository {
    /** The newest order from this phone that hasn't reached a final status and that the server still knows, if any. */
    val activeOrder: Flow<ActiveOrder?>

    /** Every order placed from this phone, newest first. */
    val history: Flow<List<SavedOrder>>

    /** Places the order and keeps it on the phone, so it can be reopened later. */
    suspend fun place(request: PlaceOrderRequest): PlacedOrder

    /**
     * Live status for one order; each update is also saved on the phone. If the server refuses the order, the flow
     * ends with [me.mpairwelauben.food.shared.ConnectionState.Refused] and [activeOrder] stops offering that order.
     */
    fun track(orderId: String, accessToken: String): Flow<Tracking>

    /** Asks to cancel an unpaid order and returns it as it now stands. */
    suspend fun cancel(orderId: String, accessToken: String): Order
}
