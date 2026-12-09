package me.mpairwelauben.food

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import io.ktor.client.engine.okhttp.OkHttp
import me.mpairwelauben.food.data.CachedMenuRepository
import me.mpairwelauben.food.data.FoodDatabase
import me.mpairwelauben.food.data.RemoteOrderRepository
import me.mpairwelauben.food.data.RoomCartRepository
import me.mpairwelauben.food.domain.CartRepository
import me.mpairwelauben.food.domain.MenuRepository
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.domain.PlaceOrderUseCase
import me.mpairwelauben.food.shared.FoodApi
import me.mpairwelauben.food.shared.OrderTracker
import me.mpairwelauben.food.shared.createFoodHttpClient

class FoodApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** The object graph, built by hand. Each layer only sees the interfaces of the layer below it. */
class AppContainer(context: Context) {
    private val dao = FoodDatabase.create(context).food()
    private val http = createFoodHttpClient(OkHttp.create())
    private val remote = FoodApi(http, BuildConfig.API_BASE_URL)
    private val wsBase = BuildConfig.API_BASE_URL.replaceFirst("http", "ws")

    val menu: MenuRepository = CachedMenuRepository(dao, remote)
    val cart: CartRepository = RoomCartRepository(dao)
    val orders: OrderRepository = RemoteOrderRepository(
        remote = remote,
        dao = dao,
        tracker = OrderTracker(http, urlFor = { "$wsBase/orders/$it/events" })::track,
    )
    val placeOrder = PlaceOrderUseCase(cart, orders)
}

val CreationExtras.container: AppContainer get() = (this[APPLICATION_KEY] as FoodApp).container
