package me.mpairwelauben.food.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import me.mpairwelauben.food.R
import me.mpairwelauben.food.shared.OrderStatus

@Composable
fun OrderStatus.headline(): String = stringResource(
    when (this) {
        OrderStatus.AWAITING_PAYMENT -> R.string.status_awaiting_payment
        OrderStatus.PAID -> R.string.status_paid
        OrderStatus.PREPARING -> R.string.status_preparing
        OrderStatus.OUT_FOR_DELIVERY -> R.string.status_out_for_delivery
        OrderStatus.DELIVERED -> R.string.status_delivered
        OrderStatus.PAYMENT_FAILED -> R.string.status_payment_failed
        OrderStatus.PAYMENT_EXPIRED -> R.string.status_payment_expired
        OrderStatus.CANCELLED -> R.string.status_cancelled
    },
)
