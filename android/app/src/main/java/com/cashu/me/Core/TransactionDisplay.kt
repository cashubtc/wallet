package com.cashu.me.Core

import java.net.URI
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry

data class TransactionDetailField(
    val label: String,
    val value: String,
    // Full untruncated payload for tap-to-copy rows (the display `value` may be
    // middle-truncated); null = row is not copyable.
    val copyValue: String? = null,
)

object TransactionDisplay {
    // Kind-first, capitalized kind, lowercase verb — single source of truth for
    // rows, the detail title AND title search, so a row and the sheet it opens
    // read identically. [mints] names a transfer's destination; a mint the
    // wallet no longer holds is named by its host (iOS `displayTitle(mints:)`).
    fun title(transaction: WalletTransaction, mints: List<MintInfo> = emptyList()): String = when {
        // Neither received nor sent: both ends are the user's own mints, so
        // the row says where the ecash went.
        transaction.transfer != null -> transaction.transfer.destinationMintUrl.let { url ->
            "Transfer to ${heldMintName(url, mints) ?: mintHost(url.trim())}"
        }
        transaction.isPendingReceiveToken -> "Ecash to claim"
        // A failed Lightning or on-chain payment never left the wallet, so its
        // title says it failed rather than "paid" or "sent" (iOS matches).
        transaction.status == TransactionStatus.Failed &&
            transaction.type == TransactionType.Outgoing &&
            transaction.kind != TransactionKind.Ecash -> "Payment failed"
        transaction.isReclaimedEcash -> "Ecash reclaimed"
        // Still with the mint: "paid" would claim a settlement that hasn't
        // happened. It becomes "Lightning paid" or "Payment failed" once it
        // settles; the muted amount marks it pending, as for sent ecash.
        transaction.isPendingLightningPayment -> "Lightning payment"
        else -> when (transaction.kind) {
            TransactionKind.Custom -> {
                val label = transaction.paymentMethodLabel ?: transaction.paymentMethod?.displayName ?: "Payment"
                val action = when (transaction.status) {
                    TransactionStatus.Pending -> "pending"
                    TransactionStatus.Failed -> "failed"
                    TransactionStatus.Expired -> "expired"
                    TransactionStatus.Completed -> if (transaction.type == TransactionType.Incoming) "received" else "paid"
                }
                "$label $action"
            }
            TransactionKind.Lightning -> when {
                transaction.type != TransactionType.Incoming -> "Lightning paid"
                // Nothing has been received while the invoice awaits payment.
                transaction.isUnpaidInvoice -> "Lightning invoice"
                else -> "Lightning received"
            }
            TransactionKind.Onchain -> when {
                transaction.type != TransactionType.Incoming -> "Bitcoin sent"
                transaction.isUnfundedAddress -> "Bitcoin address"
                // Not received until the ecash is in the wallet, whatever a
                // block explorer says about the transaction.
                transaction.isPendingOnchainDeposit -> "Receiving Bitcoin"
                else -> "Bitcoin received"
            }
            TransactionKind.Ecash -> if (transaction.type == TransactionType.Incoming) {
                "Ecash received"
            } else {
                "Ecash sent"
            }
        }
    }

    /**
     * The line under a row's title. A deposit still on its way says so in
     * place of its time, because its muted amount alone was being missed.
     */
    fun rowSubtitle(transaction: WalletTransaction, relativeTime: String): String =
        if (transaction.isPendingOnchainDeposit) transaction.statusNote ?: "Pending" else relativeTime

    // Explicit, monochrome lifecycle text in the shared receipt inspector.
    fun statusText(transaction: WalletTransaction): String = when {
        // Says which leg is outstanding while the transfer is in flight.
        transaction.transfer != null ->
            if (transaction.status == TransactionStatus.Completed) "Completed" else transaction.displayStatusText
        else -> when (transaction.status) {
            TransactionStatus.Completed -> when (transaction.kind) {
                TransactionKind.Ecash -> "Claimed"
                TransactionKind.Lightning, TransactionKind.Custom -> "Paid"
                TransactionKind.Onchain -> "Confirmed"
            }
            // An incoming deposit names its stage — the same words its History
            // row and the receive sheet use (DESIGN.md → On-chain receive status).
            TransactionStatus.Pending ->
                transaction.statusNote?.takeIf {
                    transaction.kind == TransactionKind.Onchain && transaction.type == TransactionType.Incoming
                } ?: "Pending"
            TransactionStatus.Failed -> if (transaction.isReclaimedEcash) "Reclaimed" else "Failed"
            TransactionStatus.Expired -> "Expired"
        }
    }

    fun qrContent(transaction: WalletTransaction): String? =
        if (transaction.kind == TransactionKind.Custom) transaction.quoteId else transaction.token ?: transaction.invoice

    /** Live incoming requests share Receive; funded addresses and payments retain receipts. */
    fun liveReceiveQuoteId(transaction: WalletTransaction): String? =
        (transaction.quoteId ?: transaction.id).takeIf {
            transaction.transfer == null && transaction.type == TransactionType.Incoming &&
                transaction.kind != TransactionKind.Ecash && transaction.status == TransactionStatus.Pending &&
                showsQr(transaction)
        }

