package com.cashu.me.wallet

import com.cashu.me.cdk.MintQuoteGateway
import com.cashu.me.cdk.SagaRecoveryReport
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryState
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.awaitingIssuanceMintQuoteIds
import com.cashu.me.model.draftMintQuoteIds
import com.cashu.me.model.ownedMintQuoteIds
import com.cashu.me.model.moveMintQuoteIds
import com.cashu.me.quotes.FocusedMintQuoteMonitor
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.quotes.findExistingAmountlessBolt12Offer
import com.cashu.me.quotes.findReusableOnchainAddress
import com.cashu.me.quotes.normalizedOfferDescription
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.storage.WalletStore
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield

/**
 * Receiving over Lightning and on-chain: creates mint quotes, finds out
 * whether they were paid, and issues the ecash they pay for.
 */
internal class MintQuoteCoordinator(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val walletStore: WalletStore,
    private val cashuRequestStore: CashuRequestStore,
    private val receivedPayments: ReceivedPayments,
    private val gateway: MintQuoteGateway,
    private val recoverIncompleteSagas: suspend (mintUrl: String) -> SagaRecoveryReport,
    private val useWebsockets: () -> Boolean,
    private val trackReceivedMint: (url: String, unit: String) -> Unit,
    private val reconcileReceivedAccounts: suspend () -> Unit,
    // The destination quote of a transfer between held mints was issued.
    private val noteTransferIssued: (quoteId: String) -> Unit,
    private val failEndedTransfers: suspend () -> Unit,
    private val backUpMints: () -> Unit,
    /**
     * On-chain quotes created only to read a mint's network
     * (docs/product/onchain-wallet.md §1 "Network"): hidden from History and
     * polling until Receive shows their address.
     */
    private val probeQuoteIds: () -> Set<String> = { emptySet() },
    private val markProbeQuote: (quoteId: String) -> Unit = {},
    private val releaseProbeQuote: (quoteId: String) -> Unit = {},
) {
    private val focusedMintQuoteMonitor = FocusedMintQuoteMonitor()
    private val mintQuoteSyncService = WalletMintQuoteSyncService(gateway, walletStore, focusedMintQuoteMonitor::publish)

    // Throttle state for passive mint-quote syncs (app start, resume, History
    // open, the foreground poll). Collapses overlapping triggers and
    // rate-limits how often we re-poll the mint so reusable BOLT12 offers
    // don't hammer it (iOS WalletManager+MintQuoteSync parity). Pull-to-refresh
    // calls [syncPendingMintQuotes] directly to bypass the cooldown.
    // Atomic: startup maintenance runs on Dispatchers.IO while the foreground
    // poll runs on the main-scoped job.
    private val mintQuoteSweepMutex = Mutex()
    // 0 = never synced. Written/read across the IO + Main poll jobs.
    private val lastMintQuoteSyncAtMs = AtomicLong(0L)

    /**
     * [onCreated] runs as soon as the mint has the quote, before anything can
     * list it, so a caller can claim it first (a move between Savings and
     * Spending keeps its deposit quote out of History and Receive).
     */
    suspend fun createMintQuote(
        amount: Long?,
        method: PaymentMethodKind,
        unit: String = "sat",
        description: String? = null,
        targetMintUrl: String? = null,
        onCreated: (MintQuoteInfo) -> Unit = {},
    ): MintQuoteInfo {
        val mintUrl = targetMintUrl ?: lane.current.activeMint?.url ?: throw IllegalStateException("No active mint.")
        val offerDescription = normalizedOfferDescription(description)
        return operations.loggingFailures {
            gateway.createMintQuote(
                amount, method, mintUrl, unit,
                if (method == PaymentMethodKind.Bolt12) offerDescription else description,
            ).also {
                onCreated(it)
                mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
            }.let { quote ->
                // CDK drops the description from the returned quote (write-only),
                // so re-attach it for callers that persist or display it (iOS
                // `info.description` parity). Offers are immutable, so this
                // matches what was embedded.
                if (method == PaymentMethodKind.Bolt12) quote.copy(description = offerDescription) else quote
            }
        }
    }

    /**
     * Returns the active mint's reusable amountless BOLT12 offer matching
     * [description] (null → the plain, description-less offer). CDK never
     * returns the offer description, so the match joins quotes with the
     * locally stored quote-intent memos keyed by quote id.
     */
    suspend fun existingAmountlessBolt12Offer(unit: String, description: String? = null, targetMintUrl: String? = null): MintQuoteInfo? {
        val mintUrl = targetMintUrl ?: lane.current.activeMint?.url ?: return null
        val memosByQuoteId = LinkedHashMap<String, String?>()
        cashuRequestStore.state.value.requests.forEach { request ->
            // First-wins matches offer immutability (iOS `uniquingKeysWith`
            // parity) — a quote's memo is set once and never changes.
            request.quoteId?.let { memosByQuoteId.putIfAbsent(it, request.memo) }
        }
        val quotes = gateway.listUnissuedMintQuotes().map { quote ->
            if (quote.paymentMethod == PaymentMethodKind.Bolt12) {
                quote.copy(description = memosByQuoteId[quote.id])
            } else {
                quote
            }
        }
        return findExistingAmountlessBolt12Offer(
            quotes = quotes,
            mintUrl = mintUrl,
            unit = unit,
            description = description,
        )
    }

    /** The active mint's deposit address to hand out again, if any (iOS parity). */
    suspend fun existingOnchainMintQuote(targetMintUrl: String? = null): MintQuoteInfo? {
        val mintUrl = targetMintUrl ?: lane.current.activeMint?.url ?: return null
        return findReusableOnchainAddress(
            quotes = gateway.listUnissuedMintQuotes(),
            mintUrl = mintUrl,
            nowEpochSeconds = System.currentTimeMillis() / 1000,
            // A move's deposit quote is never shown as an address to pay.
            excluding = walletStore.loadSavingsMoves().moveMintQuoteIds,
        )?.also { quote ->
            // Receive shows it now: a network probe becomes an ordinary
            // deposit address, listed and polled from here on (§1).
            val wasProbe = quote.id in probeQuoteIds()
            releaseProbeQuote(quote.id)
            if (wasProbe) ledger.loadTransactions(includeRemoteObservations = false)
        }
    }

    /**
     * The address of an unpaid on-chain mint quote at [mintUrl], for reading
     * the mint's network (docs/product/onchain-wallet.md §1 "Network"). Reuses
     * the address Receive would hand out; creates one only when there is none,
     * which Receive then reuses. No loading state: this runs in the background.
     */
    suspend fun onchainDepositAddressForNetwork(mintUrl: String): String {
        val existing = findReusableOnchainAddress(
            quotes = gateway.listUnissuedMintQuotes(),
            mintUrl = mintUrl,
            nowEpochSeconds = System.currentTimeMillis() / 1000,
        )
        val quote = existing ?: gateway.createMintQuote(null, PaymentMethodKind.Onchain, mintUrl, "sat", null).also {
            // Created only to learn the network: a probe, invisible in
            // History, pending payments and polling until Receive shows it.
            markProbeQuote(it.id)
            mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
        }
        return quote.request
    }

    /** The current seed is never replaced. Approval precedes import so normal
     * quote reconciliation may safely finish this deposit after a restart. */
    suspend fun recoverDeposit(request: DepositRecoveryRequest): DepositRecoveryResult = operations.initializationMutex.withLock {
        check(lane.current.isRuntimeReady && !lane.current.needsOnboarding) { "Restore or unlock your wallet first." }
        val input = request.validated()
        // Once import begins, native work and local bookkeeping finish even if
        // the owning screen is disposed.
        operations.walletOperation {
            walletStore.setMintRemoved(input.mintUrl, removed = false)
            walletStore.awaitSaved()
            try {
                mintQuoteSyncService.recoverDeposit(
                    importQuote = { gateway.recoverDepositKey(input) },
                    adopt = { quote ->
                        trackReceivedMint(input.mintUrl, quote.unit)
                        mintQuoteSyncService.rememberMintQuoteTimestamp(quote.id)
                        walletStore.awaitSaved()
                    },
                )
            } finally {
                // Keep any proofs already committed by NUT-09 or an issue
                // saga visible even if a later request fails.
                reconcileReceivedAccounts()
                ledger.ledgerChanged()
                backUpMints()
            }
        }
    }

    suspend fun checkMintQuote(quoteId: String): MintQuoteInfo =
        operations.loggingFailures {
            gateway.checkMintQuote(quoteId).also {
                mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
            }
        }

    suspend fun mintTokens(quoteId: String): Long =
        mintTokens(
            quoteId = quoteId,
            unit = "sat",
            confirmationOwner = ReceiveConfirmationOwner.InFlow,
        )

    suspend fun mintTokens(
        quoteId: String,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ): Long = operations.walletOperation {
        gateway.mintTokens(quoteId).also { amount ->
            ledger.ledgerChanged()
            publishMintQuoteReceipt(quoteId, amount, unit, confirmationOwner)
        }
    }

    /**
     * Silent single-quote check + mint if paid. The caller only waits for it:
     * the check and the issuance are the wallet's. [confirmationOwner] is null
     * for a quote the wallet pays itself, which is never a payment received.
     */
    suspend fun refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Boolean = false,
    ): MintQuoteSyncResult = operations.walletOperation {
        val result = reconcileMintQuote(quoteId, force)
        // Another path may already have recovered the issue saga. Re-read
        // balances for an already-settled receive too.
        if (result.minted || result.hasSettledPayment) ledger.refreshBalance()
        val hasExistingHistoryRow = lane.current.transactions.any { it.quoteId == quoteId || it.id == quoteId }
        if (shouldReloadHistoryAfterMintQuoteRefresh(result, hasExistingHistoryRow)) {
            ledger.loadTransactions(includeRemoteObservations = false)
        }
        val received = result.receivedAmount
        if (received != null && confirmationOwner != null) {
            publishMintQuoteReceipt(quoteId, received, result.unit, confirmationOwner)
        }
        result
    }

    /**
     * Issues a quote the wallet pays itself: the destination leg of a transfer
     * or of a request's top-up. It goes through the shared check → mint →
     * verify lane, so it cannot race a sweep or a screen into a second issuance
     * attempt, and it is no payment received. Null when the state is not known.
     */
    suspend fun issueOwnMintQuote(quoteId: String, force: Boolean): MintQuoteInfo? = try {
        refreshPendingMintQuote(quoteId, confirmationOwner = null, force = force).quote
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        // The payment already went out; a failed refresh is just a slow issue.
        AppLogger.wallet.error("Issuing a self-paid quote failed", error)
        null
    }

    /**
     * The one place a quote is reconciled against its mint, so a transfer's
     * issuance is recorded however it was reached — the transfer itself, a
     * sweep, or a screen showing the quote.
     */
    private suspend fun reconcileMintQuote(quoteId: String, force: Boolean): MintQuoteSyncResult {
        val result = mintQuoteSyncService.syncPendingMintQuote(quoteId, force)
        if (result.hasSettledPayment) noteTransferIssued(quoteId)
        return result
    }

    /**
     * Whether a quote on screen has been paid, and whether it has been minted.
     *
     * The quote is watched while this is collected, and completes when nothing
     * more can happen to it: it was paid and issued, or its Lightning invoice
     * ran out unpaid. A reusable offer never completes. What the screen finds
     * paid is issued by the wallet, which finishes that after the screen has
     * gone. [confirmationOwner] is null for a quote the wallet pays itself.
     */
    fun watchMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
    ): Flow<WatchedMintQuote> = focusedMintQuoteMonitor.watch(
        quoteId,
        changes = listOf(mintQuoteUpdates(quoteId), onchainDepositSightings(quoteId)),
        refresh = { id ->
            try {
                refreshPendingMintQuote(id, confirmationOwner).takeIf { it.wasChecked }?.quote
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // Already logged; the next check comes soon enough.
                null
            }
        },
    )

    /** The mint's own updates, for wallets that allow websockets. */
    private fun mintQuoteUpdates(quoteId: String): Flow<Unit> =
        if (useWebsockets()) gateway.subscribeToMintQuote(quoteId) else emptyFlow()

    /**
     * New block explorer sightings of a deposit to a watched address. Until
     * the mint credits a deposit, the explorer is the only source for "in
     * mempool" and confirmations (DESIGN.md → On-chain receive status), and
     * since the mint credits on its own confirmation threshold, each new
     * sighting is a reason to ask it.
     */
    private fun onchainDepositSightings(quoteId: String): Flow<Unit> = flow {
        var lastSighting: OnchainPaymentObservation? = null
        while (true) {
            val found = try {
                // A quote that cannot be read right now is looked at again.
                gateway.storedMintQuote(quoteId)?.let { quote ->
                    if (quote.paymentMethod != PaymentMethodKind.Onchain || quote.amountPaid > 0) return@flow
                    ledger.refreshOnchainDepositObservations(observingQuoteId = quoteId)[quoteId]?.let { quote to it }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                AppLogger.wallet.error("Looking up a deposit failed", error)
                null
            }
            if (found != null && found.second != lastSighting) {
                val (quote, sighting) = found
                lastSighting = sighting
                focusedMintQuoteMonitor.publishDeposit(quote, sighting)
                emit(Unit)
            }
            delay(ONCHAIN_SIGHTING_INTERVAL_MS)
        }
    }

    /** Advisory UI state only; NUT-25 paid/issued counters remain authoritative. */
    fun mintQuoteRetryStatus(quoteId: String) =
        mintQuoteSyncService.retryStatus(quoteId)

    /**
     * Cooldown-gated sync for passive triggers (app start, resume, History
     * open, the foreground poll). Skips when a sync ran within
     * [MINT_QUOTE_SYNC_COOLDOWN_MS]. Pull-to-refresh calls
     * [syncPendingMintQuotes] with `force = true` (explicit user intent).
     * iOS `syncPendingMintQuotesIfStale` parity.
     */
    suspend fun syncPendingMintQuotesIfStale() {
        val last = lastMintQuoteSyncAtMs.get()
        if (last != 0L && System.currentTimeMillis() - last < MINT_QUOTE_SYNC_COOLDOWN_MS) return
        syncPendingMintQuotes(force = false)
    }

    /**
     * Reconcile every persisted mint quote individually. CDK's unissued list
     * deliberately retains all BOLT12 quotes forever, so a reusable offer is
     * checked after dismissal, suspension, and relaunch as well as while its QR
     * is visible. Every path uses [WalletMintQuoteSyncService]'s single lane and
     * verifies `amountPaid` against `amountIssued` before reporting success.
     * Silent by design (iOS parity).
     *
     * @param force when false (poll / startup / History open), the pass only
     *   runs when the gateway lane is idle enough; when true (pull-to-refresh),
     *   it preempts cooldown gating (explicit user intent).
     */
    suspend fun syncPendingMintQuotes(force: Boolean = false): Int {
        val sweep = operations.walletOperation { sweepPendingMintQuotes(force) }
        if (sweep.shouldObserveOnchain) ledger.refreshOnchainDepositObservations()
        return sweep.mintedQuotes
    }

    private class MintQuoteSweep(val mintedQuotes: Int = 0, val shouldObserveOnchain: Boolean = false)

    private suspend fun sweepPendingMintQuotes(force: Boolean): MintQuoteSweep {
        // Passive triggers collapse while an existing pass is active. An
        // explicit user refresh waits its turn instead of being silently
        // discarded — this makes `force` real rather than a documentation-only
        // parameter and matches iOS's coordinated forced lane.
        if (force) {
            mintQuoteSweepMutex.lock()
        } else if (!mintQuoteSweepMutex.tryLock()) {
            return MintQuoteSweep()
        }
        lastMintQuoteSyncAtMs.set(System.currentTimeMillis())
        var recoveredAny = false
        var mintedQuotes = 0
        var selectedQuoteCount = 0
        var completedNormally = false
        var shouldObserveOnchain = false
        try {
            if (force) {
                for (mint in lane.current.mints) {
                    if (operations.gate.isClosed) break
                    val report = runCatching { recoverIncompleteSagas(mint.url) }
                        .onFailure { AppLogger.wallet.error("Mint quote refresh saga recovery failed for ${mint.url}", it) }
                        .getOrNull()
                    if (report != null && (report.recovered > 0L || report.compensated > 0L)) {
                        recoveredAny = true
                    }
                }
            }
            failEndedTransfers()
            val databaseQuotes = runCatching { gateway.listUnissuedMintQuotes() }
                .onFailure { AppLogger.wallet.error("Mint quote ledger scan failed", it) }
                .getOrDefault(emptyList())
            // Read after the ledger, so a transfer quote created a moment ago
            // already has its record.
            val transfers = walletStore.loadMintTransfers()
            val awaitingIssuanceQuoteIds = transfers.awaitingIssuanceMintQuoteIds
            // App intents are a second durable index. Usually these IDs are
            // already in CDK's list; the union also surfaces a missing local
            // quote instead of silently dropping an older/migrated offer.
            val intentQuoteIds = cashuRequestStore.state.value.requests.mapNotNull { it.quoteId }
            // CDK drops a quote from its unissued list the moment it issues,
            // which saga recovery can do without passing through this sweep.
            // A committed transfer's quote stays listed until it is seen issued.
            val probes = probeQuoteIds()
            val unfundedProbeIds = databaseQuotes
                .filter {
                    it.id in probes &&
                        it.amountPaid == 0L &&
                        it.amountIssued == 0L &&
                        it.state == MintQuoteState.Unpaid
                }
                .mapTo(HashSet()) { it.id }
            val quoteIds = (databaseQuotes.map { it.id } + intentQuoteIds + awaitingIssuanceQuoteIds)
                .distinct()
                // A transfer still under review has an invoice nothing will
                // pay until the user confirms.
                .minus(transfers.draftMintQuoteIds)
                // An unfunded network-detection probe nobody was shown stays quiet (§1),
                // but a funded one is always reconciled so money is never stranded.
                .minus(unfundedProbeIds)
                .sorted()
            val selectedQuoteIds = mintQuoteSyncService.selectQuoteIdsForSync(
                quoteIds,
                force,
                reopenedQuoteIds = databaseQuotes.filter {
                    it.paymentMethod == PaymentMethodKind.Onchain && it.amountIssued == 0L
                }.map { it.id }.toSet() +
                    // A transfer's payment can settle after its invoice expired.
                    awaitingIssuanceQuoteIds,
                // The screens that show these check them; the rest still get their turn.
                watchedQuoteIds = if (force) emptySet() else focusedMintQuoteMonitor.watchedQuoteIds,
            )
            selectedQuoteCount = selectedQuoteIds.size

            for (quoteId in selectedQuoteIds) {
                if (operations.gate.isClosed) break
                val result = reconcileMintQuote(quoteId, force)
                result.receivedAmount?.let { amount ->
                    mintedQuotes += 1
                    publishMintQuoteReceipt(
                        quoteId = quoteId,
                        amount = amount,
                        unit = result.unit,
                        confirmationOwner = ReceiveConfirmationOwner.Home,
                    )
                }
                // Each gateway call releases its native mutex. Yield between
                // rows so foreground user work can acquire it before the next
                // maintenance quote; the passive batch itself is capped at two.
                if (!force) yield()
            }
            completedNormally = true
        } finally {
            try {
                val decision = mintQuoteSweepRefreshDecision(
                    force = force,
                    mintedAny = mintedQuotes > 0,
                    recoveredAny = recoveredAny,
                    selectedQuoteCount = if (completedNormally) selectedQuoteCount else 0,
                )
                shouldObserveOnchain = decision.shouldReloadTransactions && !focusedMintQuoteMonitor.isActive
                if (decision.shouldRefreshBalance) ledger.refreshBalance()
                if (decision.shouldReloadTransactions) {
                    ledger.loadTransactions(includeRemoteObservations = false)
                }
            } finally {
                mintQuoteSweepMutex.unlock()
            }
        }
        return MintQuoteSweep(mintedQuotes, shouldObserveOnchain)
    }

    /**
     * Receipt for ecash issued from a mint quote. A transfer's destination
     * quote and a move's deposit quote are the user's own money arriving,
     * never a payment received.
     */
    private fun publishMintQuoteReceipt(
        quoteId: String,
        amount: Long,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ) {
        if (isOwnMoneyMintQuote(quoteId)) return
        receivedPayments.publishReceivedPayment(amount, unit, confirmationOwner)
    }

    private fun isOwnMoneyMintQuote(quoteId: String): Boolean =
        quoteId in walletStore.loadMintTransfers().ownedMintQuoteIds ||
            quoteId in walletStore.loadSavingsMoves().moveMintQuoteIds

    /** The invoice that tops up a mint for a Cashu Request. */
    suspend fun createTopUpQuote(amountSats: Long, targetMintUrl: String): MintQuoteInfo =
        gateway.createMintQuote(
            amount = amountSats,
            method = PaymentMethodKind.Bolt11,
            mintUrl = targetMintUrl,
            unit = "sat",
        ).also { mintQuoteSyncService.rememberMintQuoteTimestamp(it.id) }

    private companion object {
        // Minimum gap between passive mint-quote sync passes. Equal to the
        // foreground poll interval so the poll drives one pass per interval
        // (iOS `mintQuoteSyncCooldown` parity).
        const val MINT_QUOTE_SYNC_COOLDOWN_MS = 10_000L

        // How often a watched deposit address is looked up on the block
        // explorer: polite to a third-party API, and quick against a block.
        const val ONCHAIN_SIGHTING_INTERVAL_MS = 30_000L
    }
}

