package me.mpairwelauben.food.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import me.mpairwelauben.food.shared.OrderStore
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.StoredOrder
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.shared.createFoodHttpClient
import org.slf4j.LoggerFactory

class ServerTest {
    private var nextId = 0
    private var nextToken = 0
    private val backend = InMemoryFoodBackend(clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" })
    private val request = PlaceOrderRequest("checkout-1", listOf(RequestedLine("luwombo", 2)), "0772 123 456", "Plot 12, Ntinda")

    private fun ApplicationTestBuilder.api(
        backend: InMemoryFoodBackend = this@ServerTest.backend,
        ordersPerMinute: Int = 30,
        trustedProxyHops: Int? = null,
        store: PostgresOrderStore? = null,
    ): FoodApi {
        application {
            module(backend, store, simulateKitchen = false, sweepPayments = false, trustedProxyHops = trustedProxyHops, ordersPerMinute = ordersPerMinute)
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
    fun `on Netty, a forged X-Forwarded-For line before the proxy's own line doesn't give a client a fresh limit`() {
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            module(backend, simulateKitchen = false, sweepPayments = false, trustedProxyHops = 1, ordersPerMinute = 1)
        }.start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            // The Ktor client joins repeated header values into one line, so this writes the request by hand.
            fun order(vararg forwardedFor: String): Int = Socket("127.0.0.1", port).use { socket ->
                val body = FoodJson.encodeToString(PlaceOrderRequest.serializer(), request).toByteArray()
                val head = "POST /orders HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/json\r\n" +
                    forwardedFor.joinToString("") { "X-Forwarded-For: $it\r\n" } + "Content-Length: ${body.size}\r\n\r\n"
                socket.getOutputStream().write(head.toByteArray() + body)
                socket.getInputStream().bufferedReader().readLine().split(" ")[1].toInt()
            }

            assertEquals(201, order("198.51.100.7", "203.0.113.1"))
            assertEquals(429, order("198.51.100.8", "203.0.113.1"), "the proxy's line names the client")
        } finally {
            server.stop(0, 0)
        }
    }

    @Test
    fun `behind proxies that append two entries the client is the first of the two`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 2)

