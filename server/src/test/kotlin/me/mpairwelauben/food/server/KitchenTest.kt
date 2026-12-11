package me.mpairwelauben.food.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.OrderStore
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.RequestedLine
import org.slf4j.LoggerFactory

class KitchenTest {
    private var failures = 0
    private var writes = 0
    private val store = object : OrderStore by OrderStore.None {
        override suspend fun update(order: Order) {
            writes++
            // A Postgres error's detail can quote the row it refused, as this one does.
            if (failures-- > 0) throw java.sql.SQLException("Failing row contains (+256772123456, Plot 12, Ntinda)", "23514")
        }
    }
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" }, hashToken = ::sha256Hex, store = store)
    private val request = PlaceOrderRequest("checkout-1", listOf(RequestedLine("rolex", 1)), "0772 123 456", "Plot 12, Ntinda")

    @Test
    fun `an order restored part way along carries on to delivery`() = runTest {
        val placed = assertIs<PlaceResult.Placed>(backend.place(request))
        val paid = backend.advance(placed.order.id, OrderStatus.PAID)!!

        Kitchen(backend, scope = this, stepMillis = 4_000).cook(paid)
        advanceUntilIdle()

        assertEquals(OrderStatus.DELIVERED, backend.order(paid.id, placed.accessToken)?.status)
    }

    @Test
    fun `a step the store fails once is tried again, and the retry is logged without the payer's number or address`() = runTest {
        val placed = assertIs<PlaceResult.Placed>(backend.place(request))
        failures = 1
        val logged = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(Kitchen::class.java) as Logger
        logger.addAppender(logged)

        try {
            Kitchen(backend, scope = this, stepMillis = 4_000).cook(placed.order)
            advanceUntilIdle()
        } finally {
            logger.detachAppender(logged)
        }

        assertEquals(OrderStatus.DELIVERED, backend.order(placed.order.id, placed.accessToken)?.status)
        val warning = logged.list.single { it.level == Level.WARN }
        val line = warning.formattedMessage + " " + warning.throwableProxy?.message
        assertTrue(placed.order.id in line && "PAID" in line && "23514" in line, line)
        assertTrue("772123456" !in line && "Ntinda" !in line, line)
    }

    @Test
    fun `an order handed to the kitchen twice is taken along once`() = runTest {
        val placed = assertIs<PlaceResult.Placed>(backend.place(request))
        failures = Int.MAX_VALUE
        val kitchen = Kitchen(backend, scope = backgroundScope, stepMillis = 4_000)

        kitchen.cook(placed.order)
        kitchen.cook(placed.order)
        advanceTimeBy(3 * 4_000 + 1)

        assertEquals(3, writes, "one try at the payment step every 4 seconds while the store is down")
    }
}
