package me.mpairwelauben.food.shared

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json

interface FoodRemote {
    suspend fun menu(): MenuResponse

    /** Throws [OrderRejected] when the server refuses the order, and other exceptions when it can't be reached. */
    suspend fun placeOrder(request: PlaceOrderRequest): PlacedOrder

    suspend fun order(id: String, accessToken: String): Order

    /** Asks to cancel an unpaid order. Returns the order as it now stands: cancelled, or already past payment. */
    suspend fun cancelOrder(id: String, accessToken: String): Order
}

class ApiException(val status: Int) : Exception("Server answered HTTP $status")

class OrderRejected(val problem: OrderProblem) : Exception(problem.message)

class FoodApi(private val client: HttpClient, private val baseUrl: String) : FoodRemote {

    override suspend fun menu(): MenuResponse = client.get("$baseUrl/menu").expect(HttpStatusCode.OK).body()

    override suspend fun placeOrder(request: PlaceOrderRequest): PlacedOrder {
        val response = client.post("$baseUrl/orders") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return when (response.status) {
            HttpStatusCode.Created, HttpStatusCode.OK -> response.body()
            HttpStatusCode.Conflict, HttpStatusCode.UnprocessableEntity -> throw OrderRejected(response.body())
            else -> throw ApiException(response.status.value)
        }
    }

    override suspend fun order(id: String, accessToken: String): Order =
        client.get("$baseUrl/orders/$id") { bearerAuth(accessToken) }.expect(HttpStatusCode.OK).body()

    override suspend fun cancelOrder(id: String, accessToken: String): Order {
        val response = client.post("$baseUrl/orders/$id/cancel") { bearerAuth(accessToken) }
        return when (response.status) {
            HttpStatusCode.OK, HttpStatusCode.Conflict -> response.body()
            else -> throw ApiException(response.status.value)
        }
    }

    private fun io.ktor.client.statement.HttpResponse.expect(status: HttpStatusCode) =
        also { if (it.status != status) throw ApiException(it.status.value) }
}

fun createFoodHttpClient(engine: HttpClientEngine): HttpClient = HttpClient(engine) {
    install(ContentNegotiation) { json(FoodJson) }
    install(WebSockets)
}

/** The backend as the app sees it, without HTTP. Used by app tests. */
fun InMemoryFoodBackend.asRemote(): FoodRemote = object : FoodRemote {
    override suspend fun menu() = this@asRemote.menu()

    override suspend fun placeOrder(request: PlaceOrderRequest): PlacedOrder = when (val result = place(request)) {
        is PlaceResult.Placed -> PlacedOrder(result.order, result.accessToken)
        is PlaceResult.Rejected -> throw OrderRejected(result.problem)
    }

    override suspend fun order(id: String, accessToken: String): Order =
        this@asRemote.order(id, accessToken) ?: throw ApiException(404)

    override suspend fun cancelOrder(id: String, accessToken: String): Order = when (val result = cancel(id, accessToken)) {
        is CancelResult.Cancelled -> result.order
        is CancelResult.TooLate -> result.order
        CancelResult.NotFound -> throw ApiException(404)
    }
}
