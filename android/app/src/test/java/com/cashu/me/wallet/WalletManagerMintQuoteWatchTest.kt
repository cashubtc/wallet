package com.cashu.me.wallet

import com.cashu.me.model.MintQuoteRetryState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The watch as the wallet runs it: the rules of the watch itself are in [FocusedMintQuoteMonitorTest]. */
class WalletManagerMintQuoteWatchTest {
    @Test
    fun `a payment is issued although the screen closed as it arrived`() = withWallet {
        val received = receipts()
        val quote = manager.createMintQuote(40, PaymentMethodKind.Bolt11)
        val held = HeldCall()
        gateway.beforeMintTokens = held::invoke
        val screen = open(quote.id)
        gateway.markMintQuotePaid(quote.id)
        held.awaitEntered()

        screen.cancelAndJoin()
        held.release()

        awaitState { balance == 540L && transactions.any { it.quoteId == quote.id } }
        eventually { received.map { it.amount } == listOf(40L) }
        assertEquals(1, held.calls.get())
    }

    @Test
    fun `two screens and a pull to refresh issue one payment once`() = withWallet {
        val received = receipts()
        val quote = manager.createMintQuote(40, PaymentMethodKind.Bolt11)
        val issues = AtomicInteger()
        gateway.beforeMintTokens = { issues.incrementAndGet() }
        val updates = List(2) { CopyOnWriteArrayList<WatchedMintQuote>() }
        val screens = updates.map { open(quote.id, it) }

        gateway.markMintQuotePaid(quote.id)
        manager.syncPendingMintQuotes(force = true)
        screens.joinAll()

        awaitState { balance == 540L }
        settle()
        assertEquals(1, issues.get())
        assertEquals(listOf(40L), received.map { it.amount })
        assertTrue(updates.all { it.last().quote.hasSettledPayment })
    }

    /** An invoice that is up for minutes must not keep the wallet's other payments waiting. */
    @Test
    fun `a sweep goes on for the quotes that are not on screen`() = withWallet {
        val onScreen = manager.createMintQuote(40, PaymentMethodKind.Bolt11).id
        val other = manager.createMintQuote(2, PaymentMethodKind.Bolt11).id
        val screen = open(onScreen)
        val checkedByItsScreen = walletStore.loadMintQuoteSchedules().getValue(onScreen)
        gateway.markMintQuotePaid(other)

        assertEquals(1, manager.syncPendingMintQuotes(force = false))

        assertEquals(502L, balance)
        assertEquals(checkedByItsScreen, walletStore.loadMintQuoteSchedules()[onScreen])
        assertTrue(screen.isActive)
        screen.cancel()
    }

    @Test
    fun `a payment that cannot be issued yet keeps its screen and says so`() = withWallet {
        val quote = manager.createMintQuote(40, PaymentMethodKind.Bolt11)
        gateway.beforeMintTokens = { error("The mint is busy.") }
        val updates = CopyOnWriteArrayList<WatchedMintQuote>()
        val screen = open(quote.id, updates)
        gateway.markMintQuotePaid(quote.id)

        eventually { updates.lastOrNull()?.retryStatus?.state == MintQuoteRetryState.RetryScheduled }
        assertTrue(updates.last().isPaid)
        assertTrue(screen.isActive)

        // The Retry Now button.
        gateway.beforeMintTokens = {}
        manager.refreshPendingMintQuote(quote.id, ReceiveConfirmationOwner.InFlow, force = true)
        screen.join()
        assertTrue(updates.last().quote.hasSettledPayment)
        assertEquals(540L, balance)
    }

    /** The wallet pays a top-up itself, so nobody sent the user anything. */
    @Test
    fun `a watched top-up is issued without a receipt`() = withWallet {
        val received = receipts()
        val quote = manager.createMintQuote(40, PaymentMethodKind.Bolt11)
        val sheet = open(quote.id, confirmationOwner = null)
        gateway.markMintQuotePaid(quote.id)
        sheet.join()
        settle()

        assertEquals(540L, balance)
        assertTrue(received.isEmpty())
    }

    private suspend fun WalletManagerHarness.open(
        quoteId: String,
        updates: MutableList<WatchedMintQuote> = CopyOnWriteArrayList(),
        confirmationOwner: ReceiveConfirmationOwner? = ReceiveConfirmationOwner.InFlow,
    ): Job {
        val opened = screen.launch { manager.watchMintQuote(quoteId, confirmationOwner).toList(updates) }
        settle()
        return opened
    }

    private fun WalletManagerHarness.receipts() = CopyOnWriteArrayList<ReceivedPaymentEvent>()
        .also { screen.launch { manager.receivedPayments.collect(it::add) } }
}
