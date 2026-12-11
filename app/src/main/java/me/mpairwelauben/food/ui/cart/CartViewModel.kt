package me.mpairwelauben.food.ui.cart

import androidx.lifecycle.SavedStateHandle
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
import me.mpairwelauben.food.domain.CheckoutProblem
import me.mpairwelauben.food.domain.CheckoutResult
import me.mpairwelauben.food.domain.PlaceOrderUseCase
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MobileMoneyNetwork
import me.mpairwelauben.food.shared.MobileMoneyNumber
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.Pricing

sealed interface CheckoutError {
    data class Invalid(val problem: CheckoutProblem) : CheckoutError
    data class Refused(val problem: OrderProblem) : CheckoutError
    data object Unreachable : CheckoutError
    data object Busy : CheckoutError
}

data class CheckoutForm(
    val phone: String = "",
    val address: String = "",
    val paying: Boolean = false,
    val error: CheckoutError? = null,
    val placedOrder: PlacedOrder? = null,
)

data class CartUiState(
    val cart: Cart = Cart(),
    val quote: PriceQuote = Pricing.quote(Cart().subtotal),
    val form: CheckoutForm = CheckoutForm(),
) {
    /** Shown under the phone field as soon as the number is recognisable. */
    val network: MobileMoneyNetwork? get() = MobileMoneyNumber.parse(form.phone)?.network

    /** Pay stays available with a wrong number or address: tapping it is how the customer finds out what to fix. */
    val canPay: Boolean get() = cart.lines.isNotEmpty() && !form.paying
}

class CartViewModel(
    private val cart: CartRepository,
    private val placeOrder: PlaceOrderUseCase,
    /** Keeps what was typed when Android kills the app in the background, as it often does on small phones. */
    private val typed: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val form = MutableStateFlow(CheckoutForm(phone = typed[PHONE] ?: "", address = typed[ADDRESS] ?: ""))

    /** The quote from the server's last price refusal. */
    private val serverQuote = MutableStateFlow<ServerQuote?>(null)

    val state: StateFlow<CartUiState> = combine(cart.cart, form, serverQuote) { cart, form, server ->
        // The app's delivery fee and threshold may differ from the server's, so the server's own total is shown for what it priced.
        val quote = server?.takeIf { it.quantities == cart.quantities() }?.quote ?: Pricing.quote(cart.subtotal)
        CartUiState(cart, quote, form)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CartUiState())

    init {
        // A restored form keeps what the customer left in it, even two fields they emptied on purpose.
        if (!typed.contains(PHONE) && !typed.contains(ADDRESS)) viewModelScope.launch {
            val saved = cart.savedDetails()
            // Suggest last time's details, unless the user already started typing.
            form.update { if (it.phone.isEmpty() && it.address.isEmpty()) it.copy(phone = saved.phone, address = saved.address) else it }
            // Kept like anything typed, so editing one field and losing the app doesn't blank the other.
            typed[PHONE] = form.value.phone
            typed[ADDRESS] = form.value.address
        }
    }

    fun onPhoneChange(phone: String) {
        typed[PHONE] = phone
        form.update { it.copy(phone = phone, error = null) }
    }

    fun onAddressChange(address: String) {
        typed[ADDRESS] = address
        form.update { it.copy(address = address, error = null) }
    }

    fun increase(itemId: String) {
        forgetCartRefusal()
        viewModelScope.launch { cart.increase(itemId) }
    }

    fun removeOne(itemId: String) {
        forgetCartRefusal()
        viewModelScope.launch { cart.removeOne(itemId) }
    }

    /** A refusal about the cart, such as changed prices, no longer describes it once it changes. Field errors stay. */
    private fun forgetCartRefusal() = form.update { if (it.error is CheckoutError.Refused) it.copy(error = null) else it }

    fun pay() {
        if (form.value.paying) return
        val shownTotal = state.value.quote.total
        form.update { it.copy(paying = true, error = null) }
        viewModelScope.launch {
            val result = placeOrder(form.value.phone, form.value.address, shownTotal)
            val refusal = (result as? CheckoutResult.Refused)?.problem
            val priced = refusal?.lines
            val quote = refusal?.quote
            if (priced != null && quote != null) serverQuote.value = ServerQuote(priced.associate { it.itemId to it.quantity }, quote)
            form.update {
                when (result) {
                    is CheckoutResult.Placed -> it.copy(paying = false, placedOrder = result.placed)
                    is CheckoutResult.Invalid -> it.copy(paying = false, error = CheckoutError.Invalid(result.problem))
                    is CheckoutResult.Refused -> it.copy(paying = false, error = CheckoutError.Refused(result.problem))
                    CheckoutResult.Unreachable -> it.copy(paying = false, error = CheckoutError.Unreachable)
                    CheckoutResult.Busy -> it.copy(paying = false, error = CheckoutError.Busy)
                }
            }
        }
    }

    /** The screen calls this after navigating to the order, so going back doesn't navigate again. */
    fun onOrderOpened() = form.update { it.copy(placedOrder = null) }

    private companion object {
        const val PHONE = "phone"
        const val ADDRESS = "address"
    }
}

/** The server's quote for exactly these dish ids and quantities. */
private data class ServerQuote(val quantities: Map<String, Int>, val quote: PriceQuote)

private fun Cart.quantities(): Map<String, Int> = lines.associate { it.itemId to it.quantity }
