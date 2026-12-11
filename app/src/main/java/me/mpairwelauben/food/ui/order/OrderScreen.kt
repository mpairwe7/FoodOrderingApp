package me.mpairwelauben.food.ui.order

import android.text.format.DateFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Date
import me.mpairwelauben.food.BuildConfig
import me.mpairwelauben.food.R
import me.mpairwelauben.food.shared.ConnectionState
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderFlow
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.ui.CallRestaurantButton
import me.mpairwelauben.food.ui.ViewModels
import me.mpairwelauben.food.ui.headline
import me.mpairwelauben.food.ui.readingWidth
import me.mpairwelauben.food.ui.screenInsets
import me.mpairwelauben.food.ui.theme.FoodTheme
import me.mpairwelauben.food.ui.topBarInsets

@Composable
fun OrderRoute(onBackToMenu: () -> Unit, onOpenCart: () -> Unit, viewModel: OrderViewModel = viewModel(factory = ViewModels.order)) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    OrderScreen(state, BuildConfig.RESTAURANT_PHONE, onBackToMenu, viewModel::cancel, onOrderAgain = { viewModel.orderAgain(then = onOpenCart) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrderScreen(state: OrderUiState, restaurantPhone: String, onBackToMenu: () -> Unit, onCancel: () -> Unit, onOrderAgain: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.order_status)) },
                navigationIcon = {
                    IconButton(onClick = onBackToMenu) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                windowInsets = topBarInsets,
            )
        },
        contentWindowInsets = screenInsets,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            Column(Modifier.readingWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val order = state.order
                when {
                    // Checked first: once the server has refused the order, nothing shown about it can be acted on.
                    state.connection == ConnectionState.Refused -> {
                        Text(stringResource(R.string.order_not_found), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Text(stringResource(R.string.order_reference, state.reference), style = MaterialTheme.typography.titleMedium)
                        CallRestaurantButton(restaurantPhone, Modifier.fillMaxWidth())
                        Button(onClick = onBackToMenu, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.back_to_menu)) }
                    }
                    order != null -> OrderDetails(order, state, onBackToMenu, onCancel, onOrderAgain)
                    // Still waiting for the first answer: say whether that is a slow start or no connection.
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(state.connection.label())
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderDetails(order: Order, state: OrderUiState, onBackToMenu: () -> Unit, onCancel: () -> Unit, onOrderAgain: () -> Unit) {
    Text(
        order.status.headline(),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (!order.status.isFinal) Text(state.connection.label(), style = MaterialTheme.typography.bodySmall)

    if (order.status in setOf(OrderStatus.PAYMENT_FAILED, OrderStatus.PAYMENT_EXPIRED, OrderStatus.CANCELLED)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Info, contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.no_money_taken))
            }
        }
        Button(onClick = onOrderAgain, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.order_again)) }
        if (state.reorderFailed) {
            Text(
                stringResource(R.string.order_again_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    } else {
        val reached = OrderFlow.steps.indexOf(order.status)
        OrderFlow.steps.forEachIndexed { index, step -> StepRow(step, done = index <= reached) }
    }

    if (order.status == OrderStatus.AWAITING_PAYMENT) {
        order.payBy?.let { payBy ->
            val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(payBy))
            Text(stringResource(R.string.approve_by, time), style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(onClick = onCancel, enabled = state.canCancel, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.cancel_payment_request))
        }
        if (state.cancelFailed) {
            Text(
                stringResource(R.string.cancel_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    if (order.deliveryAddress.isNotEmpty()) Text(stringResource(R.string.deliver_to, order.deliveryAddress))
    order.lines.forEach { Text("${it.quantity} × ${it.name}") }
    Text(stringResource(R.string.paid_total, order.total.format()), style = MaterialTheme.typography.titleMedium)
    // Something to quote when calling the restaurant about this order.
    Text(
        stringResource(R.string.order_reference, state.reference),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (order.status.isFinal) {
        OutlinedButton(onClick = onBackToMenu, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.back_to_menu)) }
    }
}

@Composable
private fun StepRow(step: OrderStatus, done: Boolean) {
    val spoken = stringResource(if (done) R.string.step_done else R.string.step_not_yet)
    // A tick against an empty ring, and a spoken state: "done" is never carried by colour alone.
    Row(Modifier.semantics(mergeDescendants = true) { stateDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
        if (done) {
            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        } else {
            Box(Modifier.padding(2.dp).size(20.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            step.headline(),
            color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConnectionState.label(): String = when (this) {
    ConnectionState.Live -> stringResource(R.string.tracking_live)
    ConnectionState.Connecting -> stringResource(R.string.tracking_connecting)
    is ConnectionState.Offline -> stringResource(R.string.tracking_offline, (retryInMillis / 1_000).toInt().coerceAtLeast(1))
    ConnectionState.Refused -> stringResource(R.string.order_not_found)
}

@Preview(showBackground = true)
@Composable
private fun OrderScreenPreview() {
    FoodTheme {
        OrderScreen(
            OrderUiState(
                order = Order(
                    id = "1",
                    lines = listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000))),
                    subtotal = Ugx(8_000),
                    delivery = Ugx(3_000),
                    payer = "+256772123456",
                    deliveryAddress = "Plot 12, Ntinda, opposite Shell",
                    status = OrderStatus.PREPARING,
                    updatedAt = 0,
                ),
                connection = ConnectionState.Live,
            ),
            restaurantPhone = "",
            onBackToMenu = {},
            onCancel = {},
            onOrderAgain = {},
        )
    }
}
