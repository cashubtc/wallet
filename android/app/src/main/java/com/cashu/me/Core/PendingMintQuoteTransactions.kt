package com.cashu.me.Core

import com.cashu.me.Core.CDK.mintRemovalUrlsMatch
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteRetryState
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction

internal fun pendingMintQuoteTransactions(
    quotes: List<MintQuoteInfo>,
    trackedMintUrls: Set<String>,
    quoteIdsWithTransactions: Set<String>,
    timestamps: MutableMap<String, Long>,
    nowEpochMillis: Long,
    onchainObservations: Map<String, OnchainPaymentObservation> = emptyMap(),
    previousTransactions: List<WalletTransaction> = emptyList(),
    retryStates: Map<String, MintQuoteRetryState> = emptyMap(),
): List<WalletTransaction> =
    quotes.mapNotNull { quote ->
        val mintUrl = quote.mintUrl?.takeIf { stored ->
            trackedMintUrls.any { mintRemovalUrlsMatch(it, stored) }
        } ?: return@mapNotNull null
        // The loader excludes finished custom installments from this set:
        // their remaining quote still needs monitoring.
        if (quote.id in quoteIdsWithTransactions) {
            return@mapNotNull null
        }

        val observation = onchainObservations[quote.id]
            .takeIf { quote.paymentMethod == PaymentMethodKind.Onchain }
        val previous = previousTransactions.firstOrNull {
            it.quoteId == quote.id && it.kind == TransactionKind.Onchain && it.preimage != null
        }.takeIf { quote.paymentMethod == PaymentMethodKind.Onchain }
        // A requested amount is not evidence that an address was funded.
        val fundedAmount = if (quote.paymentMethod == PaymentMethodKind.Onchain) {
            quote.amountPaid.takeIf { it > 0 }
                ?: quote.amountIssued.takeIf { it > 0 }
                ?: observation?.amount
                ?: previous?.amount
        } else if (quote.paymentMethod.isCustom) {
            (maxOf(quote.amount ?: 0, quote.amountPaid) - quote.amountIssued).coerceAtLeast(0)
        } else {
            quote.amount?.takeIf { it > 0 }
                ?: quote.amountPaid.takeIf { it > 0 }
                ?: quote.amountIssued.takeIf { it > 0 }
        }
        // An address nothing has reached yet still lists, amountless, like an
        // unpaid Lightning invoice.
        val isUnfundedAddress = quote.paymentMethod == PaymentMethodKind.Onchain && fundedAmount == null
        val amount = fundedAmount ?: if (isUnfundedAddress) 0L else return@mapNotNull null
        if (amount <= 0 && !isUnfundedAddress) return@mapNotNull null

        // CDK 0.18 quotes carry `updatedAt` (creation time for an untouched
        // quote); the local first-seen map only backfills legacy rows that
        // predate the column.
        val timestamp = if (quote.updatedAtEpochSeconds > 0) {
            quote.updatedAtEpochSeconds * 1000
        } else {
            timestamps.getOrPut(quote.id) { nowEpochMillis }
        }
        // A paid-but-unissued quote stays Pending even past expiry: the invoice
        // settled, and NUT-04 lets the wallet mint it after the invoice expires.
        val isPaid = quote.state == MintQuoteState.Paid ||
            quote.state == MintQuoteState.Issued ||
            quote.amountPaid > 0
        val isUnpaidBolt11 = quote.paymentMethod == PaymentMethodKind.Bolt11 && !isPaid
        val expiry = quote.expiryEpochSeconds ?: 0
        val isPastExpiry = expiry > 0 && nowEpochMillis / 1000 > expiry
        val isExpiredUnpaidRequest = (isUnpaidBolt11 || isUnfundedAddress) && isPastExpiry
        val deposit = if (quote.paymentMethod == PaymentMethodKind.Onchain) {
            onchainDepositStatus(quote, observation, previous, retryStates[quote.id], isPastExpiry)
        } else {
            null
        }
        WalletTransaction(
            id = quote.id,
            amount = amount,
            type = TransactionType.Incoming,
            kind = if (quote.paymentMethod.isCustom) {
                TransactionKind.Custom
            } else if (quote.paymentMethod == PaymentMethodKind.Onchain) {
                TransactionKind.Onchain
            } else {
                TransactionKind.Lightning
            },
            dateEpochMillis = timestamp,
            status = when {
                isExpiredUnpaidRequest -> TransactionStatus.Expired
                isUnfundedAddress -> TransactionStatus.Pending
                !quote.paymentMethod.isCustom &&
                    (quote.state == MintQuoteState.Issued || quote.amountIssued >= amount) ->
                    TransactionStatus.Completed
                else -> TransactionStatus.Pending
            },
            statusNote = deposit?.historyText,
            onchainDeposit = deposit,
            preimage = observation?.txid ?: previous?.preimage,
            mintUrl = mintUrl,
            invoice = quote.request,
            quoteId = quote.id,
            unit = quote.unit,
            paymentMethod = quote.paymentMethod,
            isUnpaidInvoice = isUnpaidBolt11,
            isUnfundedAddress = isUnfundedAddress,
        )
    }

/**
 * One vocabulary with the receive sheet and the receipt. Offline, the last
 * reload's row stands in for the explorer and keeps the stage it reported.
 */
private fun onchainDepositStatus(
    quote: MintQuoteInfo,
    observation: OnchainPaymentObservation?,
    previous: WalletTransaction?,
    retryState: MintQuoteRetryState?,
    isPastExpiry: Boolean,
): OnchainDepositStatus {
    val sighting = observation ?: previous?.let {
        OnchainPaymentObservation(txid = it.preimage.orEmpty(), amount = it.amount, confirmed = false, confirmations = null)
    }
    val status = OnchainDepositStatus.resolve(
        amountPaid = quote.amountPaid,
        amountIssued = quote.amountIssued,
        observation = sighting,
        retryState = retryState ?: MintQuoteRetryState.None,
        isPastExpiry = isPastExpiry,
    )
    if (observation == null && status is OnchainDepositStatus.InMempool) {
        previous?.onchainDeposit?.takeIf { it is OnchainDepositStatus.Confirming }?.let { return it }
    }
    return status
}

internal fun pruneMintQuoteTimestamps(
    transactions: List<WalletTransaction>,
    timestamps: Map<String, Long>,
): Map<String, Long> {
    val quoteIds = transactions
        .filter { transaction ->
            transaction.invoice != null &&
                (transaction.kind == TransactionKind.Lightning || transaction.kind == TransactionKind.Onchain || transaction.kind == TransactionKind.Custom)
        }
        .map { it.quoteId ?: it.id }
        .toSet()
    return timestamps.filterKeys { it in quoteIds }
}

internal fun isPendingMintQuoteTransaction(transaction: WalletTransaction): Boolean =
    transaction.type == TransactionType.Incoming &&
        transaction.status == TransactionStatus.Pending &&
        transaction.invoice != null &&
        (transaction.kind == TransactionKind.Lightning || transaction.kind == TransactionKind.Onchain || transaction.kind == TransactionKind.Custom)
