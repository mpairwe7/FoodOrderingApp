package me.mpairwelauben.food.ui.cart

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import me.mpairwelauben.food.R
import me.mpairwelauben.food.domain.CheckoutProblem
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.CartLine
import me.mpairwelauben.food.shared.DeliveryAddress
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.Ugx
import me.mpairwelauben.food.ui.ViewModels
import me.mpairwelauben.food.ui.readingWidth
import me.mpairwelauben.food.ui.screenInsets
import me.mpairwelauben.food.ui.topBarInsets

@Composable
fun CartRoute(onBack: () -> Unit, onOrderPlaced: (orderId: String, accessToken: String) -> Unit, viewModel: CartViewModel = viewModel(factory = ViewModels.cart)) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.form.placedOrder) {
        state.form.placedOrder?.let {
            onOrderPlaced(it.order.id, it.accessToken)
            viewModel.onOrderOpened()
        }
    }
    CartScreen(
        state, onBack, viewModel::increase, viewModel::removeOne, viewModel::onPhoneChange, viewModel::onAddressChange, viewModel::pay,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CartScreen(
    state: CartUiState,
    onBack: () -> Unit,
    onIncrease: (String) -> Unit,
    onRemove: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onAddressChange: (String) -> Unit,
    onPay: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.your_order)) },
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
        if (state.cart.lines.isEmpty() && state.form.placedOrder == null) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.cart_empty))
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_menu)) }
            }
            return@Scaffold
        }
        LazyColumn(
            // The bars are already in the padding, so only the rest of the keyboard's height is added.
            Modifier.fillMaxSize().consumeWindowInsets(padding).imePadding(),
            contentPadding = padding,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(state.cart.lines, key = { it.itemId }) { line -> CartLineRow(line, onIncrease, onRemove) }
            item {
                HorizontalDivider(Modifier.readingWidth())
                Column(Modifier.readingWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PriceRow(stringResource(R.string.subtotal), state.quote.subtotal)
                    PriceRow(stringResource(R.string.delivery), state.quote.delivery)
                    PriceRow(stringResource(R.string.total), state.quote.total, emphasised = true)
                }
            }
            item { CheckoutForm(state, onPhoneChange, onAddressChange, onPay) }
        }
    }
}

@Composable
private fun CartLineRow(line: CartLine, onIncrease: (String) -> Unit, onRemove: (String) -> Unit) {
    val removeLabel = stringResource(R.string.remove_one, line.name)
    val addLabel = stringResource(R.string.add_one, line.name)
    ListItem(
        modifier = Modifier.readingWidth(),
        headlineContent = { Text(line.name) },
        supportingContent = { Text("${line.quantity} × ${line.unitPrice.format()}") },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onRemove(line.itemId) }, Modifier.semantics { contentDescription = removeLabel }) { Text("−") }
                Text("${line.quantity}")
                TextButton(
                    onClick = { onIncrease(line.itemId) },
                    enabled = line.quantity < Cart.MAX_QUANTITY,
                    modifier = Modifier.semantics { contentDescription = addLabel },
                ) { Text("+") }
            }
        },
    )
}

@Composable
private fun PriceRow(label: String, amount: Ugx, emphasised: Boolean = false) {
    val style = if (emphasised) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = style)
        Text(if (amount == Ugx.ZERO) stringResource(R.string.free) else amount.format(), style = style)
    }
}

