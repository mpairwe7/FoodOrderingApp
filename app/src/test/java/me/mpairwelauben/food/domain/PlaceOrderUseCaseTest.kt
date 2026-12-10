package me.mpairwelauben.food.domain

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RemoteOrderRepository
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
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
    private val address = "Plot 12, Ntinda, opposite Shell"

    /** Talks to the backend, but can fail before sending or lose the reply after the server acted. */
    private inner class FlakyNetwork(var failBeforeSending: Int = 0, var loseReplies: Int = 0) : OrderRepository {
        private val remote = backend.asRemote()
        var calls = 0

        override val activeOrder: Flow<ActiveOrder?> = flowOf(null)

        override suspend fun place(request: PlaceOrderRequest): PlacedOrder {
            calls++
            if (failBeforeSending > 0) { failBeforeSending--; throw IOException("no network") }
            val order = remote.placeOrder(request)
            if (loseReplies > 0) { loseReplies--; throw IOException("connection reset") }
            return order
        }

        override fun track(orderId: String, accessToken: String): Flow<Tracking> = emptyFlow()
        override suspend fun cancel(orderId: String, accessToken: String): Order = remote.cancelOrder(orderId, accessToken)
    }

    private fun placeOrder(network: OrderRepository, maxAttempts: Int = 3) =
        PlaceOrderUseCase(cart, network, maxAttempts, waitBeforeRetry = {})

    @Test
    fun `places the order, empties the cart, starts a new checkout and remembers the details`() = runTest {
        cart.add(rolex)
        cart.add(rolex)
        val keyUsed = cart.checkoutKey()

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())(" 0772 123 456 ", "  Plot 12,  Ntinda, opposite Shell "))

        assertEquals(2, result.placed.order.lines.single().quantity)
        assertEquals(address, result.placed.order.deliveryAddress)
        assertTrue(cart.current().lines.isEmpty())
        assertTrue(cart.checkoutKey() != keyUsed)
        assertEquals(CheckoutDetails("0772 123 456", address), cart.savedDetails())
    }

    @Test
    fun `a lost reply is retried with the same key and charges once`() = runTest {
        cart.add(rolex)

        assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork(loseReplies = 1))("0772123456", address))

        assertEquals(1, ordersCreated)
    }

    @Test
    fun `gives up when unreachable but keeps the cart and the key`() = runTest {
        cart.add(rolex)
        val key = cart.checkoutKey()

        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(failBeforeSending = 5))("0772123456", address))

        assertEquals(key, cart.checkoutKey())
        assertEquals(1, cart.current().itemCount)
        assertEquals(0, ordersCreated)
    }

    @Test
    fun `an invalid number or address fails without contacting the server`() = runTest {
        cart.add(rolex)
        val network = FlakyNetwork()

        assertEquals(CheckoutResult.Invalid(CheckoutProblem.PHONE), placeOrder(network)("123", address))
        assertEquals(CheckoutResult.Invalid(CheckoutProblem.ADDRESS), placeOrder(network)("0772123456", " x "))

        assertEquals(0, network.calls)
    }

    @Test
    fun `changing the cart after a lost reply starts a fresh checkout instead of failing`() = runTest {
        cart.add(rolex)
        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(loseReplies = 1), maxAttempts = 1)("0772123456", address))
        cart.add(tea)

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())("0772123456", address))

        assertEquals(listOf("rolex", "tea"), result.placed.order.lines.map { it.itemId })
        assertEquals(2, ordersCreated)
    }

    @Test
    fun `failing to save the details still returns the order and never places a second one`() = runTest {
        cart.add(rolex)
        val forgetful = object : CartRepository by cart {
            override suspend fun rememberDetails(details: CheckoutDetails) {
                throw IOException("disk full")
            }
        }
        val network = FlakyNetwork()

        val result = PlaceOrderUseCase(forgetful, network, waitBeforeRetry = {})("0772 123 456", address)

        assertIs<CheckoutResult.Placed>(result)
        assertEquals(1, network.calls)
        assertEquals(1, ordersCreated)
    }

    @Test
    fun `an accepted order is shown once even when the phone can't save anything`() = runTest {
        cart.add(rolex)
        val fullDisk = FakeFoodDao().apply { failOrderWrites = true }
        val orders = RemoteOrderRepository(backend.asRemote(), fullDisk, tracker = { _, _ -> emptyFlow() })
        val brokenCart = object : CartRepository by cart {
            override suspend fun finishCheckout() = throw IOException("disk full")
        }

        val result = PlaceOrderUseCase(brokenCart, orders, waitBeforeRetry = {})("0772 123 456", address)

        assertEquals("order-1", assertIs<CheckoutResult.Placed>(result).placed.order.id)
        assertEquals(1, ordersCreated)
    }

    @Test
    fun `when the cart can't be emptied after an order, paying again returns that order instead of a second one`() = runTest {
        cart.add(rolex)
        val stuck = object : CartRepository by cart {
            override suspend fun finishCheckout() = throw IOException("disk full")
        }
        val pay = PlaceOrderUseCase(stuck, FlakyNetwork(), waitBeforeRetry = {})

        val first = assertIs<CheckoutResult.Placed>(pay("0772 123 456", address))
        val again = assertIs<CheckoutResult.Placed>(pay("0772 123 456", address))

        assertEquals(first.placed.order.id, again.placed.order.id)
        assertEquals(1, ordersCreated, "the items never left the cart, so the key must not have changed either")
    }
}
