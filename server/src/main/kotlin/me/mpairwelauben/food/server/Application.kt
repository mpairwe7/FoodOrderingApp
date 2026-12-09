package me.mpairwelauben.food.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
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
import kotlinx.coroutines.launch
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module() }.start(wait = true)
}

fun Application.module(
    backend: InMemoryFoodBackend = InMemoryFoodBackend(clock = System::currentTimeMillis, newId = { UUID.randomUUID().toString() }),
    simulateKitchen: Boolean = true,
) {
    install(ContentNegotiation) { json(FoodJson) }
    install(WebSockets)
    val kitchen = Kitchen(backend, scope = this)

    routing {
        get("/health") { call.respondText("ok") }

        get("/menu") { call.respond(backend.menu()) }

        post("/orders") {
            when (val result = backend.place(call.receive<PlaceOrderRequest>())) {
                is PlaceResult.Placed -> {
                    if (result.created && simulateKitchen) kitchen.cook(result.order)
                    call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, result.order)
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

        get("/orders/{id}") {
            val order = backend.order(call.parameters["id"].orEmpty())
            if (order == null) call.respond(HttpStatusCode.NotFound) else call.respond(order)
        }

        webSocket("/orders/{id}/events") {
            val id = call.parameters["id"].orEmpty()
            if (backend.order(id) == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Unknown order"))
                return@webSocket
            }
            val forwarding = launch {
                // Subscribe first, then send the current state, so no update can slip in between.
                backend.updates
                    .onSubscription { backend.order(id)?.let { emit(it) } }
                    .filter { it.id == id }
                    .collect { order ->
                        send(Frame.Text(FoodJson.encodeToString(Order.serializer(), order)))
                        if (order.status.isFinal) close(CloseReason(CloseReason.Codes.NORMAL, "Order finished"))
                    }
            }
            incoming.consumeEach { }
            forwarding.cancel()
        }
    }
}
