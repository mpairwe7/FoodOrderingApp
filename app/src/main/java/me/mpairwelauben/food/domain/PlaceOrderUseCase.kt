package me.mpairwelauben.food.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.mpairwelauben.food.shared.ApiException
import me.mpairwelauben.food.shared.DeliveryAddress
import me.mpairwelauben.food.shared.MobileMoneyNumber
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderRejected
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.Pricing
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.backoffDelayMillis

/** A detail to fix in its own field, found by the app or by the restaurant. The screen turns each into a localised message. */
enum class CheckoutProblem { PHONE, ADDRESS, EMPTY_CART }

sealed interface CheckoutResult {
    data class Placed(val placed: PlacedOrder) : CheckoutResult
    data class Invalid(val problem: CheckoutProblem) : CheckoutResult

    /** The restaurant refused the order. The screen explains [problem]'s code in the customer's language. */
    data class Refused(val problem: OrderProblem) : CheckoutResult

    /** The server couldn't be reached. The checkout key is kept, so paying again can't create a second order. */
    data object Unreachable : CheckoutResult

    /** The server is limiting requests from this network. The checkout key is kept, as for [Unreachable]. */
    data object Busy : CheckoutResult
}

/**
 * Pays for the cart with mobile money. Every attempt for one checkout sends the same idempotency key,
 * so retrying after a dropped response returns the order the server already made instead of charging twice.
 * It also sends the total the customer saw, so a changed price is refused before any payment request goes out.
 */
class PlaceOrderUseCase(
    private val cart: CartRepository,
    private val orders: OrderRepository,
    private val maxAttempts: Int = 3,
    private val waitBeforeRetry: suspend (attempt: Int) -> Unit = { delay(backoffDelayMillis(it)) },
) {
    suspend operator fun invoke(rawPhone: String, rawAddress: String): CheckoutResult {
        val payer = MobileMoneyNumber.parse(rawPhone) ?: return CheckoutResult.Invalid(CheckoutProblem.PHONE)
        val address = DeliveryAddress.parse(rawAddress) ?: return CheckoutResult.Invalid(CheckoutProblem.ADDRESS)
        val current = cart.current()
        if (current.lines.isEmpty()) return CheckoutResult.Invalid(CheckoutProblem.EMPTY_CART)
        val lines = current.lines.map { RequestedLine(it.itemId, it.quantity) }
        val shownTotal = Pricing.quote(current.subtotal).total

        var failedAttempts = 0
        var retriedWithNewKey = false
        while (true) {
            val placed = try {
                orders.place(PlaceOrderRequest(cart.checkoutKey(), lines, payer.e164, address.value, shownTotal))
            } catch (e: OrderRejected) {
                cart.newCheckoutKey()
                // The key belongs to an earlier attempt with a different cart: start a fresh checkout once.
                if (e.problem.reason == OrderProblem.Reason.KEY_REUSED && !retriedWithNewKey) {
                    retriedWithNewKey = true
                    continue
                }
                return refused(e.problem)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The server asked for fewer requests, so no retry. The key stays, since an earlier attempt may have been accepted.
                if (e is ApiException && e.status == TOO_MANY_REQUESTS) return CheckoutResult.Busy
                if (++failedAttempts >= maxAttempts) return CheckoutResult.Unreachable
                waitBeforeRetry(failedAttempts)
                continue
            }
            // The order exists now, so the customer must see it whatever happens to the tidy-up below. A failure
            // there (a full disk) must not reach the retry above, which could place a second order.
            // If the cart can't be emptied it keeps its key, so paying for it again returns this order.
            bestEffort { cart.finishCheckout() }
            bestEffort { cart.rememberDetails(CheckoutDetails(rawPhone.trim(), address.value)) }
            return CheckoutResult.Placed(placed)
        }
    }

    /** A number or address the server refuses is shown on its field, as when the phone refuses it. */
    private suspend fun refused(problem: OrderProblem): CheckoutResult = when (problem.code) {
        OrderProblem.Code.PHONE -> CheckoutResult.Invalid(CheckoutProblem.PHONE)
        OrderProblem.Code.ADDRESS -> CheckoutResult.Invalid(CheckoutProblem.ADDRESS)
        OrderProblem.Code.PRICE_CHANGED -> {
            // If this fails the cart keeps its old prices, and the next tap is refused the same way.
            problem.lines?.let { bestEffort { cart.reprice(it) } }
            CheckoutResult.Refused(problem)
        }
        else -> CheckoutResult.Refused(problem)
    }

    private suspend fun bestEffort(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }
}

/** HTTP 429, written out so this layer doesn't depend on the HTTP library. */
private const val TOO_MANY_REQUESTS = 429