@Composable
private fun CheckoutForm(state: CartUiState, onPhoneChange: (String) -> Unit, onAddressChange: (String) -> Unit, onPay: () -> Unit) {
    val error = state.form.error
    val problem = (error as? CheckoutError.Invalid)?.problem
    val errorText = error?.text(state.cart)
    val addressFocus = remember { FocusRequester() }
    val phoneFocus = remember { FocusRequester() }
    // Focus goes to the field that needs fixing: it scrolls into view, the keyboard opens, and a screen reader
    // reads the field with its problem.
    LaunchedEffect(error) {
        when (problem) {
            CheckoutProblem.ADDRESS -> addressFocus.requestFocus()
            CheckoutProblem.PHONE -> phoneFocus.requestFocus()
            else -> Unit
        }
    }
    Column(Modifier.readingWidth().padding(16.dp)) {
        OutlinedTextField(
            value = state.form.address,
            onValueChange = onAddressChange,
            label = { Text(stringResource(R.string.delivery_address)) },
            supportingText = {
                FieldHelp(
                    hint = stringResource(R.string.address_hint, DeliveryAddress.MIN_LENGTH, DeliveryAddress.MAX_LENGTH),
                    error = errorText.takeIf { problem == CheckoutProblem.ADDRESS },
                )
            },
            isError = problem == CheckoutProblem.ADDRESS,
            minLines = 2,
            maxLines = 3,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().focusRequester(addressFocus).semantics { contentType = ContentType.AddressStreet },
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.form.phone,
            onValueChange = onPhoneChange,
            label = { Text(stringResource(R.string.mobile_money_number)) },
            placeholder = { Text("0772 123 456") },
            supportingText = {
                FieldHelp(
                    hint = state.network?.label ?: stringResource(R.string.phone_hint),
                    error = errorText.takeIf { problem == CheckoutProblem.PHONE },
                )
            },
            isError = problem == CheckoutProblem.PHONE,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().focusRequester(phoneFocus).semantics { contentType = ContentType.PhoneNumber },
        )
        if (errorText != null && problem != CheckoutProblem.ADDRESS && problem != CheckoutProblem.PHONE) {
            Text(
                errorText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onPay, enabled = state.canPay, modifier = Modifier.fillMaxWidth()) {
            if (state.form.paying) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.sending_payment_request))
            } else {
                Text(stringResource(R.string.pay_amount, state.quote.total.format()))
            }
        }
        Text(
            stringResource(R.string.payment_prompt_note),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.data_use_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** The hint under a field, replaced by what is wrong with it. A screen reader hears the problem when it appears. */
@Composable
private fun FieldHelp(hint: String, error: String?) {
    if (error == null) Text(hint) else Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun CheckoutError.text(cart: Cart): String = when (this) {
    is CheckoutError.Invalid -> when (problem) {
        CheckoutProblem.PHONE -> stringResource(R.string.error_phone)
        CheckoutProblem.ADDRESS -> stringResource(R.string.error_address, DeliveryAddress.MIN_LENGTH, DeliveryAddress.MAX_LENGTH)
        CheckoutProblem.EMPTY_CART -> stringResource(R.string.cart_empty)
    }
    is CheckoutError.Refused -> problem.text(cart)
    CheckoutError.Unreachable -> stringResource(R.string.error_unreachable)
    CheckoutError.Busy -> stringResource(R.string.error_busy)
}

/** A code added after this version shows the restaurant's own message, which is English. [cart] names a dish the server knows only by id. */
@Composable
private fun OrderProblem.text(cart: Cart): String = when (code) {
    OrderProblem.Code.OTHER -> message
    OrderProblem.Code.PHONE -> stringResource(R.string.error_phone)
    OrderProblem.Code.ADDRESS -> stringResource(R.string.error_address, DeliveryAddress.MIN_LENGTH, DeliveryAddress.MAX_LENGTH)
    OrderProblem.Code.EMPTY_CART -> stringResource(R.string.cart_empty)
    OrderProblem.Code.DUPLICATE_ITEM -> stringResource(R.string.refused_duplicate_item)
    OrderProblem.Code.NOT_ON_MENU -> cart.lines.find { it.itemId == itemId }?.let { stringResource(R.string.refused_not_on_menu_named, it.name) }
        ?: stringResource(R.string.refused_not_on_menu)
    OrderProblem.Code.SOLD_OUT -> itemName?.let { stringResource(R.string.refused_sold_out, it) } ?: message
    OrderProblem.Code.BAD_QUANTITY -> stringResource(R.string.refused_bad_quantity, Cart.MAX_QUANTITY)
    OrderProblem.Code.PRICE_CHANGED -> quote?.let { stringResource(R.string.refused_price_changed, it.total.format()) } ?: message
    OrderProblem.Code.TOO_MANY_PROMPTS -> stringResource(R.string.refused_too_many_prompts)
    OrderProblem.Code.KEY_REUSED -> stringResource(R.string.refused_key_reused)
}
