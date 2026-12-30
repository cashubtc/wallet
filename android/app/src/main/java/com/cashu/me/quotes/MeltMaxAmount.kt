package com.cashu.me.quotes

import com.cashu.me.mints.normalizedMintUrlForSelection
import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.wallet.isInsufficientBalance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Winning Send Max result: the largest amount the mint can pay from its
 * balance paired with the [MeltQuoteInfo] that proved it, so Confirm can reuse
 * the quote instead of creating a duplicate one.
 */
data class PayableMeltQuote(
    val amount: Long,
    val quote: MeltQuoteInfo,
)

/**
 * Winning Send Max melt quote held between the Amount and Confirm steps so
 * tapping Continue reuses it when still unexpired and matching the selected
 * destination, amount, and mint.
 */
data class CachedMaxMeltQuote(
    val request: String,
    val amount: Long,
    val mintUrl: String,
    val quote: MeltQuoteInfo,
) {
    fun matches(
        request: String,
        amount: Long,
        mintUrl: String?,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000,
    ): Boolean {
        if (mintUrl == null) return false
        val normalizedTarget = normalizedMintUrlForSelection(mintUrl)
        if (this.request != request ||
            this.amount != amount ||
            quote.amount != amount ||
            quote.state != MeltQuoteState.Unpaid ||
            normalizedMintUrlForSelection(this.mintUrl) != normalizedTarget ||
            normalizedMintUrlForSelection(quote.mintUrl) != normalizedTarget
        ) {
            return false
        }
        val expiry = quote.expiryEpochSeconds
        return expiry == null || expiry <= 0L || nowEpochSeconds <= expiry
    }
}

/**
 * What preparing a candidate's melt found (iOS `MeltPreparationProbe`): the
 * input and swap fees its proofs add on top of the quote, or that the proofs
 * can't cover them as well.
 */
sealed interface MeltPreparationProbe {
    data class Fees(val fees: MeltPreparationFees) : MeltPreparationProbe

    data object Unaffordable : MeltPreparationProbe
}

/** Runs [prepare] for Max: a balance its proofs can't cover is [MeltPreparationProbe.Unaffordable], not an error. */
suspend fun meltPreparationProbe(prepare: suspend () -> MeltPreparationFees): MeltPreparationProbe = try {
    MeltPreparationProbe.Fees(prepare())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (failure: Throwable) {
    if (failure.isInsufficientBalance) MeltPreparationProbe.Unaffordable else throw failure
}

/** Max with a reviewed melt can take a few more quotes to settle than one sized by its reserve alone. */
const val REVIEWED_MELT_MAX_ROUNDS = 8

/**
 * What Max means for a Lightning or on-chain send: the largest amount a mint
 * can pay from [balance] once its melt fee reserve is added, paired with the
 * winning [MeltQuoteInfo] so Confirm can reuse it without a second round-trip.
 * [quoteForAmount] quotes the mint for a candidate amount; its
 * [MeltQuoteInfo.totalAmount] is amount + fee reserve. The reserve usually
 * tracks the amount (a percentage with a floor), so each round steps down by
 * the overshoot and a second quote normally settles it. Null when nothing fits.
 * Ecash Max stays the gross balance: its fees are the receiver's.
 *
 * An on-chain melt's review also charges the input and swap fees of the
 * proofs it spends (the melt hardening). With [review], a candidate that fits
 * by its reserve is prepared too, and fits only with those fees: an overshoot
 * steps down by what they add, and proofs that can't cover them at all step
 * down by 1, 2, 4… sat until they do. The winning quote carries its
 * reviewed fees.
 * iOS parity: `largestPayableMeltAmount` in LightningService.swift.
 */
suspend fun largestPayableMeltAmount(
    balance: Long,
    rounds: Int = 4,
    review: (suspend (MeltQuoteInfo) -> MeltPreparationProbe)? = null,
    quoteForAmount: suspend (Long) -> MeltQuoteInfo,
): PayableMeltQuote? {
    var amount = balance
    var unknownFeeStep = 1L
    repeat(rounds) {
        if (amount <= 0L) return null
        currentCoroutineContext().ensureActive()
        val quote = quoteForAmount(amount)
        currentCoroutineContext().ensureActive()
        if (quote.amount < 0L || quote.feeReserve < 0L || quote.amount > Long.MAX_VALUE - quote.feeReserve) {
            error("The mint returned an invalid payment amount or fee.")
        }
        var total = quote.totalAmount
        if (total <= balance) {
            if (review == null) return PayableMeltQuote(amount = amount, quote = quote)
            val probe = review(quote)
            currentCoroutineContext().ensureActive()
            when (probe) {
                is MeltPreparationProbe.Fees -> {
                    val fees = probe.fees
                    if (fees.input < 0L || fees.swap < 0L || fees.total > Long.MAX_VALUE - total) {
                        error("The mint returned an invalid payment amount or fee.")
                    }
                    val reviewed = quote.copy(preparationFees = fees)
                    total = reviewed.amount + reviewed.maximumFee
                    if (total <= balance) return PayableMeltQuote(amount = amount, quote = reviewed)
                }
                MeltPreparationProbe.Unaffordable -> {
                    amount = (amount - unknownFeeStep).coerceAtLeast(0L)
                    unknownFeeStep = (unknownFeeStep * 2).coerceAtMost(Long.MAX_VALUE / 2)
                    return@repeat
                }
            }
        }
        amount = (amount - (total - balance)).coerceAtLeast(0L)
    }
    if (amount <= 0L) return null
    error("Couldn’t calculate the maximum amount. Try again or enter an amount.")
}
