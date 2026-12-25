package com.cashu.me.Core

import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteRetryStatus
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FocusedMintQuoteMonitorTest {
    @Test
    fun `checks only displayed invoice immediately and stops after issuance`() = runBlocking {
        val monitor = FocusedMintQuoteMonitor()
        val ids = mutableListOf<String>()
        val intervals = mutableListOf<Long>()
        monitor.monitor("displayed", refresh = { id ->
            assertTrue(monitor.isActive)
            ids += id
            quote(PaymentMethodKind.Bolt11, paid = 21, issued = if (ids.size == 1) 0 else 21)
        }, sleep = { intervals += it })

        assertEquals(listOf("displayed", "displayed"), ids)
        assertEquals(listOf(5_000L), intervals)
        assertFalse(monitor.isActive)
    }

    @Test
    fun `previously paid reusable offer keeps checking for later payments`() = runBlocking {
        val monitor = FocusedMintQuoteMonitor()
        var checks = 0
        val intervals = mutableListOf<Long>()
        try {
            monitor.monitor("displayed", refresh = {
                checks++
                val amount = if (checks == 1) 10L else 31L
                quote(PaymentMethodKind.Bolt12, paid = amount, issued = amount)
            }, sleep = {
                intervals += it
                if (intervals.size == 2) throw CancellationException()
            })
        } catch (_: CancellationException) {
            // The screen closes after observing the second payment.
        }
        assertEquals(2, checks)
        assertEquals(listOf(5_000L, 6_000L), intervals)
        assertFalse(monitor.isActive)
    }

    @Test
    fun `cancellation releases focus and reopening checks immediately`() = runBlocking {
        val monitor = FocusedMintQuoteMonitor()
        val sleeping = CompletableDeferred<Unit>()
        val ids = mutableListOf<String>()
        val job = launch {
            monitor.monitor("first", refresh = { id ->
                ids += id
                null // Missing or temporarily unavailable quotes keep retrying.
            }, sleep = {
                sleeping.complete(Unit)
                awaitCancellation()
            })
        }
        withTimeout(2_000) { sleeping.await() }
        assertTrue(monitor.isActive)
        job.cancelAndJoin()
        assertFalse(monitor.isActive)

        monitor.monitor("second", refresh = { id ->
            ids += id
            quote(PaymentMethodKind.Bolt11, paid = 21, issued = 21)
        }, sleep = { fail("Settled invoice must stop") })
        assertEquals(listOf("first", "second"), ids)
        assertFalse(monitor.isActive)
    }

    @Test
    fun `expired unpaid invoice stops but paid unissued invoice keeps retrying`() = runBlocking {
        val monitor = FocusedMintQuoteMonitor()
        monitor.monitor("displayed", refresh = {
            quote(PaymentMethodKind.Bolt11, expiry = 1)
        }, sleep = { fail("Expired unpaid invoice must stop") })

        var checks = 0
        monitor.monitor("displayed", refresh = {
            checks++
            quote(PaymentMethodKind.Bolt11, paid = 21, issued = if (checks == 1) 0 else 21, expiry = 1)
        }, sleep = {})
        assertEquals(2, checks)
    }

    @Test
    fun `onchain deposit keeps checking after expiry`() = runBlocking {
        val monitor = FocusedMintQuoteMonitor()
        var checks = 0
        monitor.monitor("displayed", refresh = {
            checks++
            val amount = if (checks == 1) 0L else 21L
            quote(PaymentMethodKind.Onchain, paid = amount, issued = amount, expiry = 1)
        }, sleep = { assertEquals(30_000L, it) })
        assertEquals(2, checks)
        assertFalse(monitor.isActive)
    }

    @Test
    fun `the poll slows down for an idle quote and not for one that waits to be issued`() {
        val idle = quote(PaymentMethodKind.Bolt12, paid = 5, issued = 5)
        val intervals = generateSequence(FocusedMintQuoteMonitor.pollInterval(idle, null)) {
            FocusedMintQuoteMonitor.pollInterval(idle, it)
        }
        assertEquals((5_000L..15_000L step 1_000L).toList() + 15_000L, intervals.take(12).toList())

        val paid = quote(PaymentMethodKind.Bolt11, paid = 5, expiry = 1)
        assertEquals(5_000L, FocusedMintQuoteMonitor.pollInterval(paid, 15_000L))
        assertEquals(30_000L, FocusedMintQuoteMonitor.pollInterval(quote(PaymentMethodKind.Onchain), 30_000L))
        // An unreachable mint reports no method to go by.
        assertEquals(6_000L, FocusedMintQuoteMonitor.pollInterval(null, 5_000L))
    }

    @Test
    fun `a payment the subscription reports first is issued without waiting for the poll`() = runTest {
        val wallet = FakeWallet(this)
        val changes = MutableSharedFlow<Unit>()
        val updates = mutableListOf<WatchedMintQuote>()
        val screen = launch { wallet.watch(changes).toList(updates) }
        runCurrent()

        wallet.pay(21)
        changes.emit(Unit)
        screen.join()

        assertEquals(0L, currentTime)
        assertEquals(listOf(21L), wallet.issued)
        assertFalse(updates.first().isPaid)
        assertTrue(updates.last().quote.hasSettledPayment)
        assertFalse(updates.last().isIssuing)
    }

    @Test
    fun `a payment the poll finds first is not issued again when the subscription reports it`() = runTest {
        val wallet = FakeWallet(this, PaymentMethodKind.Bolt12)
        val changes = MutableSharedFlow<Unit>()
        val screen = launch { wallet.watch(changes).collect() }
        runCurrent()

        wallet.pay(21)
        advanceTimeBy(5_001)
        assertEquals(listOf(21L), wallet.issued)
        changes.emit(Unit)
        runCurrent()

        assertEquals(3, wallet.checks)
        assertEquals(listOf(21L), wallet.issued)
        screen.cancel()
    }

    @Test
    fun `the poll goes on beside a subscription that is silent, failing or over`() = runTest {
        val broken = listOf<Flow<Unit>>(
            flow { awaitCancellation() },
            flow { throw IOException("socket closed") },
            emptyFlow(),
        )
        for (subscription in broken) {
            val wallet = FakeWallet(this)
            val screen = launch { wallet.watch(subscription).collect() }
            advanceTimeBy(12_000)
            wallet.pay(21)
            screen.join()
            assertEquals(listOf(21L), wallet.issued)
        }
    }

    @Test
    fun `updates that arrive during a check lead to one more check`() = runTest {
        val wallet = FakeWallet(this)
        val changes = MutableSharedFlow<Unit>()
        val mintAnswers = CompletableDeferred<Unit>()
        wallet.beforeCheck = { mintAnswers.await() }
        val screen = launch { wallet.watch(changes).collect() }
        runCurrent()

        repeat(3) { changes.emit(Unit) }
        mintAnswers.complete(Unit)
        runCurrent()

        assertEquals(2, wallet.checks)
        screen.cancel()
    }

    @Test
    fun `an invoice ends unpaid only once its mint says so after it ran out`() = runTest {
        val wallet = FakeWallet(this, expiry = 7)
        // The mint cannot be reached when the invoice runs out.
        wallet.answers = { currentTime < 6_000 || currentTime > 20_000 }

        val updates = wallet.watch().toList()

        assertFalse(updates.last().isPaid)
        // Answered at 0 s and 5 s, unanswered at 11 s and 18 s, then answered.
        assertEquals(26_000L, currentTime)
    }

    @Test
    fun `an invoice paid in time is issued after it ran out`() = runTest {
        val wallet = FakeWallet(this, expiry = 7)
        wallet.failuresBeforeIssuance = 2
        val updates = mutableListOf<WatchedMintQuote>()
        val screen = launch { wallet.watch().toList(updates) }
        advanceTimeBy(4_000)
        wallet.pay(21)
        screen.join()

        assertEquals(listOf(21L), wallet.issued)
        assertTrue(updates.last().quote.hasSettledPayment)
        // Found at 5 s, and tried again after the shortest wait each time.
        assertEquals(15_000L, currentTime)
    }

    @Test
    fun `an offer stays watched through repeated payments`() = runTest {
        val wallet = FakeWallet(this, PaymentMethodKind.Bolt12)
        val updates = mutableListOf<WatchedMintQuote>()
        val screen = launch { wallet.watch().toList(updates) }
        for (amount in listOf(10L, 5L, 5L)) {
            wallet.pay(amount)
            advanceTimeBy(20_000)
        }

        assertEquals(listOf(10L, 5L, 5L), wallet.issued)
        assertEquals(20L, updates.last().quote.amountIssued)
        assertTrue(screen.isActive)
        screen.cancel()
    }

    @Test
    fun `an address paid again while it is being issued is issued in full`() = runTest {
        val wallet = FakeWallet(this, PaymentMethodKind.Onchain)
        wallet.beforeIssuance = { if (wallet.issued.isEmpty()) wallet.pay(500) }
        wallet.pay(1_000)

        val updates = wallet.watch().toList()

        assertEquals(listOf(1_000L, 500L), wallet.issued)
        assertTrue(updates.last().quote.hasSettledPayment)
    }

    @Test
    fun `two watchers of one quote both see it issued once`() = runTest {
        val wallet = FakeWallet(this)
        val updates = List(2) { mutableListOf<WatchedMintQuote>() }
        val screens = updates.map { launch { wallet.watch().toList(it) } }
        runCurrent()
        assertEquals(setOf("displayed"), wallet.monitor.watchedQuoteIds)

        wallet.pay(21)
        screens.joinAll()

        assertEquals(listOf(21L), wallet.issued)
        assertTrue(updates.all { it.last().quote.hasSettledPayment })
        assertFalse(wallet.monitor.isActive)
    }

    @Test
    fun `one watcher leaving does not end the other`() = runTest {
        val wallet = FakeWallet(this)
        val leaving = launch { wallet.watch().collect() }
        val updates = mutableListOf<WatchedMintQuote>()
        val staying = launch { wallet.watch().toList(updates) }
        runCurrent()

        leaving.cancelAndJoin()
        assertEquals(setOf("displayed"), wallet.monitor.watchedQuoteIds)
        wallet.pay(21)
        staying.join()

        assertTrue(updates.last().quote.hasSettledPayment)
    }

    @Test
    fun `a quote issued by someone else ends the watch without waiting for the poll`() = runTest {
        val wallet = FakeWallet(this)
        val updates = mutableListOf<WatchedMintQuote>()
        val screen = launch { wallet.watch().toList(updates) }
        runCurrent()

        wallet.pay(21)
        wallet.reconcile() // A pull to refresh.
        screen.join()

        assertEquals(0L, currentTime)
        assertEquals(2, wallet.checks)
        assertTrue(updates.last().quote.hasSettledPayment)
    }

    @Test
    fun `a sighting is kept through the checks that follow it`() = runTest {
        val wallet = FakeWallet(this, PaymentMethodKind.Onchain)
        val sighting = OnchainPaymentObservation("txid", 1_000, confirmed = false, confirmations = 0)
        val updates = mutableListOf<WatchedMintQuote>()
        val sightings = flow {
            wallet.monitor.publishDeposit(wallet.quote, sighting)
            emit(Unit)
        }
        val screen = launch { wallet.watch(sightings).toList(updates) }
        runCurrent()
        assertEquals(sighting, updates.last().deposit)

        wallet.pay(1_000)
        screen.join()
        assertEquals(sighting, updates.last().deposit)
    }

    /**
     * What the wallet does for a check: ask, issue what is paid, and publish
     * each step. [watch] stands for a screen that shows the quote.
     */
    private inner class FakeWallet(
        scope: TestScope,
        method: PaymentMethodKind = PaymentMethodKind.Bolt11,
        expiry: Long? = null,
    ) {
        val monitor = FocusedMintQuoteMonitor { scope.currentTime }
        var quote = quote(method, expiry = expiry)
        var checks = 0
        val issued = mutableListOf<Long>()
        var failuresBeforeIssuance = 0
        var answers: () -> Boolean = { true }
        var beforeCheck: suspend () -> Unit = {}
        var beforeIssuance: () -> Unit = {}
        private val lane = Mutex()

        fun pay(amount: Long) {
            quote = quote.copy(state = MintQuoteState.Paid, amountPaid = quote.amountPaid + amount)
        }

        fun watch(vararg changes: Flow<Unit>): Flow<WatchedMintQuote> =
            monitor.watch(quote.id, changes.toList(), refresh = { reconcile() })

        suspend fun reconcile(): MintQuoteInfo? = lane.withLock {
            checks++
            beforeCheck()
            if (!answers()) return null
            if (quote.mintableAmount > 0) {
                monitor.publish(quote, MintQuoteRetryStatus(), isIssuing = true)
                val amount = quote.mintableAmount
                beforeIssuance()
                if (failuresBeforeIssuance > 0) {
                    failuresBeforeIssuance--
                } else {
                    issued += amount
                    quote = quote.copy(amountIssued = quote.amountIssued + amount)
                }
            }
            monitor.publish(quote, MintQuoteRetryStatus(), isIssuing = false)
            quote
        }
    }

    private fun quote(
        method: PaymentMethodKind,
        paid: Long = 0,
        issued: Long = 0,
        expiry: Long? = null,
    ) = MintQuoteInfo(
        id = "displayed", request = "request", amount = null, paymentMethod = method,
        state = if (paid > issued) MintQuoteState.Paid else if (paid > 0) MintQuoteState.Issued else MintQuoteState.Pending,
        expiryEpochSeconds = expiry, amountPaid = paid, amountIssued = issued,
    )
}
