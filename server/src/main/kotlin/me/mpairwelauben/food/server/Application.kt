package me.mpairwelauben.food.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.mpairwelauben.food.shared.CancelResult
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.OrderStore
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.PlacedOrder
import org.slf4j.LoggerFactory

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    // A typo must not leave the operator believing the limit is on.
    val hops = System.getenv("TRUSTED_PROXY_HOPS")?.let { value ->
        value.toIntOrNull()?.takeIf { it >= 0 } ?: error("TRUSTED_PROXY_HOPS must be 0 or a positive number, not \"$value\"")
    }
    val store = System.getenv("DATABASE_URL")?.let { PostgresOrderStore(DatabaseSettings.parse(it)) }
    val backend = InMemoryFoodBackend(
        clock = System::currentTimeMillis,
        newId = { UUID.randomUUID().toString() },
        newToken = { UUID.randomUUID().toString() },
        hashToken = ::sha256Hex,
        paymentWindowMillis = (System.getenv("PAYMENT_WINDOW_SECONDS")?.toLongOrNull() ?: 300) * 1_000,
        store = store ?: OrderStore.None,
    )
    val restored = runBlocking { backend.restore() }
    LoggerFactory.getLogger("me.mpairwelauben.food.server").info(
        if (store == null) "DATABASE_URL is not set, so orders are kept in memory and lost when the server stops." else "Loaded ${restored.size} orders from Postgres.",
    )
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module(backend, store, trustedProxyHops = hops, restored = restored) }.start(wait = true)
}

fun Application.module(
    backend: InMemoryFoodBackend,
    /** The database the backend writes to, if any. `/health` fails while one of its calls is stuck. */
    store: PostgresOrderStore? = null,
    simulateKitchen: Boolean = true,
    sweepPayments: Boolean = true,
    /**
     * How many X-Forwarded-For entries the platform's proxies append to each request, or 0 when clients connect directly.
     * Unknown (null) turns the per-address limit off, because guessing wrong would put every customer in one proxy's bucket.
     */
    trustedProxyHops: Int? = null,
    ordersPerMinute: Int = 30,
    /** Orders loaded at startup. The demo kitchen carries on with the ones that aren't finished. */
    restored: List<Order> = emptyList(),
    kitchenStepMillis: Long = 4_000,
) {
    install(ContentNegotiation) { json(FoodJson) }
    if (trustedProxyHops == null) {
        log.info("The per-address limit on POST /orders is off. Set TRUSTED_PROXY_HOPS to turn it on. The per-number cap still applies.")
    } else {
        install(RateLimit) {
            // Carriers put many customers behind one address, so the limit is high enough to stop only a flood.
            register(ORDERS) {
                rateLimiter(limit = ordersPerMinute, refillPeriod = 1.minutes)
                requestKey { call -> clientKey(call.request.clientAddress(trustedProxyHops)) }
            }
        }
    }
    install(WebSockets) {
        // A phone that drops off the network sends no goodbye; pings find the dead socket so it can be freed.
        pingPeriodMillis = 15_000
        timeoutMillis = 30_000
    }
    val kitchen = Kitchen(backend, scope = this, stepMillis = kitchenStepMillis)
    if (simulateKitchen) restored.forEach(kitchen::cook)
    if (sweepPayments) {
        // Tells live trackers about expired payment requests; reads already expire them lazily.
        launch {
            while (true) {
                delay(30_000)
                // A database that is out of reach for a while must not stop the sweeper for good.
                try {
                    backend.expireStalePayments()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("Couldn't expire stale payment requests: {}", e.withoutDetails())
                }
            }
        }
    }

    routing {
        get("/health") {
            // A slow or unreachable database only makes requests wait or fail, and a restart wouldn't bring it back.
            // A call stuck past its timeouts holds the backend's lock for good, and a restart frees it.
            if (store?.isStuck() == true) call.respond(HttpStatusCode.ServiceUnavailable) else call.respondText("ok")
        }

        get("/menu") { call.respond(backend.menu()) }

        val firstOrder = AtomicBoolean(true)
        val placeOrder: Route.() -> Unit = {
            post("/orders") {
                if (firstOrder.getAndSet(false)) log.info(forwardedForReport(call.request.forwardedFor().size, trustedProxyHops))
                when (val result = backend.place(call.receive<PlaceOrderRequest>())) {
                    is PlaceResult.Placed -> {
                        // A retry can be the first the server hears of an order whose insert landed unseen.
                        if (simulateKitchen && result.order.status == OrderStatus.AWAITING_PAYMENT) kitchen.cook(result.order)
                        call.respond(
                            if (result.created) HttpStatusCode.Created else HttpStatusCode.OK,
                            PlacedOrder(result.order, result.accessToken),
                        )
                    }
                    is PlaceResult.Rejected -> {
                        val status = when (result.problem.reason) {
                            OrderProblem.Reason.KEY_REUSED -> HttpStatusCode.Conflict
                            OrderProblem.Reason.INVALID_ORDER -> HttpStatusCode.UnprocessableEntity
                        }
                        call.respond(status, result.problem)
                    }
                }
            }
        }
        if (trustedProxyHops == null) placeOrder() else rateLimit(ORDERS, placeOrder)

        post("/orders/{id}/cancel") {
            when (val result = backend.cancel(call.parameters["id"].orEmpty(), call.bearerToken())) {
                is CancelResult.Cancelled -> call.respond(result.order)
                is CancelResult.TooLate -> call.respond(HttpStatusCode.Conflict, result.order)
                CancelResult.NotFound -> call.respond(HttpStatusCode.NotFound)
            }
        }

        get("/orders/{id}") {
            val order = backend.order(call.parameters["id"].orEmpty(), call.bearerToken())
            if (order == null) call.respond(HttpStatusCode.NotFound) else call.respond(order)
        }

        webSocket("/orders/{id}/events") {
            val id = call.parameters["id"].orEmpty()
            val token = call.bearerToken()
            val states = backend.watch(id, token)
            if (states == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Unknown order"))
                return@webSocket
            }
            val forwarding = launch {
                // Starts with the current state, then sends each newer one. A slow socket skips straight to
                // the latest state instead of falling behind, and the final state is never dropped.
                states.collect { order ->
                    send(Frame.Text(FoodJson.encodeToString(Order.serializer(), order)))
                    if (order.status.isFinal) close(CloseReason(CloseReason.Codes.NORMAL, "Order finished"))
                }
            }
            incoming.consumeEach { }
            forwarding.cancel()
        }
    }
}

