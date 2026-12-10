package me.mpairwelauben.food

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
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
    private val http = createFoodHttpClient(foodHttpEngine())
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

/**
 * Mobile networks drop connections without a goodbye. A ping the server doesn't answer ends the socket, so order
 * tracking shows "offline" and reconnects instead of claiming to be live. Ktor's own ping setting doesn't apply
 * to OkHttp, so the interval is set here.
 */
fun foodHttpEngine(pingMillis: Long = 15_000): HttpClientEngine =
    OkHttp.create { config { pingInterval(pingMillis, TimeUnit.MILLISECONDS) } }

val CreationExtras.container: AppContainer get() = (this[APPLICATION_KEY] as FoodApp).container
