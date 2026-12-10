package me.mpairwelauben.food.ui.order

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RemoteOrderRepository
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.asRemote
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrderViewModelTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val dao = FakeFoodDao()
    private val cart = RoomCartRepository(dao)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** The screen of an order whose payment request expired, which is where "put these items back" is offered. */
    private suspend fun TestScope.expiredOrder(cart: CartRepository): OrderViewModel {
        val placed = backend.asRemote().placeOrder(PlaceOrderRequest("k1", listOf(RequestedLine("rolex", 1)), "0772123456", "Plot 12, Ntinda"))
        val expired = Tracking.Update(placed.order.copy(status = OrderStatus.PAYMENT_EXPIRED, version = 1))
        val orders = RemoteOrderRepository(backend.asRemote(), dao, tracker = { _, _ -> flowOf(expired) })
        return OrderViewModel("order-1", "token-1", orders, cart).also { viewModel ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        }
    }

    @Test
    fun `a double tap puts the items back once`() = runTest {
        val viewModel = expiredOrder(cart)
        var cartOpened = 0

        viewModel.orderAgain { cartOpened++ }
        viewModel.orderAgain { cartOpened++ }

        assertEquals(1, cart.current().quantityOf("rolex"))
        assertEquals(1, cartOpened)
    }

    @Test
    fun `when the cart can't be saved the screen says so, and a second try works`() = runTest {
        var diskFull = true
        val flaky = object : CartRepository by cart {
            override suspend fun addAgain(lines: List<OrderLine>) =
                if (diskFull) throw IOException("disk full") else this@OrderViewModelTest.cart.addAgain(lines)
        }
        val viewModel = expiredOrder(flaky)
        var cartOpened = 0

        viewModel.orderAgain { cartOpened++ }
        assertTrue(viewModel.state.value.reorderFailed)
        assertEquals(0, cartOpened)

        diskFull = false
        viewModel.orderAgain { cartOpened++ }
        assertFalse(viewModel.state.value.reorderFailed)
        assertEquals(1, cartOpened)
        assertEquals(1, cart.current().quantityOf("rolex"))
    }
}
