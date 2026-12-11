package me.mpairwelauben.food.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.mpairwelauben.food.BuildConfig
import me.mpairwelauben.food.R
import me.mpairwelauben.food.domain.SavedOrder
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.ui.CallRestaurantButton
import me.mpairwelauben.food.ui.PriceRow
import me.mpairwelauben.food.ui.ViewModels
import me.mpairwelauben.food.ui.headline
import me.mpairwelauben.food.ui.readingWidth
import me.mpairwelauben.food.ui.screenInsets
import me.mpairwelauben.food.ui.theme.FoodTheme
import me.mpairwelauben.food.ui.timeWithDate
import me.mpairwelauben.food.ui.topBarInsets

@Composable
fun HistoryRoute(
    onBack: () -> Unit,
    onTrackOrder: (orderId: String, accessToken: String) -> Unit,
    viewModel: HistoryViewModel = viewModel(factory = ViewModels.history),
) {
    val orders by viewModel.state.collectAsStateWithLifecycle()
    HistoryScreen(orders, BuildConfig.RESTAURANT_PHONE, onBack, onTrackOrder)
}

/** Every order placed from this phone as a receipt, newest first. [orders] is null while they load. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    orders: List<SavedOrder>?,
    restaurantPhone: String,
    onBack: () -> Unit,
    onTrackOrder: (orderId: String, accessToken: String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.your_orders)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                windowInsets = topBarInsets,
            )
        },
        contentWindowInsets = screenInsets,
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, horizontalAlignment = Alignment.CenterHorizontally) {
            item { CallRestaurantButton(restaurantPhone, Modifier.readingWidth().padding(16.dp)) }
            if (orders?.isEmpty() == true) {
                item { Text(stringResource(R.string.no_orders_yet), Modifier.readingWidth().padding(16.dp)) }
            }
            items(orders.orEmpty(), key = { it.id }) { Receipt(it, onTrackOrder) }
        }
    }
}

@Composable
private fun Receipt(order: SavedOrder, onTrackOrder: (orderId: String, accessToken: String) -> Unit) {
    val reference = order.id.take(8).uppercase()
    Card(Modifier.readingWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // One stop for a screen reader: the whole receipt is read together, and Track stays a control of its own.
        Column(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.order_reference, reference),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.placed_at, timeWithDate(order.placedAt)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(if (order.refused) stringResource(R.string.order_refused_receipt) else order.status.headline())
            if (order.lines.isEmpty()) {
                Text(stringResource(R.string.lines_not_kept), style = MaterialTheme.typography.bodySmall)
            }
            order.lines.forEach { PriceRow("${it.quantity} × ${it.name}", it.unitPrice * it.quantity) }
            order.delivery?.let { PriceRow(stringResource(R.string.delivery), it) }
            PriceRow(stringResource(R.string.total), order.total, emphasised = true)
        }
        if (!order.status.isFinal && !order.refused) {
            val trackLabel = stringResource(R.string.track_order_named, reference)
            TextButton(
                onClick = { onTrackOrder(order.id, order.accessToken) },
                modifier = Modifier.align(Alignment.End).padding(end = 8.dp, bottom = 8.dp).semantics { contentDescription = trackLabel },
            ) {
                Text(stringResource(R.string.track_order))
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HistoryScreenPreview() {
    FoodTheme {
        HistoryScreen(
            orders = listOf(
                SavedOrder(
                    "9f8e7d6c", "token", OrderStatus.PREPARING, listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000))), Ugx(11_000),
                    placedAt = 0, refused = false,
                ),
            ),
            restaurantPhone = "",
            onBack = {},
            onTrackOrder = { _, _ -> },
        )
    }
}
