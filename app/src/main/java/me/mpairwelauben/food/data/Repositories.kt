package me.mpairwelauben.food.data

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.CheckoutDetails
import me.mpairwelauben.food.domain.MenuRepository
import me.mpairwelauben.food.domain.MenuSnapshot
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.FoodRemote
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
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
        dao.checkout()?.key ?: newKey().also { key -> dao.updateCheckout(newKey) { it.copy(key = key) } }

    override suspend fun newCheckoutKey() = dao.updateCheckout(newKey) { it.copy(key = newKey()) }

    override suspend fun savedDetails(): CheckoutDetails =
        dao.checkout().let { CheckoutDetails(it?.phone.orEmpty(), it?.address.orEmpty()) }

    override suspend fun rememberDetails(details: CheckoutDetails) =
        dao.updateCheckout(newKey) { it.copy(phone = details.phone, address = details.address) }
}

class RemoteOrderRepository(
    private val remote: FoodRemote,
    private val dao: FoodDao,
    private val tracker: (orderId: String, accessToken: String) -> Flow<Tracking>,
) : OrderRepository {

    override val activeOrder: Flow<ActiveOrder?> = dao.observeOrders().map { orders ->
        orders.firstOrNull { !it.status.isFinal }?.let { ActiveOrder(it.id, it.accessToken, it.status) }
    }

    override suspend fun place(request: PlaceOrderRequest): PlacedOrder = remote.placeOrder(request).also { placed ->
        // The server has accepted the order. If saving it here fails (a full disk), the customer still goes on to
        // its tracking screen with the token in hand; it just gets no "Track" banner later. Letting the error out
        // would look like a lost reply to the caller, which would retry and could end up dropping the order.
        try {
            dao.upsertOrder(
                OrderEntity(
                    placed.order.id, placed.accessToken, placed.order.status, placed.order.total.shillings,
                    placed.order.updatedAt, placed.order.version,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }

    override fun track(orderId: String, accessToken: String): Flow<Tracking> = tracker(orderId, accessToken).onEach {
        if (it is Tracking.Update) saveStatus(it.order)
    }

    override suspend fun cancel(orderId: String, accessToken: String): Order =
        remote.cancelOrder(orderId, accessToken).also { saveStatus(it) }

    /**
     * The saved copy only feeds the "Track" banner. If writing it fails, live tracking carries on: the next
     * update writes it again, and reopening an order whose final update was lost rewrites it from the server.
     */
    private suspend fun saveStatus(order: Order) {
        try {
            dao.updateOrderStatus(order.id, order.status, order.version)
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }
}
