package me.mpairwelauben.food.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.RequestedLine

class KitchenTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })

    @Test
    fun `an order restored part way along carries on to delivery`() = runTest {
        val request = PlaceOrderRequest("checkout-1", listOf(RequestedLine("rolex", 1)), "0772 123 456", "Plot 12, Ntinda")
        val placed = assertIs<PlaceResult.Placed>(backend.place(request))
        val paid = backend.advance(placed.order.id, OrderStatus.PAID)!!

        Kitchen(backend, scope = this).cook(paid)
        advanceUntilIdle()

        assertEquals(OrderStatus.DELIVERED, backend.order(paid.id, placed.accessToken)?.status)
    }
}
