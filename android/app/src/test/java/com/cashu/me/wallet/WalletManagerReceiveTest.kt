package com.cashu.me.wallet

import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.nostr.NPCQuote
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fake gateway credits 25 for every token it redeems. */
class WalletManagerReceiveTest {
    @Test
    fun `a receive whose screen closes still credits the wallet once`() = withWallet {
        val receives = leaveDuring({ beforeReceive = it }) { receiveTokens("token") }

        awaitState { balance == 525L && transactions.any { it.token == "token" } }
        assertEquals(1, receives.get())
    }

    @Test
    fun `a reopened review waits for the redemption already running`() = withWallet {
        val held = HeldCall()
        gateway.beforeReceive = held::invoke
        val closed = screen.launch { manager.receiveTokens("token") }
        held.awaitEntered()
        closed.cancelAndJoin()

        val reopened = screen.async { manager.receiveTokens("token") }
        settle()
        held.release()

        assertEquals(25L, reopened.await())
        assertEquals(1, held.calls.get())
        assertEquals(525L, balance)
    }

    @Test
    fun `a receive that fails with nobody waiting is logged and can be tried again`() = withWallet {
        val held = HeldCall()
        gateway.beforeReceive = {
            held.invoke()
            throw IOException("offline")
        }
        val closed = screen.launch { manager.receiveTokens("token") }
        held.awaitEntered()
        closed.cancelAndJoin()
        held.release()
        eventually { loggedErrors.any { "Wallet operation failed" in it } }

        gateway.beforeReceive = {}
        assertEquals(25L, manager.receiveTokens("token"))
        assertEquals(525L, balance)
    }

    @Test
    fun `a request payment is recorded on its request when the listener stops`() = withWallet {
        val request = cashuRequestStore.createNew(amount = 25, unit = "sat", mints = listOf(MintUrl), encoded = "request")

        val receives = leaveDuring({ beforeReceive = it }) {
            receiveCashuRequestPayment("token", request.id, processedId = "event")
        }

        eventually { "event" in walletStore.loadProcessedCashuRequests() }
        eventually { cashuRequestStore.request(request.id)!!.receivedPayments.isNotEmpty() }
        val payment = cashuRequestStore.request(request.id)!!.receivedPayments.single()
        assertEquals("event" to 25L, payment.transactionId to payment.amount)
        // The relay delivers the event again; it must neither redeem nor count twice.
        assertEquals(0L, manager.receiveCashuRequestPayment("token", request.id, processedId = "event"))
        assertEquals(1, cashuRequestStore.request(request.id)!!.receivedPayments.size)
        assertEquals(1, receives.get())
    }

    /** A held payment is claimed by hand while the relay delivers the same token under another event id. */
    @Test
    fun `one token claimed twice at once is one payment on its request`() = withWallet {
        val request = cashuRequestStore.createNew(amount = 25, unit = "sat", mints = listOf(MintUrl), encoded = "request")
        val held = HeldCall()
        gateway.beforeReceive = held::invoke
        val first = screen.async { manager.receiveCashuRequestPayment("token", request.id, processedId = "event") }
        held.awaitEntered()
        val second = screen.async { manager.receiveCashuRequestPayment("token", request.id, processedId = "again") }
        settle()
        held.release()

        assertEquals(listOf(25L, 25L), listOf(first.await(), second.await()))
        assertEquals(1, held.calls.get())
        assertEquals(listOf("again", "event"), walletStore.loadProcessedCashuRequests())
        assertEquals(1, cashuRequestStore.request(request.id)!!.receivedPayments.size)
    }

    @Test
    fun `an approved token leaves the pending list after its sheet closed`() = withWallet {
        val request = cashuRequestStore.createNew(amount = 25, unit = "sat", mints = listOf(MintUrl), encoded = "request")
        val pending = PendingReceiveToken(
            tokenId = PendingReceiveToken.idFor("token"),
            token = "token",
            amount = 25,
            dateEpochMillis = 1,
            mintUrl = MintUrl,
            cashuRequestId = request.id,
            processedId = "event",
        )
        manager.savePendingReceiveToken(pending)

        val receives = leaveDuring({ beforeReceive = it }) { claimPendingReceiveToken(pending) }

        awaitState { balance == 525L && pendingReceiveTokens.isEmpty() }
        assertEquals(1, cashuRequestStore.request(request.id)!!.receivedPayments.size)
        assertEquals(1, receives.get())
    }

