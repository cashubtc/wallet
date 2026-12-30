package com.cashu.me.quotes

import com.cashu.me.format.AmountParts
import com.cashu.me.model.MintQuoteRetryState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A status line and its screen-reader form. */
data class StatusText(val text: String, val spoken: String)

/**
 * Where an on-chain deposit address stands, from waiting through the ecash
 * landing. The receive sheet, the History row and the receipt all read it, so
 * a deposit says the same thing everywhere (DESIGN.md → On-chain receive
 * status; iOS `OnchainDepositStatus` parity). The mint's counters outrank the
 * block explorer, and a sighting outranks the quote's expiry: a late deposit
 * is still a deposit.
 *
 * Kept on the History row, so the receipt can draw the stage after a relaunch.
 * Each case is stored under its [SerialName], the name it had when it was first
 * stored. The names are not looked up, so they stay as they are when the class
 * moves; a changed one makes the cached history unreadable.
 */
@Serializable
sealed interface OnchainDepositStatus {
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Waiting")
    data object Waiting : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Expired")
    data object Expired : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.InMempool")
    data class InMempool(val amount: Long) : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Confirming")
    data class Confirming(val amount: Long, val confirmations: Int) : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Adding")
    data class Adding(val amount: Long) : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Retrying")
    data class Retrying(val amount: Long, override val needsAttention: Boolean) : OnchainDepositStatus
    @Serializable @SerialName("com.cashu.me.quotes.OnchainDepositStatus.Received")
    data class Received(val amount: Long) : OnchainDepositStatus

    /**
     * The receive sheet's Status row value. Since the amount took the QR's
     * place once a deposit is seen, the row only remains for an expired address.
     */
    fun sheetValue(format: (Long) -> AmountParts): StatusText = when (this) {
        Waiting -> StatusText("Waiting for deposit", "Waiting for deposit")
        Expired -> StatusText("Expired", "Expired")
        is InMempool -> format(amount).let {
            StatusText("${it.joined}, in mempool", "${it.spoken}, in mempool")
        }
        is Confirming -> format(amount).let {
            val count = confirmationText(confirmations)
            StatusText("${it.joined}, $count", "${it.spoken}, $count")
        }
        is Adding -> format(amount).let {
            StatusText("Adding ${it.joined} to wallet…", "Adding ${it.spoken} to wallet")
        }
        is Retrying -> format(amount).let {
            // Repeated failures: say where the money is, not that we're stuck.
            // The reassurance is spoken; on screen the row's retry glyph carries it.
            if (needsAttention) {
                StatusText(
                    "${it.joined}, not added yet",
                    "${it.spoken}, not added to your wallet yet. It's safe and we'll keep trying.",
                )
            } else {
                StatusText("${it.joined}, retrying", "${it.spoken}, retrying")
            }
        }
        is Received -> format(amount).let {
            StatusText("${it.joined} received", "${it.spoken} received")
        }
    }

    /**
     * History's row note: one plain word until the ecash is in the wallet, so
     * a confirmation is never read as money that has arrived. Null leaves the
     * row's own lifecycle word (Expired, Confirmed) in place.
     */
    val historyText: String?
        get() = when (this) {
            Waiting -> "Waiting for deposit"
            is InMempool, is Confirming, is Adding -> "Pending"
            is Retrying -> if (needsAttention) "Couldn’t add it yet" else "Pending"
            Expired, is Received -> null
        }

    /** The deposit's amount once it is known. */
    val seenAmount: Long?
        get() = when (this) {
            is InMempool -> amount
            is Confirming -> amount
            is Adding -> amount
            is Retrying -> amount
            is Received -> amount
            Waiting, Expired -> null
        }

    /** Money has been seen at the address, so the amount can take the QR's place. */
    val isSeen: Boolean
        get() = this != Waiting && this != Expired

    /** The quiet line under the amount on the receive sheet and the receipt. */
    val progressLine: String?
        get() = when (this) {
            is InMempool, is Confirming -> "Pending"
            is Adding -> "Adding to wallet…"
            is Retrying -> if (needsAttention) "Couldn’t add it yet" else "Retrying"
            is Received -> "Received"
            Waiting, Expired -> null
        }

    /** The wallet is still waiting on something; once it needs the person, it stops spinning. */
    val showsProgress: Boolean
        get() = when (this) {
            is InMempool, is Confirming, is Adding -> true
            is Retrying -> !needsAttention
            else -> false
        }

    /**
     * The count under [progressLine], measured against what the mint asks for
     * when it publishes that (NUT-04 on-chain `confirmations`).
     */
    fun confirmationLine(required: Int?): String? = when (this) {
        is InMempool -> required?.let { countOf(0, it) }
        is Confirming -> required?.let { countOf(minOf(confirmations, it), it) }
            ?: confirmationText(confirmations)
        else -> null
    }

    val needsAttention: Boolean
        get() = false

    companion object {
        fun resolve(
            amountPaid: Long,
            amountIssued: Long,
            observation: OnchainPaymentObservation?,
            retryState: MintQuoteRetryState,
            isPastExpiry: Boolean,
        ): OnchainDepositStatus {
            if (amountPaid > 0 && amountIssued >= amountPaid) return Received(amountPaid)
            if (amountPaid > amountIssued) {
                val outstanding = amountPaid - amountIssued
                return when (retryState) {
                    MintQuoteRetryState.None -> Adding(outstanding)
                    MintQuoteRetryState.RetryScheduled -> Retrying(outstanding, needsAttention = false)
                    MintQuoteRetryState.NeedsAttention -> Retrying(outstanding, needsAttention = true)
                }
            }
            if (observation != null) {
                val confirmations = observation.confirmations
                return when {
                    confirmations != null && confirmations > 0 -> Confirming(observation.amount, confirmations)
                    observation.confirmed -> Confirming(observation.amount, 1)
                    else -> InMempool(observation.amount)
                }
            }
            return if (isPastExpiry) Expired else Waiting
        }

        private fun confirmationText(confirmations: Int): String =
            if (confirmations == 1) "1 confirmation" else "$confirmations confirmations"

        private fun countOf(seen: Int, required: Int): String =
            "$seen of $required ${if (required == 1) "confirmation" else "confirmations"}"
    }
}
