package me.mpairwelauben.food.shared

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException

sealed interface ConnectionState {
    data object Connecting : ConnectionState
    data object Live : ConnectionState
    data class Offline(val retryInMillis: Long) : ConnectionState

    /** The server doesn't know this order or this token. Final: trying again can't change the answer. */
    data object Refused : ConnectionState
}

sealed interface Tracking {
    data class Connection(val state: ConnectionState) : Tracking
    data class Update(val order: Order) : Tracking
}

class OrderTracker(
    private val client: HttpClient,
    private val urlFor: (orderId: String) -> String,
    private val delayFor: (attempt: Int) -> Long = { backoffDelayMillis(it) },
) {
    /**
     * Follows one order over a WebSocket. The server sends the current status on every connect, so a
     * reconnect never misses a step. Completes once the order reaches a final status, or the server refuses it.
     */
    fun track(orderId: String, accessToken: String): Flow<Tracking> = channelFlow {
        var attempt = 0
        while (true) {
            send(Tracking.Connection(ConnectionState.Connecting))
            var finished = false
            try {
                client.webSocket(urlFor(orderId), request = { bearerAuth(accessToken) }) {
                    attempt = 0
                    this@channelFlow.send(Tracking.Connection(ConnectionState.Live))
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val order = try {
                            FoodJson.decodeFromString(Order.serializer(), frame.readText())
                        } catch (e: SerializationException) {
                            continue
                        }
                        this@channelFlow.send(Tracking.Update(order))
                        if (order.status.isFinal) {
                            finished = true
                            return@webSocket
                        }
                    }
                    val closed = withTimeoutOrNull(1_000) { closeReason.await() }
                    if (closed?.code == CloseReason.Codes.CANNOT_ACCEPT.code) {
                        this@channelFlow.send(Tracking.Connection(ConnectionState.Refused))
                        finished = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Dropped or refused: back off and reconnect below.
            }
            if (finished) return@channelFlow
            val wait = delayFor(attempt++)
            send(Tracking.Connection(ConnectionState.Offline(wait)))
            delay(wait)
        }
    }
}
