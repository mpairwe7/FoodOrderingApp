package me.mpairwelauben.food.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class InMemoryFoodBackendTest {
    private var nextId = 0
    private val backend = InMemoryFoodBackend(clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-$nextId" })

    private fun request(key: String = "k1", lines: List<Pair<String, Int>> = listOf("rolex" to 2), phone: String = "0772123456") =
        PlaceOrderRequest(key, lines.map { (id, qty) -> RequestedLine(id, qty) }, phone)

    @Test
    fun pricesTheOrderFromTheServerMenu() = runTest {
        val placed = assertIs<PlaceResult.Placed>(backend.place(request(lines = listOf("rolex" to 2, "tea" to 1))))
        assertEquals(Ugx(10_500), placed.order.subtotal)
        assertEquals(Pricing.DELIVERY_FEE, placed.order.delivery)
        assertEquals(OrderStatus.AWAITING_PAYMENT, placed.order.status)
        assertEquals("+256772123456", placed.order.payer)
    }

    @Test
    fun retryWithTheSameKeyReturnsTheFirstOrder() = runTest {
        val first = assertIs<PlaceResult.Placed>(backend.place(request()))
        val retry = assertIs<PlaceResult.Placed>(backend.place(request()))
        assertTrue(first.created)
        assertFalse(retry.created)
        assertEquals(first.order.id, retry.order.id)
        assertEquals(first.accessToken, retry.accessToken, "the retry gets the same token back")
    }

    @Test
    fun ordersAreOnlyReadableWithTheirToken() = runTest {
        val placed = assertIs<PlaceResult.Placed>(backend.place(request()))
        assertEquals(placed.order, backend.order(placed.order.id, placed.accessToken))
        assertNull(backend.order(placed.order.id, "wrong"))
        assertNull(backend.order(placed.order.id, null))
    }

    @Test
    fun reusingAKeyForADifferentOrderIsRefused() = runTest {
        backend.place(request())
        val reused = assertIs<PlaceResult.Rejected>(backend.place(request(lines = listOf("rolex" to 3))))
        assertEquals(OrderProblem.Reason.KEY_REUSED, reused.problem.reason)
    }

    @Test
    fun refusesSoldOutItemsBadNumbersAndEmptyCarts() = runTest {
        assertIs<PlaceResult.Rejected>(backend.place(request(key = "a", lines = listOf("kikomando" to 1))))
        assertIs<PlaceResult.Rejected>(backend.place(request(key = "b", phone = "0412123456")))
        assertIs<PlaceResult.Rejected>(backend.place(request(key = "c", lines = emptyList())))
        assertIs<PlaceResult.Rejected>(backend.place(request(key = "d", lines = listOf("rolex" to 0))))
    }

    @Test
    fun ordersOnlyMoveAlongTheAllowedFlow() = runTest {
        val order = assertIs<PlaceResult.Placed>(backend.place(request())).order
        assertNull(backend.advance(order.id, OrderStatus.DELIVERED), "can't skip payment and cooking")
        val paid = backend.advance(order.id, OrderStatus.PAID)
        assertEquals(OrderStatus.PAID, paid?.status)
        assertEquals(order.version + 1, paid?.version, "every change bumps the version")
        assertNull(backend.advance(order.id, OrderStatus.PAYMENT_FAILED), "a paid order can't fail payment")
    }
}
