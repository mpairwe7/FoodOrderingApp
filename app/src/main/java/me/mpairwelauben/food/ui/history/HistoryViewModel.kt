package me.mpairwelauben.food.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import me.mpairwelauben.food.domain.OrderRepository
import me.mpairwelauben.food.domain.SavedOrder

class HistoryViewModel(orders: OrderRepository) : ViewModel() {
    /** Null until the saved orders load, so "no orders yet" never shows while they are still being read. */
    val state: StateFlow<List<SavedOrder>?> = orders.history.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
