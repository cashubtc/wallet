package com.cashu.me.wallet

import com.cashu.me.cdk.SagaRecoveryReport
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NwcManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** What the wallet does on its own: catching up after a start, and looking for payments while the app is open. */
internal class WalletMaintenance(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val ecash: EcashTokenCoordinator,
    private val melts: MeltCoordinator,
    private val mintQuotes: MintQuoteCoordinator,
    private val mintTransfers: MintTransferCoordinator,
    private val npcService: NPCService,
    private val nwcManager: NwcManager,
    private val recoverIncompleteSagas: suspend (mintUrl: String) -> SagaRecoveryReport,
    private val startNwc: Boolean = true,
    private val pollQuotesInForeground: Boolean = true,
) {
    // Foreground quote poll (started and stopped by `AppRuntime`). Re-checks pending
    // mint + melt quotes while the app is active so a payment lands without
    // pull-to-refresh (iOS parity).
    private var pendingQuotePollJob: Job? = null
    private var startupMaintenanceJob: Job? = null

    fun startDeferredStartupMaintenance(hasStoredWallet: Boolean) {
        startupMaintenanceJob?.cancel()
        startupMaintenanceJob = operations.scope.launch(Dispatchers.IO) {
            // Give Compose a scheduling opportunity to render cached state before
            // background maintenance contends for CDK's operation mutex.
            yield()
            if (hasStoredWallet) {
                // Ensure wallets that entered without initialize()'s local pass
                // publish local balance and history before network recovery starts.
                if (lane.current.transactionUpdateVersion == 0L) {
                    maintenanceStep("Deferred balance refresh") { operations.walletOperation { ledger.refreshBalance() } }
                    maintenanceStep("Deferred local transaction load") {
                        operations.walletOperation { ledger.loadTransactions(includeRemoteObservations = false) }
                    }
                }
                maintenanceStep("Receipt recovery") { operations.walletOperation { ecash.reconcileReceivedAccounts() } }

                // iOS startup maintenance parity: complete/compensate wallet
                // sagas interrupted by a process death (e.g. mid-melt), then
                // settle any melt/mint quotes that moved while the app was gone.
                var recoveredAnySaga = false
                lane.current.mints.forEach { mint ->
                    maintenanceStep("Wallet saga recovery for mint ${mint.url}") {
                        val report = operations.walletOperation { recoverIncompleteSagas(mint.url) }
                        if (report.recovered > 0L || report.compensated > 0L) {
                            recoveredAnySaga = true
                        }
                        if (report.hasActivity) {
                            AppLogger.wallet.info(
                                "Recovered wallet sagas for mint ${mint.url}: " +
                                    "recovered=${report.recovered} compensated=${report.compensated} " +
                                    "skipped=${report.skipped} failed=${report.failed}",
                            )
                        }
                    }
                }
                if (recoveredAnySaga) {
                    maintenanceStep("Post-recovery balance refresh") { operations.walletOperation { ledger.refreshBalance() } }
                    maintenanceStep("Post-recovery transaction refresh") {
                        operations.walletOperation { ledger.loadTransactions(includeRemoteObservations = false) }
                    }
                }
                // After saga recovery, so a transfer interrupted mid-melt is
                // judged on its recovered state rather than mistaken for one
                // that never started.
                maintenanceStep("Abandoned transfer draft cleanup") {
                    operations.walletOperation { mintTransfers.discardAbandonedDrafts() }
                }
                maintenanceStep("Startup pending melt sync") { melts.syncPendingMeltQuotes() }
                maintenanceStep("Startup pending mint quote sync") { mintQuotes.syncPendingMintQuotes() }
            }
            if (startNwc) maintenanceStep("Deferred NWC startup") { operations.walletOperation { nwcManager.startIfEnabled() } }
        }
    }

    /**
     * Each step is a wallet operation of its own. It writes to the wallet, so
     * deleting or replacing the wallet has to wait for it, but only for the
     * step that is running. The steps left over were meant for the wallet that
     * is gone, so they end with it. Any other failure leaves the next step to run.
     */
    private suspend fun maintenanceStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (replaced: WalletReplaced) {
            throw replaced
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            AppLogger.wallet.error("$name failed", error)
        }
    }

    // MARK: - Foreground quote polling

    /**
     * iOS `scenePhase == .active` parity: one-shot stale mint/melt sync, then
     * arm the repeating poll. Safe to call repeatedly (poll start is
     * idempotent; mint sync is cooldown-gated).
     */
    fun onAppEnteredForeground() {
        if (!pollQuotesInForeground) return
        startPendingQuoteForegroundPolling()
        if (!lane.current.isRuntimeReady) return
        npcService.initializeIfEnabled()
        operations.scope.launch {
            try {
                mintQuotes.syncPendingMintQuotesIfStale()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("Foreground mint quote sync failed", error)
            }
            try {
                melts.syncPendingMeltQuotes()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("Foreground melt quote sync failed", error)
            }
        }
    }

    /**
     * While the app is active, re-check pending quotes every
     * [PENDING_QUOTE_POLL_INTERVAL_MS] so a payment lands on its own — e.g. a
     * BOLT12 offer paid from another wallet while Home sits open — instead of
     * waiting for pull-to-refresh. The mint sync stays cooldown-gated (the
     * poll interval equals the cooldown in [MintQuoteCoordinator], so this never
     * exceeds one pass per interval); the melt sync is a cheap no-op unless a
     * NUT-05 async melt is tracked and its in-process waiter died.
     * Started and stopped by `AppRuntime`: foreground is the process's, not the
     * Activity's, since ModalBottomSheet dialogs must not stop it.
     */
    fun startPendingQuoteForegroundPolling() {
        if (!pollQuotesInForeground) return
        if (pendingQuotePollJob?.isActive == true) return
        pendingQuotePollJob = operations.scope.launch {
            while (isActive) {
                // Delay first: [onAppEnteredForeground] already did the immediate
                // pass (iOS poll-loop + scenePhase one-shot shape).
                delay(PENDING_QUOTE_POLL_INTERVAL_MS)
                if (!isActive) break
                if (!lane.current.isRuntimeReady) continue
                try {
                    mintQuotes.syncPendingMintQuotesIfStale()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Foreground mint quote sync failed", error)
                }
                try {
                    melts.syncPendingMeltQuotes()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Foreground melt quote sync failed", error)
                }
            }
        }
    }

    fun stopPendingQuoteForegroundPolling() {
        pendingQuotePollJob?.cancel()
        pendingQuotePollJob = null
    }

    /** Both jobs belong to the wallet that is being closed. */
    suspend fun stop() {
        pendingQuotePollJob?.cancelAndJoin()
        startupMaintenanceJob?.cancelAndJoin()
    }

    private companion object {
        // How often the foreground poll re-checks pending quotes while the
        // app is active (iOS `pendingQuotePollInterval` parity).
        const val PENDING_QUOTE_POLL_INTERVAL_MS = 10_000L
    }
}
