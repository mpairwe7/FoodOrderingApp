package me.mpairwelauben.food.shared

/** Keeps orders across restarts. The backend writes a change here before anyone can see it. */
interface OrderStore {
    suspend fun load(): List<StoredOrder>

    /** The order as stored, or null. */
    suspend fun find(id: String): StoredOrder?

    /** The order placed by the checkout whose key hashes to [keyHash], as stored, or null. */
    suspend fun findByCheckout(keyHash: String): StoredOrder?

    /** A new order with its token hash and checkout key hash. */
    suspend fun insert(stored: StoredOrder)

    /** The hash of another token issued for an order, by a retry of its checkout. */
    suspend fun addTokenHash(orderId: String, tokenHash: String)

    /** A status change. [Order.version] is one above the stored one, and the store refuses anything else. */
    suspend fun update(order: Order)

    /** Keeps nothing, so orders last as long as the process. */
    object None : OrderStore {
        override suspend fun load() = emptyList<StoredOrder>()
        override suspend fun find(id: String): StoredOrder? = null
        override suspend fun findByCheckout(keyHash: String): StoredOrder? = null
        override suspend fun insert(stored: StoredOrder) {}
        override suspend fun addTokenHash(orderId: String, tokenHash: String) {}
        override suspend fun update(order: Order) {}
    }
}

/**
 * An order with what the backend needs to answer for it after a restart. It holds no token and no checkout key,
 * only their hashes, so a copy of the store can't be replayed into a token.
 */
data class StoredOrder(val order: Order, val tokenHashes: Set<String>, val idempotencyKeyHash: String, val fingerprint: String)
