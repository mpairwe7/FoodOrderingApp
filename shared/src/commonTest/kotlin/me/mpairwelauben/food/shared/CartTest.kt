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
}
