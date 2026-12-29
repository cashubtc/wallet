package com.cashu.me.wallet

import com.cashu.me.model.MintTransferRecord
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Adding and removing mints, and moving ecash between them. */
class WalletManagerMintTest {
    @Test
    fun `a mint joins the list after its sheet was swiped away`() = withWallet {
        val connections = leaveDuring({ beforeMintInfo = it }) { addMint(OtherMintUrl) }

        awaitState { mints.map { it.url } == listOf(MintUrl, OtherMintUrl) }
        assertEquals(listOf(MintUrl, OtherMintUrl), walletStore.loadMints().map { it.url })
        assertEquals(1, connections.get())
    }

    /** The native wallet is gone by then; a mint left in the list could not be used. */
    @Test
    fun `a removed mint leaves the list after its screen closed`() = withWallet {
        val mint = manager.state.value.mints.single()

        val removals = leaveDuring({ beforeRemoveWallets = it }) { removeMint(mint) }

        awaitState { mints.isEmpty() && balance == 0L }
        assertTrue(walletStore.loadMints().isEmpty())
        assertNull(walletStore.activeMintURL)
        assertEquals(1, removals.get())
    }

    @Test
    fun `a transfer reaches the other mint after its screen closed`() = withWallet {
        addMint(OtherMintUrl)
        val plan = manager.prepareMintTransfer(MintUrl, OtherMintUrl, amount = 100)

        val payments = leaveDuring({ beforeMeltPayment = it }) { executeMintTransfer(plan) }

        // The source paid 100 and a fee of 2.
        awaitState { mints.map { it.balance } == listOf(398L, 100L) }
        eventually { records().single().state == MintTransferRecord.State.Completed }
        assertEquals(1, payments.get())
    }

    @Test
    fun `leaving while a transfer is quoted leaves no quote and no record`() = withWallet {
        addMint(OtherMintUrl)

        val quotes = leaveDuring({ beforeMeltQuote = it }) { prepareMintTransfer(MintUrl, OtherMintUrl, amount = 100) }

        eventually { gateway.listMeltQuotes().isEmpty() && gateway.latestMintQuoteId == null && records().isEmpty() }
        assertEquals(1, quotes.get())
    }

    @Test
    fun `a transfer the user backs out of is forgotten`() = withWallet {
        addMint(OtherMintUrl)
        val plan = manager.prepareMintTransfer(MintUrl, OtherMintUrl, amount = 100)
        assertEquals(MintTransferRecord.State.Draft, records().single().state)

        manager.discardMintTransferPlan(plan)

        eventually { records().isEmpty() && gateway.latestMintQuoteId == null }
    }

    @Test
    fun `a Wallet Connect setting is applied after Settings closed`() = withWallet {
        manager.updateWalletConnect { setEnabled(true, defaultMintUrl = MintUrl) }

        eventually { nwcManager.state.value.isRunning }
    }

    private fun WalletManagerHarness.records() = walletStore.loadMintTransfers()

    private companion object {
        const val OtherMintUrl = "https://second.test"
    }
}
