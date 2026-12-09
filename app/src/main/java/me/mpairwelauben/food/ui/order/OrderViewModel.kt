package me.mpairwelauben.food.ui.order

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.Tracking

data class OrderUiState(val order: Order? = null, val connection: ConnectionState = ConnectionState.Connecting)

class OrderViewModel(orderId: String, accessToken: String, orders: OrderRepository) : ViewModel() {

    /** Tracking stops 5 s after the screen leaves, and by itself once the order is delivered or failed. */
    val state: StateFlow<OrderUiState> = orders.track(orderId, accessToken)
        .runningFold(OrderUiState()) { state, update ->
            when (update) {
                is Tracking.Connection -> state.copy(connection = update.state)
                is Tracking.Update -> state.copy(order = update.order)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OrderUiState())
}
