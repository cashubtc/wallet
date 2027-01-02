package com.cashu.me.wallet

import com.cashu.me.cdk.MeltGateway
import com.cashu.me.cdk.MintQuoteGateway
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltProofSelection
import com.cashu.me.model.MintTransferOutcome
import com.cashu.me.model.MintTransferPlan
import com.cashu.me.model.MintTransferStage
import com.cashu.me.model.hasUnfinishedTransfer
import com.cashu.me.storage.WalletStore
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Moves ecash between two held mints for a screen that may close meanwhile: [WalletMintTransferService]. */
internal class MintTransferCoordinator(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val walletStore: WalletStore,
    mintQuotes: MintQuoteGateway,
    melts: MeltGateway,
    melt: suspend (quoteId: String, mintUrl: String, selection: MeltProofSelection) -> MeltPaymentResult,
    // Check the destination quote and issue what is outstanding.
    issueMintQuote: suspend (quoteId: String) -> Boolean,
) {
    private val mintTransferService = WalletMintTransferService(
        mintQuotes = mintQuotes,
        melts = melts,
        walletStore = walletStore,
        mints = { lane.current.mints },
        melt = melt,
        issue = issueMintQuote,
    )

    // Transfers between mints that are executing right now. Maintenance reads
    // their quotes as untouched until the melt begins, so it leaves them be.
    // Concurrent: the startup sweep runs on Dispatchers.IO.
    private val mintTransfersInFlight = ConcurrentHashMap.newKeySet<String>()

    // When this process began managing the wallet. A transfer draft older than
    // this belongs to a review screen that no longer exists.
    private val startedAtEpochMillis = System.currentTimeMillis()

    /** A transfer into or out of the mint has been paid for and not finished. */
    fun hasUnfinishedMintTransfer(mintUrl: String): Boolean =
        walletStore.loadMintTransfers().hasUnfinishedTransfer(referencing = mintUrl)

    /**
     * Quote moving [amount] from one held mint to another. [amount] is what
     * arrives; the source pays it plus the fee reserve.
     *
     * The quotes exist at both mints from here on. Pass the plan to
     * [executeMintTransfer], or to [discardMintTransferPlan] if the user backs
     * out — never just drop it.
     */
    suspend fun prepareMintTransfer(
        sourceMintUrl: String,
        destinationMintUrl: String,
        amount: Long,
    ): MintTransferPlan = prepareMintTransferPlan {
        mintTransferService.prepare(sourceMintUrl, destinationMintUrl, amount)
    }

    /**
     * Quote the largest amount the source can move to the destination in one
     * payment. Makes several quotes at both mints to find it, so call it for
     * an explicit request only.
     */
    suspend fun prepareMaxMintTransfer(
        sourceMintUrl: String,
        destinationMintUrl: String,
    ): MintTransferPlan = prepareMintTransferPlan {
        mintTransferService.prepareMax(sourceMintUrl, destinationMintUrl)
    }

    /**
     * Run a prepared transfer: pay the destination's invoice from the source,
     * then issue the ecash at the destination.
     *
     * Returns [MintTransferOutcome.Settling] when either leg is slow. Nothing
     * more is needed from the caller then: the pending-quote sweeps finish it,
     * across relaunches.
     */
    suspend fun executeMintTransfer(
        plan: MintTransferPlan,
        onStage: (MintTransferStage) -> Unit = {},
    ): MintTransferOutcome = operations.walletOperation {
        mintTransfersInFlight += plan.id
        try {
            mintTransferService.execute(plan, onStage).also {
                AppLogger.wallet.info("Mint transfer ${it.logLabel}")
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            // A failed transfer may have removed its quotes or changed its row.
            runCatching { ledger.loadTransactions(includeRemoteObservations = false) }
            throw error
        } finally {
            mintTransfersInFlight -= plan.id
        }
    }

    /**
     * Forget a plan the user backed out of. Safe to call at any point: once
     * the melt has started it removes nothing. Nobody waits for it, because
     * backing out usually tears the caller down.
     */
    fun discardMintTransferPlan(plan: MintTransferPlan) {
        operations.scope.launch { runCatching { operations.walletOperation { mintTransferService.discard(plan) } } }
    }

    /**
     * Quoting creates state at both mints and always reaches the draft
     * record. A caller that left meanwhile has nobody to hand the plan to, so
     * the plan is discarded here.
     */
    private suspend fun prepareMintTransferPlan(prepare: suspend () -> MintTransferPlan): MintTransferPlan {
        val preparation = operations.startWalletOperation(prepare)
        try {
            return preparation.await()
        } catch (cancellation: CancellationException) {
            operations.scope.launch { runCatching { preparation.await() }.onSuccess(::discardMintTransferPlan) }
            throw cancellation
        }
    }

    /** The destination quote was issued, by whichever sweep or screen got to it. */
    fun noteIssued(quoteId: String) = mintTransferService.noteIssued(quoteId)

    /** Runs inside a wallet operation, like the rest of the sweep it is part of. */
    suspend fun failEndedTransfers() = mintTransferService.failEndedTransfers(excluding = mintTransfersInFlight)

    /** Drafts of an earlier process. Runs inside a wallet operation. */
    suspend fun discardAbandonedDrafts() = mintTransferService.discardAbandonedDrafts(startedAtEpochMillis)
}

private val MintTransferOutcome.logLabel: String
    get() = when (this) {
        is MintTransferOutcome.Completed -> "completed"
        is MintTransferOutcome.Settling -> when (leg) {
            MintTransferOutcome.Leg.Payment -> "payment settling"
            MintTransferOutcome.Leg.Issuance -> "issuance settling"
        }
    }