    /** Pending artifacts retain their QR. Settled offers live in request details, not receipts. */
    fun showsQr(transaction: WalletTransaction): Boolean = when (transaction.kind) {
        TransactionKind.Custom -> transaction.quoteId != null
        TransactionKind.Ecash ->
            !transaction.token.isNullOrEmpty() &&
                transaction.type == TransactionType.Outgoing &&
                transaction.status == TransactionStatus.Pending
        TransactionKind.Lightning ->
            !transaction.invoice.isNullOrEmpty() &&
                transaction.status == TransactionStatus.Pending
        // A deposit address is a live request only until money is seen; a
        // funded address is not handed out again, so its receipt retires the QR.
        TransactionKind.Onchain ->
            !transaction.invoice.isNullOrEmpty() &&
                transaction.status == TransactionStatus.Pending &&
                (transaction.type == TransactionType.Outgoing || transaction.isUnfundedAddress)
    }

    /**
     * Keep re-checking the quote while this receipt is open. Separate from the
     * QR: a deposit in the mempool has no QR but is still on its way.
     */
    fun monitorsWhileOpen(transaction: WalletTransaction): Boolean =
        transaction.mintQuoteIdForStatusRefresh != null && transaction.status == TransactionStatus.Pending

    /**
     * Settled-ecash receipt carve-out: a completed ecash transaction keeps a
     * passive Copy of the raw token as a record — never the QR or Share.
     */
    fun copyableContent(transaction: WalletTransaction): String? = when {
        showsQr(transaction) -> qrContent(transaction)
        transaction.kind == TransactionKind.Ecash &&
            transaction.status == TransactionStatus.Completed -> transaction.token
        else -> null
    }

    fun qrLabel(transaction: WalletTransaction): String = when (transaction.kind) {
        TransactionKind.Ecash -> "Ecash token"
        TransactionKind.Lightning -> "Payment request"
        TransactionKind.Onchain -> "Bitcoin address"
        TransactionKind.Custom -> "Quote ID"
    }

    /** The toast after copying the receipt's QR. "Bitcoin" keeps its capital. */
    fun qrCopiedMessage(transaction: WalletTransaction): String = when (transaction.kind) {
        TransactionKind.Onchain -> "Copied Bitcoin address"
        else -> "Copied ${qrLabel(transaction).replaceFirstChar { it.lowercase() }}"
    }

    // Detail rows follow the iOS canon: Status first (monochrome), Date, then
    // conditional essentials — Fee when > 0, Mint, Lightning payment proof,
    // or on-chain Address/Transaction ID. Type/Direction/Unit rows stay dropped;
    // amounts and fees already carry their native unit. A transfer names its
    // two mints as From and To instead. [mintName] resolves a mint URL to the
    // name the wallet knows it by; the host is the fallback.
    fun detailFields(
        transaction: WalletTransaction,
        mintName: (String) -> String = ::mintHost,
    ): List<TransactionDetailField> =
        buildList {
            add(TransactionDetailField("Status", statusText(transaction)))
            add(TransactionDetailField("Date", formatDetailDate(transaction.dateEpochMillis)))
            if (transaction.fee > 0) add(TransactionDetailField("Fee", formatNativeAmount(transaction.fee, transaction.unit)))
            transaction.transfer?.let { transfer ->
                // Both ends are the user's own mints; the Lightning payment
                // between them is plumbing, so its proof is not shown.
                add(TransactionDetailField("From", mintName(transfer.sourceMintUrl)))
                add(TransactionDetailField("To", mintName(transfer.destinationMintUrl)))
                return@buildList
            }
            transaction.mintUrl?.let { add(TransactionDetailField("Mint", mintName(it))) }
            val descriptionHash = transaction.descriptionHash
            if (descriptionHash != null) {
                add(TransactionDetailField("Hash", middleTruncated(descriptionHash), copyValue = descriptionHash))
            } else {
                transaction.displayDescription
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add(TransactionDetailField("Memo", it)) }
            }
            if (transaction.kind == TransactionKind.Onchain) {
                // Address/txid are reference blobs — show the decoder's standard
                // 8…6 short form; tap-to-copy carries the full value.
                transaction.invoice?.let {
                    add(TransactionDetailField("Address", middleTruncated(it), copyValue = it))
                }
                transaction.preimage?.let {
                    add(TransactionDetailField("Transaction ID", middleTruncated(it), copyValue = it))
                }
            } else {
                transaction.preimage?.let {
                    add(TransactionDetailField("Payment Proof", middleTruncated(it), copyValue = it))
                }
            }
        }

    /** `prefix(8)…suffix(6)` middle-truncation, the decoder's convention for
     *  opaque destination blobs; short strings pass through untouched. */
    internal fun middleTruncated(value: String): String =
        if (value.length > 16) "${value.take(8)}…${value.takeLast(6)}" else value

    internal fun formatNativeAmount(amount: Long, unit: String): String =
        if (CurrencyRegistry.isSatoshiUnit(unit)) {
            AmountFormatter().formatSats(amount, includeUnit = true, useBitcoinSymbol = false)
        } else {
            CurrencyAmount(amount, CurrencyRegistry.currencyForMintUnit(unit)).formatted()
        }

    // "Dec 30, 2026 at 2:09 PM", on the phone's clock (iOS TransactionDetailView).
    private fun formatDetailDate(epochMillis: Long): String = DateDisplay().dateAndTime(epochMillis)

    private fun mintHost(url: String): String =
        runCatching { URI.create(url).host }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
}
