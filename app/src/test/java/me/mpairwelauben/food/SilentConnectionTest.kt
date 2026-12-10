package me.mpairwelauben.food

import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.createFoodHttpClient
import org.junit.After
import org.junit.Test

/**
 * A phone that loses its network sends no goodbye: the socket stays open and nothing more arrives. This runs the
 * engine the app is built with, [foodHttpEngine], against a server that accepts a WebSocket and then says nothing.
 */
class SilentConnectionTest {
    private val server = ServerSocket(0)
    private val held = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                held += socket
                val reader = socket.getInputStream().bufferedReader()
                val key = generateSequence { reader.readLine() }
                    .first { it.startsWith("Sec-WebSocket-Key", ignoreCase = true) }.substringAfter(":").trim()
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()),
                )
                socket.getOutputStream().apply {
                    write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                    flush()
                }
            }
        }
    }

    @After
    fun close() {
        server.close()
        held.forEach { it.close() }
    }

    /** The first three connection states a tracker reports, or null if the third hasn't come after [waitMillis]. */
    private fun firstStates(waitMillis: Long, pingMillis: Long) = runBlocking {
        val tracker = OrderTracker(
            createFoodHttpClient(foodHttpEngine(pingMillis)),
            urlFor = { "ws://127.0.0.1:${server.localPort}/orders/$it/events" },
        )
        withTimeoutOrNull(waitMillis) {
            tracker.track("order-1", "token-1").filterIsInstance<Tracking.Connection>().take(3).toList().map { it.state }
        }
    }

    @Test
    fun `without pings a dead connection keeps claiming to be live`() {
        assertNull(firstStates(waitMillis = 2_000, pingMillis = 0), "nothing ever follows Connecting and Live")
    }

    @Test
    fun `with pings a dead connection is noticed and shown as offline`() {
        val states = firstStates(waitMillis = 10_000, pingMillis = 300)

        assertEquals(listOf(ConnectionState.Connecting, ConnectionState.Live), states?.take(2))
        assertIs<ConnectionState.Offline>(states?.last())
    }
}
