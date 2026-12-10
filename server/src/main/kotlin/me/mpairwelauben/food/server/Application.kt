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
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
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
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.mpairwelauben.food.shared.CancelResult
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.PlacedOrder

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    // A typo must not leave the operator believing the limit is on.
    val hops = System.getenv("TRUSTED_PROXY_HOPS")?.let { value ->
        value.toIntOrNull()?.takeIf { it >= 0 } ?: error("TRUSTED_PROXY_HOPS must be 0 or a positive number, not \"$value\"")
    }
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module(trustedProxyHops = hops) }.start(wait = true)
}

fun Application.module(
    backend: InMemoryFoodBackend = InMemoryFoodBackend(
        clock = System::currentTimeMillis,
        newId = { UUID.randomUUID().toString() },
        newToken = { UUID.randomUUID().toString() },
        paymentWindowMillis = (System.getenv("PAYMENT_WINDOW_SECONDS")?.toLongOrNull() ?: 300) * 1_000,
    ),
    simulateKitchen: Boolean = true,
    sweepPayments: Boolean = true,
    /**
     * How many proxies in front of the server append to X-Forwarded-For, or 0 when clients connect directly. Unknown (null)
     * turns the per-address limit off, because guessing wrong would put every customer in one proxy's bucket.
     */
    trustedProxyHops: Int? = null,
    ordersPerMinute: Int = 30,
) {
    install(ContentNegotiation) { json(FoodJson) }
    if (trustedProxyHops == null) {
        log.info("The per-address limit on POST /orders is off. Set TRUSTED_PROXY_HOPS to turn it on. The per-number cap still applies.")
    } else {
        // Each trusted proxy appends the address it saw. Entries before those are written by the client and can be forged.
        if (trustedProxyHops > 0) install(XForwardedHeaders) { skipLastProxies(trustedProxyHops - 1) }
        install(RateLimit) {
            // Carriers put many customers behind one address, so the limit is high enough to stop only a flood.
            register(ORDERS) {
                rateLimiter(limit = ordersPerMinute, refillPeriod = 1.minutes)
                requestKey { call -> clientKey(call.request.origin.remoteAddress) }
            }
        }
    }
    install(WebSockets) {
        // A phone that drops off the network sends no goodbye; pings find the dead socket so it can be freed.
        pingPeriodMillis = 15_000
        timeoutMillis = 30_000
    }
    val kitchen = Kitchen(backend, scope = this)
    if (sweepPayments) {
        // Tells live trackers about expired payment requests; reads already expire them lazily.
        launch {
            while (true) {
                delay(30_000)
                backend.expireStalePayments()
            }
        }
    }

    routing {
        get("/health") { call.respondText("ok") }

        get("/menu") { call.respond(backend.menu()) }

        val placeOrder: Route.() -> Unit = {
            post("/orders") {
                when (val result = backend.place(call.receive<PlaceOrderRequest>())) {
                    is PlaceResult.Placed -> {
                        if (result.created && simulateKitchen) kitchen.cook(result.order)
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

/** One device can use any address in its IPv6 /64, so the /64 is the client. An IPv4 address is kept whole. */
private fun clientKey(address: String): String {
    if (':' !in address) return address
    // Inside brackets InetAddress parses a literal or fails. It never looks the text up in DNS.
    val bytes = try {
        InetAddress.getByName("[$address]").address
    } catch (ignored: UnknownHostException) {
        return address
    }
    return if (bytes.size == 16) bytes.copyOf(8).joinToString("") { "%02x".format(it) } + "/64" else address
}

/** The token from `Authorization: Bearer <token>`, or null. */
private fun ApplicationCall.bearerToken(): String? =
    request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")?.trim()?.takeIf { it.isNotEmpty() }
