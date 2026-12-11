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
import me.mpairwelauben.food.domain.SavedOrder
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.CartLine
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.FoodRemote
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx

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
    override suspend fun finishCheckout() = dao.finishCheckout(newKey)

    override suspend fun addAgain(lines: List<OrderLine>) = dao.updateCart { cart ->
        lines.fold(cart) { sum, line -> sum.addLine(CartLine(line.itemId, line.name, line.unitPrice, line.quantity)) }
    }

    override suspend fun reprice(lines: List<OrderLine>) = dao.updateCart { it.reprice(lines) }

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

    /** Orders the server refused whose refusal the phone couldn't save. They stay here for as long as the app runs. */
    private val unsavedRefusals = MutableStateFlow<Set<String>>(emptySet())

    override val history: Flow<List<SavedOrder>> = combine(dao.observeOrders(), unsaved, unsavedRefusals) { saved, notYetSaved, refusedHere ->
        // A copy the phone couldn't save can be newer than the saved one, and its order newer than any saved order.
        (saved + notYetSaved.values).groupBy { it.id }.values
            .map { copies ->
                val newest = copies.maxBy { it.version }
                SavedOrder(
                    id = newest.id,
                    accessToken = newest.accessToken,
                    status = newest.status,
                    lines = newest.lines,
                    total = Ugx(newest.total),
                    placedAt = copies.minOf { it.placedAt },
                    refused = copies.any { it.refused } || newest.id in refusedHere,
                )
            }
            .sortedByDescending { it.placedAt }
    }

    override val activeOrder: Flow<ActiveOrder?> = history.map { orders ->
        orders.firstOrNull { !it.status.isFinal && !it.refused }?.let { ActiveOrder(it.id, it.accessToken, it.status) }
    }

    // A failed save must not escape: the caller would take it for a lost reply, retry, and could drop the order.
    override suspend fun place(request: PlaceOrderRequest): PlacedOrder =
        remote.placeOrder(request).also { save(it.order, it.accessToken) }

    override fun track(orderId: String, accessToken: String): Flow<Tracking> = tracker(orderId, accessToken).onEach {
        when (it) {
            is Tracking.Update -> save(it.order, accessToken)
            is Tracking.Connection -> if (it.state == ConnectionState.Refused) saveRefusal(orderId)
        }
    }

    override suspend fun cancel(orderId: String, accessToken: String): Order =
        remote.cancelOrder(orderId, accessToken).also { save(it, accessToken) }

    /**
     * The saved copy stays on the phone, because the order may have been paid for and its id is all the customer has
     * to quote. It stops being offered for reopening. A refusal that can't be saved is kept in [unsavedRefusals].
     */
    private suspend fun saveRefusal(orderId: String) {
        val saved = try {
            dao.markRefused(orderId) > 0 // 0 when the order is held only in memory
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
            false
        }
        if (!saved) unsavedRefusals.update { it + orderId }
    }

    /** Saves the server's copy. If that fails, live tracking carries on and the order is kept in [unsaved]. */
    private suspend fun save(order: Order, accessToken: String) {
        val entity = OrderEntity(order.id, accessToken, order.status, order.total.shillings, order.updatedAt, order.version, order.lines)
        // Replies can arrive out of order. A newer copy that couldn't be saved earlier is the one to write now.
        val newest = unsaved.value[order.id]?.takeIf { it.version > entity.version } ?: entity
        try {
            dao.saveOrder(newest)
            unsaved.update { all -> if ((all[order.id]?.version ?: -1) > newest.version) all else all - order.id }
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
            unsaved.update { all -> if ((all[order.id]?.version ?: -1) >= order.version) all else all + (order.id to entity) }
        }
    }
}
