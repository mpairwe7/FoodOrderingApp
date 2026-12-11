package me.mpairwelauben.food.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.Ugx
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upgrades a database written by each earlier version, with rows in it, and checks the result against the schema
 * Room exported for the new version. It runs on the JVM, and the schemas reach the test as assets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FoodDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FoodDatabase::class.java)

    /** The app's own file name, so [FoodDatabase.create] opens what the helper wrote. */
    private val name = "food.db"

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

    private fun writeVersion2Rows() = helper.createDatabase(name, 2).apply {
        execSQL("INSERT INTO checkout VALUES (0, 'key-2', '0772123456', 'Plot 12, Ntinda')")
        execSQL("INSERT INTO orders VALUES ('order-1', 'token-1', 'PREPARING', 11000, 1700000000000, 2)")
        close()
    }

    private fun openAsTheAppDoes(check: suspend (FoodDao) -> Unit) = runTest {
        val db = FoodDatabase.create(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            check(db.food())
        } finally {
            db.close()
        }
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

    @Test
    fun `version 2 to 3 keeps saved orders, with no lines and not refused`() {
        writeVersion2Rows()

        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_2_3)

        assertEquals(
            listOf(listOf("order-1", "token-1", "PREPARING", "11000", "1700000000000", "2", "[]", "0")),
            db.rows("SELECT id, accessToken, status, total, placedAt, version, lines, refused FROM orders"),
        )
        assertEquals(listOf(listOf("key-2", "0772123456", "Plot 12, Ntinda")), db.rows("SELECT `key`, phone, address FROM checkout"))
    }

    @Test
    fun `version 1 to 3 in one go keeps the cart and the checkout key`() {
        writeVersion1Rows()

        val db = helper.runMigrationsAndValidate(name, 3, true, MIGRATION_1_2, MIGRATION_2_3)

        assertEquals(listOf(listOf("rolex", "2")), db.rows("SELECT itemId, quantity FROM cart_lines"))
        assertEquals(listOf(listOf("key-1")), db.rows("SELECT `key` FROM checkout"))
    }

    @Test
    fun `the app opens a version 1 database with its cart and checkout key`() {
        writeVersion1Rows()

        openAsTheAppDoes { dao ->
            assertEquals(listOf(CartLineEntity("rolex", "Rolex", 4_000, 2, 0)), dao.cartLines())
            assertEquals(CheckoutEntity(key = "key-1"), dao.checkout())
        }
    }

    @Test
    fun `the app reads an order saved before version 3, and keeps the lines and refusal of new ones`() {
        writeVersion2Rows()
        val rolex = listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000)))

        openAsTheAppDoes { dao ->
            assertEquals(OrderEntity("order-1", "token-1", OrderStatus.PREPARING, 11_000, 1_700_000_000_000, 2), dao.order("order-1"))

            dao.saveOrder(OrderEntity("order-2", "token-2", OrderStatus.AWAITING_PAYMENT, 11_000, 1_800_000_000_000, 0, rolex))
            dao.saveOrder(OrderEntity("order-2", "token-2", OrderStatus.PAID, 11_000, 1_800_000_000_000, 1))
            assertEquals(1, dao.markRefused("order-2"))
            assertEquals(0, dao.markRefused("never-saved"))

            val saved = dao.order("order-2")
            assertEquals(rolex, saved?.lines, "a status update doesn't touch the lines")
            assertEquals(OrderStatus.PAID, saved?.status)
            assertEquals(true, saved?.refused)
        }
    }
}
