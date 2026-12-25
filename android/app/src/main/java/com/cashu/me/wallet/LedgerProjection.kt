package com.cashu.me.wallet

import com.cashu.me.cdk.WalletRepositoryGateway
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.history.withLoadedTransactions
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.storage.WalletStore

/**
 * Shows in the [WalletState] what CDK's database says: balances and history.
 * Before that is open, the copy that [walletStore] kept of them.
 */
internal class LedgerProjection(
    private val lane: WalletStateLane,
    private val walletStore: WalletStore,
    private val cashuRequestStore: CashuRequestStore,
    private val gateway: WalletRepositoryGateway,
    private val transactionLoader: WalletTransactionLoader,
) {
    private val balanceReads = LatestRead()
    private val historyReads = LatestRead()

    /**
     * Ecash came in or went out: read the balance, then the history. What
     * changes only one of the two, or must not fail with the other, reads it
     * on its own.
     */
    suspend fun ledgerChanged() {
        refreshBalance()
        loadTransactions(includeRemoteObservations = false)
    }

    suspend fun refreshBalance() {
        val read = lane.change(balanceReads::begin)
        val mints = lane.current.mints
        val accounts = try { gateway.storedAccounts() } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            AppLogger.wallet.error("Unable to discover stored currency accounts", error)
            return
        }
        val projection = projectStoredBalances(
            accounts = accounts.filter { account -> mints.any { com.cashu.me.cdk.mintRemovalUrlsMatch(it.url, account.mintUrl) } },
            previousTotals = lane.current.balancesByUnit,
            read = gateway::storedAccountBalance,
        )
        val unitTotals = projection.totals
        val total = unitTotals["sat"] ?: 0L
        lane.change {
            if (!balanceReads.keep(read)) return@change
            // Native balance reads suspend. Preserve mints added or removed while
            // they were in flight instead of writing the old membership back.
            val updated = lane.current.mints.map { mint ->
                val account = accounts.firstOrNull { it.unit == "sat" && com.cashu.me.cdk.mintRemovalUrlsMatch(it.mintUrl, mint.url) }
                mint.copy(balance = if (account == null) 0L else projection.balances[account] ?: mint.balance)
            }
            walletStore.saveMints(updated)
            walletStore.saveBalancesByUnit(unitTotals)
            lane.update {
                copy(
                    balance = total,
                    balancesByUnit = unitTotals.toMap(),
                    mints = updated,
                    activeMint = lane.activeMintFrom(updated),
                )
            }
        }
    }

    suspend fun loadTransactions(includeRemoteObservations: Boolean = true) {
        projectHistory()
        if (includeRemoteObservations) refreshOnchainDepositObservations()
    }

    /** False when a read that began later has already been published. */
    private suspend fun projectHistory(
        observations: Map<String, OnchainPaymentObservation> = emptyMap(),
    ): Boolean {
        val read = lane.change(historyReads::begin)
        val result = transactionLoader.read(
            mints = lane.current.mints,
            includeRemoteObservations = false,
            precomputedObservations = observations,
        )
        return lane.change {
            if (!historyReads.keep(read)) return@change false
            transactionLoader.save(result)
            // Quote-backed requests (notably the long-lived BOLT12 offer) own their
            // received payments in history. Reconcile before publishing so the UI
            // shows the one reusable-invoice row rather than duplicate payments.
            cashuRequestStore.reconcileIncomingQuotePayments(result.transactions)
            lane.update {
                withLoadedTransactions(
                    loadedTransactions = result.transactions,
                    // One may have been held or claimed during the read.
                    loadedPendingReceiveTokens = walletStore.loadPendingReceiveTokens(),
                )
            }
            true
        }
    }

    /**
     * Observe unissued on-chain deposit addresses against the block explorer
     * without holding the sweep mutex or blocking the local ledger read.
     * Re-projects local history only when an explorer sighting returned data.
     * Returns the sightings by quote.
     */
    suspend fun refreshOnchainDepositObservations(
        observingQuoteId: String? = null,
    ): Map<String, OnchainPaymentObservation> {
        if (!lane.current.isRuntimeReady) return emptyMap()
        val observations = transactionLoader.observeUnissuedOnchainDeposits(
            mints = lane.current.mints,
            observingQuoteId = observingQuoteId,
        )
        if (observations.isEmpty() || !lane.current.isRuntimeReady) return observations
        // A read that overtook this one does not have the sightings.
        if (!projectHistory(observations)) projectHistory(observations)
        return observations
    }

    fun loadCachedState(needsOnboarding: Boolean) = lane.change {
        val mints = walletStore.loadMints()
        val cachedBalance = mints.sumOf { it.balance }
        val cachedBalancesByUnit = walletStore.loadBalancesByUnit().toMutableMap().apply {
            this["sat"] = cachedBalance
        }
        val active = lane.activeMintFrom(mints)
        val transactions = transactionLoader.cached(mints)
        val pendingReceiveTokens = walletStore.loadPendingReceiveTokens()
        lane.update {
            copy(
                balance = cachedBalance,
                balancesByUnit = cachedBalancesByUnit,
                isInitialized = true,
                needsOnboarding = needsOnboarding,
                mints = mints,
                activeMint = active,
                transactions = transactions,
                pendingReceiveTokens = pendingReceiveTokens,
            )
        }
    }

    /**
     * Reads of the wallet that is going away, which nobody waits for, must
     * not be saved for the next one.
     */
    fun dropReadsInFlight() = lane.change {
        balanceReads.dropBegun()
        historyReads.dropBegun()
    }
}
