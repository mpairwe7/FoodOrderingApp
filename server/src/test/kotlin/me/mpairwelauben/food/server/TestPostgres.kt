package me.mpairwelauben.food.server

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

/** One real Postgres for the test run, started on first use, with a fresh database for each test. */
object TestPostgres {
    private val postgres by lazy { EmbeddedPostgres.start() }
    private val databases = AtomicInteger()

    fun newDatabase(): DatabaseSettings {
        val name = "test_${databases.incrementAndGet()}"
        postgres.postgresDatabase.connection.use { connection -> connection.createStatement().use { it.execute("CREATE DATABASE $name") } }
        return DatabaseSettings.parse(postgres.getJdbcUrl("postgres", name))
    }
}

fun <T> DatabaseSettings.sql(query: String, read: (java.sql.ResultSet) -> T): T = DriverManager.getConnection(jdbcUrl).use { connection ->
    connection.createStatement().use { statement -> statement.executeQuery(query).use(read) }
}

/** Holds every order row locked from another connection while [block] runs, so a statement that changes one waits. */
suspend fun <T> DatabaseSettings.withRowsLocked(block: suspend (release: () -> Unit) -> T): T = DriverManager.getConnection(jdbcUrl).use { locker ->
    locker.autoCommit = false
    locker.createStatement().use { it.execute("SELECT 1 FROM orders FOR UPDATE") }
    try {
        block(locker::rollback)
    } finally {
        locker.rollback()
    }
}

fun DatabaseSettings.awaitAStatementWaitingForALock() {
    val deadline = System.nanoTime() + 10_000_000_000
    val waiting = "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'"
    while (sql(waiting) { it.next(); it.getInt(1) } == 0) {
        check(System.nanoTime() < deadline) { "no statement waited for the lock" }
        Thread.sleep(10)
    }
}
