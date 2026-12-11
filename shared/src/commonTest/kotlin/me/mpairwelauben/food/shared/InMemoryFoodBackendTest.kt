package me.mpairwelauben.food.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class InMemoryFoodBackendTest {
    private var nextId = 0
    private var nextToken = 0
    private var now = 1_000L
    private val window = 300_000L
    private val backend = InMemoryFoodBackend(
        clock = { now },
        newId = { "order-${++nextId}" },
        newToken = { "token-${++nextToken}" },
        paymentWindowMillis = window,
    )

    private fun request(
        key: String = "k1",
        lines: List<Pair<String, Int>> = listOf("rolex" to 2),
        phone: String = "0772123456",
        address: String = "Plot 12, Ntinda, opposite Shell",
        expectedTotal: Ugx? = null,
    ) = PlaceOrderRequest(key, lines.map { (id, qty) -> RequestedLine(id, qty) }, phone, address, expectedTotal)

    private suspend fun placed(request: PlaceOrderRequest = request()) = assertIs<PlaceResult.Placed>(backend.place(request))

    @Test
    fun pricesTheOrderFromTheServerMenu() = runTest {
        val placed = placed(request(lines = listOf("rolex" to 2, "tea" to 1)))
        assertEquals(Ugx(10_500), placed.order.subtotal)
        assertEquals(Pricing.DELIVERY_FEE, placed.order.delivery)
        assertEquals(OrderStatus.AWAITING_PAYMENT, placed.order.status)
        assertEquals("+256772123456", placed.order.payer)
        assertEquals("Plot 12, Ntinda, opposite Shell", placed.order.deliveryAddress)
    }

    @Test
    fun retryWithTheSameKeyReturnsTheFirstOrder() = runTest {
        val first = placed()
        val retry = placed()
        assertTrue(first.created)
        assertFalse(retry.created)
        assertEquals(first.order.id, retry.order.id)
        assertEquals(first.order, backend.order(first.order.id, retry.accessToken), "the retry gets a token that works")
        assertEquals(first.order, backend.order(first.order.id, first.accessToken), "and the first token still works")
    }

    @Test
    fun ordersAreOnlyReadableWithTheirToken() = runTest {
        val placed = placed()
        assertEquals(placed.order, backend.order(placed.order.id, placed.accessToken))
        assertNull(backend.order(placed.order.id, "wrong"))
        assertNull(backend.order(placed.order.id, null))
    }

    @Test
    fun reusingAKeyForADifferentOrderIsRefused() = runTest {
        backend.place(request())
        val otherItems = assertIs<PlaceResult.Rejected>(backend.place(request(lines = listOf("rolex" to 3))))
        val otherAddress = assertIs<PlaceResult.Rejected>(backend.place(request(address = "Kira town, near the market")))
        assertEquals(OrderProblem.Reason.KEY_REUSED, otherItems.problem.reason)
        assertEquals(OrderProblem.Reason.KEY_REUSED, otherAddress.problem.reason)
        assertEquals(OrderProblem.Code.KEY_REUSED, otherItems.problem.code)
    }

    private fun assertRefused(code: OrderProblem.Code, request: PlaceOrderRequest) = runTest {
        val problem = assertIs<PlaceResult.Rejected>(backend.place(request)).problem
        assertEquals(code, problem.code)
        assertEquals(OrderProblem.Reason.INVALID_ORDER, problem.reason)
        assertEquals(0, nextId, "a refused order is never created")
    }

    @Test
    fun aNumberThatIsNotMtnOrAirtelUgandaIsRefusedAsPhone() = assertRefused(OrderProblem.Code.PHONE, request(phone = "0412123456"))

    @Test
    fun aTooShortAddressIsRefusedAsAddress() = assertRefused(OrderProblem.Code.ADDRESS, request(address = "  ab  "))

    @Test
    fun anEmptyCartIsRefusedAsEmptyCart() = assertRefused(OrderProblem.Code.EMPTY_CART, request(lines = emptyList()))

    @Test
    fun aDishListedTwiceIsRefusedAsDuplicateItem() =
        assertRefused(OrderProblem.Code.DUPLICATE_ITEM, request(lines = listOf("rolex" to 1, "rolex" to 2)))

    @Test
    fun aDishNoLongerOnTheMenuIsRefusedAsNotOnMenu() = assertRefused(OrderProblem.Code.NOT_ON_MENU, request(lines = listOf("pizza" to 1)))

    @Test
    fun aDishNoLongerOnTheMenuIsNamedByItsId() = runTest {
        val problem = assertIs<PlaceResult.Rejected>(backend.place(request(lines = listOf("rolex" to 1, "pizza" to 1)))).problem

        assertEquals(OrderProblem.Code.NOT_ON_MENU, problem.code)
        assertEquals("pizza", problem.itemId)
    }

    @Test
    fun aQuantityOutsideTheLimitsIsRefusedAsBadQuantity() = assertRefused(OrderProblem.Code.BAD_QUANTITY, request(lines = listOf("rolex" to 0)))

    @Test
    fun aSoldOutDishIsRefusedWithItsName() = runTest {
        val problem = assertIs<PlaceResult.Rejected>(backend.place(request(lines = listOf("rolex" to 1, "kikomando" to 1)))).problem

        assertEquals(OrderProblem.Code.SOLD_OUT, problem.code)
        assertEquals("Kikomando", problem.itemName)
        assertEquals("kikomando", problem.itemId)
    }

    @Test
    fun ordersOnlyMoveAlongTheAllowedFlow() = runTest {
        val order = placed().order
        assertNull(backend.advance(order.id, OrderStatus.DELIVERED), "can't skip payment and cooking")
        val paid = backend.advance(order.id, OrderStatus.PAID)
        assertEquals(OrderStatus.PAID, paid?.status)
        assertEquals(order.version + 1, paid?.version, "every change bumps the version")
        assertNull(backend.advance(order.id, OrderStatus.PAYMENT_FAILED), "a paid order can't fail payment")
    }

    @Test
    fun anUnapprovedPaymentExpiresWhenReadAfterTheWindow() = runTest {
        val placed = placed()
        now += window - 1
        assertEquals(OrderStatus.AWAITING_PAYMENT, backend.order(placed.order.id, placed.accessToken)?.status)

        now += 1
        assertEquals(OrderStatus.PAYMENT_EXPIRED, backend.order(placed.order.id, placed.accessToken)?.status)
        assertNull(backend.advance(placed.order.id, OrderStatus.PAID), "a payment landing after expiry is refused")
    }

    @Test
    fun theSweeperExpiresOnlyOverduePaymentRequests() = runTest {
        val overdue = placed()
        val paidOrder = placed(request(key = "k2")).order.also { backend.advance(it.id, OrderStatus.PAID) }
        now += window
        val fresh = placed(request(key = "k3"))

        val expired = backend.expireStalePayments()

        assertEquals(listOf(overdue.order.id), expired.map { it.id })
        assertEquals(OrderStatus.PAID, backend.order(paidOrder.id, "token-2")?.status)
        assertEquals(OrderStatus.AWAITING_PAYMENT, backend.order(fresh.order.id, fresh.accessToken)?.status)
    }

    @Test
    fun anUnpaidOrderCanBeCancelledButAPaidOneCannot() = runTest {
        val unpaid = placed()
        val paid = placed(request(key = "k2")).also { backend.advance(it.order.id, OrderStatus.PAID) }

        assertEquals(OrderStatus.CANCELLED, assertIs<CancelResult.Cancelled>(backend.cancel(unpaid.order.id, unpaid.accessToken)).order.status)
        assertEquals(OrderStatus.PAID, assertIs<CancelResult.TooLate>(backend.cancel(paid.order.id, paid.accessToken)).order.status)
        assertEquals(CancelResult.NotFound, backend.cancel(unpaid.order.id, "guessed"))
    }

    @Test
    fun aWatcherSeesItsOrderExpireEvenInALargeSweep() = runTest {
        val first = placed(request(key = "k0"))
        val watched = backend.watch(first.order.id, first.accessToken)!!
        assertNull(backend.watch(first.order.id, "guessed"))
        repeat(70) { placed(request(key = "k${it + 1}", phone = "0772${100_000 + it}")) }

        now += window
        assertEquals(71, backend.expireStalePayments().size, "more changes at once than the old 64-entry buffer held")

        assertEquals(OrderStatus.PAYMENT_EXPIRED, watched.value.status)
    }

    @Test
    fun aNumberGetsOnlyAFewPaymentRequestsPerWindow() = runTest {
        val sent = List(InMemoryFoodBackend.MAX_PROMPTS_PER_NUMBER) { placed(request(key = "k$it")) }

        val refused = assertIs<PlaceResult.Rejected>(backend.place(request(key = "one-too-many")))
        assertEquals(OrderProblem.Reason.INVALID_ORDER, refused.problem.reason)
        assertEquals(OrderProblem.Code.TOO_MANY_PROMPTS, refused.problem.code)
        placed(request(key = "someone-else", phone = "0702123456"))
        placed(request(key = "k0")) // a retry of an accepted checkout still gets its order back

        backend.cancel(sent[0].order.id, sent[0].accessToken)
        backend.advance(sent[1].order.id, OrderStatus.PAID)
        assertIs<PlaceResult.Rejected>(backend.place(request(key = "after-cancel")), "cancelling or paying must not buy another prompt")

        now += window
        placed(request(key = "next-window"))
    }

    @Test
    fun aTotalTheServerNoLongerChargesIsRefusedWithItsPricesAndSendsNoPrompt() = runTest {
        val stale = request(lines = listOf("rolex" to 2, "tea" to 1), expectedTotal = Ugx(12_000))

        val problem = assertIs<PlaceResult.Rejected>(backend.place(stale)).problem

        assertEquals(OrderProblem.Code.PRICE_CHANGED, problem.code)
        assertEquals(OrderProblem.Reason.INVALID_ORDER, problem.reason)
        assertEquals(listOf(OrderLine("rolex", "Rolex", 2, Ugx(4_000)), OrderLine("tea", "African tea", 1, Ugx(2_500))), problem.lines)
        assertEquals(PriceQuote(Ugx(10_500), Pricing.DELIVERY_FEE), problem.quote)
        assertEquals(0, nextId, "no order was created")
    }

    @Test
    fun aRefusedTotalCarriesTheServersQuoteWhenItsDeliveryFeeDiffersFromTheApps() = runTest {
        val backend = InMemoryFoodBackend(
            clock = { now }, newId = { "order-${++nextId}" }, newToken = { "token" }, pricing = { PriceQuote(it, Ugx(3_500)) },
        )

        val problem = assertIs<PlaceResult.Rejected>(backend.place(request(expectedTotal = Pricing.quote(Ugx(8_000)).total))).problem

        assertEquals(PriceQuote(Ugx(8_000), Ugx(3_500)), problem.quote)
        assertEquals(Ugx(11_500), assertIs<PlaceResult.Placed>(backend.place(request(expectedTotal = Ugx(11_500)))).order.total)
    }

    @Test
    fun theTotalIsCheckedBeforeTheCapOnPaymentRequests() = runTest {
        repeat(InMemoryFoodBackend.MAX_PROMPTS_PER_NUMBER) { placed(request(key = "k$it")) }

        val problem = assertIs<PlaceResult.Rejected>(backend.place(request(key = "stale", expectedTotal = Ugx(1)))).problem

        assertEquals(OrderProblem.Code.PRICE_CHANGED, problem.code)
    }

    @Test
    fun aRefusedTotalDoesNotUseUpTheNumbersPaymentRequests() = runTest {
        repeat(InMemoryFoodBackend.MAX_PROMPTS_PER_NUMBER) {
            assertIs<PlaceResult.Rejected>(backend.place(request(key = "stale-$it", expectedTotal = Ugx(1))))
        }

        placed(request(key = "fresh", expectedTotal = Ugx(11_000)))
    }

    @Test
    fun aMatchingTotalOrNoTotalFromAnOlderAppPlacesTheOrder() = runTest {
        assertEquals(Ugx(11_000), placed(request(key = "matching", expectedTotal = Ugx(11_000))).order.total)
        placed(request(key = "older-app", expectedTotal = null))
    }

    @Test
    fun aRetryOfAPlacedOrderReturnsItWhateverTotalItCarries() = runTest {
        val first = placed(request(expectedTotal = Ugx(11_000)))

        val retry = placed(request(expectedTotal = Ugx(1)))

        assertEquals(first.order.id, retry.order.id)
        assertFalse(retry.created)
    }

    @Test
    fun anOrderSaysWhenItsPaymentRequestExpires() = runTest {
        assertEquals(now + window, placed().order.payBy)
    }

    @Test
    fun aDeliveryAddressWithAControlCharacterIsRefusedAsAddress() =
        assertRefused(OrderProblem.Code.ADDRESS, request(address = "Plot 12, Ntinda\u0000"))

    private fun hash(token: String) = "hash-of-$token"

    private fun backendOn(store: OrderStore, pricing: (Ugx) -> PriceQuote = Pricing::quote) = InMemoryFoodBackend(
        clock = { now }, newId = { "order-${++nextId}" }, newToken = { "token-${++nextToken}" }, hashToken = ::hash,
        paymentWindowMillis = window, store = store, pricing = pricing,
    )

    @Test
    fun aBackendWithAStoreNeedsAHashForTokensAndCheckoutKeys() {
        assertFailsWith<IllegalArgumentException> { InMemoryFoodBackend(clock = { now }, newId = { "x" }, newToken = { "t" }, store = FlakyStore()) }
    }

    @Test
    fun aChangeTheStoreCannotSaveIsNotMadeAndARetryMakesItOnce() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)

        store.down = true
        assertFailsWith<IllegalStateException> { backend.place(request()) }
        store.down = false
        val placed = assertIs<PlaceResult.Placed>(backend.place(request()))
        assertTrue(placed.created, "the failed attempt left no order behind for the key")
        store.down = true
        assertFailsWith<IllegalStateException> { backend.place(request()) }
        store.down = false
        val retry = assertIs<PlaceResult.Placed>(backend.place(request()))
        assertEquals(setOf(hash(placed.accessToken), hash(retry.accessToken)), store.saved.getValue(placed.order.id).tokenHashes, "only the saved retry added a token")

        val states = backend.watch(placed.order.id, placed.accessToken)!!
        store.down = true
        assertFailsWith<IllegalStateException> { backend.advance(placed.order.id, OrderStatus.PAID) }
        assertEquals(OrderStatus.AWAITING_PAYMENT, backend.order(placed.order.id, placed.accessToken)?.status)
        assertEquals(OrderStatus.AWAITING_PAYMENT, states.value.status, "trackers never saw the change")
        now += window
        assertFailsWith<IllegalStateException> { backend.order(placed.order.id, placed.accessToken) }

        store.down = false
        val expired = backend.order(placed.order.id, placed.accessToken)!!
        assertEquals(OrderStatus.PAYMENT_EXPIRED, expired.status)
        assertEquals(1, expired.version, "only the change that was saved counts")
        assertEquals(listOf(expired), store.saved.values.map { it.order }, "the store holds what the backend shows")
    }

    @Test
    fun anOrderSavedWhoseReplyWasLostIsPlacedByThatCall() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)

        store.afterNextSave = { error("reply lost") }
        val placed = assertIs<PlaceResult.Placed>(backend.place(request()))

        assertTrue(placed.created)
        assertEquals(placed.order, backend.order(placed.order.id, placed.accessToken))
        assertEquals(listOf(placed.order), store.saved.values.map { it.order })
    }

    @Test
    fun aCheckoutSavedWhoseReplyWasLostIsKnownToTheNextCall() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)
        for (key in listOf("k1", "k2")) {
            store.afterNextSave = { store.down = true; error("reply lost") }
            assertFailsWith<IllegalStateException> { backend.place(request(key = key)) }
            store.down = false
        }

        val retry = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1")))
        val changedCart = assertIs<PlaceResult.Rejected>(backend.place(request(key = "k2", lines = listOf("rolex" to 3))))

        assertFalse(retry.created)
        assertEquals(OrderProblem.Code.KEY_REUSED, changedCart.problem.code)
        assertEquals(2, store.saved.size, "no second order for either checkout")
        assertEquals(retry.order, backend.order(retry.order.id, retry.accessToken))
        assertEquals(OrderStatus.PAID, backend.advance(retry.order.id, OrderStatus.PAID)?.status)
    }

    @Test
    fun aCheckoutThatMayHaveBeenSavedIsLookedUpBeforeAnythingCouldRefuseIt() = runTest {
        val store = FlakyStore()
        var delivery = Ugx(1_000)
        val backend = backendOn(store, pricing = { PriceQuote(it, delivery) })
        val checkout = request(expectedTotal = Ugx(9_000))
        store.afterNextSave = { store.down = true; error("reply lost") }
        assertFailsWith<IllegalStateException> { backend.place(checkout) }
        delivery = Ugx(2_000)

        assertFailsWith<IllegalStateException>("the store can't say yet whether the order exists") { backend.place(checkout) }
        store.down = false
        val retry = assertIs<PlaceResult.Placed>(backend.place(checkout))

        assertFalse(retry.created)
        assertEquals(store.saved.values.single().order, retry.order)
    }

    @Test
    fun aLookupThatFailsAfterAFailedWriteKeepsTheWritesError() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)
        val placed = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1")))

        for (write in listOf<suspend () -> Unit>({ backend.place(request(key = "k2")) }, { backend.advance(placed.order.id, OrderStatus.PAID) })) {
            store.afterNextSave = { store.down = true; error("reply lost") }
            val error = assertFailsWith<IllegalStateException> { write() }
            store.down = false

            assertEquals("reply lost", error.message)
            assertEquals(listOf("store is down"), error.suppressedExceptions.map { it.message })
        }
    }

    @Test
    fun aCallThatFindsItsOwnOrderIsPlacedHoweverTheStoreReadsItBack() = runTest {
        val store = FlakyStore()
        val backend = backendOn(object : OrderStore by store {
            override suspend fun findByCheckout(keyHash: String) =
                store.findByCheckout(keyHash)?.let { it.copy(order = it.order.copy(updatedAt = it.order.updatedAt / 1_000 * 1_000)) }
        })
        now = 1_234
        store.afterNextSave = { error("reply lost") }

        val placed = assertIs<PlaceResult.Placed>(backend.place(request()))

        assertTrue(placed.created)
        assertEquals(setOf(hash(placed.accessToken)), store.saved.values.single().tokenHashes, "no token for a retry")
    }

    @Test
    fun aMoveSavedWhoseReplyWasLostIsTakenFromTheStore() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)
        val placed = assertIs<PlaceResult.Placed>(backend.place(request()))
        val id = placed.order.id
        val states = backend.watch(id, placed.accessToken)!!

        store.afterNextSave = { store.down = true; error("reply lost") }
        assertFailsWith<IllegalStateException> { backend.advance(id, OrderStatus.PAID) }
        store.down = false
        val tooLate = assertIs<CancelResult.TooLate>(backend.cancel(id, placed.accessToken), "the stored payment can't be cancelled")
        assertEquals(OrderStatus.PAID, tooLate.order.status)
        assertEquals(OrderStatus.PAID, states.value.status, "trackers see the stored state")

        store.afterNextSave = { store.down = true; error("reply lost") }
        assertFailsWith<IllegalStateException> { backend.advance(id, OrderStatus.PREPARING) }
        store.down = false
        assertEquals(OrderStatus.PREPARING, backend.advance(id, OrderStatus.PREPARING)?.status, "the retried move finds itself made")
        assertEquals(OrderStatus.OUT_FOR_DELIVERY, backend.advance(id, OrderStatus.OUT_FOR_DELIVERY)?.status)
        assertEquals(listOf(OrderStatus.OUT_FOR_DELIVERY to 3), store.saved.values.map { it.order.status to it.order.version })
    }

    @Test
    fun anOrderTheStoreCannotExpireDoesNotStopTheOthers() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)
        val refused = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1"))).order
        val other = assertIs<PlaceResult.Placed>(backend.place(request(key = "k2"))).order
        store.refused = refused.id
        now += window

        assertFailsWith<IllegalStateException> { backend.expireStalePayments() }

        assertEquals(OrderStatus.PAYMENT_EXPIRED, store.saved.getValue(other.id).order.status)
    }

    @Test
    fun aSweepLetsOtherRequestsInBetweenTheOrdersItExpires() = runTest {
        val writes = mutableMapOf<String, CompletableDeferred<Unit>>()
        val backend = backendOn(object : OrderStore by OrderStore.None {
            override suspend fun update(order: Order) = writes.getOrPut(order.id) { CompletableDeferred() }.await()
        })
        val first = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1"))).order
        val second = assertIs<PlaceResult.Placed>(backend.place(request(key = "k2"))).order
        now += window
        val other = assertIs<PlaceResult.Placed>(backend.place(request(key = "k3")))

        val sweep = async { backend.expireStalePayments() }
        runCurrent()
        val read = async { backend.order(other.order.id, other.accessToken) }
        runCurrent()
        writes.getValue(first.id).complete(Unit)
        runCurrent()

        assertTrue(read.isCompleted, "the read waited for the whole sweep")
        writes.getValue(second.id).complete(Unit)
        assertEquals(listOf(first.id, second.id), sweep.await().map { it.id })
    }

    @Test
    fun aCancelledSweepStopsBeforeTheNextOrder() = runTest {
        val write = CompletableDeferred<Unit>()
        val written = mutableListOf<String>()
        val backend = backendOn(object : OrderStore by OrderStore.None {
            // As in PostgresOrderStore, a write that started finishes even when its caller is cancelled.
            override suspend fun update(order: Order) {
                written += order.id
                withContext(NonCancellable) { write.await() }
            }
        })
        val first = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1"))).order
        backend.place(request(key = "k2"))
        now += window

        val sweep = launch { backend.expireStalePayments() }
        runCurrent()
        sweep.cancel()
        write.complete(Unit)
        sweep.join()

        assertEquals(listOf(first.id), written)
    }

    @Test
    fun aSweepReturnsOnlyTheOrdersThatEndUpExpired() = runTest {
        val store = FlakyStore()
        val backend = backendOn(store)
        val paid = assertIs<PlaceResult.Placed>(backend.place(request(key = "k1"))).order
        val unpaid = assertIs<PlaceResult.Placed>(backend.place(request(key = "k2"))).order
        store.afterNextSave = { store.down = true; error("reply lost") }
        assertFailsWith<IllegalStateException> { backend.advance(paid.id, OrderStatus.PAID) }
        store.down = false
        now += window

        val expired = backend.expireStalePayments()

        assertEquals(listOf(unpaid.id), expired.map { it.id }, "the store shows the first order was paid")
        assertEquals(OrderStatus.PAID, store.saved.getValue(paid.id).order.status)
    }

    private class FlakyStore : OrderStore {
        var down = false

        /** Writes to this order fail, as for a row the database refuses. */
        var refused: String? = null

        /** Runs once, after the next write is saved, to fail it as a lost reply would. */
        var afterNextSave: (() -> Unit)? = null
        val saved = mutableMapOf<String, StoredOrder>()

        private fun write(orderId: String, change: () -> Unit) {
            check(!down && orderId != refused) { "store is down" }
            change()
            afterNextSave?.also { afterNextSave = null }?.invoke()
        }

        override suspend fun load() = saved.values.toList()

        override suspend fun find(id: String): StoredOrder? {
            check(!down) { "store is down" }
            return saved[id]
        }

        override suspend fun findByCheckout(keyHash: String): StoredOrder? {
            check(!down) { "store is down" }
            return saved.values.singleOrNull { it.idempotencyKeyHash == keyHash }
        }

        override suspend fun insert(stored: StoredOrder) = write(stored.order.id) {
            check(saved.values.none { it.idempotencyKeyHash == stored.idempotencyKeyHash }) { "checkout key taken" }
            saved[stored.order.id] = stored
        }

        override suspend fun addTokenHash(orderId: String, tokenHash: String) = write(orderId) {
            saved[orderId] = saved.getValue(orderId).let { it.copy(tokenHashes = it.tokenHashes + tokenHash) }
        }

        override suspend fun update(order: Order) = write(order.id) {
            val old = saved.getValue(order.id)
            check(old.order.version == order.version - 1) { "version ${order.version - 1} is not stored" }
            saved[order.id] = old.copy(order = order)
        }
    }
}
