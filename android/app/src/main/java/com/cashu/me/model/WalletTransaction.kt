package com.cashu.me.model

import kotlinx.serialization.Serializable
import com.cashu.me.quotes.OnchainDepositStatus
import com.cashu.me.requests.PaymentRequestDecoder

@Serializable
data class WalletTransaction(
    val id: String,
    val amount: Long,
    val type: TransactionType,
    val kind: TransactionKind,
    val dateEpochMillis: Long,
    val memo: String? = null,
    val status: TransactionStatus,
    val statusNote: String? = null,
    /** An incoming on-chain deposit's stage, which [statusNote] words for the row. */
    val onchainDeposit: OnchainDepositStatus? = null,
    val mintUrl: String? = null,
    val preimage: String? = null,
    val token: String? = null,
    val invoice: String? = null,
    val fee: Long = 0,
    /** Mint account unit for [amount] and [fee] (sat, usd, eur, or custom). */
    val unit: String = "sat",
    /**
     * CDK wallet-saga (operation) id backing this transaction, when the row
     * came from CDK. Pending sent tokens use it for claim checks / revoke;
     * null for app-synthesized rows (quotes, held receives).
     */
    val sagaId: String? = null,
    val quoteId: String? = null,
    val cashuRequestId: String? = null,
    /** Incoming ecash held for user approval ("Receive later" / NUT-18). Opens
     * the claim flow instead of a plain receipt. iOS parity. */
    val isPendingReceiveToken: Boolean = false,
    /** BOLT11 mint quote still awaiting payment — titles the row "Lightning invoice". */
    val isUnpaidInvoice: Boolean = false,
    /** On-chain deposit address nothing has reached yet — titles the row
     * "Bitcoin address" and carries no amount until a deposit is seen. */
    val isUnfundedAddress: Boolean = false,
    /** Explicit CDK method; absent in older cached history. */
    val paymentMethod: PaymentMethodKind? = null,
    /**
     * Set when this row stands for a whole transfer between two held mints
     * rather than for the Lightning payment that carried it.
     */
    val transfer: MintTransferLeg? = null,
    /**
     * Set when this row is a transaction of the wallet's own on-chain rail
     * (BDK), not a mint's: paid or received on-chain, visible on the chain.
     * These rows are merged in for display and never cached with CDK history,
     * so the field is never stored either.
     */
    @kotlinx.serialization.Transient
    val onchainRail: OnchainRailDetails? = null,
    /**
     * Set when this row stands for a whole move between Savings and
     * Spending, folding the Savings transaction and the mint's deposit or
     * melt into one row (`SavingsMoveProjection`). Built for display only,
     * never stored.
     */
    @kotlinx.serialization.Transient
    val savingsMove: SavingsMoveDetails? = null,
) {
    /**
     * A move between the wallet's own places or a transfer between its own
     * mints: neither received nor sent.
     */
    val isOwnTransfer: Boolean
        get() = transfer != null || savingsMove != null

    /** Private: Yes for every ecash-rail row, No for the on-chain rail. */
    val isPrivate: Boolean
        get() = onchainRail == null

    val displayDescription: String?
        get() = memo?.takeIf(String::isNotBlank) ?: PaymentRequestDecoder.description(invoice)

    /** Display the decoder's hashed Lightning description as a copyable reference. */
    val descriptionHash: String?
        get() {
            if (kind != TransactionKind.Lightning) return null
            val description = displayDescription?.trim() ?: return null
            if (!description.startsWith("Hash:")) return null
            return description.removePrefix("Hash:").trim().takeIf { hash ->
                hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            }
        }

    /**
     * Sent ecash the user took back. CDK closes a reclaimed send as failed, but
     * nothing failed: the ecash is back in the wallet, so it reads as
     * reclaimed, the word the Pending Ecash screen uses, and shows no X.
     */
    val isReclaimedEcash: Boolean
        get() = transfer == null && kind == TransactionKind.Ecash &&
            type == TransactionType.Outgoing && status == TransactionStatus.Failed

    /** An outgoing Lightning payment the mint hasn't settled yet; not paid until it settles. */
    val isPendingLightningPayment: Boolean
        get() = transfer == null && kind == TransactionKind.Lightning &&
            type == TransactionType.Outgoing && status == TransactionStatus.Pending

    /** Failed in a way to show as a failure (the row's X, the receipt's red glyph). A reclaimed send is not one. */
    val showsFailure: Boolean
        get() = status == TransactionStatus.Failed && !isReclaimedEcash

    val displayStatusText: String
        get() = when {
            isReclaimedEcash -> "Reclaimed"
            status == TransactionStatus.Pending -> statusNote ?: status.displayText
            else -> status.displayText
        }

    /** Bitcoin has arrived, but the mint has not issued its ecash yet. */
    val isPendingOnchainDeposit: Boolean
        get() = kind == TransactionKind.Onchain && type == TransactionType.Incoming &&
            status == TransactionStatus.Pending && !isUnfundedAddress && onchainRail == null

    /** Quiet Pending rule: expired never credited the balance, so it keeps the bare muted amount. */
    val isUnsettled: Boolean
        get() = status == TransactionStatus.Pending || status == TransactionStatus.Expired

    /**
     * Mint-quote id to re-check when opening this row's detail, if any.
     * Incoming unsettled mint quotes and reusable offers (not ecash or melts).
     * Expired unpaid invoices are included so a late-paid NUT-04
     * quote can still mint after the invoice timer.
     */
    val mintQuoteIdForStatusRefresh: String?
        get() {
            // The wallet's own on-chain transactions have no mint quote.
            if (onchainRail != null) return null
            // A transfer still arriving is waiting on its destination quote.
            if (transfer != null) {
                return if (status == TransactionStatus.Pending) transfer.destinationQuoteId else null
            }
            if (type != TransactionType.Incoming) return null
            if (kind != TransactionKind.Lightning && kind != TransactionKind.Onchain) return null
            if (invoice == null) return null
            val reusableOffer = kind == TransactionKind.Lightning &&
                status == TransactionStatus.Completed && invoice.startsWith("lno", ignoreCase = true)
            if (status != TransactionStatus.Pending && status != TransactionStatus.Expired && !reusableOffer) return null
            return quoteId ?: id
        }
}

