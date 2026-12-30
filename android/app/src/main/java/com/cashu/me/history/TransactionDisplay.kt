package com.cashu.me.history

import com.cashu.me.requests.PaymentRequestParser
import java.net.URI
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.DateDisplay
import com.cashu.me.mints.heldMintName
import com.cashu.me.model.MintInfo
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction

data class TransactionDetailField(
    val label: String,
    val value: String,
    // Full untruncated payload for tap-to-copy rows (the display `value` may be
    // middle-truncated); null = row is not copyable.
    val copyValue: String? = null,
    /** Forces the value's typeface; null leaves it to the screen's label rules. */
    val monospaced: Boolean? = null,
    /** What the toast says after a copy; null lets the screen word it from the label. */
    val copyMessage: String? = null,
)

object TransactionDisplay {
    // Kind-first, capitalized kind, lowercase verb — single source of truth for
    // rows, the detail title AND title search, so a row and the sheet it opens
    // read identically. [mints] names a transfer's destination; a mint the
    // wallet no longer holds is named by its host (iOS `displayTitle(mints:)`).
    fun title(transaction: WalletTransaction, mints: List<MintInfo> = emptyList()): String = when {
        // A move between Savings and Spending is one row for its two legs.
        transaction.savingsMove != null ->
            if (transaction.status == TransactionStatus.Failed) "Move failed" else transaction.savingsMove.direction.doneTitle
        // Savings reads like the mint's on-chain deposits and withdrawals:
        // one wallet, one vocabulary. Which source moved it shows only in the
        // detail's From / To row ("Spending · <mint>" or "Savings").
        transaction.onchainRail != null ->
            if (transaction.type == TransactionType.Incoming) "Bitcoin received" else "Bitcoin sent"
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
    fun rowSubtitle(transaction: WalletTransaction, relativeTime: String): String = when {
        transaction.isPendingOnchainDeposit -> transaction.statusNote ?: "Pending"
        // A Savings payment says "Pending" until its first confirmation, then the date.
        transaction.onchainRail != null || transaction.savingsMove != null -> transaction.statusNote ?: relativeTime
        else -> relativeTime
    }

    // Explicit, monochrome lifecycle text in the shared receipt inspector.
    fun statusText(transaction: WalletTransaction): String = when {
        transaction.savingsMove != null -> savingsMoveStatusText(transaction.savingsMove, transaction.status)
        transaction.onchainRail != null -> onchainStatusText(transaction.onchainRail.confirmations)
        // Says which leg is outstanding while the transfer is in flight.
        transaction.transfer != null ->
            if (transaction.status == TransactionStatus.Completed) "Completed" else transaction.displayStatusText
        else -> when (transaction.status) {
            TransactionStatus.Completed -> when (transaction.kind) {
                TransactionKind.Ecash -> "Claimed"
                TransactionKind.Lightning -> "Paid"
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
        // The on-chain rail's own payments carry no request at all.
        TransactionKind.Onchain ->
            transaction.onchainRail == null &&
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

    // Detail rows follow the iOS canon: Status first (monochrome), Date, then
    // conditional essentials — Fee when > 0, Mint, Lightning payment proof,
    // or on-chain Address/Transaction ID. Type/Direction/Unit rows stay dropped;
    // amounts and fees already carry their native unit. A transfer names its
    // two mints as From and To instead. [mintName] resolves a mint URL to the
    // name the wallet knows it by; the host is the fallback.
    fun detailFields(
        transaction: WalletTransaction,
        // Once the wallet has Savings, a Bitcoin payment's source is named
        // ("Spending · <mint>"); a Cashu-only wallet's receipts stay as they were.
        showsPrivacy: Boolean = false,
        useBitcoinSymbol: Boolean = false,
        mintName: (String) -> String = ::mintHost,
    ): List<TransactionDetailField> =
        savingsMoveDetailFields(transaction, useBitcoinSymbol, mintName)
            ?: bitcoinSendDetailFields(transaction, showsPrivacy, useBitcoinSymbol, mintName)
            ?: bitcoinReceiveDetailFields(transaction, showsPrivacy, mintName) ?: buildList {
            add(TransactionDetailField("Status", statusText(transaction)))
            add(TransactionDetailField("Date", formatDetailDate(transaction.dateEpochMillis)))
            // Always "N sat", as iOS shows it; only the Bitcoin receipt rows
            // above follow the ₿ symbol setting.
            if (transaction.fee > 0) add(TransactionDetailField("Fee", formatNativeAmount(transaction.fee, transaction.unit)))
            transaction.transfer?.let { transfer ->
                // Both ends are the user's own mints; the Lightning payment
                // between them is plumbing, so its proof is not shown.
                add(TransactionDetailField("From", mintName(transfer.sourceMintUrl)))
                add(TransactionDetailField("To", mintName(transfer.destinationMintUrl)))
                return@buildList
            }
            transaction.mintUrl?.let { url -> add(TransactionDetailField("Mint", mintName(url))) }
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

    const val SavingsSource = "Savings"

    /** "Spending · <mint>": ecash at one of the user's mints (onchain-wallet.md §1). */
    fun spendingSource(mintName: String): String = "Spending · $mintName"

    /**
     * A Bitcoin send's receipt reads the same whichever source paid it
     * (docs/product/onchain-wallet.md §8): Amount, To, Network fee, Total,
     * From ("Spending · <mint>" or "Savings"), then Status and Date, then the rail's extras (the wallet's
     * fee rate and block height; the transaction ID). Null for anything that
     * isn't an outgoing on-chain payment.
     */
    private fun bitcoinSendDetailFields(
        transaction: WalletTransaction,
        showsPrivacy: Boolean,
        useBitcoinSymbol: Boolean,
        mintName: (String) -> String,
    ): List<TransactionDetailField>? {
        if (transaction.type != TransactionType.Outgoing) return null
        val rail = transaction.onchainRail
        if (rail == null && transaction.kind != TransactionKind.Onchain) return null
        val unit = transaction.unit
        return buildList {
            add(TransactionDetailField("Amount", formatNativeAmount(transaction.amount, unit, useBitcoinSymbol), monospaced = true))
            transaction.invoice?.let(PaymentRequestParser::normalizeBitcoinRequest)?.let { address ->
                add(
                    TransactionDetailField(
                        label = "To",
                        value = middleTruncated(address),
                        copyValue = address,
                        monospaced = true,
                        copyMessage = "Copied Bitcoin address",
                    ),
                )
            }
            add(
                TransactionDetailField(
                    "Network fee",
                    when {
                        transaction.fee > 0 -> formatNativeAmount(transaction.fee, unit, useBitcoinSymbol)
                        // Not known until it settles; the Status row already says Pending (iOS shows "—" too).
                        transaction.status == TransactionStatus.Pending -> "—"
                        else -> "No fee"
                    },
                    monospaced = true,
                ),
            )
            add(TransactionDetailField("Total", formatNativeAmount(transaction.amount + transaction.fee, unit, useBitcoinSymbol), monospaced = true))
            val from = when {
                rail != null -> SavingsSource
                // Without Savings there is one source, named by its mint.
                !showsPrivacy -> transaction.mintUrl?.let(mintName)
                else -> spendingSource(transaction.mintUrl?.let(mintName) ?: "your mint")
            }
            from?.let { add(TransactionDetailField("From", it)) }
            add(TransactionDetailField("Status", statusText(transaction)))
            add(TransactionDetailField("Date", formatDetailDate(transaction.dateEpochMillis)))
            rail?.feeRateSatPerVb?.let { add(TransactionDetailField("Fee rate", formatFeeRate(it), monospaced = true)) }
            rail?.blockHeight?.let {
                add(TransactionDetailField("Block height", AmountFormatter().grouped(it.toLong()), monospaced = true))
            }
            (rail?.txid ?: transaction.preimage)?.let { txid ->
                add(
                    TransactionDetailField(
                        label = "Transaction ID",
                        value = middleTruncated(txid),
                        copyValue = txid,
                        monospaced = true,
                        copyMessage = "Copied transaction ID",
                    ),
                )
            }
        }
    }

    /**
     * A Bitcoin receive's receipt reads the same whichever source it went to
     * (docs/product/onchain-wallet.md §8): Address, To ("Spending · <mint>" or
     * "Savings"), Status and Date, then the extras (block height; the
     * transaction ID). The amount is the sheet's hero, so it isn't repeated.
     * Null for anything that isn't a received on-chain payment, and for a
     * Cashu-only wallet's deposits, whose receipts stay as they were.
     */
    private fun bitcoinReceiveDetailFields(
        transaction: WalletTransaction,
        showsPrivacy: Boolean,
        mintName: (String) -> String,
    ): List<TransactionDetailField>? {
        if (transaction.type != TransactionType.Incoming || transaction.transfer != null) return null
        val rail = transaction.onchainRail
        if (rail == null && !(showsPrivacy && transaction.kind == TransactionKind.Onchain)) return null
        return buildList {
            transaction.invoice?.let { address ->
                add(
                    TransactionDetailField(
                        label = "Address",
                        value = middleTruncated(address),
                        copyValue = address,
                        monospaced = true,
                        copyMessage = "Copied Bitcoin address",
                    ),
                )
            }
            val to = if (rail != null) SavingsSource else spendingSource(transaction.mintUrl?.let(mintName) ?: "your mint")
            add(TransactionDetailField("To", to))
            add(TransactionDetailField("Status", statusText(transaction)))
            add(TransactionDetailField("Date", formatDetailDate(transaction.dateEpochMillis)))
            rail?.blockHeight?.let {
                add(TransactionDetailField("Block height", AmountFormatter().grouped(it.toLong()), monospaced = true))
            }
            (rail?.txid ?: transaction.preimage)?.let { txid ->
                add(
                    TransactionDetailField(
                        label = "Transaction ID",
                        value = middleTruncated(txid),
                        copyValue = txid,
                        monospaced = true,
                        copyMessage = "Copied transaction ID",
                    ),
                )
            }
        }
    }

    /**
     * A move's receipt (onchain-wallet.md §10, iOS `SavingsMoveReceiptRows`):
     * Amount, From, To, Network fee and Mint fee (each only above zero),
     * Status, Date, Transaction ID. Null for anything that isn't a move.
     */
    private fun savingsMoveDetailFields(
        transaction: WalletTransaction,
        useBitcoinSymbol: Boolean,
        mintName: (String) -> String,
    ): List<TransactionDetailField>? {
        val details = transaction.savingsMove ?: return null
        val spending = spendingSource(details.mintUrl?.let(mintName) ?: "your mint")
        val toSpending = details.direction == com.cashu.me.model.SavingsMoveDirection.ToSpending
        return buildList {
            add(TransactionDetailField("Amount", formatNativeAmount(transaction.amount, "sat", useBitcoinSymbol), monospaced = true))
            add(TransactionDetailField("From", if (toSpending) SavingsSource else spending))
            add(TransactionDetailField("To", if (toSpending) spending else SavingsSource))
            if (details.networkFee > 0) {
                add(TransactionDetailField("Network fee", formatNativeAmount(details.networkFee, "sat", useBitcoinSymbol), monospaced = true))
            }
            if (details.mintFee > 0) {
                add(TransactionDetailField("Mint fee", formatNativeAmount(details.mintFee, "sat", useBitcoinSymbol), monospaced = true))
            }
            add(TransactionDetailField("Status", savingsMoveStatusText(details, transaction.status)))
            add(TransactionDetailField("Date", formatDetailDate(transaction.dateEpochMillis)))
            details.txid?.let { txid ->
                add(
                    TransactionDetailField(
                        label = "Transaction ID",
                        value = middleTruncated(txid),
                        copyValue = txid,
                        monospaced = true,
                        copyMessage = "Copied transaction ID",
                    ),
                )
            }
        }
    }

    /** "Pending, 1 of 3 confirmations", "Completed, 4 confirmations" (iOS `SavingsMoveReceiptRows.statusText`). */
    fun savingsMoveStatusText(details: com.cashu.me.model.SavingsMoveDetails, status: TransactionStatus): String {
        val confirmations = details.confirmations
        val counted = if (confirmations == 1) "1 confirmation" else "${AmountFormatter().grouped(confirmations.toLong())} confirmations"
        return when (status) {
            TransactionStatus.Failed, TransactionStatus.Expired -> "Failed"
            TransactionStatus.Completed -> if (details.isTransactionKnown) "Completed, $counted" else "Completed"
            TransactionStatus.Pending -> when {
                !details.isTransactionKnown ->
                    if (details.direction == com.cashu.me.model.SavingsMoveDirection.ToSavings) {
                        "Pending, the mint is paying it out"
                    } else {
                        "Pending"
                    }
                else -> {
                    val required = details.requiredConfirmations ?: com.cashu.me.model.OnchainRailDetails.SettledConfirmations
                    "Pending, $confirmations of $required confirmations"
                }
            }
        }
    }

    /** "Unconfirmed", "1 confirmation", "12 confirmations". */
    fun onchainConfirmationsText(confirmations: Int): String = when {
        confirmations <= 0 -> "Unconfirmed"
        confirmations == 1 -> "1 confirmation"
        else -> "${AmountFormatter().grouped(confirmations.toLong())} confirmations"
    }

    /** Receipt Status text for a Savings payment (iOS `OnchainTransactionDetailView.statusText` parity). */
    fun onchainStatusText(confirmations: Int): String {
        val settled = com.cashu.me.model.OnchainRailDetails.SettledConfirmations
        return when {
            confirmations <= 0 -> "Pending, 0 of $settled confirmations"
            confirmations < settled -> "Confirmed, $confirmations of $settled confirmations"
            else -> "Confirmed, ${AmountFormatter().grouped(confirmations.toLong())} confirmations"
        }
    }

    /** "2 sat/vB", "1.5 sat/vB". */
    fun formatFeeRate(satPerVb: Double): String {
        val rounded = kotlin.math.round(satPerVb * 10.0) / 10.0
        val text = if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
        return "$text sat/vB"
    }

    /** `prefix(8)…suffix(6)` middle-truncation, the decoder's convention for
     *  opaque destination blobs; short strings pass through untouched. */
    internal fun middleTruncated(value: String): String =
        if (value.length > 16) "${value.take(8)}…${value.takeLast(6)}" else value

    internal fun formatNativeAmount(amount: Long, unit: String, useBitcoinSymbol: Boolean = false): String =
        AmountFormatter().mintUnitText(amount, unit, useBitcoinSymbol = useBitcoinSymbol)

    // "Dec 30, 2026 at 2:09 PM", on the phone's clock (iOS TransactionDetailView).
    private fun formatDetailDate(epochMillis: Long): String = DateDisplay().dateAndTime(epochMillis)

    private fun mintHost(url: String): String =
        runCatching { URI.create(url).host }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
}
