package me.mpairwelauben.food.domain

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.asRemote
import org.junit.Test

class PlaceOrderUseCaseTest {
    private var ordersCreated = 0
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-${++ordersCreated}" }, newToken = { "token" })
    private var keysIssued = 0
    private val cart = RoomCartRepository(FakeFoodDao(), newKey = { "key-${++keysIssued}" })
    private val rolex = SampleMenu.items.first { it.id == "rolex" }
    private val tea = SampleMenu.items.first { it.id == "tea" }

    /** Talks to the backend, but can fail before sending or lose the reply after the server acted. */
    private inner class FlakyNetwork(var failBeforeSending: Int = 0, var loseReplies: Int = 0) : OrderRepository {
        private val remote = backend.asRemote()

        override suspend fun place(request: PlaceOrderRequest): PlacedOrder {
            if (failBeforeSending > 0) { failBeforeSending--; throw IOException("no network") }
            val order = remote.placeOrder(request)
            if (loseReplies > 0) { loseReplies--; throw IOException("connection reset") }
            return order
        }

        override fun track(orderId: String, accessToken: String): Flow<Tracking> = emptyFlow()
    }

    private fun placeOrder(network: OrderRepository, maxAttempts: Int = 3) =
        PlaceOrderUseCase(cart, network, maxAttempts, waitBeforeRetry = {})

    @Test
    fun `places the order, empties the cart and starts a new checkout`() = runTest {
        cart.add(rolex)
        cart.add(rolex)
        val keyUsed = cart.checkoutKey()

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())("0772 123 456"))

        assertEquals(2, result.placed.order.lines.single().quantity)
        assertTrue(cart.current().lines.isEmpty())
        assertTrue(cart.checkoutKey() != keyUsed)
    }

    @Test
    fun `a lost reply is retried with the same key and charges once`() = runTest {
        cart.add(rolex)

        assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork(loseReplies = 1))("0772123456"))

        assertEquals(1, ordersCreated)
    }

    @Test
    fun `gives up when unreachable but keeps the cart and the key`() = runTest {
        cart.add(rolex)
        val key = cart.checkoutKey()

        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(failBeforeSending = 5))("0772123456"))

        assertEquals(key, cart.checkoutKey())
        assertEquals(1, cart.current().itemCount)
        assertEquals(0, ordersCreated)
    }

    @Test
    fun `an invalid number fails without contacting the server`() = runTest {
        cart.add(rolex)

        assertIs<CheckoutResult.Failed>(placeOrder(FlakyNetwork())("123"))

        assertEquals(0, ordersCreated)
    }

    @Test
    fun `changing the cart after a lost reply starts a fresh checkout instead of failing`() = runTest {
        cart.add(rolex)
        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(loseReplies = 1), maxAttempts = 1)("0772123456"))
        cart.add(tea)

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())("0772123456"))

        assertEquals(listOf("rolex", "tea"), result.placed.order.lines.map { it.itemId })
        assertEquals(2, ordersCreated)
    }
}
