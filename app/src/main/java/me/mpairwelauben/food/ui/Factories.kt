package me.mpairwelauben.food.ui

import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.toRoute
import me.mpairwelauben.food.container
import me.mpairwelauben.food.ui.cart.CartViewModel
import me.mpairwelauben.food.ui.history.HistoryViewModel
import me.mpairwelauben.food.ui.menu.MenuViewModel
import me.mpairwelauben.food.ui.order.OrderViewModel

object ViewModels {
    val menu = viewModelFactory { initializer { MenuViewModel(container.menu, container.cart, container.orders) } }
    val cart = viewModelFactory { initializer { CartViewModel(container.cart, container.placeOrder, createSavedStateHandle()) } }
    val order = viewModelFactory {
        initializer {
            val route = createSavedStateHandle().toRoute<Destination.Order>()
            OrderViewModel(route.orderId, route.accessToken, container.orders, container.cart)
        }
    }
    val history = viewModelFactory { initializer { HistoryViewModel(container.orders) } }
}
