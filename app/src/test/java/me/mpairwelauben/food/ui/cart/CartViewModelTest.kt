package me.mpairwelauben.food.ui.cart

import androidx.lifecycle.SavedStateHandle
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
import me.mpairwelauben.food.domain.SavedOrder
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.MobileMoneyNetwork
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Tracking
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.shared.asRemote
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CartViewModelTest {
    private val backend = InMemoryFoodBackend(clock = { 0 }, newId = { "order-1" }, newToken = { "token-1" })
    private val cart = RoomCartRepository(FakeFoodDao())
    private val orders = ordersOn(backend)

    /** A restaurant whose delivery fee is UGX 3,500, where the app charges UGX 3,000. */
    private var dearerOrdersCreated = 0
    private val dearer = InMemoryFoodBackend(
        clock = { 0 }, newId = { "order-${++dearerOrdersCreated}" }, newToken = { "token-1" }, pricing = { PriceQuote(it, Ugx(3_500)) },
    )

    private fun ordersOn(backend: InMemoryFoodBackend) = object : OrderRepository {
        override val activeOrder: Flow<ActiveOrder?> = flowOf(null)
        override val history: Flow<List<SavedOrder>> = flowOf(emptyList())
        override suspend fun place(request: PlaceOrderRequest): PlacedOrder = backend.asRemote().placeOrder(request)
        override fun track(orderId: String, accessToken: String): Flow<Tracking> = emptyFlow()
        override suspend fun cancel(orderId: String, accessToken: String): Order = backend.asRemote().cancelOrder(orderId, accessToken)
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun runWithViewModel(orders: OrderRepository = this.orders, block: suspend (CartViewModel) -> Unit) = runTest {
        val viewModel = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        block(viewModel)
    }

    @Test
    fun `pay is available once the cart has items, and a wrong detail is explained on tap`() = runWithViewModel { viewModel ->
        viewModel.onPhoneChange("0772")
        viewModel.onAddressChange("abc")
        assertFalse(viewModel.state.value.canPay, "empty cart")

        cart.add(SampleMenu.items.first())
        assertTrue(viewModel.state.value.canPay, "a greyed-out button can't say what is wrong")

        viewModel.pay()
        assertEquals(CheckoutError.Invalid(CheckoutProblem.PHONE), viewModel.state.value.form.error)

        viewModel.onPhoneChange("0702 123 456")
        assertNull(viewModel.state.value.form.error, "editing clears the message")
        assertEquals(MobileMoneyNetwork.AIRTEL_MONEY, viewModel.state.value.network)
        viewModel.pay()
        assertEquals(CheckoutError.Invalid(CheckoutProblem.ADDRESS), viewModel.state.value.form.error)
    }

    @Test
    fun `what was typed comes back after Android kills the app`() = runTest {
        val saved = SavedStateHandle()
        cart.rememberDetails(CheckoutDetails("0772 123 456", "Plot 12, Ntinda"))
        CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved).apply {
            onPhoneChange("0702 999 111")
            onAddressChange("Kira Road, next to the police station")
        }

        val restored = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.state.collect {} }

        assertEquals("0702 999 111", restored.state.value.form.phone)
        assertEquals("Kira Road, next to the police station", restored.state.value.form.address)
    }

    @Test
    fun `fields the customer emptied stay empty after a restart`() = runTest {
        val saved = SavedStateHandle()
        cart.rememberDetails(CheckoutDetails("0772 123 456", "Plot 12, Ntinda"))
        val first = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { first.state.collect {} }
        first.onPhoneChange("")
        first.onAddressChange("")

        val restored = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.state.collect {} }

        assertEquals("", restored.state.value.form.phone)
        assertEquals("", restored.state.value.form.address)
    }

    @Test
    fun `editing only the address keeps the suggested number through a restart`() = runTest {
        val saved = SavedStateHandle()
        cart.rememberDetails(CheckoutDetails("0772 123 456", "Plot 12, Ntinda"))
        val first = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { first.state.collect {} }
        first.onAddressChange("Kira Road, next to the police station")

        val restored = CartViewModel(cart, PlaceOrderUseCase(cart, orders, waitBeforeRetry = {}), saved)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.state.collect {} }

        assertEquals("0772 123 456", restored.state.value.form.phone)
        assertEquals("Kira Road, next to the police station", restored.state.value.form.address)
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
    fun `a changed price is refused before any prompt, and the cart shows the server's total`() = runWithViewModel { viewModel ->
        cart.addAgain(listOf(OrderLine("rolex", "Rolex", 1, Ugx(3_500))))
        viewModel.onPhoneChange("0772123456")
        viewModel.onAddressChange("Plot 12, Ntinda")
        assertEquals(Ugx(6_500), viewModel.state.value.quote.total)

        viewModel.pay()

        assertEquals(OrderProblem.Code.PRICE_CHANGED, assertIs<CheckoutError.Refused>(viewModel.state.value.form.error).problem.code)
        assertEquals(Ugx(7_000), viewModel.state.value.quote.total)
        assertNull(viewModel.state.value.form.placedOrder)
        assertNull(backend.order("order-1", "token-1"), "the restaurant has no order")
    }

    @Test
    fun `when the server's delivery fee differs from the app's, the screen shows its total and the next tap orders once`() =
        runWithViewModel(ordersOn(dearer)) { viewModel ->
            cart.add(SampleMenu.items.first { it.id == "rolex" })
            viewModel.onPhoneChange("0772123456")
            viewModel.onAddressChange("Plot 12, Ntinda")
            assertEquals(Ugx(7_000), viewModel.state.value.quote.total)

            viewModel.pay()
            assertEquals(OrderProblem.Code.PRICE_CHANGED, assertIs<CheckoutError.Refused>(viewModel.state.value.form.error).problem.code)
            assertEquals(PriceQuote(Ugx(4_000), Ugx(3_500)), viewModel.state.value.quote)
            assertEquals(0, dearerOrdersCreated)

            viewModel.pay()
            assertEquals(Ugx(7_500), viewModel.state.value.form.placedOrder?.order?.total)
            assertEquals(1, dearerOrdersCreated)
        }

    @Test
    fun `changing the cart after a price refusal shows the app's own prices again`() = runWithViewModel(ordersOn(dearer)) { viewModel ->
        cart.add(SampleMenu.items.first { it.id == "rolex" })
        viewModel.onPhoneChange("0772123456")
        viewModel.onAddressChange("Plot 12, Ntinda")
        viewModel.pay()
        assertEquals(Ugx(7_500), viewModel.state.value.quote.total)

        viewModel.increase("rolex")

        assertEquals(PriceQuote(Ugx(8_000), Ugx(3_000)), viewModel.state.value.quote, "the server priced one Rolex, not two")
        assertNull(viewModel.state.value.form.error, "the refusal named a total for the old cart")
    }

    @Test
    fun `changing the cart keeps an error about the number`() = runWithViewModel { viewModel ->
        cart.add(SampleMenu.items.first { it.id == "rolex" })
        viewModel.onPhoneChange("0412123456")
        viewModel.onAddressChange("Plot 12, Ntinda")
        viewModel.pay()

        viewModel.increase("rolex")

        assertEquals(CheckoutError.Invalid(CheckoutProblem.PHONE), viewModel.state.value.form.error)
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
