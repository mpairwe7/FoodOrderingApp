package me.mpairwelauben.food.ui

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.unit.width
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PriceQuote
import me.mpairwelauben.food.shared.Pricing
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.domain.CheckoutProblem
import me.mpairwelauben.food.domain.SavedOrder
import me.mpairwelauben.food.ui.cart.CartScreen
import me.mpairwelauben.food.ui.cart.CheckoutError
import me.mpairwelauben.food.ui.cart.CartUiState
import me.mpairwelauben.food.ui.cart.CheckoutForm
import me.mpairwelauben.food.ui.history.HistoryScreen
import me.mpairwelauben.food.ui.menu.MenuScreen
import me.mpairwelauben.food.ui.menu.MenuUiState
import me.mpairwelauben.food.ui.order.OrderScreen
import me.mpairwelauben.food.ui.order.OrderUiState
import me.mpairwelauben.food.ui.theme.FoodTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Robolectric's Android 16 image needs Java 21 and this project builds on 17, so the screens render on Android 15. */
private const val ROBOLECTRIC_SDK = 35
private const val SMALL_PHONE = "w320dp-h640dp"
private const val TABLET = "w1000dp-h700dp"

/** Android lets people raise text to 200%; nothing they need may be cut off or pushed away at that size. */
private const val LARGEST_FONT = 2f

private const val RESTAURANT_PHONE = "+256 772 000 111"

