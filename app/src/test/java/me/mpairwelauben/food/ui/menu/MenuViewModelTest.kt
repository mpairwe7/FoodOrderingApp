package me.mpairwelauben.food.ui.menu

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RemoteOrderRepository
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.domain.MenuRepository
import me.mpairwelauben.food.domain.MenuSnapshot
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.asRemote
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MenuViewModelTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val dao = FakeFoodDao()
    private val server = MutableSharedFlow<Tracking>()
    private val orders = RemoteOrderRepository(backend.asRemote(), dao, tracker = { _, _ -> server })
    private val menu = object : MenuRepository {
        override val menu = flowOf(MenuSnapshot(SampleMenu.items, fetchedAt = 0))
        override suspend fun refresh() = true
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the order banner follows the order while the menu is open`() = runTest {
        val placed = orders.place(PlaceOrderRequest("k1", listOf(RequestedLine("rolex", 1)), "0772123456", "Plot 12, Ntinda"))
        val viewModel = MenuViewModel(menu, RoomCartRepository(dao), orders)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        assertEquals(OrderStatus.AWAITING_PAYMENT, viewModel.state.value.activeOrder?.status)

        server.emit(Tracking.Update(placed.order.copy(status = OrderStatus.PREPARING, version = 2)))
        assertEquals(OrderStatus.PREPARING, viewModel.state.value.activeOrder?.status, "no stale \"approve the payment\"")

        server.emit(Tracking.Connection(ConnectionState.Refused))
        assertNull(viewModel.state.value.activeOrder, "an order the server lost doesn't leave a banner behind")
    }
}
