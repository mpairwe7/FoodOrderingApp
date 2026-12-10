package me.mpairwelauben.food.ui.order

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.Tracking

data class OrderUiState(
    val order: Order? = null,
    val connection: ConnectionState = ConnectionState.Connecting,
    val cancelling: Boolean = false,
    val cancelFailed: Boolean = false,
    val reorderFailed: Boolean = false,
    val orderId: String = order?.id.orEmpty(),
) {
    val canCancel: Boolean get() = order?.status == OrderStatus.AWAITING_PAYMENT && !cancelling

    /** Short enough to read out on a call to the restaurant. Known even when the order itself can't be loaded. */
    val reference: String get() = orderId.take(8).uppercase()
}

class OrderViewModel(
    private val orderId: String,
    private val accessToken: String,
    private val orders: OrderRepository,
    private val cart: CartRepository,
) : ViewModel() {
    private data class Cancel(val running: Boolean = false, val failed: Boolean = false, val result: Order? = null)

    private val cancel = MutableStateFlow(Cancel())
    private var reordering = false
    private val reorderFailed = MutableStateFlow(false)

    private val tracking = orders.track(orderId, accessToken).runningFold(OrderUiState(orderId = orderId)) { state, update ->
        when (update) {
            is Tracking.Connection -> state.copy(connection = update.state)
            is Tracking.Update -> state.copy(order = update.order)
        }
    }

    /** Tracking stops 5 s after the screen leaves, and by itself once the order is delivered or failed. */
    val state: StateFlow<OrderUiState> = combine(tracking, cancel, reorderFailed) { tracked, cancel, reorderFailed ->
        // The cancel answer can arrive before the socket's own update; show whichever copy is newer.
        val newest = listOfNotNull(tracked.order, cancel.result).maxByOrNull { it.version }
        tracked.copy(order = newest, cancelling = cancel.running, cancelFailed = cancel.failed, reorderFailed = reorderFailed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OrderUiState(orderId = orderId))

    /** Puts this order's items back in the cart, so a payment that failed can be tried again without rebuilding it. */
    fun orderAgain(then: () -> Unit) {
        val lines = state.value.order?.lines ?: return
        // A second tap before the cart screen opens must not add everything twice.
        if (reordering) return
        reordering = true
        reorderFailed.value = false
        viewModelScope.launch {
            try {
                cart.addAgain(lines)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The phone couldn't save the cart (a full disk). Nothing was added, so another try is safe.
                reordering = false
                reorderFailed.value = true
                return@launch
            }
            then()
        }
    }

    fun cancel() {
        if (cancel.value.running) return
        cancel.value = Cancel(running = true)
        viewModelScope.launch {
            cancel.value = try {
                Cancel(result = orders.cancel(orderId, accessToken))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Cancel(failed = true)
            }
        }
    }
}