/**
 * Renders the three screens on the JVM and checks what a person with a small phone, a tablet, large text or
 * a screen reader gets. Native graphics mode measures text with real fonts, so the layouts are the real ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = SMALL_PHONE)
class ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val luwombo = SampleMenu.items.first { it.id == "luwombo" }
    private val rolex = SampleMenu.items.first { it.id == "rolex" }
    private val order = Order(
        id = "1a2b3c4d-0000-4000-8000-000000000000",
        lines = listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000))),
        subtotal = Ugx(8_000),
        delivery = Ugx(3_000),
        payer = "+256772123456",
        deliveryAddress = "Plot 12, Ntinda, opposite Shell",
        status = OrderStatus.PREPARING,
        updatedAt = 0,
    )

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            FoodTheme(content)
        }
    }

    private fun showMenu(cart: Cart = Cart(), fontScale: Float = 1f, onOpenOrders: () -> Unit = {}) = show(fontScale) {
        MenuScreen(
            state = MenuUiState(
                sections = SampleMenu.items.groupBy { it.category }.toList(),
                cart = cart,
                fetchedAt = 0,
                refreshing = false,
            ),
            onAdd = {}, onRemove = {}, onRefresh = {}, onOpenCart = {}, onTrackOrder = { _, _ -> }, onOpenOrders = onOpenOrders,
        )
    }

    private fun showCart(form: CheckoutForm = CheckoutForm(), fontScale: Float = 1f) = show(fontScale) {
        val cart = Cart().add(rolex)
        CartScreen(
            state = CartUiState(cart, Pricing.quote(cart.subtotal), form),
            onBack = {}, onIncrease = {}, onRemove = {}, onPhoneChange = {}, onAddressChange = {}, onPay = {},
        )
    }

    private fun showOrder(state: OrderUiState, fontScale: Float = 1f, phone: String = "") =
        show(fontScale) { OrderScreen(state, phone, onBackToMenu = {}, onCancel = {}, onOrderAgain = {}) }

    private val matooke = OrderLine("matooke", "Matooke and groundnut sauce", 1, Ugx(12_000))
    private val onTheWay = SavedOrder(
        "9f8e7d6c-0000-4000-8000-000000000000", "token-2", OrderStatus.OUT_FOR_DELIVERY, listOf(matooke, order.lines.single()),
        Ugx(23_000), placedAt = System.currentTimeMillis(), refused = false,
    )
    private val delivered = SavedOrder(order.id, "token-1", OrderStatus.DELIVERED, order.lines, order.total, placedAt = 0, refused = false)

    private fun showHistory(
        orders: List<SavedOrder>? = listOf(onTheWay, delivered),
        phone: String = "",
        fontScale: Float = 1f,
        onTrackOrder: (String, String) -> Unit = { _, _ -> },
    ) = show(fontScale) { HistoryScreen(orders, phone, onBack = {}, onTrackOrder = onTrackOrder) }

    /** Checks the controls that are wholly on screen; one that is partly scrolled away reports only its visible part. */
    private fun assertEveryControlIsBigEnoughToTap() = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        .filter { it.boundsInRoot.size == it.size.toSize() }
        .also { assertTrue(it.isNotEmpty()) }
        .forEach { node ->
            val size = with(compose.density) { node.touchBoundsInRoot.size.toDpSize() }
            assertTrue(size.width >= 48.dp && size.height >= 48.dp, "${node.config} is $size")
        }

    /** On screen, inside its parent, and with every line of its text drawn. */
    private fun SemanticsNodeInteraction.assertFullyVisible() = apply {
        assertIsDisplayed()
        assertEquals(getUnclippedBoundsInRoot(), getBoundsInRoot(), "part of it is outside the visible area")
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        // Not hasVisualOverflow: that also reports a short line in a wide box, which is not a cut.
        val cut = layouts.any { text ->
            text.didOverflowHeight || text.multiParagraph.didExceedMaxLines ||
                (0 until text.lineCount).any { text.getLineRight(it) > text.size.width + 0.5f }
        }
        assertFalse(cut, "its text is cut off")
    }

    @Test
    fun `the visibility check itself notices text that is cut off`() {
        show {
            Box(Modifier.size(width = 60.dp, height = 10.dp)) { Text("Tall and far too long for its box") }
            Text("Shortened", Modifier.requiredWidth(30.dp), maxLines = 1)
        }

        assertFailsWith<AssertionError> { compose.onNodeWithText("Tall and far too long for its box").assertFullyVisible() }
        assertFailsWith<AssertionError> { compose.onNodeWithText("Shortened").assertFullyVisible() }
    }

    @Test
    fun `the cart button stays on screen at the largest font size`() {
        showMenu(cart = Cart().add(luwombo).add(luwombo).add(luwombo), fontScale = LARGEST_FONT)

        compose.onNodeWithText("View cart", useUnmergedTree = true).assertFullyVisible()
    }

    @Test
    fun `the menu's freshness line is readable at the largest font size`() {
        showMenu(fontScale = LARGEST_FONT)

        compose.onNodeWithText("Menu is up to date").assertFullyVisible()
    }

    @Test
    fun `each add button says which dish it adds`() {
        showMenu()

        compose.onNodeWithContentDescription("Add one Rolex").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `a wide window shows the menu in columns`() {
        showMenu()

        val first = compose.onNodeWithText("Rolex").getBoundsInRoot()
        val second = compose.onNodeWithText("Kikomando").getBoundsInRoot()
        assertEquals(first.top, second.top, "the first two dishes share a row")
        assertTrue(second.left > first.left)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `a wide window keeps the checkout form at a readable width`() {
        showCart()

        assertTrue(compose.onNodeWithText("Pay UGX 7,000").getBoundsInRoot().width <= 600.dp)
    }

    @Test
    fun `pay can be tapped before the details are valid, so the problem can be explained`() {
        showCart(CheckoutForm(phone = "0412 123 456", address = "Plot 12, Ntinda"))

        compose.onNodeWithText("Pay UGX 7,000").assertIsEnabled()
    }

    @Test
    fun `the pay button says what is happening while the request is sent`() {
        showCart(CheckoutForm(phone = "0772 123 456", address = "Plot 12, Ntinda", paying = true))

        compose.onNodeWithText("Sending the payment request…").assertIsDisplayed()
    }

    @Test
    fun `the phone and address fields declare their purpose for autofill`() {
        showCart()

        fun field(label: String, type: ContentType) =
            compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.ContentType, type))
        field("Mobile money number", ContentType.PhoneNumber).assertExists()
        field("Delivery address or landmark", ContentType.AddressStreet).assertExists()
    }

    @Test
    fun `each order step tells a screen reader whether it is done`() {
        showOrder(OrderUiState(order, ConnectionState.Live))

        compose.onNode(hasText("Payment received") and hasStateDescription("Done")).assertExists()
        compose.onNode(hasText("Your rider is on the way") and hasStateDescription("Not yet")).assertExists()
    }

    @Test
    fun `an order opened without a connection says it is offline`() {
        showOrder(OrderUiState(order = null, connection = ConnectionState.Offline(retryInMillis = 4_000)))

        compose.onNodeWithText("Offline · retrying in 4s").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    @Test
    fun `every control on the menu is at least 48dp in both directions`() {
        showMenu(cart = Cart().add(rolex))

        assertEveryControlIsBigEnoughToTap()
    }

    @Test
    fun `checkout stays usable at the largest font size`() {
        showCart(CheckoutForm(phone = "0772 123 456", address = "Plot 12, Ntinda"), fontScale = LARGEST_FONT)

        assertEveryControlIsBigEnoughToTap()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Pay UGX 7,000"))
        compose.onNodeWithText("Pay UGX 7,000", useUnmergedTree = true).assertFullyVisible()
        assertEveryControlIsBigEnoughToTap()
    }

    @Test
    fun `a waiting payment can be read and cancelled at the largest font size`() {
        showOrder(OrderUiState(order.copy(status = OrderStatus.AWAITING_PAYMENT, payBy = 0), ConnectionState.Live), LARGEST_FONT)

        assertEveryControlIsBigEnoughToTap()
        compose.onNodeWithText("Approve it by", substring = true).performScrollTo().assertFullyVisible()
        compose.onNodeWithText("Cancel payment request", useUnmergedTree = true).performScrollTo().assertFullyVisible()
        assertEveryControlIsBigEnoughToTap()
    }

    @Test
    fun `an order the server can't find says so and offers the way back`() {
        // Refused after the order had loaded: nothing about it can be acted on any more.
        showOrder(OrderUiState(order.copy(status = OrderStatus.AWAITING_PAYMENT), ConnectionState.Refused), phone = RESTAURANT_PHONE)

        compose.onNodeWithText("We can't find this order", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Order 1A2B3C4D").assertIsDisplayed()
        compose.onNodeWithText("Call the restaurant on $RESTAURANT_PHONE").assertIsDisplayed()
        compose.onNodeWithText("Back to menu").assertIsDisplayed()
        compose.onNodeWithText("Cancel payment request").assertDoesNotExist()
    }

    @Test
    fun `a waiting payment says when it expires, and a failed one can be ordered again`() {
        val state = mutableStateOf(OrderUiState(order.copy(status = OrderStatus.AWAITING_PAYMENT, payBy = 0), ConnectionState.Live))
        show { OrderScreen(state.value, restaurantPhone = "", onBackToMenu = {}, onCancel = {}, onOrderAgain = {}) }
        compose.onNodeWithText("Approve it by", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Order 1A2B3C4D").assertExists()

        state.value = OrderUiState(order.copy(status = OrderStatus.PAYMENT_EXPIRED, version = 1), ConnectionState.Live)
        compose.onNodeWithText("Put these items back in the cart").assertIsDisplayed()
    }

    @Test
    fun `a sold-out dish is named in the app's own words`() {
        val soldOut = OrderProblem(OrderProblem.Reason.INVALID_ORDER, "Rolex is sold out", OrderProblem.Code.SOLD_OUT, itemName = "Rolex")
        showCart(CheckoutForm(error = CheckoutError.Refused(soldOut)))

        compose.onNodeWithText("Rolex is sold out. Remove it to continue.").assertExists()
    }

    @Test
    fun `changed prices name the new total and ask the customer to pay it`() {
        val changed = OrderProblem(
            OrderProblem.Reason.INVALID_ORDER, "Prices have changed", OrderProblem.Code.PRICE_CHANGED, quote = PriceQuote(Ugx(8_000), Ugx(3_500)),
        )
        showCart(CheckoutForm(error = CheckoutError.Refused(changed)))

        compose.onNodeWithText("Prices have changed. The total is now UGX 11,500. Tap Pay to send a request for that amount.").assertExists()
    }

    @Test
    fun `a dish no longer on the menu is named from the cart`() {
        showCart(CheckoutForm(error = CheckoutError.Refused(notOnMenu(itemId = "rolex"))))

        compose.onNodeWithText("Rolex is no longer on the menu. Remove it to continue.").assertExists()
    }

    @Test
    fun `a dish no longer on the menu that isn't in the cart is described instead`() {
        showCart(CheckoutForm(error = CheckoutError.Refused(notOnMenu(itemId = "pizza"))))

        compose.onNodeWithText("A dish in your cart is no longer on the menu. Remove it to continue.").assertExists()
    }

    private fun notOnMenu(itemId: String) =
        OrderProblem(OrderProblem.Reason.INVALID_ORDER, "An item in your cart is no longer on the menu", OrderProblem.Code.NOT_ON_MENU, itemId = itemId)

    @Test
    fun `a refusal this version has no words for shows the restaurant's own message`() {
        showCart(CheckoutForm(error = CheckoutError.Refused(OrderProblem(OrderProblem.Reason.INVALID_ORDER, "The kitchen is closed"))))

        compose.onNodeWithText("The kitchen is closed").assertExists()
    }

    @Test
    fun `the note on what the number and address are used for is readable at the largest font size`() {
        showCart(CheckoutForm(phone = "0772 123 456", address = "Plot 12, Ntinda"), fontScale = LARGEST_FONT)
        val note = hasText("We use your number only to send this payment request", substring = true)

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(note)
        compose.onNode(note).assertFullyVisible()
    }

    @Test
    fun `a wrong number is explained under its own field`() {
        showCart(CheckoutForm(phone = "0412 123 456", error = CheckoutError.Invalid(CheckoutProblem.PHONE)))

        compose.onNodeWithText("Enter an MTN or Airtel Uganda number", substring = true).assertExists()
        compose.onNodeWithText("MTN MoMo or Airtel Money").assertDoesNotExist()
    }

    @Test
    fun `the menu's top bar opens order history`() {
        var opened = false
        showMenu(onOpenOrders = { opened = true })

        compose.onNodeWithContentDescription("Your orders").performClick()

        assertTrue(opened)
    }

    @Test
    fun `order history stays readable at the largest font size, with each receipt and Track on screen`() {
        showHistory(phone = RESTAURANT_PHONE, fontScale = LARGEST_FONT)
        val list = compose.onNode(hasScrollToNodeAction())

        assertEveryControlIsBigEnoughToTap()
        for (text in listOf("Order 9F8E7D6C", "1 × Matooke and groundnut sauce", "UGX 12,000", "UGX 23,000", "Order 1A2B3C4D", "UGX 11,000")) {
            list.performScrollToNode(hasText(text))
            compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertFullyVisible()
        }
        list.performScrollToNode(hasText("Track"))
        compose.onNodeWithText("Track", useUnmergedTree = true).performScrollTo().assertFullyVisible()
        assertEveryControlIsBigEnoughToTap()
    }

    @Test
    @Config(qualifiers = TABLET)
    fun `a wide window keeps receipts at a readable width`() {
        showHistory()

        val receipt = compose.onNode(hasText("Order 1A2B3C4D")).getBoundsInRoot().width
        assertTrue(receipt in 400.dp..600.dp, "the receipt is $receipt wide")
    }

    @Test
    fun `order history with no orders says so`() {
        showHistory(orders = emptyList())

        compose.onNodeWithText("Orders you place on this phone appear here.").assertIsDisplayed()
    }

    @Test
    fun `the call button shows only when the build has a number, and opens the dialler with it`() {
        val phone = mutableStateOf("")
        show { HistoryScreen(listOf(delivered), phone.value, onBack = {}, onTrackOrder = { _, _ -> }) }
        compose.onNodeWithText("Call the restaurant", substring = true).assertDoesNotExist()

        phone.value = RESTAURANT_PHONE
        compose.onNodeWithText("Call the restaurant on $RESTAURANT_PHONE").performClick()

        val dial = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, dial.action)
        assertEquals("tel", dial.data?.scheme)
        assertEquals(RESTAURANT_PHONE, dial.data?.schemeSpecificPart)
    }

    @Test
    fun `a refused order's receipt says to quote its reference, and it can't be tracked`() {
        showHistory(orders = listOf(onTheWay.copy(refused = true)))

        compose.onNodeWithText(
            "The restaurant can't find this order. Quote this reference if money left your account.", useUnmergedTree = true,
        ).assertIsDisplayed()
        compose.onNodeWithText("Your rider is on the way", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Track").assertDoesNotExist()
    }

    @Test
    fun `each receipt is read as one heading with its status, and Track names its order`() {
        var tracked: Pair<String, String>? = null
        showHistory(onTrackOrder = { id, token -> tracked = id to token })

        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        compose.onNode(heading and hasText("Order 9F8E7D6C") and hasText("Your rider is on the way")).assertExists()
        compose.onNode(heading and hasText("Order 1A2B3C4D") and hasText("Delivered. Enjoy your meal")).assertExists()
        compose.onNodeWithContentDescription("Track order 9F8E7D6C").performClick()
        assertEquals(onTheWay.id to "token-2", tracked)
        compose.onNodeWithContentDescription("Track order 1A2B3C4D").assertDoesNotExist()
    }

    @Test
    fun `a receipt saved before the phone kept its lines says so`() {
        showHistory(orders = listOf(delivered.copy(lines = emptyList())))

        compose.onNodeWithText("The items in this order weren't kept on this phone.", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Delivery", useUnmergedTree = true).assertDoesNotExist()
    }
}
