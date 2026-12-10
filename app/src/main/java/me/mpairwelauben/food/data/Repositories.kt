package me.mpairwelauben.food.data

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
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

    /**
     * Orders the server accepted that the phone couldn't save yet (a full disk). They stay here for as long as the
     * app runs, so the menu can still reopen them, and the next status update for each one saves it again.
     */
    private val unsaved = MutableStateFlow<Map<String, OrderEntity>>(emptyMap())

    override val activeOrder: Flow<ActiveOrder?> = combine(dao.observeOrders(), unsaved) { saved, notYetSaved ->
        val savedIds = saved.map { it.id }.toSet()
        (saved + notYetSaved.values.filter { it.id !in savedIds })
            .firstOrNull { !it.status.isFinal }
            ?.let { ActiveOrder(it.id, it.accessToken, it.status) }
    }

    // A failed save must not escape: the caller would take it for a lost reply, retry, and could drop the order.
    override suspend fun place(request: PlaceOrderRequest): PlacedOrder =
        remote.placeOrder(request).also { save(it.order, it.accessToken) }

    override fun track(orderId: String, accessToken: String): Flow<Tracking> = tracker(orderId, accessToken).onEach {
        if (it is Tracking.Update) save(it.order, accessToken)
    }

    override suspend fun cancel(orderId: String, accessToken: String): Order =
        remote.cancelOrder(orderId, accessToken).also { save(it, accessToken) }

    /** Saves the server's copy. If that fails, live tracking carries on and the order is kept in [unsaved]. */
    private suspend fun save(order: Order, accessToken: String) {
        val entity = OrderEntity(order.id, accessToken, order.status, order.total.shillings, order.updatedAt, order.version)
        try {
            dao.saveOrder(entity)
            unsaved.update { it - order.id }
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
            unsaved.update { all -> if ((all[order.id]?.version ?: -1) >= order.version) all else all + (order.id to entity) }
        }
    }
}
