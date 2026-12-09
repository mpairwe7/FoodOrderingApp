package me.mpairwelauben.food.ui.cart

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import me.mpairwelauben.food.data.FakeFoodDao
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.domain.CheckoutDetails
import me.mpairwelauben.food.domain.CheckoutProblem
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.domain.PlaceOrderUseCase
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.MobileMoneyNetwork
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.asRemote
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CartViewModelTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val cart = RoomCartRepository(FakeFoodDao())
    private val orders = object : OrderRepository {
        override val activeOrder: Flow<ActiveOrder?> = flowOf(null)
        override suspend fun place(request: PlaceOrderRequest): PlacedOrder = backend.asRemote().placeOrder(request)
        override fun track(orderId: String, accessToken: String): Flow<Tracking> = emptyFlow()
        override suspend fun cancel(orderId: String, accessToken: String): Order = backend.asRemote().cancelOrder(orderId, accessToken)
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun runWithViewModel(block: suspend (CartViewModel) -> Unit) = runTest {
        val viewModel = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        block(viewModel)
    }

    @Test
    fun `pay is enabled only with items, a recognised number and an address`() = runWithViewModel { viewModel ->
        viewModel.onPhoneChange("0772123456")
        viewModel.onAddressChange("Plot 12, Ntinda")
        assertFalse(viewModel.state.value.canPay, "empty cart")

        cart.add(SampleMenu.items.first())
        viewModel.onPhoneChange("0772")
        assertFalse(viewModel.state.value.canPay, "incomplete number")

        viewModel.onPhoneChange("0702 123 456")
        viewModel.onAddressChange("abc")
        assertFalse(viewModel.state.value.canPay, "address too short")

        viewModel.onAddressChange("Plot 12, Ntinda")
        assertEquals(MobileMoneyNetwork.AIRTEL_MONEY, viewModel.state.value.network)
        assertTrue(viewModel.state.value.canPay)
    }

    @Test
    fun `last time's phone and address are suggested`() = runTest {
        cart.rememberDetails(CheckoutDetails("0772 123 456", "Plot 12, Ntinda"))
        val viewModel = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }

        assertEquals("0772 123 456", viewModel.state.value.form.phone)
        assertEquals("Plot 12, Ntinda", viewModel.state.value.form.address)
    }

    @Test
    fun `paying hands the new order to the screen once`() = runWithViewModel { viewModel ->
        cart.add(SampleMenu.items.first())
        viewModel.onPhoneChange("0772123456")
        viewModel.onAddressChange("Plot 12, Ntinda")

        viewModel.pay()
        assertEquals("order-1", viewModel.state.value.form.placedOrder?.order?.id)
        assertEquals("token-1", viewModel.state.value.form.placedOrder?.accessToken)

        viewModel.onOrderOpened()
        assertNull(viewModel.state.value.form.placedOrder)
    }

    @Test
    fun `a refused payment shows why`() = runWithViewModel { viewModel ->
        cart.add(SampleMenu.items.first())
        viewModel.onPhoneChange("0412123456")
        viewModel.onAddressChange("Plot 12, Ntinda")

        viewModel.pay()

        assertEquals(CheckoutError.Invalid(CheckoutProblem.PHONE), viewModel.state.value.form.error)
        assertFalse(viewModel.state.value.form.paying)
    }
}
