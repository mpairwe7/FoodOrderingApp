package me.mpairwelauben.food.ui.menu

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.mpairwelauben.food.R
import me.mpairwelauben.food.domain.ActiveOrder
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.SampleMenu
import me.mpairwelauben.food.ui.ViewModels
import me.mpairwelauben.food.ui.headline
import me.mpairwelauben.food.ui.screenInsets
import me.mpairwelauben.food.ui.theme.FoodTheme
import me.mpairwelauben.food.ui.topBarInsets

@Composable
fun MenuRoute(
    onOpenCart: () -> Unit,
    onTrackOrder: (orderId: String, accessToken: String) -> Unit,
    viewModel: MenuViewModel = viewModel(factory = ViewModels.menu),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    MenuScreen(state, viewModel::add, viewModel::removeOne, viewModel::refresh, onOpenCart, onTrackOrder)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MenuScreen(
    state: MenuUiState,
    onAdd: (MenuItem) -> Unit,
    onRemove: (MenuItem) -> Unit,
    onRefresh: () -> Unit,
    onOpenCart: () -> Unit,
    onTrackOrder: (orderId: String, accessToken: String) -> Unit,
) {
    Scaffold(
        topBar = {
            // The freshness line sits under the bar, not in it: the bar has a fixed height and cut it off at large text.
            // The surface keeps dishes from showing through the line as they scroll under it.
            Surface {
              Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.restaurant_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.refresh_menu))
                        }
                    },
                    windowInsets = topBarInsets,
                )
                MenuStatus(
                    state,
                    Modifier
                        .windowInsetsPadding(screenInsets.only(WindowInsetsSides.Horizontal))
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
              }
            }
        },
        bottomBar = { if (state.cart.itemCount > 0) CartBar(state.cart, onOpenCart) },
        contentWindowInsets = screenInsets,
    ) { padding ->
        when {
            state.sections.isEmpty() && state.refreshing -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
                CircularProgressIndicator()
            }
            state.sections.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.menu_unavailable))
                TextButton(onClick = onRefresh) { Text(stringResource(R.string.try_again)) }
            }
            // One column on a phone; two or three on a tablet, a foldable or a phone held sideways.
            else -> LazyVerticalGrid(GridCells.Adaptive(minSize = 320.dp), contentPadding = padding) {
                state.activeOrder?.let { active ->
                    item(key = "active-order", span = { GridItemSpan(maxLineSpan) }) { ActiveOrderBanner(active, onTrackOrder) }
                }
                state.sections.forEach { (category, items) ->
                    item(key = "header-$category", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            category,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                        )
                    }
                    items(items, key = { it.id }) { item ->
                        MenuRow(item, state.cart.quantityOf(item.id), onAdd, onRemove)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveOrderBanner(active: ActiveOrder, onTrackOrder: (String, String) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.order_in_progress), style = MaterialTheme.typography.labelLarge)
                Text(active.status.headline(), style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = { onTrackOrder(active.id, active.accessToken) }) { Text(stringResource(R.string.track_order)) }
        }
    }
}

@Composable
private fun MenuStatus(state: MenuUiState, modifier: Modifier = Modifier) {
    val text = when {
        state.refreshing -> stringResource(R.string.menu_updating)
        state.offline && state.fetchedAt != null -> {
            // A copy saved on another day says which day, so old prices aren't taken for this morning's.
            val day = if (DateUtils.isToday(state.fetchedAt)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
            val savedAt = DateUtils.formatDateTime(LocalContext.current, state.fetchedAt, DateUtils.FORMAT_SHOW_TIME or day)
            stringResource(R.string.menu_offline_saved, savedAt)
        }
        state.offline -> stringResource(R.string.menu_offline)
        else -> stringResource(R.string.menu_fresh)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun MenuRow(item: MenuItem, quantity: Int, onAdd: (MenuItem) -> Unit, onRemove: (MenuItem) -> Unit) {
    ListItem(
        headlineContent = { Text(item.name, fontWeight = FontWeight.Medium) },
        supportingContent = {
            Column {
                Text(item.description)
                Text(
                    if (item.available) item.price.format() else stringResource(R.string.sold_out),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
        trailingContent = {
            when {
                !item.available -> Unit
                quantity == 0 -> {
                    val addLabel = stringResource(R.string.add_one, item.name)
                    FilledTonalButton(onClick = { onAdd(item) }, Modifier.semantics { contentDescription = addLabel }) {
                        Text(stringResource(R.string.add))
                    }
                }
                else -> QuantityStepper(item, quantity, onAdd, onRemove)
            }
        },
    )
}

@Composable
private fun QuantityStepper(item: MenuItem, quantity: Int, onAdd: (MenuItem) -> Unit, onRemove: (MenuItem) -> Unit) {
    val removeLabel = stringResource(R.string.remove_one, item.name)
    val addLabel = stringResource(R.string.add_one, item.name)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onRemove(item) }, modifier = Modifier.semantics { contentDescription = removeLabel }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        Text("$quantity", style = MaterialTheme.typography.titleMedium)
        TextButton(
            onClick = { onAdd(item) },
            enabled = quantity < Cart.MAX_QUANTITY,
            modifier = Modifier.semantics { contentDescription = addLabel },
        ) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun CartBar(cart: Cart, onOpenCart: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(screenInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The summary takes what the button leaves, so large text wraps instead of pushing the button away.
            Text(
                pluralStringResource(R.plurals.cart_summary, cart.itemCount, cart.itemCount, cart.subtotal.format()),
                Modifier.weight(1f),
            )
            Button(onClick = onOpenCart) { Text(stringResource(R.string.view_cart)) }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MenuScreenPreview() {
    FoodTheme {
        MenuScreen(
            state = MenuUiState(
                sections = SampleMenu.items.groupBy { it.category }.toList(),
                cart = Cart().add(SampleMenu.items.first()),
                fetchedAt = 0,
                refreshing = false,
                offline = true,
            ),
            onAdd = {}, onRemove = {}, onRefresh = {}, onOpenCart = {}, onTrackOrder = { _, _ -> },
        )
    }
}
