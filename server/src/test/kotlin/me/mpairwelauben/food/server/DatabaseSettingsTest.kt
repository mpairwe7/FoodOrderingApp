package me.mpairwelauben.food.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DatabaseSettingsTest {
    @Test
    fun `reads a Neon connection string, and keeps channel binding by pgJDBC's name for it`() {
        val settings = DatabaseSettings.parse(
            "postgresql://neondb_owner:npg_AbC123@ep-quiet-sky-a1b2c3d4.eu-central-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require",
        )

        assertEquals(
            DatabaseSettings(
                "jdbc:postgresql://ep-quiet-sky-a1b2c3d4.eu-central-1.aws.neon.tech/neondb?sslmode=require&channelBinding=require",
                "neondb_owner",
                "npg_AbC123",
            ),
            settings,
        )
    }

    @Test
    fun `keeps a port and decodes a percent-encoded user and password`() {
        val settings = DatabaseSettings.parse("postgres://app%40shop:p%40ss%3Aw+rd%2F1@db.example.com:6543/orders")

        assertEquals(DatabaseSettings("jdbc:postgresql://db.example.com:6543/orders", "app@shop", "p@ss:w+rd/1"), settings)
    }

    @Test
    fun `takes a pgJDBC URL as it is`() {
        val url = "jdbc:postgresql://localhost:5432/orders?user=app&password=secret"

        assertEquals(DatabaseSettings(url, null, null), DatabaseSettings.parse(url))
    }

    @Test
    fun `a URL it can't read is refused without repeating the password`() {
        val notPostgres = assertFailsWith<IllegalArgumentException> { DatabaseSettings.parse("mysql://app:secret@db.example.com/orders") }
        val malformed = assertFailsWith<IllegalArgumentException> { DatabaseSettings.parse("postgresql://app:sec ret@db.example.com/orders") }

        assertFalse("secret" in notPostgres.message.orEmpty())
        assertFalse("sec ret" in malformed.message.orEmpty() || "sec ret" in malformed.cause?.message.orEmpty())
        assertFalse("secret" in DatabaseSettings("jdbc:postgresql://db/orders", "app", "secret").toString())
        assertFalse("secret" in DatabaseSettings.parse("jdbc:postgresql://db/orders?user=app&password=secret&sslpassword=secret2").toString())
    }
}
