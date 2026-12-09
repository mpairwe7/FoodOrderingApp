package me.mpairwelauben.food.ui.menu

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.MenuRepository
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MenuItem

data class MenuUiState(
    val sections: List<Pair<String, List<MenuItem>>> = emptyList(),
    val activeOrder: ActiveOrder? = null,
    val cart: Cart = Cart(),
    val fetchedAt: Long? = null,
    val refreshing: Boolean = true,
    val offline: Boolean = false,
)

class MenuViewModel(
    private val menu: MenuRepository,
    private val cart: CartRepository,
    orders: OrderRepository,
) : ViewModel() {
    private val refresh = MutableStateFlow(RefreshState(refreshing = true, offline = false))

    val state: StateFlow<MenuUiState> = combine(menu.menu, cart.cart, refresh, orders.activeOrder) { snapshot, cart, refresh, active ->
        MenuUiState(
            sections = snapshot.items.groupBy { it.category }.toList(),
            activeOrder = active,
            cart = cart,
            fetchedAt = snapshot.fetchedAt,
            refreshing = refresh.refreshing,
            offline = refresh.offline,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MenuUiState())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            refresh.value = refresh.value.copy(refreshing = true)
            val online = menu.refresh()
            refresh.value = RefreshState(refreshing = false, offline = !online)
        }
    }

    fun add(item: MenuItem) {
        viewModelScope.launch { cart.add(item) }
    }

    fun removeOne(item: MenuItem) {
        viewModelScope.launch { cart.removeOne(item.id) }
    }

    private data class RefreshState(val refreshing: Boolean, val offline: Boolean)
}
