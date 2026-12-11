package me.mpairwelauben.food.ui.history

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RemoteOrderRepository
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.asRemote
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val orders = RemoteOrderRepository(backend.asRemote(), FakeFoodDao(), tracker = { _, _ -> flowOf() })

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the list is unknown until the saved orders load, then holds every one`() = runTest {
        orders.place(PlaceOrderRequest("k1", listOf(RequestedLine("rolex", 1)), "0772123456", "Plot 12, Ntinda"))
        val viewModel = HistoryViewModel(orders)
        assertNull(viewModel.state.value, "not an empty list, which would say there are no orders")

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }

        assertEquals(listOf("order-1"), viewModel.state.value?.map { it.id })
    }
}
