package me.mpairwelauben.food.server

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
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
