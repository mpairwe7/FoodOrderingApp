package me.mpairwelauben.food.data

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.MenuRepository
import me.mpairwelauben.food.domain.MenuSnapshot
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.FoodRemote
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.Tracking

/** Shows the saved menu at once, then replaces it when a download succeeds. Works offline after one visit. */
class CachedMenuRepository(
    private val dao: FoodDao,
    private val remote: FoodRemote,
    private val clock: () -> Long = System::currentTimeMillis,
) : MenuRepository {

    override val menu: Flow<MenuSnapshot> = combine(dao.observeMenu(), dao.observeFetchedAt()) { rows, fetchedAt ->
        MenuSnapshot(rows.map(MenuItemEntity::toItem), fetchedAt)
    }

    override suspend fun refresh(): Boolean = try {
        dao.replaceMenu(remote.menu().items, fetchedAt = clock())
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}

class RoomCartRepository(
    private val dao: FoodDao,
    private val newKey: () -> String = { UUID.randomUUID().toString() },
) : CartRepository {
    override val cart: Flow<Cart> = dao.observeCart().map { it.toCart() }
    override suspend fun current(): Cart = dao.cartLines().toCart()
    override suspend fun add(item: MenuItem) = dao.updateCart { it.add(item) }
    override suspend fun increase(itemId: String) = dao.updateCart { it.increase(itemId) }
    override suspend fun removeOne(itemId: String) = dao.updateCart { it.removeOne(itemId) }
    override suspend fun clear() = dao.clearCart()

    override suspend fun checkoutKey(): String =
        dao.checkoutKey() ?: newKey().also { dao.saveCheckoutKey(CheckoutEntity(key = it)) }

    override suspend fun newCheckoutKey() = dao.saveCheckoutKey(CheckoutEntity(key = newKey()))
}

class RemoteOrderRepository(private val remote: FoodRemote, private val tracker: OrderTracker) : OrderRepository {
    override suspend fun place(request: PlaceOrderRequest): PlacedOrder = remote.placeOrder(request)
    override fun track(orderId: String, accessToken: String): Flow<Tracking> = tracker.track(orderId, accessToken)
}
