package me.mpairwelauben.food.data

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.shared.FoodRemote
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.MenuResponse
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.PlacedOrder
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.shared.asRemote
import org.junit.Test

class CachedMenuRepositoryTest {
    private val dao = FakeFoodDao()
    private val online = InMemoryFoodBackend(clock = { 0 }, newId = { "x" }, newToken = { "t" }).asRemote()
    private val offline = object : FoodRemote {
        override suspend fun menu(): MenuResponse = throw IOException("no network")
        override suspend fun placeOrder(request: PlaceOrderRequest): PlacedOrder = throw IOException("no network")
        override suspend fun order(id: String, accessToken: String): Order = throw IOException("no network")
        override suspend fun cancelOrder(id: String, accessToken: String): Order = throw IOException("no network")
    }

    @Test
    fun `a successful refresh saves the menu and when it was fetched`() = runTest {
        val repository = CachedMenuRepository(dao, online, clock = { 42 })

        assertTrue(repository.refresh())

        val snapshot = repository.menu.first()
        assertEquals(SampleMenu.items, snapshot.items)
        assertEquals(42, snapshot.fetchedAt)
    }

    @Test
    fun `offline the saved menu stays on screen`() = runTest {
        CachedMenuRepository(dao, online, clock = { 42 }).refresh()

        val repository = CachedMenuRepository(dao, offline, clock = { 99 })

        assertFalse(repository.refresh())
        assertEquals(SampleMenu.items.size, repository.menu.first().items.size)
        assertEquals(42, repository.menu.first().fetchedAt)
    }
}
