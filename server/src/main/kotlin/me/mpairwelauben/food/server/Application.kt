package me.mpairwelauben.food.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import java.util.UUID
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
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
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module() }.start(wait = true)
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
) {
    install(ContentNegotiation) { json(FoodJson) }
    install(WebSockets)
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
            if (backend.order(id, token) == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Unknown order"))
                return@webSocket
            }
            val forwarding = launch {
                // Subscribe first, then send the current state, so no update can slip in between. Updates queued
                // while the current state was read may be older than it, so only newer versions are sent.
                var lastSent = -1
                backend.updates
                    .onSubscription { backend.order(id, token)?.let { emit(it) } }
                    .filter { it.id == id }
                    .collect { order ->
                        if (order.version <= lastSent) return@collect
                        lastSent = order.version
                        send(Frame.Text(FoodJson.encodeToString(Order.serializer(), order)))
                        if (order.status.isFinal) close(CloseReason(CloseReason.Codes.NORMAL, "Order finished"))
                    }
            }
            incoming.consumeEach { }
            forwarding.cancel()
        }
    }
}

/** The token from `Authorization: Bearer <token>`, or null. */
private fun ApplicationCall.bearerToken(): String? =
    request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")?.trim()?.takeIf { it.isNotEmpty() }
