package me.mpairwelauben.food.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import me.mpairwelauben.food.shared.Cart
import me.mpairwelauben.food.shared.CartLine
import me.mpairwelauben.food.shared.MenuItem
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

@Entity(tableName = "checkout")
data class CheckoutEntity(@PrimaryKey val id: Int = 0, val key: String)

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

    @Query("SELECT `key` FROM checkout WHERE id = 0")
    abstract suspend fun checkoutKey(): String?

    @Upsert
    abstract suspend fun saveCheckoutKey(checkout: CheckoutEntity)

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
}

@Database(
    entities = [MenuItemEntity::class, MenuMetaEntity::class, CartLineEntity::class, CheckoutEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class FoodDatabase : RoomDatabase() {
    abstract fun food(): FoodDao

    companion object {
        fun create(context: Context): FoodDatabase =
            Room.databaseBuilder(context, FoodDatabase::class.java, "food.db").build()
    }
}