private val ORDERS = RateLimitName("orders")

/**
 * Every X-Forwarded-For entry, in order. Some proxies add a header line of their own after the client's instead of
 * extending it, so every line counts.
 */
private fun ApplicationRequest.forwardedFor(): List<String> =
    headers.getAll(HttpHeaders.XForwardedFor).orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }

/**
 * The index of the client's entry, the first of the [hops] entries the platform's proxies appended. Entries before it are
 * written by the client and can be forged. Null when there are fewer, because the request didn't come through those proxies.
 */
private fun clientEntry(entries: Int, hops: Int): Int? = (entries - hops).takeIf { hops > 0 && it >= 0 }

private fun ApplicationRequest.clientAddress(hops: Int): String {
    val entries = forwardedFor()
    return clientEntry(entries.size, hops)?.let { entries[it] } ?: local.remoteAddress
}

/** Lets the operator check TRUSTED_PROXY_HOPS against what the platform's proxies send. It names no address. */
private fun forwardedForReport(entries: Int, hops: Int?): String {
    val used = if (hops == null) {
        "TRUSTED_PROXY_HOPS is unset, so the per-address limit is off"
    } else {
        "With TRUSTED_PROXY_HOPS=$hops the per-address limit uses " + (clientEntry(entries, hops)?.let { "entry ${it + 1}" } ?: "the connection's address")
    }
    return "X-Forwarded-For entries on the first POST /orders: $entries. $used."
}

/**
 * One device can use any address in its IPv6 /64, so the /64 is the client. An IPv4 address is kept whole.
 * A port is dropped, or every connection would be a client of its own.
 */
private fun clientKey(entry: String): String {
    val address = when {
        entry.startsWith('[') -> entry.substring(1).substringBefore(']')
        entry.count { it == ':' } == 1 -> entry.substringBefore(':')
        else -> entry
    }
    if (':' !in address) return address
    // Inside brackets InetAddress parses a literal or fails. It never looks the text up in DNS.
    val bytes = try {
        InetAddress.getByName("[$address]").address
    } catch (ignored: UnknownHostException) {
        return address
    }
    return if (bytes.size == 16) bytes.copyOf(8).joinToString("") { "%02x".format(it) } + "/64" else address
}

/** Tokens are random UUIDs, not passwords, so one plain SHA-256 is enough to keep them from anyone reading the database. */
internal fun sha256Hex(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

/** The token from `Authorization: Bearer <token>`, or null. */
private fun ApplicationCall.bearerToken(): String? =
    request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Names a failure without its message. A Postgres error's detail can quote a whole row, with the payer's number and
 * the delivery address, so only the type and SQL state reach the log.
 */
internal fun Throwable.withoutDetails(): String =
    this::class.simpleName + ((this as? java.sql.SQLException)?.sqlState?.let { " (SQL state $it)" } ?: "")
