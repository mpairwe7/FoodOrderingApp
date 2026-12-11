package me.mpairwelauben.food.data

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.asRemote
import org.junit.Test

class RemoteOrderRepositoryTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val dao = FakeFoodDao()
    private val request = PlaceOrderRequest("k1", listOf(RequestedLine("rolex", 1)), "0772123456", "Plot 12, Ntinda")

    private fun repository(updates: List<Tracking> = emptyList()) =
        RemoteOrderRepository(backend.asRemote(), dao, tracker = { _, _ -> flowOf(*updates.toTypedArray()) })

    @Test
    fun `a placed order can be reopened until it finishes`() = runTest {
        val placed = repository().place(request)
        assertEquals(ActiveOrder("order-1", "token-1", OrderStatus.AWAITING_PAYMENT), repository().activeOrder.first())

        val delivered = placed.order.copy(status = OrderStatus.DELIVERED, version = 4)
        repository(listOf(Tracking.Connection(ConnectionState.Live), Tracking.Update(delivered))).track("order-1", "token-1").toList()

        assertNull(repository().activeOrder.first(), "a delivered order no longer shows as in progress")
    }

    @Test
    fun `cancelling saves the cancelled status`() = runTest {
        repository().place(request)

        val cancelled = repository().cancel("order-1", "token-1")

        assertEquals(OrderStatus.CANCELLED, cancelled.status)
        assertNull(repository().activeOrder.first())
    }

    @Test
    fun `a late cancel reply never overwrites a newer status`() = runTest {
        val placed = repository().place(request)
        backend.advance("order-1", OrderStatus.PAID)
        // Tracking saved the delivered order before the reply to an earlier cancel (paid, so refused) arrived.
        val delivered = placed.order.copy(status = OrderStatus.DELIVERED, version = 4)
        repository(listOf(Tracking.Update(delivered))).track("order-1", "token-1").toList()

        assertEquals(OrderStatus.PAID, repository().cancel("order-1", "token-1").status)

        assertNull(repository().activeOrder.first(), "the order stays delivered instead of showing as in progress again")
    }

    @Test
    fun `live tracking carries on when saving a status fails`() = runTest {
        val placed = repository().place(request)
        dao.failOrderWrites = true
        val paid = placed.order.copy(status = OrderStatus.PAID, version = 1)
        val delivered = placed.order.copy(status = OrderStatus.DELIVERED, version = 4)

        val received = repository(listOf(Tracking.Update(paid), Tracking.Update(delivered))).track("order-1", "token-1").toList()

        assertEquals(listOf(paid, delivered), received.map { (it as Tracking.Update).order })
    }

    @Test
    fun `an order the server accepted is still returned when saving it fails`() = runTest {
        dao.failOrderWrites = true
        val orders = repository()

        val placed = orders.place(request)

        assertEquals("token-1", placed.accessToken, "the customer can still open its tracking screen")
        assertEquals(ActiveOrder("order-1", "token-1", OrderStatus.AWAITING_PAYMENT), orders.activeOrder.first(), "and reopen it from the menu")
    }

    @Test
    fun `an order whose first save failed is saved by the next update once storage recovers`() = runTest {
        dao.failOrderWrites = true
        val placed = assertIs<PlaceResult.Placed>(backend.place(request)).order
        val paid = placed.copy(status = OrderStatus.PAID, version = 1)
        val orders = repository(listOf(Tracking.Update(paid)))
        orders.place(request) // same key, so the same order

        dao.failOrderWrites = false
        orders.track("order-1", "token-1").toList()

        assertEquals(ActiveOrder("order-1", "token-1", OrderStatus.PAID), repository().activeOrder.first(), "saved on the phone, not just in memory")
    }

    @Test
    fun `a status the phone couldn't save still reaches the menu banner`() = runTest {
        val placed = repository().place(request)
        dao.failOrderWrites = true
        val orders = repository(listOf(Tracking.Update(placed.order.copy(status = OrderStatus.PREPARING, version = 2))))

        orders.track("order-1", "token-1").toList()

        assertEquals(OrderStatus.PREPARING, orders.activeOrder.first()?.status, "not the older status still on disk")
    }

    @Test
    fun `an older reply that saves never discards a newer status the phone is holding`() = runTest {
        dao.failOrderWrites = true
        val placed = assertIs<PlaceResult.Placed>(backend.place(request)).order
        val orders = repository(listOf(Tracking.Update(placed.copy(status = OrderStatus.DELIVERED, version = 4))))
        orders.track("order-1", "token-1").toList()
        backend.advance("order-1", OrderStatus.PAID)

        dao.failOrderWrites = false
        orders.cancel("order-1", "token-1") // refused because it's paid, and answered with the older paid copy

        assertEquals(OrderStatus.DELIVERED, dao.order("order-1")?.status)
        assertNull(orders.activeOrder.first(), "a delivered order isn't offered as in progress")
    }

    @Test
    fun `a newer order the phone couldn't save is offered ahead of an older saved one`() = runTest {
        var now = 0L
        var placed = 0
        val backend = InMemoryFoodBackend(clock = { now }, newId = { "order-${++placed}" }, newToken = { "token-1" })
        val orders = RemoteOrderRepository(backend.asRemote(), dao, tracker = { _, _ -> flowOf() })
        orders.place(request)

        now = 60_000
        dao.failOrderWrites = true
        orders.place(request.copy(idempotencyKey = "k2"))

        assertEquals("order-2", orders.activeOrder.first()?.id)
    }

    @Test
    fun `an order the server no longer has stops being offered, but its record stays on the phone`() = runTest {
        repository().place(request)
        val orders = repository(listOf(Tracking.Connection(ConnectionState.Refused)))

        orders.track("order-1", "token-1").toList()

        assertNull(orders.activeOrder.first())
        assertEquals("order-1", dao.order("order-1")?.id, "it may have been paid for, so the id is kept to quote")
    }

    @Test
    fun `a refused order stays refused after the app restarts`() = runTest {
        repository().place(request)
        repository(listOf(Tracking.Connection(ConnectionState.Refused))).track("order-1", "token-1").toList()

        val afterRestart = repository()

        assertNull(afterRestart.activeOrder.first(), "the menu doesn't offer it again")
        assertTrue(afterRestart.history.first().single().refused)
    }

    @Test
    fun `a refusal the phone couldn't save still holds while the app runs`() = runTest {
        repository().place(request)
        dao.failOrderWrites = true
        val orders = repository(listOf(Tracking.Connection(ConnectionState.Refused)))

        orders.track("order-1", "token-1").toList()

        assertNull(orders.activeOrder.first())
        assertTrue(orders.history.first().single().refused)
    }

    @Test
    fun `a refusal for an order the phone never saved still holds while the app runs`() = runTest {
        dao.failOrderWrites = true
        val orders = repository(listOf(Tracking.Connection(ConnectionState.Refused)))
        orders.place(request)
        dao.failOrderWrites = false

        orders.track("order-1", "token-1").toList()

        assertNull(orders.activeOrder.first())
    }

    @Test
    fun `a placed order keeps its lines and delivery, and a status update doesn't change them`() = runTest {
        val placed = repository().place(request).order
        repository(listOf(Tracking.Update(placed.copy(status = OrderStatus.PAID, version = 1)))).track("order-1", "token-1").toList()

        val saved = repository().history.first().single()

        assertEquals(placed.lines, saved.lines, "read back by a new repository, as after a restart")
        assertEquals(placed.delivery, saved.delivery)
        assertEquals(placed.total, saved.total)
        assertEquals(OrderStatus.PAID, saved.status)
    }

    @Test
    fun `history lists every order newest first, finished ones included`() = runTest {
        var now = 0L
        var placed = 0
        val backend = InMemoryFoodBackend(clock = { now }, newId = { "order-${++placed}" }, newToken = { "token-1" })
        val orders = RemoteOrderRepository(backend.asRemote(), dao, tracker = { _, _ -> flowOf() })
        orders.place(request)
        orders.cancel("order-1", "token-1")

        now = 60_000
        orders.place(request.copy(idempotencyKey = "k2"))

        val history = orders.history.first()
        assertEquals(listOf("order-2", "order-1"), history.map { it.id })
        assertEquals(OrderStatus.CANCELLED, history.last().status)
    }

    @Test
    fun `ordering again adds the old lines to the cart`() = runTest {
        val cart = RoomCartRepository(dao)
        cart.add(me.mpairwelauben.food.shared.SampleMenu.items.first { it.id == "rolex" })

        cart.addAgain(repository().place(request).order.lines)

        assertEquals(2, cart.current().quantityOf("rolex"))
    }
}
