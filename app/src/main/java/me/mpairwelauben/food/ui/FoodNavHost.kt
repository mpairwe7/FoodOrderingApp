package me.mpairwelauben.food.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import me.mpairwelauben.food.ui.cart.CartRoute
import me.mpairwelauben.food.ui.history.HistoryRoute
import me.mpairwelauben.food.ui.menu.MenuRoute
import me.mpairwelauben.food.ui.order.OrderRoute

/** Type-safe routes: the compiler checks every destination and its arguments. */
sealed interface Destination {
    @Serializable
    data object Menu : Destination

    @Serializable
    data object Cart : Destination

    @Serializable
    data class Order(val orderId: String, val accessToken: String) : Destination

    @Serializable
    data object Orders : Destination
}

@Composable
fun FoodNavHost() {
    val nav = rememberNavController()
    NavHost(nav, startDestination = Destination.Menu) {
        composable<Destination.Menu> {
            MenuRoute(
                onOpenCart = { nav.navigate(Destination.Cart) },
                onTrackOrder = { id, token -> nav.navigate(Destination.Order(id, token)) },
                onOpenOrders = { nav.navigate(Destination.Orders) },
            )
        }
        composable<Destination.Orders> {
            HistoryRoute(
                onBack = { nav.popBackStack() },
                onTrackOrder = { id, token -> nav.navigate(Destination.Order(id, token)) },
            )
        }
        composable<Destination.Cart> {
            CartRoute(
                onBack = { nav.popBackStack() },
                onOrderPlaced = { id, token -> nav.navigate(Destination.Order(id, token)) { popUpTo<Destination.Menu>() } },
            )
        }
        composable<Destination.Order> {
            OrderRoute(
                onBackToMenu = { nav.popBackStack<Destination.Menu>(inclusive = false) },
                onOpenCart = { nav.navigate(Destination.Cart) { popUpTo<Destination.Menu>() } },
            )
        }
    }
}
