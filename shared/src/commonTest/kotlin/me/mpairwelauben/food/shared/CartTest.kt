package me.mpairwelauben.food.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class CartTest {
    private val rolex = SampleMenu.items.first { it.id == "rolex" }
    private val luwombo = SampleMenu.items.first { it.id == "luwombo" }
    private val soldOut = SampleMenu.items.first { !it.available }

    @Test
    fun addingTheSameItemIncreasesItsQuantity() {
        val cart = Cart().add(rolex).add(rolex).add(luwombo)
        assertEquals(2, cart.quantityOf("rolex"))
        assertEquals(3, cart.itemCount)
        assertEquals(Ugx(33_000), cart.subtotal)
    }

    @Test
    fun removingTheLastOneDropsTheLine() {
        val cart = Cart().add(rolex).removeOne("rolex")
        assertEquals(emptyList(), cart.lines)
    }

    @Test
    fun soldOutItemsAndQuantitiesAboveTheLimitAreIgnored() {
        var cart = Cart()
        repeat(Cart.MAX_QUANTITY + 5) { cart = cart.add(rolex) }
        assertEquals(Cart.MAX_QUANTITY, cart.quantityOf("rolex"))
        assertSame(cart, cart.add(soldOut))
    }

    @Test
    fun deliveryIsFreeFromTheThreshold() {
        assertEquals(Pricing.DELIVERY_FEE, Pricing.quote(Ugx(49_999)).delivery)
        assertEquals(Ugx.ZERO, Pricing.quote(Pricing.FREE_DELIVERY_FROM).delivery)
    }

    @Test
    fun formatsShillingsWithThousandSeparators() {
        assertEquals("UGX 1,250,000", Ugx(1_250_000).format())
        assertEquals("UGX 500", Ugx(500).format())
    }

    @Test
    fun repricingTakesTheServersPriceAndNameAndLeavesOtherLinesAlone() {
        val cart = Cart().add(rolex).add(rolex).add(luwombo)

        val repriced = cart.reprice(listOf(OrderLine(rolex.id, "Rolex with avocado", 2, Ugx(4_500))))

        assertEquals(CartLine(rolex.id, "Rolex with avocado", Ugx(4_500), 2), repriced.lines[0])
        assertEquals(cart.lines[1], repriced.lines[1])
        assertEquals(Ugx(34_000), repriced.subtotal)
    }

    @Test
    fun puttingAnOrderedLineBackAddsToWhatIsThereUpToTheLimit() {
        val again = CartLine(rolex.id, rolex.name, rolex.price, quantity = 2)

        assertEquals(listOf(again), Cart().addLine(again).lines)
        assertEquals(3, Cart().add(rolex).addLine(again).quantityOf(rolex.id))
        assertEquals(rolex.price, Cart().add(rolex).addLine(again.copy(unitPrice = Ugx(1))).lines.single().unitPrice, "today's price stays")
        assertEquals(Cart.MAX_QUANTITY, Cart().addLine(again.copy(quantity = 19)).addLine(again).quantityOf(rolex.id))
    }
}
