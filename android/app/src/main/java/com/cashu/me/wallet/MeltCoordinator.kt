package com.cashu.me.wallet

import com.cashu.me.cdk.MeltGateway
import com.cashu.me.cdk.MeltPaymentRecoveryException
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltProofSelection
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.rails.FeeTier
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cashudevkit.PendingMelt

/** Paying over Lightning and on-chain: quotes, melts, and the ones a mint settles later. */
internal class MeltCoordinator(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val gateway: MeltGateway,
) {
    // In-process waiters for melts a mint accepted asynchronously (NUT-05),
    // keyed by quote ID. These die with the process; CDK's durable melt sagas
    // plus [syncPendingMeltQuotes] are the relaunch backstop (iOS
    // WalletManager+PendingMelts parity).
    private val pendingMeltWaiters = mutableMapOf<String, Job>()

    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo =
        operations.loggingFailures { gateway.createMeltQuote(request, amountSats, preferredMintURL) }

    /** An on-chain melt quote at the mint's fee option for [feeTier] (§8); null is the mint's first. */
    suspend fun createOnchainMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        feeTier: FeeTier?,
    ): MeltQuoteInfo =
        operations.loggingFailures { gateway.createOnchainMeltQuote(request, amountSats, preferredMintURL, feeTier) }

    /**
     * The input and swap fees melting [quoteId] would charge on top of its fee
     * reserve, learned by preparing the melt and releasing it again; nothing
     * is sent. Pass them back to [meltTokens] so it pays only what was reviewed.
     */
    suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): MeltPreparationFees =
        operations.loggingFailures { gateway.reviewMeltPreparation(quoteId, mintUrl) }

    suspend fun meltTokens(
        quoteId: String,
        mintUrl: String? = null,
        reviewedFees: MeltPreparationFees? = null,
    ): MeltPaymentResult =
        operations.outgoingPayment { melt(quoteId, mintUrl, reviewedFees) }

    /** [meltTokens] as a part of a payment that is already a wallet operation. */
    suspend fun melt(quoteId: String, mintUrl: String?, reviewedFees: MeltPreparationFees? = null): MeltPaymentResult {
        val confirmation = try {
            gateway.meltTokens(quoteId, mintUrl, reviewedFees)
        } catch (failure: MeltPaymentRecoveryException) {
            ledger.ledgerChanged()
            throw failure
        }
        val result = confirmation.result
        val pendingMelt = confirmation.pendingMelt
        if (pendingMelt != null) {
            // Mint accepted the payment for asynchronous NUT-05 settlement
            // (the usual case for on-chain melts). CDK persists the melt as
            // a Pending transaction backed by a durable saga, so no local
            // bookkeeping is needed; the in-process waiter below completes
            // the fast path and startup/foreground recovery the slow one.
            watchPendingMelt(pendingMelt, quoteId)
        }
        ledger.ledgerChanged()
        return result
    }

    /** The source leg of a transfer between held mints. */
    suspend fun meltForMintTransfer(
        quoteId: String,
        mintUrl: String,
        selection: MeltProofSelection,
    ): MeltPaymentResult = when (selection) {
        MeltProofSelection.Automatic -> melt(quoteId, mintUrl)
        is MeltProofSelection.AllUnspentSkippingSwap -> {
            val confirmation = try {
                gateway.meltAllUnspentSkippingSwap(quoteId, mintUrl, selection.expectedInputFee)
            } catch (failure: MeltPaymentRecoveryException) {
                ledger.ledgerChanged()
                throw failure
            }
            confirmation.residualSettlement?.let { watchResidualMeltSettlement(it, quoteId) }
            ledger.ledgerChanged()
            confirmation.result
        }
    }

    // MARK: - Asynchronous melt settlement (NUT-05, iOS WalletManager+PendingMelts parity)

    /**
     * Wait in the background for an async-accepted melt that is still pending
     * after the gateway's in-lane lightning wait gave up (or is on-chain,
     * which never waits in-lane). Re-`wait()`ing the same handle creates a
     * fresh Rust future, so re-arming after the capped wait is sound. One
     * waiter per quote; the waiter dies with the process and
     * [syncPendingMeltQuotes] takes over after relaunch. Settlement facts
     * (preimage, actual fee) persist on the CDK transaction itself — no
     * app-side metadata to write.
     */
    private fun watchPendingMelt(pendingMelt: PendingMelt, quoteId: String) {
        if (pendingMeltWaiters[quoteId]?.isActive == true) return
        pendingMeltWaiters[quoteId] = operations.scope.launch {
            try {
                withContext(Dispatchers.IO) { pendingMelt.wait() }
                ledger.ledgerChanged()
            } catch (error: Throwable) {
                // Recovery polling retries the reconciliation later.
                AppLogger.wallet.error("Pending melt wait failed for quote $quoteId", error)
            } finally {
                pendingMeltWaiters.remove(quoteId)
            }
        }
    }

    /**
     * A skip-swap melt that outlived the gateway's settlement cap keeps its
     * native confirmation running. Observe it so balance and history refresh
     * the moment the payment lands, as [watchPendingMelt] does for a handle;
     * [syncPendingMeltQuotes] takes over after a relaunch.
     */
    private fun watchResidualMeltSettlement(settlement: Deferred<*>, quoteId: String) {
        if (pendingMeltWaiters[quoteId]?.isActive == true) return
        pendingMeltWaiters[quoteId] = operations.scope.launch {
            try {
                settlement.await()
                ledger.ledgerChanged()
            } catch (error: Throwable) {
                // Recovery polling retries the reconciliation later.
                AppLogger.wallet.error("Residual melt settlement failed for quote $quoteId", error)
            } finally {
                pendingMeltWaiters.remove(quoteId)
            }
        }
    }

    /**
     * Reconcile melts still recorded as pending — e.g. after a relaunch killed
     * the in-process waiter. CDK's saga recovery re-checks in-flight melts
     * with their mints and flips the transactions to completed/failed when
     * settlement resolves. Cheap no-op when no saga is incomplete.
     */
    suspend fun syncPendingMeltQuotes() = operations.walletOperation {
        if (!lane.current.isRuntimeReady) return@walletOperation

        var settledAny = false
        for (mint in lane.current.mints) {
            if (operations.gate.isClosed) break
            runCatching { gateway.recoverIncompleteSagas(mint.url) }
                .onSuccess { report ->
                    if (report.recovered > 0 || report.compensated > 0) settledAny = true
                }
                .onFailure { AppLogger.wallet.error("Pending melt reconciliation failed for ${mint.url}", it) }
        }

        if (settledAny) {
            ledger.ledgerChanged()
        }
    }

    /** The melts belong to the wallet that is being closed. */
    suspend fun stopWaiting() {
        pendingMeltWaiters.values.toList().forEach { it.cancelAndJoin() }
        pendingMeltWaiters.clear()
    }
}
