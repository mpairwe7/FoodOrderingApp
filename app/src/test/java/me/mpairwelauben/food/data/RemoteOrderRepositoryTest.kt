package me.mpairwelauben.food.data

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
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

        val placed = repository().place(request)

        assertEquals("token-1", placed.accessToken, "the customer can still open its tracking screen")
        assertNull(repository().activeOrder.first())
    }
}
