package me.mpairwelauben.food.shared

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val FoodJson = Json {
    ignoreUnknownKeys = true
    // A refusal code added after this build reads as OrderProblem.Code.OTHER instead of failing the whole reply.
    coerceInputValues = true
}

@Serializable
data class RequestedLine(val itemId: String, val quantity: Int)

/**
 * Body of `POST /orders`. The client sends item ids and quantities; the server prices the order
 * from its own menu. [idempotencyKey] stays the same across retries of one checkout, so a retry after
 * a dropped response returns the first order instead of charging twice.
 */
@Serializable
data class PlaceOrderRequest(
    val idempotencyKey: String,
    val lines: List<RequestedLine>,
    val payerPhone: String,
    val deliveryAddress: String,
    /** The total the customer saw. The server refuses the order if its own total differs. Null from older app builds. */
    val expectedTotal: Ugx? = null,
)

/**
 * Answer to `POST /orders`. Only the client that placed the order gets [accessToken], and reading the order
 * or tracking it requires it, so an order id alone doesn't reveal what was ordered or the payer's number.
 */
@Serializable
data class PlacedOrder(val order: Order, val accessToken: String)

/**
 * Body of a 4xx answer to `POST /orders`. The client acts on [reason], explains [code] in the customer's language,
 * and keeps [message] for logs. App builds older than [code] show [message], which is English.
 */
@Serializable
data class OrderProblem(
    val reason: Reason,
    val message: String,
    val code: Code = Code.OTHER,
    /** The dish, for [Code.SOLD_OUT]. */
    val itemName: String? = null,
    /** The server's price for every line asked for, for [Code.PRICE_CHANGED]. */
    val lines: List<OrderLine>? = null,
    /** The dish, for [Code.NOT_ON_MENU] and [Code.SOLD_OUT]. */
    val itemId: String? = null,
    /** The server's subtotal and delivery for [lines], for [Code.PRICE_CHANGED]. */
    val quote: PriceQuote? = null,
) {
    @Serializable
    enum class Reason { INVALID_ORDER, KEY_REUSED }

    @Serializable
    enum class Code { OTHER, PHONE, ADDRESS, EMPTY_CART, DUPLICATE_ITEM, NOT_ON_MENU, SOLD_OUT, BAD_QUANTITY, PRICE_CHANGED, TOO_MANY_PROMPTS, KEY_REUSED }
}