        assertTrue(order("203.0.113.1, 10.0.0.1").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("198.51.100.7, 203.0.113.1, 10.0.0.2"))
        assertTrue(order("203.0.113.2, 10.0.0.1").isSuccess(), "another client behind the same load balancer")
    }

    @Test
    fun `fewer X-Forwarded-For entries than proxies means the request skipped them, so it is keyed on the connection`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 2)

        assertTrue(order("203.0.113.1").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("198.51.100.7"), "a client can't name its own key")
    }

    @Test
    fun `a port after a forwarded IPv4 address is not part of the client's key`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 1)

        assertTrue(order("203.0.113.1:5678").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("203.0.113.1:5679"))
        assertTrue(order("203.0.113.2:5678").isSuccess(), "another client")
    }

    @Test
    fun `a bracketed IPv6 address with a port is keyed on its slash-64`() = testApplication {
        api(ordersPerMinute = 1, trustedProxyHops = 1)

        assertTrue(order("[2001:db8:1:2::1]:443").isSuccess())
        assertEquals(HttpStatusCode.TooManyRequests, order("[2001:db8:1:2::1]:8443"))
        assertEquals(HttpStatusCode.TooManyRequests, order("2001:db8:1:2::2"), "the same /64 without brackets or a port")
        assertTrue(order("[2001:db8:1:3::1]:443").isSuccess(), "the next /64")
    }

    @Test
    fun `forwarded port, host and proto headers from a client don't break a request`() = testApplication {
        api(trustedProxyHops = 1)

        val menu = client.get("/menu") {
            header("X-Forwarded-Port", "x")
            header(HttpHeaders.XForwardedHost, "evil.example")
            header(HttpHeaders.XForwardedProto, "gopher")
        }

        assertEquals(HttpStatusCode.OK, menu.status)
    }

    @Test
    fun `the first order request logs how many X-Forwarded-For entries arrived and which one is used, and no address`() {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val logged = ListAppender<ILoggingEvent>().apply { start() }
        root.addAppender(logged)
        try {
            testApplication {
                api(trustedProxyHops = 1)
                order("198.51.100.7, 203.0.113.1, 192.0.2.9")
                order("203.0.113.2")
            }
        } finally {
            root.detachAppender(logged)
        }

        val report = logged.list.map { it.formattedMessage }.filter { "X-Forwarded-For" in it }
        assertEquals(1, report.size, "logged once: $report")
        assertTrue("POST /orders: 3." in report.single() && "uses entry 3" in report.single(), report.single())
        assertTrue(listOf("198.51", "203.0", "192.0").none { it in report.single() }, report.single())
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
    fun `the demo kitchen carries an order restored at startup on to delivery`() {
        val database = TestPostgres.newDatabase()
        val backendOn = { store: PostgresOrderStore ->
            InMemoryFoodBackend(clock = System::currentTimeMillis, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::sha256Hex, store = store)
        }
        val placed = PostgresOrderStore(database).use { store -> runBlocking { assertIs<PlaceResult.Placed>(backendOn(store).place(request)) } }

        PostgresOrderStore(database).use { store ->
            val backend = backendOn(store)
            val restored = runBlocking { backend.restore() }
            testApplication {
                application { module(backend, sweepPayments = false, restored = restored, kitchenStepMillis = 10) }
                startApplication()
                withTimeout(10_000) {
                    while (backend.order(placed.order.id, placed.accessToken)?.status != OrderStatus.DELIVERED) delay(10)
                }
            }
        }
    }

    @Test
    fun `an order the server first learns of on its retry still goes to the kitchen`() = testApplication {
        var saved: StoredOrder? = null
        var lookups = 0
        val lostReply = object : OrderStore by OrderStore.None {
            override suspend fun insert(stored: StoredOrder) {
                check(saved == null) { "checkout key taken" }
                saved = stored
                error("reply lost")
            }

            override suspend fun findByCheckout(keyHash: String) = saved.also { check(lookups++ > 0) { "database down" } }
        }
        val backend = InMemoryFoodBackend(
            clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::sha256Hex, store = lostReply,
        )
        application { module(backend, sweepPayments = false, kitchenStepMillis = 10) }
        val api = FoodApi(createFoodHttpClient(client.engine), baseUrl = "")

        assertFails { api.placeOrder(request) }
        val retry = api.placeOrder(request)

        withTimeout(10_000) {
            while (backend.order(retry.order.id, retry.accessToken)?.status != OrderStatus.DELIVERED) delay(10)
        }
    }

    @Test
    fun `health stays ok while requests wait on a slow store, and fails once a store call outlives its timeouts`() {
        val database = TestPostgres.newDatabase()
        val time = TestTimeSource()
        // A call may take 6 seconds for a connection and 10 for a reply, and health allows 10 more.
        PostgresOrderStore(database, socketTimeout = 10.seconds, connectionTimeout = 6.seconds, time = time).use { store ->
            val backend = InMemoryFoodBackend(
                clock = { 1_000 }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::sha256Hex, store = store,
            )
            testApplication {
                val api = api(backend, store = store)
                val placed = api.placeOrder(request)
                suspend fun health() = client.get("/health").status

                database.withRowsLocked { release ->
                    coroutineScope {
                        val paying = launch(Dispatchers.Default) { backend.advance(placed.order.id, OrderStatus.PAID) }
                        database.awaitAStatementWaitingForALock()
                        val reading = async { api.order(placed.order.id, placed.accessToken) }

                        assertEquals(HttpStatusCode.OK, health(), "requests wait behind a slow call")
                        time += 25.seconds
                        assertEquals(HttpStatusCode.OK, health(), "the call is within its timeouts")
                        time += 2.seconds
                        assertEquals(HttpStatusCode.ServiceUnavailable, health(), "the call outlived its timeouts")
                        release()
                        paying.join()
                        assertEquals(OrderStatus.PAID, reading.await().status, "the waiting request was served")
                    }
                }
                assertEquals(HttpStatusCode.OK, health())
            }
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
        assertEquals(PriceQuote(Ugx(50_000), Ugx.ZERO), stale.problem.quote)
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
