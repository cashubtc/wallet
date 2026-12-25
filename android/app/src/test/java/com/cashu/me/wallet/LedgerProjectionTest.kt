package com.cashu.me.wallet

import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerProjectionTest {
    @Test
    fun `an account that cannot be read keeps the balance it had`() = withArea {
        hold(OtherMintUrl, 100)
        ledger.refreshBalance()
        assertEquals(600L, state.balance)
        gateway.setBalance(MintUrl, 400)
        var reads = 0
        gateway.beforeStoredAccountBalance = { check(++reads != 2) { "The second account cannot be read." } }

        ledger.refreshBalance()

        assertEquals(listOf(400L, 100L), state.mints.map { it.balance })
        // A total made up of old and new balances was never true.
        assertEquals(600L, state.balance)
        assertEquals(listOf(400L, 100L), walletStore.loadMints().map { it.balance })
    }

    @Test
    fun `a deposit sighting that a later history read overtook is still shown`() = withArea {
        val quote = gateway.createMintQuote(21, PaymentMethodKind.Onchain, MintUrl)
        onchainSighting = OnchainPaymentObservation("txid", 21, confirmed = true, confirmations = 1)
        val held = HeldCall()
        gateway.afterListTransactions = held::invoke
        val sighting = scope.async { ledger.refreshOnchainDepositObservations() }
        held.awaitEntered()

        gateway.afterListTransactions = {}
        ledger.loadTransactions(includeRemoteObservations = false)
        assertTrue(state.transactions.none { it.preimage == "txid" })
        held.release()

        assertEquals(setOf(quote.id), sighting.await().keys)
        assertEquals("txid", state.transactions.single { it.quoteId == quote.id }.preimage)
    }

    @Test
    fun `the stored copy is shown before the wallet database is open`() = withArea {
        ledger.refreshBalance()
        gateway.setBalance(MintUrl, 1)
        lane.update { WalletState() }

        ledger.loadCachedState(needsOnboarding = false)

        assertEquals(500L, state.balance)
        assertEquals(MintUrl, state.activeMint?.url)
        assertTrue(state.isInitialized)
    }
}
