package com.cashu.me.wallet

import com.cashu.me.cdk.CdkWalletGateway
import com.cashu.me.history.MintReceiptProjection
import com.cashu.me.history.MintTransferProjection
import com.cashu.me.history.pendingMintQuoteTransactions
import com.cashu.me.history.pendingReceiveTokenTransactions
import com.cashu.me.history.pruneMintQuoteTimestamps
import com.cashu.me.mints.mintDisplayName
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryState
import com.cashu.me.model.MintTransferRecord
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.model.ownedMintQuoteIds
import com.cashu.me.model.restoringDescription
import com.cashu.me.quotes.MintQuoteSchedulePolicy
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.quotes.OnchainExplorer
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.storage.WalletStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal data class WalletTransactionLoadResult(
    val transactions: List<WalletTransaction>,
    /**
     * The rows from before transfers are folded into single rows. A failed
     * read falls back to these, so a folded row is never folded twice.
     */
    val cachedRows: List<WalletTransaction>,
    val mintQuoteTimestamps: Map<String, Long>,
    /** Sent tokens found again in their send saga, by transaction id. */
    val recoveredTokens: Map<String, String>,
)

/**
 * Assembles History from CDK's own transaction store.
 *
 * CDK 0.18 tracks the full transaction lifecycle (pending / completed /
 * failed) with stable saga-derived ids, including in-flight sends, melts, and
 * mints, so this loader is a thin projection: CDK rows + token strings from
 * the txId-keyed token store + synthesized rows for quotes that have no
 * transaction yet (unpaid invoices, paid-not-yet-minted quotes) + incoming
 * ecash held for user approval.
 */
