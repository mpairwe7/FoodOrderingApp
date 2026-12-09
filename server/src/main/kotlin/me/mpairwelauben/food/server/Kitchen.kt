package me.mpairwelauben.food.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderStatus

/**
 * Stands in for the mobile-money provider and the restaurant in the demo. A real backend would receive
 * the MTN MoMo or Airtel Money payment callback instead of waiting a few seconds.
 */
class Kitchen(
    private val backend: InMemoryFoodBackend,
    private val scope: CoroutineScope,
    private val stepMillis: Long = 4_000,
) {
    fun cook(order: Order) {
        scope.launch {
            delay(stepMillis)
            // Demo rule: numbers ending in 000 decline the payment prompt, so the failure path can be tried.
            if (order.payer.endsWith("000")) {
                backend.advance(order.id, OrderStatus.PAYMENT_FAILED)
                return@launch
            }
            backend.advance(order.id, OrderStatus.PAID)
            for (status in listOf(OrderStatus.PREPARING, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
                delay(stepMillis)
                backend.advance(order.id, status)
            }
        }
    }
}