/**
 * Skip a full history rebuild while a watched quote is unchanged and unpaid
 * (iOS `shouldReloadHistoryAfterMintQuoteRefresh` parity). On-chain quotes
 * always reload, so their row keeps the stage of the deposit.
 */
internal fun shouldReloadHistoryAfterMintQuoteRefresh(
    result: MintQuoteSyncResult,
    hasExistingHistoryRow: Boolean,
): Boolean {
    val quote = result.quote ?: return true
    return quote.paymentMethod == PaymentMethodKind.Onchain ||
        result.minted || result.hasSettledPayment || result.hadOutstandingPayment ||
        (quote.state != MintQuoteState.Unpaid && quote.state != MintQuoteState.Pending) ||
        result.retryStatus.state != MintQuoteRetryState.None || quote.isExpired ||
        (quote.paymentMethod == PaymentMethodKind.Bolt11 && !hasExistingHistoryRow)
}

internal data class MintQuoteSweepRefreshDecision(
    val shouldRefreshBalance: Boolean,
    val shouldReloadTransactions: Boolean,
)

internal fun mintQuoteSweepRefreshDecision(
    force: Boolean,
    mintedAny: Boolean,
    recoveredAny: Boolean,
    selectedQuoteCount: Int,
): MintQuoteSweepRefreshDecision =
    MintQuoteSweepRefreshDecision(
        shouldRefreshBalance = force || mintedAny || recoveredAny,
        shouldReloadTransactions = force || mintedAny || recoveredAny || selectedQuoteCount > 0,
    )
