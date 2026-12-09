package me.mpairwelauben.food.server

import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import me.mpairwelauben.food.shared.FoodApi
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderRejected
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.shared.createFoodHttpClient

class ServerTest {
    private var nextId = 0
    private val backend = InMemoryFoodBackend(clock = { 1_000 }, newId = { "order-${++nextId}" })
    private val request = PlaceOrderRequest("checkout-1", listOf(RequestedLine("luwombo", 2)), "0772 123 456")

    private fun ApplicationTestBuilder.api(): FoodApi {
        application { module(backend, simulateKitchen = false) }
        return FoodApi(createFoodHttpClient(client.engine), baseUrl = "")
    }

    @Test
    fun `serves the menu including sold-out items`() = testApplication {
        val menu = api().menu()
        assertTrue(menu.items.any { it.id == "kikomando" && !it.available })
    }

    @Test
    fun `places an order priced by the server and repeats it for the same key`() = testApplication {
        val api = api()

        val first = api.placeOrder(request)
        val retry = api.placeOrder(request)

        assertEquals(Ugx(50_000), first.subtotal)
        assertEquals(Ugx.ZERO, first.delivery)
        assertEquals(first.id, retry.id)
    }

    @Test
    fun `refuses a reused key and an invalid phone number`() = testApplication {
        val api = api()
        api.placeOrder(request)

        val reused = assertFailsWith<OrderRejected> { api.placeOrder(request.copy(lines = listOf(RequestedLine("tea", 1)))) }
        val badPhone = assertFailsWith<OrderRejected> { api.placeOrder(request.copy(idempotencyKey = "checkout-2", payerPhone = "123")) }

        assertEquals(OrderProblem.Reason.KEY_REUSED, reused.problem.reason)
        assertEquals(OrderProblem.Reason.INVALID_ORDER, badPhone.problem.reason)
    }

    @Test
    fun `tracking streams every status until delivery`() = testApplication {
        val api = api()
        val order = api.placeOrder(request)
        val tracker = OrderTracker(createFoodHttpClient(client.engine), urlFor = { "/orders/$it/events" })

        coroutineScope {
            val statuses = async {
                tracker.track(order.id).filterIsInstance<Tracking.Update>().map { it.order.status }.toList()
            }
            backend.subscribers.first { it > 0 }
            for (status in listOf(OrderStatus.PAID, OrderStatus.PREPARING, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
                backend.advance(order.id, status)
            }

            assertEquals(
                listOf(
                    OrderStatus.AWAITING_PAYMENT, OrderStatus.PAID, OrderStatus.PREPARING,
                    OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED,
                ),
                statuses.await(),
            )
        }
    }
}
