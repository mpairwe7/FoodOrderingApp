package me.mpairwelauben.food.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val FoodJson = Json { ignoreUnknownKeys = true }

@Serializable
data class RequestedLine(val itemId: String, val quantity: Int)

/**
 * Body of `POST /orders`. The client sends item ids and quantities only; the server prices the order
 * from its own menu. [idempotencyKey] stays the same across retries of one checkout, so a retry after
 * a dropped response returns the first order instead of charging twice.
 */
@Serializable
data class PlaceOrderRequest(val idempotencyKey: String, val lines: List<RequestedLine>, val payerPhone: String)

/** Body of a 4xx answer to `POST /orders`. */
@Serializable
data class OrderProblem(val reason: Reason, val message: String) {
    @Serializable
    enum class Reason { INVALID_ORDER, KEY_REUSED }
}