/**
 * What the on-chain rail knows about one of its transactions, for the row's
 * confirmations line and the detail's Fee rate, Block height, Explorer and
 * Speed up (docs/product/onchain-wallet.md §2).
 */
@Serializable
data class OnchainRailDetails(
    val txid: String,
    /** `OnchainNetwork.raw`. */
    val network: String,
    val confirmations: Int,
    val blockHeight: Int? = null,
    val feeRateSatPerVb: Double? = null,
    val canSpeedUp: Boolean = false,
    val explorerUrl: String? = null,
) {
    companion object {
        const val SettledConfirmations = 3
    }
}

/**
 * The two ends of a transfer between held mints, carried by the one row that
 * represents it.
 */
@Serializable
data class MintTransferLeg(
    val recordId: String,
    val sourceMintUrl: String,
    val destinationMintUrl: String,
    /** Re-checked from the row's detail while the transfer is still arriving. */
    val destinationQuoteId: String,
)

@Serializable
enum class TransactionType {
    Incoming,
    Outgoing,
}

@Serializable
enum class TransactionKind {
    Ecash,
    Lightning,
    Onchain,
}

@Serializable
enum class TransactionStatus {
    Pending,
    Completed,
    Failed,
    Expired;

    val displayText: String
        get() = when (this) {
            Pending -> "Pending"
            Completed -> "Completed"
            Failed -> "Failed"
            Expired -> "Expired"
        }
}

/**
 * Resolve the live row for a detail screen opened with [openId] (and the
 * open-time [openQuoteId]). Pending quote rows use `id == quoteId`; once
 * minting starts CDK replaces them with a saga-derived transaction id that
 * still carries `quoteId`, so fall back to the quoteId to keep following the
 * row as it flips Pending → Completed in place. Rows are newest-first, so a
 * reusable offer resolves to its latest payment. iOS `liveDetail` parity.
 */
internal fun List<WalletTransaction>.liveDetail(
    openId: String,
    openQuoteId: String? = null,
): WalletTransaction? =
    firstOrNull { it.id == openId }
        ?: firstOrNull { it.quoteId != null && it.quoteId == openQuoteId }

/** CDK may omit a mint transaction's memo and request after settlement. */
internal fun WalletTransaction.restoringDescription(requests: List<CashuRequest>): WalletTransaction {
    val description = displayDescription ?: requests.firstOrNull { request ->
        type == TransactionType.Incoming && unit.equals(request.unit, ignoreCase = true) &&
            (request.receivedPayments.any { it.transactionId == id } || cashuRequestId == request.id ||
                (quoteId != null && quoteId == request.quoteId &&
                    request.mints.any { it.trimEnd('/') == mintUrl?.trimEnd('/') }))
    }?.displayDescription
    return if (description == memo) this else copy(memo = description)
}
