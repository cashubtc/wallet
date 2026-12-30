package com.cashu.me.Models

import kotlinx.serialization.Serializable

@Serializable
enum class MintQuoteState {
    Unpaid,
    Pending,
    Paid,
    Issued,
    Failed,
    Unknown,
}

/** What the wallet can honestly promise after a paid quote fails to issue. */
@Serializable
enum class MintQuoteRetryState {
    None,
    RetryScheduled,
    NeedsAttention,
}

/**
 * Durable maintenance metadata kept outside CDK's money ledger. CDK remains
 * authoritative for paid/issued counters; this record only bounds when the app
 * asks again and preserves retry truth across process restarts.
 */
@Serializable
data class MintQuoteScheduleRecord(
    val firstObservedAtEpochMillis: Long,
    val lastAttemptAtEpochMillis: Long? = null,
    val nextAttemptAtEpochMillis: Long = 0,
    val consecutiveFailures: Int = 0,
    val hadOutstandingPayment: Boolean = false,
    val isReusable: Boolean = false,
    val isComplete: Boolean = false,
)

data class MintQuoteRetryStatus(
    val state: MintQuoteRetryState = MintQuoteRetryState.None,
    val nextRetryAtEpochMillis: Long? = null,
    val failureCount: Int = 0,
)

@Serializable
data class MintQuoteInfo(
    val id: String,
    val request: String,
    val amount: Long?,
    // BOLT12 amountless offers may later display the amount received. Preserve
    // their original shape so they can still be reused after a payment.
    val isAmountless: Boolean = amount == null,
    val paymentMethod: PaymentMethodKind,
    val state: MintQuoteState,
    val expiryEpochSeconds: Long?,
    val mintUrl: String? = null,
    val amountPaid: Long = 0,
    val amountIssued: Long = 0,
    /** Last update timestamp (creation time for an untouched quote). 0 for
     * rows stored before CDK 0.18. */
    val updatedAtEpochSeconds: Long = 0,
    // Unit the quote mints into; poll/redeem must resolve the same-unit wallet.
    val unit: String = "sat",
    // Payer-facing description embedded in a BOLT12 offer. CDK never returns it
    // (write-only on mintQuote), so this is populated from local quote-intent
    // metadata (CashuRequest.memo) — null everywhere else.
    val description: String? = null,
) {
    val isExpired: Boolean
        get() = expiryEpochSeconds != null &&
            expiryEpochSeconds > 0 &&
            System.currentTimeMillis() / 1000 > expiryEpochSeconds

    /** NUT-25's authoritative amount still available for issuance. */
    val mintableAmount: Long
        get() = (amountPaid - amountIssued).coerceAtLeast(0)

    /** A payment is complete only after ecash issuance catches up. */
    val hasSettledPayment: Boolean
        get() = amountPaid > 0 && amountIssued >= amountPaid
}

@Serializable
enum class MeltQuoteState {
    Unpaid,
    Pending,
    Paid,
    Failed,
    Unknown,
}

@Serializable
data class MeltQuoteInfo(
    val id: String,
    val mintUrl: String,
    val amount: Long,
    val feeReserve: Long,
    val paymentMethod: PaymentMethodKind,
    val state: MeltQuoteState,
    val expiryEpochSeconds: Long?,
    val request: String? = null,
    val paymentProof: String? = null,
    /** On-chain melts: the confirmation target of the selected fee option. */
    val estimatedBlocks: Int? = null,
    /**
     * On-chain melts: every fee option the mint offered for this payment
     * (NUT-05 on-chain `fee_options`), the selected one included.
     */
    val onchainFeeOptions: List<OnchainMeltFeeOption> = emptyList(),
    /**
     * The input and swap fees this wallet's proofs add to the melt, learned
     * when the quote was reviewed; null when the melt wasn't prepared for review.
     */
    val preparationFees: MeltPreparationFees? = null,
) {
    val totalAmount: Long get() = amount + feeReserve

    /** The most the melt can cost on top of [amount]: the fee reserve plus any reviewed preparation fees. */
    val maximumFee: Long get() = feeReserve + (preparationFees?.total ?: 0L)

    val isExpired: Boolean
        get() = expiryEpochSeconds != null &&
            expiryEpochSeconds > 0 &&
            System.currentTimeMillis() / 1000 > expiryEpochSeconds
}

/**
 * The fees a prepared melt charges on top of its quote: the mint's input fee
 * on the proofs it spends, and the fee of a swap that makes exact change first.
 * iOS `MeltPreparationFees` parity.
 */
@Serializable
data class MeltPreparationFees(
    val input: Long,
    val swap: Long,
) {
    val total: Long get() = input + swap
}

/** One fee option of a mint's on-chain melt quote. */
@Serializable
data class OnchainMeltFeeOption(
    val estimatedBlocks: Int,
    val feeReserve: Long,
)

@Serializable
enum class MeltSettlement {
    /** The mint paid out; the fee is final when available after recovery. */
    Settled,

    /**
     * The mint accepted the melt for asynchronous (NUT-05) settlement —
     * typical for on-chain. The fee bound includes the quote reserve and
     * prepared input/swap fees until the payment settles; the pending-melt watcher or
     * `syncPendingMeltQuotes` completes the bookkeeping (iOS parity).
     */
    Pending,
}

@Serializable
data class MeltPaymentResult(
    val preimage: String?,
    val amount: Long,
    /** All payment fees including a preparatory swap; upper bound when pending, null if unknown. */
    val feePaid: Long?,
    val mintUrl: String,
    val paymentMethod: PaymentMethodKind? = null,
    val request: String? = null,
    val settlement: MeltSettlement = MeltSettlement.Settled,
)

/** The fee and debit shown on confirmation and receipt screens. */
data class MeltPaymentSummary(
    val amount: Long,
    val fee: Long?,
    val isUpperBound: Boolean,
    val excludesMintFees: Boolean = false,
) {
    constructor(quote: MeltQuoteInfo) : this(quote.amount, quote.feeReserve, true, true)
    constructor(result: MeltPaymentResult) : this(result.amount, result.feePaid, result.settlement == MeltSettlement.Pending)

    val total: Long?
        get() = fee?.let { if (amount < 0 || it < 0 || amount > Long.MAX_VALUE - it) null else amount + it }
    val totalLabel: String get() = if (excludesMintFees) "Amount + fee reserve" else "Total"
}

/** Finalized CDK melt fees exclude the preparatory swap's input fee. */
object MeltFeeAccounting {
    fun adding(fee: Long?, additionalFee: Long?): Long? =
        if (fee == null || additionalFee == null || fee < 0 || additionalFee < 0 || fee > Long.MAX_VALUE - additionalFee) null
        else fee + additionalFee
}
