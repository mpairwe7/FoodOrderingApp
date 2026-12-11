package me.mpairwelauben.food.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.mpairwelauben.food.R
import me.mpairwelauben.food.shared.Ugx

/** A label and an amount. The amount keeps its width and the label wraps, so large text never cuts a price off. */
@Composable
fun PriceRow(label: String, amount: Ugx, emphasised: Boolean = false) {
    val style = if (emphasised) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), style = style)
        Text(if (amount == Ugx.ZERO) stringResource(R.string.free) else amount.format(), style = style)
    }
}

/** The time, with the date as well when it isn't today, so an old time isn't taken for this morning's. */
@Composable
fun timeWithDate(millis: Long): String {
    val day = if (DateUtils.isToday(millis)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(LocalContext.current, millis, DateUtils.FORMAT_SHOW_TIME or day)
}

/** Opens the dialler with the number filled in, so the app needs no call permission. Shows nothing when [phone] is blank. */
@Composable
fun CallRestaurantButton(phone: String, modifier: Modifier = Modifier) {
    if (phone.isBlank()) return
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))
            } catch (ignored: ActivityNotFoundException) {
                // A tablet may have no dialler. The label shows the number, so it can still be called from another phone.
            }
        },
        modifier = modifier,
    ) {
        Icon(Icons.Outlined.Call, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.call_restaurant, phone))
    }
}