internal class WalletTransactionLoader(
    private val walletStore: WalletStore,
    private val gateway: CdkWalletGateway,
    /** Network-detection probe quotes (§1): never a History row or an observed address. */
    private val probeQuoteIds: () -> Set<String> = { emptySet() },
    private val observeOnchainPayment: suspend (String, String?, Long, Long) -> OnchainPaymentObservation? =
        OnchainExplorer::observePayment,
) {
    /** Stores nothing: the caller decides whether the result is still wanted, and hands it to [save]. */
    suspend fun read(
        mints: List<MintInfo>,
        includeRemoteObservations: Boolean = true,
        observingQuoteId: String? = null,
        precomputedObservations: Map<String, OnchainPaymentObservation> = emptyMap(),
    ): WalletTransactionLoadResult {
        val trackedMintUrls = mints.map { it.url }.toSet()
        val savedTokens = walletStore.loadSavedTokens()
        val pendingReceiveTokens = walletStore.loadPendingReceiveTokens()
        val previous = walletStore.loadTransactions().filter { !it.isPendingReceiveToken }
        // Synthesized invoice rows use the quote id as their row id; CDK rows
        // use transaction ids. Only CDK rows may suppress a fresh quote read.
        val previousAccountTransactions = previous.filter { it.id != it.quoteId }
        val remote = try {
            gateway.storedAccounts().filter { account ->
                mints.any { com.cashu.me.cdk.mintRemovalUrlsMatch(it.url, account.mintUrl) }
            }.flatMap { account ->
                try {
                    gateway.listTransactions(mapOf(account.mintUrl to listOf(account.unit)))
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    previousAccountTransactions.filter { it.unit == account.unit && com.cashu.me.cdk.mintRemovalUrlsMatch(it.mintUrl.orEmpty(), account.mintUrl) }
                }
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            previousAccountTransactions.filter { tx -> mints.any { com.cashu.me.cdk.mintRemovalUrlsMatch(it.url, tx.mintUrl.orEmpty()) } }
        }
        val remoteWithSavedTokens = remote
            .map { transaction ->
                if (transaction.kind == TransactionKind.Ecash && transaction.token == null) {
                    transaction.copy(token = savedTokens[transaction.id])
                } else {
                    transaction
                }
            }
        // A sent token's string survives in the send saga until the token is
        // claimed. Backfill rows that predate the transaction-id-keyed token
        // store (e.g. sends recorded by an older app version) from the saga.
        val recoveredTokens = mutableMapOf<String, String>()
        val remoteWithTokens = remoteWithSavedTokens.map { transaction ->
            if (
                transaction.kind == TransactionKind.Ecash &&
                transaction.type == TransactionType.Outgoing &&
                transaction.status == TransactionStatus.Pending &&
                transaction.token == null &&
                transaction.sagaId != null
            ) {
                val token = runCatching { gateway.pendingSendTokenFromSaga(transaction.sagaId) }
                    .getOrNull()
                if (token != null) {
                    recoveredTokens[transaction.id] = token
                    transaction.copy(token = token)
                } else {
                    transaction
                }
            } else {
                transaction
            }
        }
        // A credited deposit whose ecash keeps failing reads "Retrying", not
        // "Adding to wallet…" (one vocabulary with the receive sheet).
        val retryStates = walletStore.loadMintQuoteSchedules()
            .mapValues { (_, record) -> MintQuoteSchedulePolicy.retryStatus(record).state }
        val remoteWithStages = remoteWithTokens.map { transaction ->
            if (
                transaction.kind == TransactionKind.Onchain &&
                transaction.type == TransactionType.Incoming &&
                transaction.status == TransactionStatus.Pending
            ) {
                // CDK records a deposit's mint while it is in flight: the mint
                // has credited it and the ecash is landing.
                val deposit = OnchainDepositStatus.resolve(
                    amountPaid = transaction.amount,
                    amountIssued = 0,
                    observation = null,
                    retryState = transaction.quoteId?.let { retryStates[it] } ?: MintQuoteRetryState.None,
                    isPastExpiry = false,
                )
                transaction.copy(statusNote = deposit.historyText, onchainDeposit = deposit)
            } else {
                transaction
            }
        }
        val quoteIdsWithTransactions = remoteWithStages.mapNotNull { it.quoteId }.toSet()
        val mintQuoteTimestamps = walletStore.loadMintQuoteTimestamps().toMutableMap()
        val quoteRead = runCatching { gateway.listUnissuedMintQuotes() }
        quoteRead.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
        // A transfer's destination quote is paid by the wallet itself, so it is
        // never an invoice the user is waiting on. Read after the quotes, so a
        // quote created a moment ago already has its record.
        val transfers = walletStore.loadMintTransfers()
        val transferQuoteIds = transfers.ownedMintQuoteIds
        val unissuedMintQuotes = visibleUnissuedMintQuotes(
            quotes = quoteRead.getOrDefault(emptyList()),
            transferQuoteIds = transferQuoteIds,
            probeQuoteIds = probeQuoteIds(),
        )
        val retainedQuotes = if (quoteRead.isFailure) previous.filter {
            it.id == it.quoteId && it.id !in quoteIdsWithTransactions && it.id !in transferQuoteIds &&
                trackedMintUrls.any { tracked -> com.cashu.me.cdk.mintRemovalUrlsMatch(tracked, it.mintUrl.orEmpty()) }
        } else emptyList()
        // Observe addresses before building rows: amountless quotes have no
        // paid amount until the mint's confirmation threshold is reached.
        val observations = mutableMapOf<String, OnchainPaymentObservation>()
        observations.putAll(precomputedObservations)
        if (includeRemoteObservations) {
            val fetched = observeOnchainQuotes(
                quotes = unissuedMintQuotes,
                trackedMintUrls = trackedMintUrls,
                quoteIdsWithTransactions = quoteIdsWithTransactions,
                mintQuoteTimestamps = mintQuoteTimestamps,
                observingQuoteId = observingQuoteId,
            )
            observations.putAll(fetched)
        }
        val pendingQuoteTransactions = pendingMintQuoteTransactions(
            quotes = unissuedMintQuotes,
            trackedMintUrls = trackedMintUrls,
            quoteIdsWithTransactions = quoteIdsWithTransactions,
            timestamps = mintQuoteTimestamps,
            nowEpochMillis = System.currentTimeMillis(),
            onchainObservations = observations,
            previousTransactions = previous,
            retryStates = retryStates,
        )
        val requests = walletStore.loadCashuRequests()
        val receiveTokenTransactions = pendingReceiveTokenTransactions(pendingReceiveTokens)
        // Row id spaces are disjoint by construction (saga-derived tx ids,
        // mint-issued quote ids, random pending-receive ids) and quote-backed
        // rows are skipped once CDK owns a transaction for the quote.
        // ID dedupe removes repeated reads. BOLT11 attempts additionally project
        // to one receipt without modifying CDK records.
        val merged = (remoteWithStages + pendingQuoteTransactions + retainedQuotes + receiveTokenTransactions)
            .map { it.restoringDescription(requests) }
            .distinctBy { it.id }
            .let(MintReceiptProjection::project)
            .sortedByDescending { it.dateEpochMillis }
        return WalletTransactionLoadResult(
            transactions = foldingTransfers(merged, transfers, mints),
            cachedRows = merged,
            mintQuoteTimestamps = pruneMintQuoteTimestamps(merged, mintQuoteTimestamps),
            recoveredTokens = recoveredTokens,
        )
    }

    /** Runs in [WalletStateLane.change], so tokens sent during the read are kept. */
    fun save(result: WalletTransactionLoadResult) {
        if (result.recoveredTokens.isNotEmpty()) {
            walletStore.saveSavedTokens(walletStore.loadSavedTokens() + result.recoveredTokens)
        }
        walletStore.saveTransactions(result.cachedRows)
        walletStore.saveMintQuoteTimestamps(result.mintQuoteTimestamps)
    }

    /**
     * Observe unissued on-chain deposit quotes concurrently without blocking
     * local SQLite history reads behind block-explorer HTTP timeouts.
     */
    suspend fun observeUnissuedOnchainDeposits(
        mints: List<MintInfo>,
        observingQuoteId: String? = null,
    ): Map<String, OnchainPaymentObservation> {
        val trackedMintUrls = mints.map { it.url }.toSet()
        if (trackedMintUrls.isEmpty()) return emptyMap()
        val quoteRead = runCatching { gateway.listUnissuedMintQuotes() }
        quoteRead.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
        val transferQuoteIds = walletStore.loadMintTransfers().ownedMintQuoteIds
        val unissuedMintQuotes = quoteRead.getOrDefault(emptyList()).filterNot { it.id in transferQuoteIds }
        if (unissuedMintQuotes.isEmpty()) return emptyMap()
        val quoteIdsWithTransactions = walletStore.loadTransactions()
            .filter { !it.isPendingReceiveToken && it.id != it.quoteId }
            .mapNotNull { it.quoteId }
            .toSet()
        val mintQuoteTimestamps = walletStore.loadMintQuoteTimestamps().toMutableMap()
        return observeOnchainQuotes(
            quotes = unissuedMintQuotes,
            trackedMintUrls = trackedMintUrls,
            quoteIdsWithTransactions = quoteIdsWithTransactions,
            mintQuoteTimestamps = mintQuoteTimestamps,
            observingQuoteId = observingQuoteId,
        )
    }

    private suspend fun observeOnchainQuotes(
        quotes: List<MintQuoteInfo>,
        trackedMintUrls: Set<String>,
        quoteIdsWithTransactions: Set<String>,
        mintQuoteTimestamps: MutableMap<String, Long>,
        observingQuoteId: String?,
    ): Map<String, OnchainPaymentObservation> {
        val candidates = quotes.mapNotNull { quote ->
            if ((observingQuoteId != null && observingQuoteId != quote.id) ||
                quote.paymentMethod != PaymentMethodKind.Onchain ||
                trackedMintUrls.none { com.cashu.me.cdk.mintRemovalUrlsMatch(it, quote.mintUrl.orEmpty()) } ||
                quote.id in quoteIdsWithTransactions
            ) {
                return@mapNotNull null
            }
            val createdAt = if (quote.updatedAtEpochSeconds > 0) {
                quote.updatedAtEpochSeconds * 1000
            } else {
                mintQuoteTimestamps.getOrPut(quote.id) { System.currentTimeMillis() }
            }
            quote to createdAt
        }
        if (candidates.isEmpty()) return emptyMap()

        val observed = coroutineScope {
            candidates.map { (quote, createdAt) ->
                async {
                    val observation = observeOnchainPayment(
                        quote.request,
                        quote.mintUrl,
                        1,
                        createdAt,
                    )
                    observation?.let { quote.id to it }
                }
            }.awaitAll().filterNotNull().toMap()
        }
        if (observed.isNotEmpty()) {
            val preimages = walletStore.loadPaymentPreimages().toMutableMap()
            var dirty = false
            observed.forEach { (quoteId, observation) ->
                if (preimages[quoteId] != observation.txid) {
                    preimages[quoteId] = observation.txid
                    dirty = true
                }
            }
            if (dirty) {
                walletStore.savePaymentPreimages(preimages)
            }
        }
        return observed
    }

    /** The cached history as [read] would show it, before the wallet runtime is up. */
    fun cached(mints: List<MintInfo>): List<WalletTransaction> =
        // The persisted cache can predate id dedupe; it is shown before any refresh.
        foldingTransfers(walletStore.loadTransactions().distinctBy { it.id }, walletStore.loadMintTransfers(), mints)

    private fun foldingTransfers(
        rows: List<WalletTransaction>,
        transfers: List<MintTransferRecord>,
        mints: List<MintInfo>,
    ): List<WalletTransaction> =
        MintTransferProjection.project(rows, transfers) { mintDisplayName(it, mints) }
}

/** CDK stores an independent wallet per (mint, unit), including transaction history. */
internal fun transactionUnitsByMint(mints: List<MintInfo>): Map<String, List<String>> =
    mints.associate { mint ->
        val units = buildList {
            add("sat")
            addAll(mint.units)
        }.map(String::trim)
            .filter(String::isNotEmpty)
            .distinctBy(String::lowercase)
        mint.url to units
    }

/**
 * The unissued mint quotes History lists and observes: not a transfer's own
 * quote (the wallet pays it), and not a network-detection probe nobody has
 * been shown (docs/product/onchain-wallet.md §1 "Network").
 */
internal fun visibleUnissuedMintQuotes(
    quotes: List<com.cashu.me.model.MintQuoteInfo>,
    transferQuoteIds: Set<String>,
    probeQuoteIds: Set<String>,
): List<com.cashu.me.model.MintQuoteInfo> =
    quotes.filterNot { quote ->
        quote.id in transferQuoteIds ||
            (quote.id in probeQuoteIds &&
                quote.amountPaid == 0L &&
                quote.amountIssued == 0L &&
                quote.state == com.cashu.me.model.MintQuoteState.Unpaid)
    }
