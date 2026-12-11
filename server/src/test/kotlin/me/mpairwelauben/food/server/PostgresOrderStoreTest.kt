package me.mpairwelauben.food.server

import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.InMemoryFoodBackend
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderProblem
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.PlaceOrderRequest
import me.mpairwelauben.food.shared.PlaceResult
import me.mpairwelauben.food.shared.RequestedLine
import me.mpairwelauben.food.shared.StoredOrder
import me.mpairwelauben.food.shared.Ugx

class PostgresOrderStoreTest {
    private val database = TestPostgres.newDatabase()
    private var nextId = 0
    private var nextToken = 0
    private var now = 1_000L
    private val window = 300_000L

    private val order = Order(
        "order-1", listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000))), Ugx(8_000), Ugx(3_000), "+256772123456", "Plot 12, Ntinda",
        OrderStatus.AWAITING_PAYMENT, updatedAt = 1_000, payBy = 301_000,
    )
    private val stored = StoredOrder(order, setOf("hash-1"), "key-hash-1", "rolexx2|+256772123456|Plot 12, Ntinda")

    private fun request(key: String = "checkout-1") = PlaceOrderRequest(key, listOf(RequestedLine("rolex", 2)), "0772 123 456", "Plot 12, Ntinda")

    /** A backend as the server builds it when it starts, with its own connection pool to [database]. */
    private suspend fun <T> afterStart(block: suspend (InMemoryFoodBackend) -> T): T = PostgresOrderStore(database).use { store ->
        val backend = InMemoryFoodBackend(
            clock = { now }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::sha256Hex,
            paymentWindowMillis = window, store = store,
        )
        backend.restore()
        block(backend)
    }

    private suspend fun InMemoryFoodBackend.placed(request: PlaceOrderRequest = request()) = assertIs<PlaceResult.Placed>(place(request))

    private fun storedOrders() = PostgresOrderStore(database).use { runBlocking { it.load() } }

    private fun <T> sql(query: String, read: (java.sql.ResultSet) -> T): T = DriverManager.getConnection(database.jdbcUrl).use { connection ->
        connection.createStatement().use { statement -> statement.executeQuery(query).use(read) }
    }

    /** Every row of the table, each as Postgres prints the whole row. */
    private fun rows(): List<String> = sql("SELECT o::text FROM orders o") { buildList { while (it.next()) add(it.getString(1)) } }

    /** Holds every row locked from another connection while [block] runs, so a statement that changes one waits. */
    private suspend fun <T> withRowsLocked(block: suspend (release: () -> Unit) -> T): T = DriverManager.getConnection(database.jdbcUrl).use { locker ->
        locker.autoCommit = false
        locker.createStatement().use { it.execute("SELECT 1 FROM orders FOR UPDATE") }
        try {
            block(locker::rollback)
        } finally {
            locker.rollback()
        }
    }

    private fun awaitAStatementWaitingForALock() {
        val deadline = System.nanoTime() + 10_000_000_000
        while (sql("SELECT count(*) FROM pg_locks WHERE NOT granted") { it.next(); it.getInt(1) } == 0) {
            check(System.nanoTime() < deadline) { "no statement waited for the lock" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `an order is inserted, loaded and updated`() = runBlocking<Unit> {
        val paid = order.copy(status = OrderStatus.PAID, updatedAt = 2_000, version = 1)
        PostgresOrderStore(database).use { store ->
            store.insert(stored)
            assertEquals(listOf(stored), store.load())
            assertEquals(stored, store.find(order.id))
            assertEquals(stored, store.findByCheckout("key-hash-1"))
            assertNull(store.find("order-99"))
            assertNull(store.findByCheckout("key-hash-99"))
            store.update(paid)
            store.addTokenHash(order.id, "hash-2")
        }

        assertEquals(listOf(StoredOrder(paid, setOf("hash-1", "hash-2"), "key-hash-1", stored.fingerprint)), storedOrders())
    }

    @Test
    fun `an update from a stale copy is refused and changes nothing`() = runBlocking<Unit> {
        val paid = order.copy(status = OrderStatus.PAID, updatedAt = 2_000, version = 1)
        PostgresOrderStore(database).use { store ->
            store.insert(stored)
            store.update(paid)

            assertFailsWith<IllegalStateException> { store.update(order.copy(status = OrderStatus.CANCELLED, version = 1)) }
            assertFailsWith<IllegalStateException> { store.addTokenHash("order-99", "hash-2") }
        }

        assertEquals(listOf(stored.copy(order = paid)), storedOrders())
    }

    @Test
    fun `a second order with the same checkout key is refused`() = runBlocking<Unit> {
        PostgresOrderStore(database).use { store ->
            store.insert(stored)

            assertFailsWith<SQLException> { store.insert(stored.copy(order = order.copy(id = "order-2"))) }
        }

        assertEquals(listOf(stored), storedOrders())
    }

    @Test
    fun `an order comes back after a restart, and a retry of its checkout returns it`() = runBlocking<Unit> {
        val placed = afterStart { backend ->
            backend.placed().also { backend.advance(it.order.id, OrderStatus.PAID) }
        }

        afterStart { backend ->
            val paid = backend.order(placed.order.id, placed.accessToken)!!
            val retry = backend.placed()

            assertEquals(OrderStatus.PAID, paid.status)
            assertFalse(retry.created)
            assertEquals(paid, retry.order)
            assertEquals(paid, backend.order(placed.order.id, retry.accessToken), "the retry's token works")
        }
    }

    @Test
    fun `a token issued before a restart still works after it`() = runBlocking<Unit> {
        val tokens = afterStart { backend ->
            listOf(backend.placed(), backend.placed()).map { it.order.id to it.accessToken }
        }

        afterStart { backend ->
            for ((id, token) in tokens) assertEquals(OrderStatus.AWAITING_PAYMENT, backend.order(id, token)?.status, "token $token")
        }
    }

    @Test
    fun `the database holds no token issued to a client`() = runBlocking<Unit> {
        val tokens = afterStart { backend -> listOf(backend.placed().accessToken, backend.placed().accessToken) }

        val row = DriverManager.getConnection(database.jdbcUrl).use { connection ->
            connection.createStatement().use { it.executeQuery("SELECT o::text FROM orders o").use { rows -> rows.next(); rows.getString(1) } }
        }

        for (token in tokens) {
            assertTrue(sha256Hex(token) in row, "the row holds the token's hash")
            assertFalse(token in row, "the row holds token $token")
        }
    }

    @Test
    fun `the database holds no checkout key a client sent`() = runBlocking<Unit> {
        val keys = listOf("checkout-5f0c1e", "checkout-9a7d42")
        afterStart { backend -> keys.forEach { backend.placed(request(key = it)) } }

        val rows = rows()

        assertEquals(2, rows.size)
        for (key in keys) {
            assertTrue(rows.none { key in it }, "a row holds key $key")
            assertTrue(rows.any { sha256Hex(key) in it }, "a row holds the key's hash")
        }
    }

    @Test
    fun `a checkout replayed from a stored row is not taken for its retry, and gets no token for its order`() = runBlocking<Unit> {
        val placed = afterStart { backend -> backend.placed() }
        val (keyHash, fingerprint, body) = sql("SELECT idempotency_key_hash, fingerprint, body FROM orders") {
            it.next()
            Triple(it.getString(1), it.getString(2), FoodJson.decodeFromString(Order.serializer(), it.getString(3)))
        }

        afterStart { backend ->
            for (key in listOf(keyHash, fingerprint, body.id)) {
                val replay = PlaceOrderRequest(key, body.lines.map { RequestedLine(it.itemId, it.quantity) }, body.payer, body.deliveryAddress)
                val answer = backend.place(replay)

                if (answer is PlaceResult.Placed) {
                    assertNotEquals(placed.order.id, answer.order.id, "replayed with $key")
                    assertNull(backend.order(placed.order.id, answer.accessToken), "replayed with $key")
                }
            }
        }
    }

    @Test
    fun `a statement the database never answers fails after the socket timeout`() = runBlocking<Unit> {
        PostgresOrderStore(database).use { store ->
            store.insert(stored)
            val started = System.nanoTime()
            withRowsLocked { release ->
                // Without a socket timeout the update would wait until this lets the lock go, and then succeed.
                val timer = Executors.newSingleThreadScheduledExecutor()
                timer.schedule(Runnable { release() }, 45, TimeUnit.SECONDS)
                try {
                    assertFailsWith<SQLException> { store.update(order.copy(status = OrderStatus.PAID, version = 1)) }
                } finally {
                    timer.shutdownNow()
                }
            }
            val waited = (System.nanoTime() - started) / 1_000_000_000.0
            assertTrue(waited in 29.0..44.0, "waited $waited seconds")
        }
    }

    @Test
    fun `a status change whose caller is cancelled while it runs still reaches memory`() = runBlocking<Unit> {
        afterStart { backend ->
            val placed = backend.placed()
            withRowsLocked { release ->
                coroutineScope {
                    val paying = launch(Dispatchers.Default) { backend.advance(placed.order.id, OrderStatus.PAID) }
                    awaitAStatementWaitingForALock()
                    paying.cancel()
                    release()
                    paying.join()
                }
            }

            assertEquals(OrderStatus.PAID, backend.order(placed.order.id, placed.accessToken)?.status)
            assertEquals(OrderStatus.PREPARING, backend.advance(placed.order.id, OrderStatus.PREPARING)?.status)
        }
        assertEquals(OrderStatus.PREPARING, storedOrders().single().order.status)
    }

    @Test
    fun `a row the server can't read stops the start, and the error names the order and nothing in it`() = runBlocking<Unit> {
        PostgresOrderStore(database).use { it.insert(stored) }
        DriverManager.getConnection(database.jdbcUrl).use { connection ->
            connection.createStatement().use { it.execute("""UPDATE orders SET body = jsonb_set(body, '{payBy}', '"soon"')""") }
        }

        val error = assertFails { storedOrders() }

        val logged = generateSequence(error) { it.cause }.joinToString(" / ") { it.toString() }
        assertTrue("order-1" in logged, logged)
        assertFalse("772123456" in logged || "Ntinda" in logged, logged)
    }

    @Test
    fun `the cap on payment requests counts orders placed before a restart`() = runBlocking<Unit> {
        afterStart { backend -> repeat(InMemoryFoodBackend.MAX_PROMPTS_PER_NUMBER) { backend.placed(request(key = "checkout-$it")) } }

        afterStart { backend ->
            val refused = assertIs<PlaceResult.Rejected>(backend.place(request(key = "after-restart")))
            assertEquals(OrderProblem.Code.TOO_MANY_PROMPTS, refused.problem.code)
        }
    }

    @Test
    fun `a payment request restored after a restart still expires, and the expiry is kept`() = runBlocking<Unit> {
        val placed = afterStart { backend -> backend.placed() }
        now += window

        afterStart { backend ->
            assertEquals(OrderStatus.PAYMENT_EXPIRED, backend.order(placed.order.id, placed.accessToken)?.status)
        }

        assertEquals(OrderStatus.PAYMENT_EXPIRED, storedOrders().single().order.status)
    }
}
