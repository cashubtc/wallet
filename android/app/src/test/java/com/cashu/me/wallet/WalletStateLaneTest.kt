package com.cashu.me.wallet

import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Changes to the wallet state from two threads, or around a read that takes its time. */
class WalletStateLaneTest {
    @Test
    fun `a balance refresh does not drop a mint that is added while it is being saved`() = withWallet {
        var adding: Deferred<Unit>? = null
        gateway.onStoredAccountsUsed = {
            if (adding == null) {
                adding = screen.async { manager.addMint(OtherMintUrl) }
                // Until the mint is saved, or for long enough to see that it has to wait.
                runBlocking { withTimeoutOrNull(500) { while (walletStore.loadMints().size < 2) delay(5) } }
            }
        }

        // As startup maintenance does.
        screen.async(Dispatchers.IO) { manager.refreshBalance() }.await()
        checkNotNull(adding).await()

        assertEquals(listOf(MintUrl, OtherMintUrl), walletStore.loadMints().map { it.url })
        assertEquals(listOf(MintUrl, OtherMintUrl), manager.state.value.mints.map { it.url })
    }

    @Test
    fun `a balance read that began before a payment does not undo it`() = withWallet {
        addMint(OtherMintUrl)
        val quote = manager.createMeltQuote("lnbc21n1invoice", preferredMintURL = MintUrl)
        // It has read the first mint and waits for the second.
        val held = HeldCall()
        var reads = 0
        gateway.beforeStoredAccountBalance = { if (++reads == 2) held.invoke() }
        val early = screen.async { manager.refreshBalance() }
        held.awaitEntered()

        manager.meltTokens(quote.id, MintUrl)
        assertEquals(477L, balance)
        held.release()
        early.await()

        assertEquals(477L, balance)
        assertEquals(477L, walletStore.loadMints().first().balance)
    }

    @Test
    fun `a payment held for approval during a history read stays in the list`() = withWallet {
        val held = holdHistoryReads()
        val read = screen.async { manager.loadTransactions(includeRemoteObservations = false) }
        held.awaitEntered()

        manager.savePendingReceiveToken(pending)
        held.release()
        read.await()

        assertEquals(listOf(pending), manager.state.value.pendingReceiveTokens)
    }

    @Test
    fun `a history read that a deletion overtook is not saved`() = withWallet {
        manager.receiveTokens("token")
        assertFalse(walletStore.loadTransactions().isEmpty())
        val held = holdHistoryReads()
        val read = screen.async { manager.loadTransactions(includeRemoteObservations = false) }
        held.awaitEntered()

        manager.deleteWallet()
        held.release()
        read.await()

        assertTrue(walletStore.loadTransactions().isEmpty())
        assertTrue(manager.state.value.transactions.isEmpty())
    }

    private fun WalletManagerHarness.holdHistoryReads() = HeldCall().also { gateway.afterListTransactions = it::invoke }

    private companion object {
        const val OtherMintUrl = "https://second.test"
        val pending = PendingReceiveToken(
            tokenId = PendingReceiveToken.idFor("held"),
            token = "held",
            amount = 25,
            dateEpochMillis = 1,
            mintUrl = MintUrl,
        )
    }
}

class LatestReadTest {
    private val reads = LatestRead()

    @Test
    fun `an older read that ends last is dropped`() {
        val older = reads.begin()
        val newer = reads.begin()

        assertTrue(reads.keep(newer))
        assertFalse(reads.keep(older))
    }

    @Test
    fun `reads that end in order are all kept`() {
        val older = reads.begin()
        val newer = reads.begin()

        assertTrue(reads.keep(older))
        assertTrue(reads.keep(newer))
    }

    @Test
    fun `a read of a wallet that is gone is dropped and the next one is kept`() {
        val gone = reads.begin()
        reads.dropBegun()

        assertFalse(reads.keep(gone))
        assertTrue(reads.keep(reads.begin()))
    }
}
