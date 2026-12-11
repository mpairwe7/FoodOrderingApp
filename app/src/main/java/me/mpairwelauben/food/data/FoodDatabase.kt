package me.mpairwelauben.food.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.CartLine
import me.mpairwelauben.food.shared.FoodJson
import me.mpairwelauben.food.shared.MenuItem
import me.mpairwelauben.food.shared.OrderLine
import me.mpairwelauben.food.shared.OrderStatus
import me.mpairwelauben.food.shared.Ugx

@Entity(tableName = "menu_items")
data class MenuItemEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val price: Long,
    val category: String,
    val available: Boolean,
    val position: Int,
)

@Entity(tableName = "menu_meta")
data class MenuMetaEntity(@PrimaryKey val id: Int = 0, val fetchedAt: Long)

@Entity(tableName = "cart_lines")
data class CartLineEntity(
    @PrimaryKey val itemId: String,
    val name: String,
    val unitPrice: Long,
    val quantity: Int,
    val position: Int,
)

/** The checkout in progress (its idempotency key) and the payer details to suggest next time. One row, id 0. */
@Entity(tableName = "checkout")
data class CheckoutEntity(
    @PrimaryKey val id: Int = 0,
    val key: String,
    @ColumnInfo(defaultValue = "") val phone: String = "",
    @ColumnInfo(defaultValue = "") val address: String = "",
)

/** Orders placed from this phone. One still in progress can be reopened, and every one is listed as a receipt. */
@Entity(tableName = "orders")
data class OrderEntity(
    @PrimaryKey val id: String,
    val accessToken: String,
    val status: OrderStatus,
    val total: Long,
    val placedAt: Long,
    /** The server's version of [status]. Replies can arrive out of order, so an older one never overwrites a newer one. */
    val version: Int,
    /** As the server priced them. Empty for an order saved before version 3 of the database. */
    @ColumnInfo(defaultValue = "[]") val lines: List<OrderLine> = emptyList(),
    /** The server no longer knows this order. The row stays, because it may have been paid for. */
    @ColumnInfo(defaultValue = "0") val refused: Boolean = false,
)

class Converters {
    @TypeConverter
    fun linesToJson(lines: List<OrderLine>): String = FoodJson.encodeToString(ListSerializer(OrderLine.serializer()), lines)

    @TypeConverter
    fun linesFromJson(json: String): List<OrderLine> = FoodJson.decodeFromString(ListSerializer(OrderLine.serializer()), json)
}

fun MenuItemEntity.toItem() = MenuItem(id, name, description, Ugx(price), category, available)
fun MenuItem.toEntity(position: Int) = MenuItemEntity(id, name, description, price.shillings, category, available, position)
fun List<CartLineEntity>.toCart() = Cart(map { CartLine(it.itemId, it.name, Ugx(it.unitPrice), it.quantity) })

@Dao
abstract class FoodDao {
    @Query("SELECT * FROM menu_items ORDER BY position")
    abstract fun observeMenu(): Flow<List<MenuItemEntity>>

    @Query("SELECT fetchedAt FROM menu_meta WHERE id = 0")
    abstract fun observeFetchedAt(): Flow<Long?>

    @Query("DELETE FROM menu_items")
    abstract suspend fun clearMenu()

    @Insert
    abstract suspend fun insertMenu(items: List<MenuItemEntity>)

    @Upsert
    abstract suspend fun saveMenuMeta(meta: MenuMetaEntity)

    @Query("SELECT * FROM cart_lines ORDER BY position")
    abstract fun observeCart(): Flow<List<CartLineEntity>>

    @Query("SELECT * FROM cart_lines ORDER BY position")
    abstract suspend fun cartLines(): List<CartLineEntity>

    @Query("DELETE FROM cart_lines")
    abstract suspend fun clearCart()

    @Insert
    abstract suspend fun insertCart(lines: List<CartLineEntity>)

    @Query("SELECT * FROM checkout WHERE id = 0")
    abstract suspend fun checkout(): CheckoutEntity?

    @Upsert
    abstract suspend fun saveCheckout(checkout: CheckoutEntity)

    @Query("SELECT * FROM orders ORDER BY placedAt DESC")
    abstract fun observeOrders(): Flow<List<OrderEntity>>

    @Upsert
    abstract suspend fun upsertOrder(order: OrderEntity)

    @Query("UPDATE orders SET status = :status, version = :version WHERE id = :id AND version < :version")
    abstract suspend fun updateOrderStatus(id: String, status: OrderStatus, version: Int)

    @Query("SELECT * FROM orders WHERE id = :id")
    abstract suspend fun order(id: String): OrderEntity?

    /** Returns the number of rows changed. It is 0 when the order was never saved. */
    @Query("UPDATE orders SET refused = 1 WHERE id = :id")
    abstract suspend fun markRefused(id: String): Int

    /** Saves the server's copy of an order: adds it if no earlier save succeeded, otherwise moves its status forward. */
    @Transaction
    open suspend fun saveOrder(order: OrderEntity) {
        if (order(order.id) == null) upsertOrder(order) else updateOrderStatus(order.id, order.status, order.version)
    }

    /** Swaps in a freshly downloaded menu in one step, so the screen never shows a half-written list. */
    @Transaction
    open suspend fun replaceMenu(items: List<MenuItem>, fetchedAt: Long) {
        clearMenu()
        insertMenu(items.mapIndexed { index, item -> item.toEntity(index) })
        saveMenuMeta(MenuMetaEntity(fetchedAt = fetchedAt))
    }

    /** Applies a pure [Cart] change and saves the result. The cart is a few lines, so rewriting it is cheap. */
    @Transaction
    open suspend fun updateCart(change: (Cart) -> Cart) {
        val updated = change(cartLines().toCart())
        clearCart()
        insertCart(updated.lines.mapIndexed { index, line ->
            CartLineEntity(line.itemId, line.name, line.unitPrice.shillings, line.quantity, index)
        })
    }

    /**
     * Empties the cart and replaces the checkout key in one step. Done apart, a failure between the two leaves the
     * old items with a new key, so paying again makes a second order, or an empty cart with the old key, so the
     * same cart rebuilt later brings back the old order.
     */
    @Transaction
    open suspend fun finishCheckout(newKey: () -> String) {
        clearCart()
        updateCheckout(newKey) { it.copy(key = newKey()) }
    }

    /** Changes the checkout row without losing the fields [change] leaves alone. */
    @Transaction
    open suspend fun updateCheckout(newKey: () -> String, change: (CheckoutEntity) -> CheckoutEntity) {
        saveCheckout(change(checkout() ?: CheckoutEntity(key = newKey())))
    }
}

/** Version 2 remembers payer details and the orders placed from this phone. */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `checkout` ADD COLUMN `phone` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `checkout` ADD COLUMN `address` TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `orders` (`id` TEXT NOT NULL, `accessToken` TEXT NOT NULL, " +
                "`status` TEXT NOT NULL, `total` INTEGER NOT NULL, `placedAt` INTEGER NOT NULL, `version` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))",
        )
    }
}

/** Version 3 keeps each order's lines for its receipt, and remembers an order the server refused across restarts. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `orders` ADD COLUMN `lines` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE `orders` ADD COLUMN `refused` INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(
    entities = [MenuItemEntity::class, MenuMetaEntity::class, CartLineEntity::class, CheckoutEntity::class, OrderEntity::class],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class FoodDatabase : RoomDatabase() {
    abstract fun food(): FoodDao

    companion object {
        fun create(context: Context): FoodDatabase =
            Room.databaseBuilder(context, FoodDatabase::class.java, "food.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
    }
}
