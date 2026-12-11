package me.mpairwelauben.food.server

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.mpairwelauben.food.shared.ApiException
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.FoodApi
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderRejected
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.shared.createFoodHttpClient

class ServerTest {
    private var nextId = 0
    private var nextToken = 0
    private val backend = InMemoryFoodBackend(clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" })
    private val request = PlaceOrderRequest("checkout-1", listOf(RequestedLine("luwombo", 2)), "0772 123 456", "Plot 12, Ntinda")

    private fun ApplicationTestBuilder.api(
        backend: InMemoryFoodBackend = this@ServerTest.backend,
        ordersPerMinute: Int = 30,
        trustedProxyHops: Int? = null,
    ): FoodApi {
        application {
            module(backend, simulateKitchen = false, sweepPayments = false, trustedProxyHops = trustedProxyHops, ordersPerMinute = ordersPerMinute)
        }
        return FoodApi(createFoodHttpClient(client.engine), baseUrl = "")
    }

    /** Sends the same order each time, so every call after the first is an idempotent retry the server answers. */
    private suspend fun ApplicationTestBuilder.order(forwardedFor: String? = null): HttpStatusCode = client.post("/orders") {
        forwardedFor?.let { header(HttpHeaders.XForwardedFor, it) }
        contentType(ContentType.Application.Json)
        setBody(FoodJson.encodeToString(PlaceOrderRequest.serializer(), request))
    }.status

    @Test
    fun `a direct client gets a limited number of order requests a minute, and the menu is not limited`() = testApplication {
        val api = api(ordersPerMinute = 2, trustedProxyHops = 0)
        api.placeOrder(request)
        api.placeOrder(request)

        val limited = client.post("/orders")
        assertEquals(HttpStatusCode.TooManyRequests, limited.status)
        assertNotNull(limited.headers[HttpHeaders.RetryAfter]?.toLongOrNull(), "says how many seconds to wait")
        assertEquals(429, assertFailsWith<ApiException> { api.placeOrder(request) }.status, "the app sees the limit as HTTP 429")
        repeat(5) { api.menu() }
    }

    @Test
    fun `behind one proxy each client address it reports has its own limit`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 1)

