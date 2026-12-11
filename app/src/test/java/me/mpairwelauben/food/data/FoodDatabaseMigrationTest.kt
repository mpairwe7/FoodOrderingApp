package me.mpairwelauben.food.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upgrades a database written by each released version, with rows in it, and checks the result against the schema
 * Room exported for the new version. Runs on the JVM; the schemas reach the test as assets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FoodDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FoodDatabase::class.java)

    private val name = "migration-test.db"

    private fun SupportSQLiteDatabase.rows(sql: String): List<List<String?>> = query(sql).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add((0 until cursor.columnCount).map { cursor.getString(it) })
        }
    }

    private fun writeVersion1Rows() = helper.createDatabase(name, 1).apply {
        execSQL("INSERT INTO menu_items VALUES ('rolex', 'Rolex', 'Chapati and eggs', 4000, 'Mains', 1, 0)")
        execSQL("INSERT INTO menu_meta VALUES (0, 1700000000000)")
        execSQL("INSERT INTO cart_lines VALUES ('rolex', 'Rolex', 4000, 2, 0)")
        execSQL("INSERT INTO checkout VALUES (0, 'key-1')")
        close()
    }

    @Test
    fun `version 1 to 2 keeps the menu, the cart and the checkout key`() {
        writeVersion1Rows()

        val db = helper.runMigrationsAndValidate(name, 2, true, MIGRATION_1_2)

        assertEquals(listOf(listOf("rolex", "Rolex", "4000", "2", "0")), db.rows("SELECT * FROM cart_lines"))
        assertEquals(listOf(listOf("Rolex", "1700000000000")), db.rows("SELECT name, fetchedAt FROM menu_items, menu_meta"))
        assertEquals(listOf(listOf("key-1", "", "")), db.rows("SELECT `key`, phone, address FROM checkout"), "the key survives, so a paid checkout isn't paid again")
        assertEquals(emptyList(), db.rows("SELECT * FROM orders"))
    }
}
