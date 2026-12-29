package com.cashu.me.Core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction

data class CashuRequestStoreState(
    val requests: List<CashuRequest> = emptyList(),
    val currentRequestId: String? = null,
) {
    val currentRequest: CashuRequest?
        get() = currentRequestId?.let { id -> requests.firstOrNull { it.id == id } }
}

interface CashuRequestPersistence {
    fun loadCashuRequests(): List<CashuRequest>
    fun saveCashuRequests(requests: List<CashuRequest>)
    var currentCashuRequestId: String?
}

/**
 * Requests change on the main thread and, when history is read, off it. Every
 * change starts from the list the last one left, so changes run one at a time.
 */
class CashuRequestStore(
    private val walletStore: CashuRequestPersistence,
) {
    private val mutableState = MutableStateFlow(loadState())
    val state: StateFlow<CashuRequestStoreState> = mutableState.asStateFlow()

    /**
     * Requests a detail screen is showing. That screen confirms their
     * payments itself, so home leaves out its haptic and announcement.
     */
    private val watchedRequestCounts = mutableMapOf<String, Int>()

    @Synchronized
    fun beginWatching(requestId: String) {
        watchedRequestCounts[requestId] = (watchedRequestCounts[requestId] ?: 0) + 1
    }

    @Synchronized
    fun endWatching(requestId: String) {
        val count = watchedRequestCounts[requestId] ?: return
        if (count > 1) watchedRequestCounts[requestId] = count - 1 else watchedRequestCounts.remove(requestId)
    }

    @Synchronized
    fun isWatching(requestId: String): Boolean = requestId in watchedRequestCounts

    @Synchronized
    fun createNew(
        id: String = CashuRequest.newId(),
        amount: Long? = null,
        unit: String = "sat",
        mints: List<String> = emptyList(),
        memo: String? = null,
        encoded: String,
    ): CashuRequest {
        val request = CashuRequest(
            id = id,
            encoded = encoded,
            amount = amount,
            unit = unit,
            mints = mints,
            memo = memo?.takeIf { it.isNotBlank() },
        )
        val updated = listOf(request) + mutableState.value.requests.filterNot { it.id == request.id }
        persist(updated, request.id)
        return request
    }

    @Synchronized
    fun upsert(request: CashuRequest, makeCurrent: Boolean = true): CashuRequest {
        val updated = listOf(request) + mutableState.value.requests.filterNot { it.id == request.id }
        persist(updated, if (makeCurrent) request.id else mutableState.value.currentRequestId)
        return request
    }

    /**
     * Keep amount/mint edits in place within one currency. A currency change
     * starts a separate intent so payments to old codes retain their unit, and so
     * does [asNew]: the old request stays in History with what it was paid.
     * Encoding must succeed before either intent is persisted.
     */
    @Synchronized
    fun update(
        id: String,
        amount: Long?,
        unit: String,
        mints: List<String>,
        memo: String?,
        asNew: Boolean = false,
        encoded: (String) -> String,
    ): CashuRequest? {
        val existing = request(id) ?: return null
        if (asNew || !existing.unit.equals(unit, ignoreCase = true)) {
            val newId = CashuRequest.newId()
            val newEncoded = encoded(newId)
            return createNew(id = newId, amount = amount, unit = unit, mints = mints, memo = memo, encoded = newEncoded)
        }
        val updatedRequest = existing.copy(
            amount = amount,
            unit = unit,
            mints = mints,
            memo = memo?.takeIf { it.isNotBlank() },
            encoded = encoded(existing.id),
        )
        upsert(updatedRequest, makeCurrent = mutableState.value.currentRequestId == id)
        return updatedRequest
    }

    @Synchronized
    fun upsertQuoteIntent(
        id: String = CashuRequest.newId(),
        quoteId: String,
        quoteKind: String,
        amount: Long?,
        unit: String = "sat",
        mints: List<String> = emptyList(),
        memo: String? = null,
        encoded: String,
    ): CashuRequest {
        // Re-opening an amountless BOLT12 offer must keep its request identity
        // and its accumulated payments. Otherwise every visit creates another
        // history row for the same reusable invoice.
        val existing = mutableState.value.requests.firstOrNull { it.quoteId == quoteId }
        return upsert(
            CashuRequest(
                id = existing?.id ?: id,
                encoded = encoded,
                amount = amount,
                unit = unit,
                mints = mints,
                // Quote-level metadata is immutable (BOLT12 offers can't change
                // their description), so a null memo means "unknown here" and
                // must not wipe the previously stored one.
                memo = memo?.takeIf { it.isNotBlank() } ?: existing?.memo,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: System.currentTimeMillis(),
                lastPresentedAtEpochMillis = existing?.lastPresentedAtEpochMillis,
                quoteId = quoteId,
                quoteKind = quoteKind,
                receivedPayments = existing?.receivedPayments.orEmpty(),
                receivedPaymentIds = existing?.receivedPaymentIds.orEmpty(),
            ),
        )
    }

    @Synchronized
    fun attachPayment(requestId: String, transactionId: String, amount: Long, mintUrl: String? = null) {
        val current = mutableState.value
        val updated = current.requests.map { request ->
            if (request.id != requestId || request.receivedPayments.any { it.transactionId == transactionId }) {
                request
            } else {
                request.copy(
                    receivedPayments = request.receivedPayments + CashuRequestPayment(
                        transactionId = transactionId,
                        amount = amount,
                        receivedAtEpochMillis = System.currentTimeMillis(),
                        mintUrl = mintUrl,
                    ),
                )
            }
        }
        persist(updated, current.currentRequestId)
    }

    /** Remember reuse separately from creation so clearing a memo survives reopening. */
    @Synchronized
    fun markQuotePresented(quoteId: String) {
        val request = mutableState.value.requests.firstOrNull { it.quoteId == quoteId } ?: return
        upsert(request.copy(lastPresentedAtEpochMillis = System.currentTimeMillis()), makeCurrent = false)
    }

    fun lastPresentedAmountlessOffer(mintUrl: String, unit: String): CashuRequest? =
        mutableState.value.requests.filter {
            it.quoteKind == "bolt12" && it.amount == null && mintUrl in it.mints &&
                it.unit.equals(unit, ignoreCase = true)
        }.maxByOrNull { it.lastPresentedAtEpochMillis ?: it.createdAtEpochMillis }

    /**
     * Reconcile received wallet transactions with persistent quote-backed
     * requests. A reusable BOLT12 offer stays as one history item while each
     * incoming payment is attached to it by its stable transaction id.
     */
    @Synchronized
    fun reconcileIncomingQuotePayments(transactions: List<WalletTransaction>) {
        val current = mutableState.value
        val incomingByQuoteId = transactions
            .asSequence()
            .filter { it.type == TransactionType.Incoming }
            .mapNotNull { transaction ->
                transaction.quoteId?.let { quoteId -> quoteId to transaction }
            }
            .groupBy({ it.first }, { it.second })
        if (incomingByQuoteId.isEmpty()) return

        var changed = false
        val updated = current.requests.map { request ->
            val quoteId = request.quoteId ?: return@map request
            val payments = request.receivedPayments.toMutableList()
            incomingByQuoteId[quoteId].orEmpty().forEach { transaction ->
                val existingIndex = payments.indexOfFirst { it.transactionId == transaction.id }
                if (existingIndex == -1) {
                    payments += CashuRequestPayment(
                        transactionId = transaction.id,
                        amount = transaction.amount,
                        receivedAtEpochMillis = transaction.dateEpochMillis,
                        mintUrl = transaction.mintUrl,
                    )
                    changed = true
                } else if (
                    // When offline, the pending-quote fallback is keyed by the
                    // quote itself and reports its latest aggregate amount.
                    // Refresh that synthetic entry instead of double-counting.
                    transaction.id == quoteId &&
                    transaction.amount > payments[existingIndex].amount
                ) {
                    payments[existingIndex] = payments[existingIndex].copy(
                        amount = transaction.amount,
                        receivedAtEpochMillis = transaction.dateEpochMillis,
                    )
                    changed = true
                }
            }
            request.takeIf { payments == request.receivedPayments }
                ?: request.copy(receivedPayments = payments)
        }
        if (changed) persist(updated, current.currentRequestId)
    }

    @Synchronized
    fun delete(id: String) {
        val current = mutableState.value
        val updated = current.requests.filterNot { it.id == id }
        val nextCurrent = current.currentRequestId.takeUnless { it == id }
        persist(updated, nextCurrent)
    }

    fun request(id: String): CashuRequest? =
        mutableState.value.requests.firstOrNull { it.id == id }

    @Synchronized
    fun reload() {
        mutableState.value = loadState()
    }

    /** Clear both observable and persisted request state before changing wallets. */
    fun resetForWalletBoundary() {
        reset()
    }

    @Synchronized
    fun reset() {
        persist(emptyList(), null)
    }

    private fun loadState(): CashuRequestStoreState {
        val requests = walletStore.loadCashuRequests()
        val currentId = walletStore.currentCashuRequestId
            ?.takeIf { id -> requests.any { it.id == id } }
        if (currentId != walletStore.currentCashuRequestId) {
            walletStore.currentCashuRequestId = currentId
        }
        return CashuRequestStoreState(
            requests = requests.sortedByDescending { it.createdAtEpochMillis },
            currentRequestId = currentId,
        )
    }

    private fun persist(requests: List<CashuRequest>, currentRequestId: String?) {
        val normalized = requests.map { it.withLegacyPaymentFallback() }
            .sortedByDescending { it.createdAtEpochMillis }
        walletStore.saveCashuRequests(normalized)
        walletStore.currentCashuRequestId = currentRequestId
        mutableState.value = CashuRequestStoreState(
            requests = normalized,
            currentRequestId = currentRequestId,
        )
    }
}
