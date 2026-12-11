package me.mpairwelauben.food.server

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.ResultSet
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.Order
import me.mpairwelauben.food.shared.OrderStore
import me.mpairwelauben.food.shared.StoredOrder

/**
 * Keeps orders in one Postgres table, such as in a Neon database. `body` holds the whole order and is what [load]
 * reads; the other columns repeat fields for queries. `updated_at` and `pay_by` are epoch milliseconds, as in [Order].
 */
class PostgresOrderStore(
    settings: DatabaseSettings,
    socketTimeout: Duration = 30.seconds,
    connectionTimeout: Duration = 5.seconds,
    /** Below [socketTimeout], so that Postgres ends a statement stuck on a lock before the store stops waiting for it. */
    statementTimeout: Duration = 20.seconds,
    private val time: TimeSource = TimeSource.Monotonic,
) : OrderStore, AutoCloseable {
    private val stuckAfter = socketTimeout + connectionTimeout + 10.seconds
    private val callsStarted = ConcurrentHashMap<Any, TimeMark>()

    private val pool = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = settings.jdbcUrl
            username = settings.user
            password = settings.password
            poolName = "orders"
            maximumPoolSize = 4
            // Neon suspends a database after 5 idle minutes and drops its connections. Letting idle connections go
            // lets it sleep, and Hikari tests a connection that sat idle before lending it, so a dropped one is replaced.
            minimumIdle = 0
            idleTimeout = 60_000
            this.connectionTimeout = connectionTimeout.inWholeMilliseconds
            // pgJDBC waits forever for a reply by default, and a call that never returns holds the backend's only lock.
            addDataSourceProperty("socketTimeout", socketTimeout.inWholeSeconds.toString())
            addDataSourceProperty("tcpKeepAlive", "true")
            // A statement the store stopped waiting for could otherwise still commit, unseen by memory.
            connectionInitSql = "SET statement_timeout = ${statementTimeout.inWholeMilliseconds}"
        },
    )

    init {
        // shortcut: the schema is created here. Bring in Flyway or similar when it first changes.
        pool.connection.use { connection ->
            connection.createStatement().use {
                it.execute(
                    """
                    CREATE TABLE IF NOT EXISTS orders (
                        id text PRIMARY KEY,
                        token_hashes text[] NOT NULL,
                        idempotency_key_hash text NOT NULL UNIQUE,
                        fingerprint text NOT NULL,
                        payer text NOT NULL,
                        status text NOT NULL,
                        version integer NOT NULL,
                        updated_at bigint NOT NULL,
                        pay_by bigint,
                        body jsonb NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }
    }

    // shortcut: loads every order ever placed. Load only recent and unfinished ones, and read the rest on demand,
    // once the table outgrows the server's memory.
    override suspend fun load(): List<StoredOrder> = select("")

    override suspend fun find(id: String): StoredOrder? = select("WHERE id = ?", id).singleOrNull()

    override suspend fun findByCheckout(keyHash: String): StoredOrder? = select("WHERE idempotency_key_hash = ?", keyHash).singleOrNull()

    override suspend fun insert(stored: StoredOrder) {
        val order = stored.order
        change(
            """
            INSERT INTO orders (id, token_hashes, idempotency_key_hash, fingerprint, payer, status, version, updated_at, pay_by, body)
            VALUES (?, ?::text[], ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
            """.trimIndent(),
            order.id, stored.tokenHashes.toTypedArray(), stored.idempotencyKeyHash, stored.fingerprint, order.payer,
            order.status.name, order.version, order.updatedAt, order.payBy, FoodJson.encodeToString(Order.serializer(), order),
        )
    }

    override suspend fun addTokenHash(orderId: String, tokenHash: String) {
        val changed = change("UPDATE orders SET token_hashes = array_append(token_hashes, ?::text) WHERE id = ?", tokenHash, orderId)
        check(changed == 1) { "Order $orderId is not stored" }
    }

    override suspend fun update(order: Order) {
        val changed = change(
            "UPDATE orders SET status = ?, version = ?, updated_at = ?, body = ?::jsonb WHERE id = ? AND version = ?",
            order.status.name, order.version, order.updatedAt, FoodJson.encodeToString(Order.serializer(), order),
            order.id, order.version - 1,
        )
        check(changed == 1) { "Order ${order.id} is not stored at version ${order.version - 1}" }
    }

    /** True while a call has run longer than its timeouts allow, which a slow or unreachable database can't cause. */
    fun isStuck(): Boolean = callsStarted.values.any { it.elapsedNow() > stuckAfter }

    override fun close() = pool.close()

    private suspend fun select(where: String, vararg parameters: Any?): List<StoredOrder> = withConnection { connection ->
        connection.prepareStatement("SELECT id, body, token_hashes, idempotency_key_hash, fingerprint FROM orders $where").use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.storedOrder()) } }
        }
    }

    private fun ResultSet.storedOrder(): StoredOrder {
        val id = getString(1)
        val order = try {
            FoodJson.decodeFromString(Order.serializer(), getString(2))
        } catch (ignored: IllegalArgumentException) {
            // The decoder's message quotes the JSON, with the payer's number and address, so it stays out of the logs.
            throw IllegalStateException("Order $id is stored in a form this server can't read")
        }
        val tokenHashes = (getArray(3).array as Array<*>).map { it as String }.toSet()
        return StoredOrder(order, tokenHashes, getString(4), getString(5))
    }

    /** Runs [sql] with [parameters] in order, and returns how many rows it changed. */
    private suspend fun change(sql: String, vararg parameters: Any?): Int = withConnection { connection ->
        connection.prepareStatement(sql).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeUpdate()
        }
    }

    // A statement that started runs to the end and its result reaches the caller, even if the caller was cancelled
    // meanwhile, so cancelling a request doesn't leave memory behind the database. NonCancellable goes outside the switch
    // to IO, because withContext(Dispatchers.IO + NonCancellable) would still drop the result on the way back to a
    // cancelled caller.
    private suspend fun <T> withConnection(block: (Connection) -> T): T = withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            val call = Any()
            callsStarted[call] = time.markNow()
            try {
                pool.connection.use(block)
            } finally {
                callsStarted.remove(call)
            }
        }
    }
}