        assertTrue(order("203.0.113.1").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("203.0.113.1"))
        assertTrue(order("203.0.113.2").isSuccess(), "another customer behind the same proxy")
    }

    @Test
    fun `a forged first X-Forwarded-For entry doesn't give a client a fresh limit`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 1)

        assertTrue(order("203.0.113.1").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("198.51.100.7, 203.0.113.1"))
    }

    @Test
    fun `addresses in one IPv6 slash-64 share a limit`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 1)

        assertTrue(order("2001:db8:1:2::1").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("2001:db8:1:2:ffff:ffff:ffff:ffff"))
        assertTrue(order("2001:db8:1:3::1").isSuccess(), "the next /64 is another client")
    }

    @Test
    fun `with the proxy hops unknown, order requests are never limited per address`() = testApplication {
        api(ordersPerMinute = 1)

        repeat(5) { assertTrue(order("203.0.113.1").isSuccess()) }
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

        assertEquals(Ugx(50_000), first.order.subtotal)
        assertEquals(Ugx.ZERO, first.order.delivery)
        assertEquals(first.order, retry.order)
        assertEquals(first.order, api.order(first.order.id, retry.accessToken), "the retry's token works")
        assertEquals(first.order, api.order(first.order.id, first.accessToken), "and so does the first one")
    }

    @Test
    fun `an order placed before a restart can be read with its token after it`() {
        val database = TestPostgres.newDatabase()
        val backendOn = { store: PostgresOrderStore ->
            InMemoryFoodBackend(clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::sha256Hex, store = store)
        }
        lateinit var placed: PlacedOrder

        PostgresOrderStore(database).use { store ->
            testApplication { placed = api(backendOn(store).also { it.restore() }).placeOrder(request) }
        }
        PostgresOrderStore(database).use { store ->
            testApplication { assertEquals(placed.order, api(backendOn(store).also { it.restore() }).order(placed.order.id, placed.accessToken)) }
        }
    }

    @Test
    fun `refuses a reused key, an invalid phone number and a stale total, saying which`() = testApplication {
        val api = api()
        api.placeOrder(request)

        val reused = assertFailsWith<OrderRejected> { api.placeOrder(request.copy(lines = listOf(RequestedLine("tea", 1)))) }
        val badPhone = assertFailsWith<OrderRejected> { api.placeOrder(request.copy(idempotencyKey = "checkout-2", payerPhone = "123")) }
        val stale = assertFailsWith<OrderRejected> { api.placeOrder(request.copy(idempotencyKey = "checkout-3", expectedTotal = Ugx(53_000))) }

        assertEquals(OrderProblem.Reason.KEY_REUSED, reused.problem.reason)
        assertEquals(OrderProblem.Reason.INVALID_ORDER, badPhone.problem.reason)
        assertEquals(OrderProblem.Code.KEY_REUSED, reused.problem.code)
        assertEquals(OrderProblem.Code.PHONE, badPhone.problem.code)
        assertEquals(OrderProblem.Code.PRICE_CHANGED, stale.problem.code)
        assertEquals(listOf(OrderLine("luwombo", "Chicken luwombo", 2, Ugx(25_000))), stale.problem.lines)
    }

    @Test
    fun `tracking streams every status until delivery`() = testApplication {
        val api = api()
        val placed = api.placeOrder(request)
        val order = placed.order
        val tracker = OrderTracker(createFoodHttpClient(client.engine), urlFor = { "/orders/$it/events" })

        coroutineScope {
            val received = Channel<OrderStatus>(Channel.UNLIMITED)
            val tracking = launch {
                tracker.track(order.id, placed.accessToken).filterIsInstance<Tracking.Update>().collect { received.send(it.order.status) }
            }

            assertEquals(OrderStatus.AWAITING_PAYMENT, received.receive(), "the current state arrives on connect")
            for (status in listOf(OrderStatus.PAID, OrderStatus.PREPARING, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
                backend.advance(order.id, status)
                assertEquals(status, received.receive())
            }
            tracking.join() // tracking completes by itself once the order is delivered
        }
    }

    @Test
    fun `an order can only be read with its access token`() = testApplication {
        val api = api()
        val placed = api.placeOrder(request)

        assertEquals(placed.order, api.order(placed.order.id, placed.accessToken))
        val stranger = assertFailsWith<ApiException> { api.order(placed.order.id, "guessed-token") }
        val unknown = assertFailsWith<ApiException> { api.order("order-99", placed.accessToken) }

        assertEquals(404, stranger.status)
        assertEquals(404, unknown.status, "an unknown id and a wrong token look the same")
    }

    @Test
    fun `an unpaid order can be cancelled, and cancelling again is refused`() = testApplication {
        val api = api()
        val placed = api.placeOrder(request)

        assertEquals(OrderStatus.CANCELLED, api.cancelOrder(placed.order.id, placed.accessToken).status)
        assertEquals(OrderStatus.CANCELLED, api.cancelOrder(placed.order.id, placed.accessToken).status, "409 still returns the order")
        assertEquals(404, assertFailsWith<ApiException> { api.cancelOrder(placed.order.id, "guessed-token") }.status)
    }

    @Test
    fun `tracking an order the server doesn't know ends instead of retrying forever`() = testApplication {
        val placed = api().placeOrder(request)
        val tracker = OrderTracker(createFoodHttpClient(client.engine), urlFor = { "/orders/$it/events" })

        // The limit turns a tracker that retries forever into a failure instead of a hung build.
        val (wrongToken, unknownOrder) = withTimeout(10_000) {
            tracker.track(placed.order.id, "guessed-token").toList() to tracker.track("order-99", placed.accessToken).toList()
        }

        assertEquals(Tracking.Connection(ConnectionState.Refused), wrongToken.last())
        assertEquals(Tracking.Connection(ConnectionState.Refused), unknownOrder.last())
    }
}
