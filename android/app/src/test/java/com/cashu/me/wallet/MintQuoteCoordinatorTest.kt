package com.cashu.me.wallet

import com.cashu.me.cdk.SagaRecoveryReport
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MintQuoteCoordinatorTest {
    private val issuedTransfers = mutableListOf<String>()
    private var sweeps = 0

    @Test
    fun `triggers that follow each other sweep once and a pull to refresh sweeps again`() = withArea {
        val quotes = coordinator()

        repeat(3) { quotes.syncPendingMintQuotesIfStale() }
        assertEquals(1, sweeps)

        quotes.syncPendingMintQuotes(force = true)
        assertEquals(2, sweeps)
    }

    @Test
    fun `ecash moved between held mints is issued without a receipt`() = withArea {
        val quotes = coordinator()
        val transfer = quotes.createMintQuote(21, PaymentMethodKind.Bolt11)
        saveTransfer("transfer", transfer.id)
        gateway.markMintQuotePaid(transfer.id)

        val result = quotes.refreshPendingMintQuote(transfer.id, ReceiveConfirmationOwner.Home)

        assertEquals(21L, result.receivedAmount)
        assertEquals(listOf(transfer.id), issuedTransfers)
        assertEquals(emptyList<ReceivedPaymentEvent>(), published)
        assertEquals(521L, state.balance)
    }

    @Test
    fun `a move from Savings is issued without a receipt, on its screen or in a sweep`() = withArea {
        val quotes = coordinator()
        val watched = quotes.createMintQuote(21, PaymentMethodKind.Bolt11)
        val swept = quotes.createMintQuote(33, PaymentMethodKind.Bolt11)
        walletStore.saveSavingsMoves(
            listOf(watched.id, swept.id).mapIndexed { index, quoteId ->
                SavingsMoveRecord(
                    id = "move-$index",
                    direction = SavingsMoveDirection.ToSpending,
                    mintUrl = MintUrl,
                    quoteId = quoteId,
                    address = "tb1qdeposit$index",
                    amount = 21,
                    createdAtEpochMillis = 1,
                    state = SavingsMoveRecord.State.Committed,
                )
            },
        )
        listOf(watched, swept).forEach { gateway.markMintQuotePaid(it.id) }

        assertEquals(21L, quotes.refreshPendingMintQuote(watched.id, ReceiveConfirmationOwner.InFlow).receivedAmount)
        assertEquals(1, quotes.syncPendingMintQuotes(force = true))

        assertEquals(554L, state.balance)
        assertEquals(emptyList<ReceivedPaymentEvent>(), published)
    }

    @Test
    fun `a sweep issues what was paid and leaves a transfer under review alone`() = withArea {
        val quotes = coordinator()
        val invoice = quotes.createMintQuote(21, PaymentMethodKind.Bolt11)
        val draft = quotes.createMintQuote(33, PaymentMethodKind.Bolt11)
        saveTransfer("draft", draft.id)
        listOf(invoice, draft).forEach { gateway.markMintQuotePaid(it.id) }

        assertEquals(1, quotes.syncPendingMintQuotes(force = true))

        assertEquals(521L, state.balance)
        assertEquals(MintQuoteState.Paid, gateway.storedMintQuote(draft.id)?.state)
        assertEquals(listOf(21L), published.map { it.amount })
    }

    @Test
    fun `a deposit is recovered only into an open wallet`() = withArea {
        lane.update { copy(isRuntimeReady = false) }

        val failure = runCatching {
            coordinator().recoverDeposit(DepositRecoveryRequest(quoteId = "quote", mintUrl = MintUrl, unit = "sat", method = PaymentMethodKind.Bolt11))
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(0, gateway.depositRecoveryCalls.get())
    }

    private fun WalletAreaFixture.coordinator() = MintQuoteCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        receivedPayments = receivedPayments,
        gateway = gateway,
        recoverIncompleteSagas = { SagaRecoveryReport(0, 0, 0, 0) },
        useWebsockets = { false },
        trackReceivedMint = mints::trackReceivedMintLocally,
        reconcileReceivedAccounts = {},
        noteTransferIssued = { if (it in walletStore.loadMintTransfers().map { record -> record.mintQuoteId }) issuedTransfers += it },
        failEndedTransfers = { sweeps++ },
        backUpMints = {},
    )
}
