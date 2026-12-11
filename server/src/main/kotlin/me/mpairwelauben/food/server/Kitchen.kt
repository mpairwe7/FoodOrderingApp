package me.mpairwelauben.food.server

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderFlow
import me.mpairwelauben.food.shared.OrderStatus
import org.slf4j.LoggerFactory

/**
 * Stands in for the mobile-money provider and the restaurant in the demo. A real backend would receive
 * the MTN MoMo or Airtel Money payment callback instead of waiting a few seconds.
 */
class Kitchen(
    private val backend: InMemoryFoodBackend,
    private val scope: CoroutineScope,
    private val stepMillis: Long,
) {
    private val log = LoggerFactory.getLogger(Kitchen::class.java)
    private val cooking = ConcurrentHashMap.newKeySet<String>()

    /**
     * Takes the order along the happy path from its current status, so an order restored after a restart carries on.
     * An order already handed over is left to that run, so a retried checkout sends no second payment prompt.
     */
    fun cook(order: Order) {
        if (!cooking.add(order.id)) return
        scope.launch {
            for (status in OrderFlow.steps.dropWhile { it != order.status }.drop(1)) {
                delay(stepMillis)
                if (status == OrderStatus.PAID) {
                    // Demo rules: numbers ending in 000 decline the payment prompt, and numbers ending in 999 never answer
                    // it, so the failure and expiry paths can be tried.
                    if (order.payer.endsWith("000")) {
                        advance(order.id, OrderStatus.PAYMENT_FAILED)
                        return@launch
                    }
                    if (order.payer.endsWith("999")) return@launch
                }
                // A cancelled or expired order refuses PAID; a real backend would refund a payment that lands late.
                advance(order.id, status) ?: return@launch
            }
        }
    }

    /** Tries the step again until the store takes it, so a database blip doesn't strand the order. */
    private suspend fun advance(id: String, to: OrderStatus): Order? {
        while (true) {
            try {
                return backend.advance(id, to)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The order holds the customer's number and address, so the log names only its id.
                log.warn("Order {} couldn't move to {}, so the kitchen tries again in {} ms: {}", id, to, stepMillis, e.withoutDetails())
                delay(stepMillis)
            }
        }
    }
}
