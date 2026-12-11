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
import me.mpairwelauben.food.shared.ApiException
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderRejected
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.Pricing
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx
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

    /** Talks to the backend, but can fail before sending, be rate-limited, or lose the reply after the server acted. */
    private inner class FlakyNetwork(var failBeforeSending: Int = 0, var loseReplies: Int = 0, var rateLimited: Int = 0) : OrderRepository {
        private val remote = backend.asRemote()
        var calls = 0

        override val activeOrder: Flow<ActiveOrder?> = flowOf(null)
        override val history: Flow<List<SavedOrder>> = flowOf(emptyList())

        override suspend fun place(request: PlaceOrderRequest): PlacedOrder {
            calls++
            if (failBeforeSending > 0) { failBeforeSending--; throw IOException("no network") }
            if (rateLimited > 0) { rateLimited--; throw ApiException(429) }
            val order = remote.placeOrder(request)
            if (loseReplies > 0) { loseReplies--; throw IOException("connection reset") }
            return order
        }

        override fun track(orderId: String, accessToken: String): Flow<Tracking> = emptyFlow()
        override suspend fun cancel(orderId: String, accessToken: String): Order = remote.cancelOrder(orderId, accessToken)
    }

    private fun placeOrder(network: OrderRepository, maxAttempts: Int = 3) =
        PlaceOrderUseCase(cart, network, maxAttempts, waitBeforeRetry = {})

    /** The total the cart screen shows while the server prices as the app does. */
    private suspend fun shownTotal() = Pricing.quote(cart.current().subtotal).total

    @Test
    fun `places the order, empties the cart, starts a new checkout and remembers the details`() = runTest {
        cart.add(rolex)
        cart.add(rolex)
        val keyUsed = cart.checkoutKey()

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())(" 0772 123 456 ", "  Plot 12,  Ntinda, opposite Shell ", shownTotal()))

        assertEquals(2, result.placed.order.lines.single().quantity)
        assertEquals(address, result.placed.order.deliveryAddress)
        assertTrue(cart.current().lines.isEmpty())
        assertTrue(cart.checkoutKey() != keyUsed)
        assertEquals(CheckoutDetails("0772 123 456", address), cart.savedDetails())
    }

    @Test
    fun `a lost reply is retried with the same key and charges once`() = runTest {
        cart.add(rolex)

        assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork(loseReplies = 1))("0772123456", address, shownTotal()))

        assertEquals(1, ordersCreated)
    }

    @Test
    fun `gives up when unreachable but keeps the cart and the key`() = runTest {
        cart.add(rolex)
        val key = cart.checkoutKey()

        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(failBeforeSending = 5))("0772123456", address, shownTotal()))

        assertEquals(key, cart.checkoutKey())
        assertEquals(1, cart.current().itemCount)
        assertEquals(0, ordersCreated)
    }

    @Test
    fun `a price that changed since the cart was filled is refused, the cart takes the new price, and paying again orders once`() = runTest {
        cart.addAgain(listOf(OrderLine(rolex.id, rolex.name, 2, Ugx(3_500))))
        val network = FlakyNetwork()

        val refused = assertIs<CheckoutResult.Refused>(placeOrder(network)("0772123456", address, shownTotal()))
        assertEquals(OrderProblem.Code.PRICE_CHANGED, refused.problem.code)
        assertEquals(0, ordersCreated, "no payment request for an amount the customer didn't see")
        assertEquals(Ugx(8_000), cart.current().subtotal)

        val placed = assertIs<CheckoutResult.Placed>(placeOrder(network)("0772123456", address, shownTotal()))
        assertEquals(Ugx(11_000), placed.placed.order.total)
        assertEquals(1, ordersCreated)
    }

    @Test
    fun `when the server's delivery fee differs from the app's, the refusal carries its total and paying that total orders once`() = runTest {
        val dearer = InMemoryFoodBackend(
            clock = { 0 }, newId = { "order-${++ordersCreated}" }, newToken = { "token" }, pricing = { PriceQuote(it, Ugx(3_500)) },
        )
        val network = object : OrderRepository by FlakyNetwork() {
            override suspend fun place(request: PlaceOrderRequest): PlacedOrder = dearer.asRemote().placeOrder(request)
        }
        cart.add(rolex)
        val pay = placeOrder(network)

        val refused = assertIs<CheckoutResult.Refused>(pay("0772123456", address, shownTotal()))
        assertEquals(OrderProblem.Code.PRICE_CHANGED, refused.problem.code)
        assertEquals(Ugx(7_500), refused.problem.quote?.total)
        assertEquals(0, ordersCreated)

        assertEquals(Ugx(7_500), assertIs<CheckoutResult.Placed>(pay("0772123456", address, Ugx(7_500))).placed.order.total)
        assertEquals(1, ordersCreated)
    }

    @Test
    fun `a rate-limited checkout stops at once and keeps its key, so paying later returns the order the server already made`() = runTest {
        cart.add(rolex)
        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(loseReplies = 1), maxAttempts = 1)("0772123456", address, shownTotal()))
        val key = cart.checkoutKey()
        val limited = FlakyNetwork(rateLimited = 1)

        assertEquals(CheckoutResult.Busy, placeOrder(limited)("0772123456", address, shownTotal()))

        assertEquals(1, limited.calls, "a server that asked for less traffic isn't retried")
        assertEquals(key, cart.checkoutKey())
        assertEquals("order-1", assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())("0772123456", address, shownTotal())).placed.order.id)
        assertEquals(1, ordersCreated)
    }

    @Test
    fun `a number the server refuses is shown on the number field, like one the phone refuses`() = runTest {
        cart.add(rolex)
        val stricter = object : OrderRepository by FlakyNetwork() {
            override suspend fun place(request: PlaceOrderRequest): PlacedOrder =
                throw OrderRejected(OrderProblem(OrderProblem.Reason.INVALID_ORDER, "This number can't pay", OrderProblem.Code.PHONE))
        }

        assertEquals(CheckoutResult.Invalid(CheckoutProblem.PHONE), placeOrder(stricter)("0772123456", address, shownTotal()))
    }

    @Test
    fun `an invalid number or address fails without contacting the server`() = runTest {
        cart.add(rolex)
        val network = FlakyNetwork()

        assertEquals(CheckoutResult.Invalid(CheckoutProblem.PHONE), placeOrder(network)("123", address, shownTotal()))
        assertEquals(CheckoutResult.Invalid(CheckoutProblem.ADDRESS), placeOrder(network)("0772123456", " x ", shownTotal()))

        assertEquals(0, network.calls)
    }

    @Test
    fun `changing the cart after a lost reply starts a fresh checkout instead of failing`() = runTest {
        cart.add(rolex)
        assertEquals(CheckoutResult.Unreachable, placeOrder(FlakyNetwork(loseReplies = 1), maxAttempts = 1)("0772123456", address, shownTotal()))
        cart.add(tea)

        val result = assertIs<CheckoutResult.Placed>(placeOrder(FlakyNetwork())("0772123456", address, shownTotal()))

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

        val result = PlaceOrderUseCase(forgetful, network, waitBeforeRetry = {})("0772 123 456", address, shownTotal())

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

        val result = PlaceOrderUseCase(brokenCart, orders, waitBeforeRetry = {})("0772 123 456", address, shownTotal())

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

        val first = assertIs<CheckoutResult.Placed>(pay("0772 123 456", address, shownTotal()))
        val again = assertIs<CheckoutResult.Placed>(pay("0772 123 456", address, shownTotal()))

        assertEquals(first.placed.order.id, again.placed.order.id)
        assertEquals(1, ordersCreated, "the items never left the cart, so the key must not have changed either")
    }
}
