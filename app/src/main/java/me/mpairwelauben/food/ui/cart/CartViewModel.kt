package me.mpairwelauben.food.ui.cart

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.CheckoutResult
import me.mpairwelauben.food.domain.PlaceOrderUseCase
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MobileMoneyNetwork
import me.mpairwelauben.food.shared.MobileMoneyNumber
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.Pricing

data class CheckoutForm(
    val phone: String = "",
    val paying: Boolean = false,
    val error: String? = null,
    val placedOrder: PlacedOrder? = null,
)

data class CartUiState(
    val cart: Cart = Cart(),
    val quote: PriceQuote = Pricing.quote(Cart().subtotal),
    val form: CheckoutForm = CheckoutForm(),
) {
    /** Shown under the phone field as soon as the number is recognisable. */
    val network: MobileMoneyNetwork? get() = MobileMoneyNumber.parse(form.phone)?.network
    val canPay: Boolean get() = cart.lines.isNotEmpty() && network != null && !form.paying
}

class CartViewModel(private val cart: CartRepository, private val placeOrder: PlaceOrderUseCase) : ViewModel() {
    private val form = MutableStateFlow(CheckoutForm())

    val state: StateFlow<CartUiState> = combine(cart.cart, form) { cart, form ->
        CartUiState(cart, Pricing.quote(cart.subtotal), form)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CartUiState())

    fun onPhoneChange(phone: String) = form.update { it.copy(phone = phone, error = null) }

    fun increase(itemId: String) {
        viewModelScope.launch { cart.increase(itemId) }
    }

    fun removeOne(itemId: String) {
        viewModelScope.launch { cart.removeOne(itemId) }
    }

    fun pay() {
        if (form.value.paying) return
        form.update { it.copy(paying = true, error = null) }
        viewModelScope.launch {
            val result = placeOrder(form.value.phone)
            form.update {
                when (result) {
                    is CheckoutResult.Placed -> it.copy(paying = false, placedOrder = result.placed)
                    is CheckoutResult.Failed -> it.copy(paying = false, error = result.message)
                    CheckoutResult.Unreachable -> it.copy(
                        paying = false,
                        error = "Couldn't reach the restaurant. Check your connection and tap Pay again; you won't be charged twice.",
                    )
                }
            }
        }
    }

    /** The screen calls this after navigating to the order, so going back doesn't navigate again. */
    fun onOrderOpened() = form.update { it.copy(placedOrder = null) }
}
