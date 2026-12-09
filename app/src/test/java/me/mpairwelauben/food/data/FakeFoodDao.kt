package me.mpairwelauben.food.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory stand-in for Room. It inherits the real replaceMenu and updateCart logic. */
class FakeFoodDao : FoodDao() {
    private val menu = MutableStateFlow<List<MenuItemEntity>>(emptyList())
    private val fetchedAt = MutableStateFlow<Long?>(null)
    private val cart = MutableStateFlow<List<CartLineEntity>>(emptyList())
    private var key: String? = null

    override fun observeMenu(): Flow<List<MenuItemEntity>> = menu.map { rows -> rows.sortedBy { it.position } }
    override fun observeFetchedAt(): Flow<Long?> = fetchedAt
    override suspend fun clearMenu() { menu.value = emptyList() }
    override suspend fun insertMenu(items: List<MenuItemEntity>) { menu.value += items }
    override suspend fun saveMenuMeta(meta: MenuMetaEntity) { fetchedAt.value = meta.fetchedAt }

    override fun observeCart(): Flow<List<CartLineEntity>> = cart.map { rows -> rows.sortedBy { it.position } }
    override suspend fun cartLines(): List<CartLineEntity> = cart.value.sortedBy { it.position }
    override suspend fun clearCart() { cart.value = emptyList() }
    override suspend fun insertCart(lines: List<CartLineEntity>) { cart.value += lines }

    override suspend fun checkoutKey(): String? = key
    override suspend fun saveCheckoutKey(checkout: CheckoutEntity) { key = checkout.key }
}
