package me.mpairwelauben.food.data

import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import me.mpairwelauben.food.shared.OrderStatus

/** In-memory stand-in for Room. It inherits the real replaceMenu, updateCart and updateCheckout logic. */
class FakeFoodDao : FoodDao() {
    /** Makes order writes fail, as a full disk would. */
    var failOrderWrites = false

    private val menu = MutableStateFlow<List<MenuItemEntity>>(emptyList())
    private val fetchedAt = MutableStateFlow<Long?>(null)
    private val cart = MutableStateFlow<List<CartLineEntity>>(emptyList())
    private val orders = MutableStateFlow<Map<String, OrderEntity>>(emptyMap())
    private var checkoutRow: CheckoutEntity? = null

    override fun observeMenu(): Flow<List<MenuItemEntity>> = menu.map { rows -> rows.sortedBy { it.position } }
    override fun observeFetchedAt(): Flow<Long?> = fetchedAt
    override suspend fun clearMenu() { menu.value = emptyList() }
    override suspend fun insertMenu(items: List<MenuItemEntity>) { menu.value += items }
    override suspend fun saveMenuMeta(meta: MenuMetaEntity) { fetchedAt.value = meta.fetchedAt }

    override fun observeCart(): Flow<List<CartLineEntity>> = cart.map { rows -> rows.sortedBy { it.position } }
    override suspend fun cartLines(): List<CartLineEntity> = cart.value.sortedBy { it.position }
    override suspend fun clearCart() { cart.value = emptyList() }
    override suspend fun insertCart(lines: List<CartLineEntity>) { cart.value += lines }

    override suspend fun checkout(): CheckoutEntity? = checkoutRow
    override suspend fun saveCheckout(checkout: CheckoutEntity) { checkoutRow = checkout }

    override fun observeOrders(): Flow<List<OrderEntity>> = orders.map { all -> all.values.sortedByDescending { it.placedAt } }
    override suspend fun upsertOrder(order: OrderEntity) {
        if (failOrderWrites) throw IOException("disk full")
        orders.value += order.id to order
    }
    override suspend fun order(id: String): OrderEntity? = orders.value[id]
    override suspend fun updateOrderStatus(id: String, status: OrderStatus, version: Int) {
        if (failOrderWrites) throw IOException("disk full")
        orders.value[id]?.takeIf { it.version < version }?.let { orders.value += id to it.copy(status = status, version = version) }
    }
    override suspend fun markRefused(id: String): Int {
        if (failOrderWrites) throw IOException("disk full")
        val order = orders.value[id] ?: return 0
        orders.value += id to order.copy(refused = true)
        return 1
    }
}