    @Test
    fun `a tapped payment is received after the reader stopped waiting`() = withWallet {
        val receives = leaveDuring({ beforeReceive = it }) { receiveNfcCashuRequestPayment("token", "nfc:1") }

        awaitState { balance == 525L }
        assertEquals(listOf("nfc:1"), walletStore.loadProcessedCashuRequests())
        assertEquals(1, receives.get())
    }

    @Test
    fun `a paid invoice is issued after its screen closed`() = withWallet {
        val received = CopyOnWriteArrayList<ReceivedPaymentEvent>()
        screen.launch { manager.receivedPayments.collect(received::add) }
        val quote = paidQuote(40)

        val issues = leaveDuring({ beforeMintTokens = it }) {
            refreshPendingMintQuote(quote, confirmationOwner = ReceiveConfirmationOwner.InFlow)
        }

        awaitState { balance == 540L && transactions.any { it.quoteId == quote } }
        eventually { received.map { it.amount } == listOf(40L) }
        assertEquals(1, issues.get())
    }

    @Test
    fun `reopening the invoice while it is being issued does not issue it twice`() = withWallet {
        val quote = paidQuote(40)
        val held = HeldCall()
        gateway.beforeMintTokens = held::invoke
        val closed = screen.launch {
            manager.refreshPendingMintQuote(quote, confirmationOwner = ReceiveConfirmationOwner.InFlow)
        }
        held.awaitEntered()
        closed.cancelAndJoin()

        val reopened = screen.async {
            manager.refreshPendingMintQuote(quote, confirmationOwner = ReceiveConfirmationOwner.InFlow)
        }
        settle()
        held.release()

        assertTrue(reopened.await().hasSettledPayment)
        assertEquals(540L, balance)
        assertEquals(1, held.calls.get())
    }

    @Test
    fun `a pull to refresh issues every paid invoice after its screen closed`() = withWallet {
        paidQuote(40)
        paidQuote(2)

        val issues = leaveDuring({ beforeMintTokens = it }) { syncPendingMintQuotes(force = true) }

        awaitState { balance == 542L }
        assertEquals(2, issues.get())
    }

    @Test
    fun `a sweep leaves the remaining invoices when the wallet is being deleted`() = withWallet {
        paidQuote(40)
        paidQuote(2)
        val held = HeldCall()
        gateway.beforeMintTokens = held::invoke
        val sweep = screen.async { manager.syncPendingMintQuotes(force = true) }
        held.awaitEntered()

        val deletion = screen.async { manager.deleteWallet() }
        settle()
        held.release()

        assertEquals(1, sweep.await())
        deletion.await()
        assertEquals(1, held.calls.get())
    }

    @Test
    fun `an address payment is claimed after its caller stopped`() = withWallet {
        val quote = NPCQuote(
            id = "npc",
            amount = 30,
            mintUrl = MintUrl,
            state = "PAID",
            locked = false,
            createdAtEpochSeconds = 1,
            paidAtEpochSeconds = 2,
        )

        val claims = leaveDuring({ beforeNPCMint = it }) { claimNPCQuote(quote, null) }

        awaitState { balance == 530L }
        assertTrue(manager.isNPCQuoteProcessed("npc"))
        assertEquals(1, claims.get())
    }

    @Test
    fun `recovering a deposit finishes after its screen closed`() = withWallet {
        val recoveries = leaveDuring({ hold ->
            beforeDepositRecovery = {
                hold()
                setBalance(MintUrl, 521)
            }
        }) {
            recoverDeposit(DepositRecoveryRequest(MintUrl, "deposit", PaymentMethodKind.Bolt11))
        }

        awaitState { balance == 521L }
        assertEquals(1, recoveries.get())
    }

    /** An invoice someone has paid and the wallet has not issued yet. */
    private suspend fun WalletManagerHarness.paidQuote(amount: Long): String =
        manager.createMintQuote(amount, PaymentMethodKind.Bolt11).id.also(gateway::markMintQuotePaid)
}
