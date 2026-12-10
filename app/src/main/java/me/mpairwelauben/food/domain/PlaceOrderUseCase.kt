package me.mpairwelauben.food.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.mpairwelauben.food.shared.DeliveryAddress
import me.mpairwelauben.food.shared.MobileMoneyNumber
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderRejected
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.backoffDelayMillis

/** Input the app rejects before contacting the restaurant. The screen turns each into a localised message. */
enum class CheckoutProblem { PHONE, ADDRESS, EMPTY_CART }

sealed interface CheckoutResult {
    data class Placed(val placed: PlacedOrder) : CheckoutResult
    data class Invalid(val problem: CheckoutProblem) : CheckoutResult

    /** The restaurant refused the order; [message] is its explanation. */
    data class Refused(val message: String) : CheckoutResult

    /** The server couldn't be reached. The checkout key is kept, so paying again can't create a second order. */
    data object Unreachable : CheckoutResult
}

/**
 * Pays for the cart with mobile money. Every attempt for one checkout sends the same idempotency key,
 * so retrying after a dropped response returns the order the server already made instead of charging twice.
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

        var failedAttempts = 0
        var retriedWithNewKey = false
        while (true) {
            val placed = try {
                orders.place(PlaceOrderRequest(cart.checkoutKey(), lines, payer.e164, address.value))
            } catch (e: OrderRejected) {
                cart.newCheckoutKey()
                // The key belongs to an earlier attempt with a different cart: start a fresh checkout once.
                if (e.problem.reason == OrderProblem.Reason.KEY_REUSED && !retriedWithNewKey) {
                    retriedWithNewKey = true
                    continue
                }
                return CheckoutResult.Refused(e.problem.message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (++failedAttempts >= maxAttempts) return CheckoutResult.Unreachable
                waitBeforeRetry(failedAttempts)
                continue
            }
            // The order exists now, so the customer must see it whatever happens to the tidy-up below. A failure
            // there (a full disk) must not reach the retry above, which could place a second order.
            // If the cart can't be emptied it keeps its key, so paying for it again returns this order.
            afterPlacing { cart.finishCheckout() }
            afterPlacing { cart.rememberDetails(CheckoutDetails(rawPhone.trim(), address.value)) }
            return CheckoutResult.Placed(placed)
        }
    }

    private suspend fun afterPlacing(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
        }
    }
}
