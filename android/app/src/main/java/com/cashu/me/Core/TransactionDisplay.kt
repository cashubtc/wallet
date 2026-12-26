package com.cashu.me.Core

import java.net.URI
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry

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

    fun qrContent(transaction: WalletTransaction): String? =
        transaction.token ?: transaction.invoice

    /** Live incoming requests share Receive; funded addresses and payments retain receipts. */
    fun liveReceiveQuoteId(transaction: WalletTransaction): String? =
        (transaction.quoteId ?: transaction.id).takeIf {
            transaction.transfer == null && transaction.type == TransactionType.Incoming &&
                transaction.kind != TransactionKind.Ecash && showsQr(transaction)
        }

    /** Pending artifacts retain their QR. Settled offers live in request details, not receipts. */
    fun showsQr(transaction: WalletTransaction): Boolean = when (transaction.kind) {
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
    }

    /** The toast after copying the receipt's QR. "Bitcoin" keeps its capital. */
    fun qrCopiedMessage(transaction: WalletTransaction): String = when (transaction.kind) {
        TransactionKind.Onchain -> "Copied Bitcoin address"
        else -> "Copied ${qrLabel(transaction).replaceFirstChar { it.lowercase() }}"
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

    private fun mintHost(url: String): String =
        runCatching { URI.create(url).host }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
}
