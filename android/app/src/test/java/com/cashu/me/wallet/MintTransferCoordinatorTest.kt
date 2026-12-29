package com.cashu.me.wallet

import com.cashu.me.model.MintTransferRecord
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MintTransferCoordinatorTest {
    @Test
    fun `a sweep does not give up on a transfer that is running`() = withArea {
        hold(OtherMintUrl, 0)
        val transfers = coordinator()
        val plan = transfers.prepareMintTransfer(MintUrl, OtherMintUrl, 21)
        val held = HeldCall()
        gateway.beforeMeltPayment = held::invoke
        val transfer = scope.async { transfers.executeMintTransfer(plan) }
        held.awaitEntered()

        // Its melt quote still looks as if it had never been paid.
        assertTrue(gateway.meltEndedUnpaid(plan.meltQuoteId))
        transfers.failEndedTransfers()
        assertEquals(MintTransferRecord.State.Committed, walletStore.loadMintTransfers().single().state)
        assertTrue(transfers.hasUnfinishedMintTransfer(OtherMintUrl))
        held.release()
        transfer.await()

        assertEquals(21L, gateway.totalBalance(OtherMintUrl))
        assertEquals(MintTransferRecord.State.Completed, walletStore.loadMintTransfers().single().state)
    }

    @Test
    fun `a transfer that ended unpaid while nobody ran it is given up`() = withArea {
        hold(OtherMintUrl, 0)
        val transfers = coordinator()
        val plan = transfers.prepareMintTransfer(MintUrl, OtherMintUrl, 21)
        walletStore.saveMintTransfers(walletStore.loadMintTransfers().map { it.copy(state = MintTransferRecord.State.Committed) })

        transfers.failEndedTransfers()

        assertEquals(plan.id, walletStore.loadMintTransfers().single().id)
        assertEquals(MintTransferRecord.State.Failed, walletStore.loadMintTransfers().single().state)
    }

    @Test
    fun `only drafts of an earlier process are forgotten`() = withArea {
        hold(OtherMintUrl, 0)
        val earlier = gateway.createMintQuote(33, com.cashu.me.model.PaymentMethodKind.Bolt11, OtherMintUrl)
        saveTransfer("earlier", earlier.id, createdAtEpochMillis = 1)
        val transfers = coordinator()
        val plan = transfers.prepareMintTransfer(MintUrl, OtherMintUrl, 21)

        transfers.discardAbandonedDrafts()

        assertEquals(listOf(plan.id), walletStore.loadMintTransfers().map { it.id })
        assertEquals(null, gateway.storedMintQuote(earlier.id))
    }

    private fun WalletAreaFixture.coordinator() = MintTransferCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        mintQuotes = gateway,
        melts = gateway,
        melt = MeltCoordinator(lane, ledger, operations, gateway)::meltForMintTransfer,
        issueMintQuote = { quoteId -> gateway.mintTokens(quoteId) > 0 },
    )
}
