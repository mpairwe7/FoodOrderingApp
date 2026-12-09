package me.mpairwelauben.food.domain

import kotlinx.coroutines.flow.Flow
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.Tracking

/** The menu as last saved on the phone. [fetchedAt] is null until the first successful download. */
data class MenuSnapshot(val items: List<MenuItem>, val fetchedAt: Long?)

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
    suspend fun clear()

    /** The idempotency key for the checkout in progress. It survives app restarts until [newCheckoutKey]. */
    suspend fun checkoutKey(): String
    suspend fun newCheckoutKey()
}

interface OrderRepository {
    suspend fun place(request: PlaceOrderRequest): PlacedOrder
    fun track(orderId: String, accessToken: String): Flow<Tracking>
}
