package com.cashu.me.Core

import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.PaymentMethodKind

internal const val CASHU_REQUEST_MAX_INPUT_PROOFS = 32L

internal sealed interface CashuRequestAcquireResult {
    data class Paid(val fundingResult: MeltPaymentResult?) : CashuRequestAcquireResult

    data class NeedsExternalTopUp(
        val quote: MintQuoteInfo,
        val targetMintUrl: String,
        val requestedAmountSats: Long,
    ) : CashuRequestAcquireResult
}

/**
 * The top-up landed but the mint has not issued its proofs yet. [fundingResult]
 * is the transfer that paid the top-up when a held mint paid it, so the
 * failure face can still show what that transfer cost.
 */
internal class CashuRequestMintSettling(
    val fundingResult: MeltPaymentResult? = null,
) : Exception(
    "The mint is still settling this payment. Try again in a moment.",
)

/**
 * Returns how many sats are missing at the target mint to cover
 * [requestedAmountSats] plus the input-fee buffer, or `0` when
 * [heldBalanceSats] already covers the total.
 */
internal fun cashuRequestTopUpShortfall(
    requestedAmountSats: Long,
    inputFeePpk: Long?,
    heldBalanceSats: Long = 0L,
    maximumInputProofs: Long = CASHU_REQUEST_MAX_INPUT_PROOFS,
): Long {
    require(requestedAmountSats > 0) { "Cashu Request top-up amount must be positive." }
    require(maximumInputProofs > 0) { "Cashu Request input-proof limit must be positive." }
    val ppk = inputFeePpk?.coerceAtLeast(0L) ?: 0L
    val needed = if (ppk == 0L) {
        requestedAmountSats
    } else {
        val totalPpk = Math.multiplyExact(ppk, maximumInputProofs)
        val feeBuffer = Math.addExact(totalPpk, 999L) / 1_000L
        Math.addExact(requestedAmountSats, feeBuffer.coerceAtLeast(1L))
    }
    return (needed - heldBalanceSats.coerceAtLeast(0L)).coerceAtLeast(0L)
}

/**
 * How much to mint at a Cashu Request's target mint before paying it. A mint
 * the wallet already holds only needs what its balance is missing, so the
 * top-up covers the shortfall, not the whole request; a new mint holds nothing
 * and gets the whole amount. The buffer covers the target's input fee across a
 * bounded number of proofs; virtually all mints charge none.
 */
internal fun cashuRequestTopUpAmount(
    requestedAmountSats: Long,
    inputFeePpk: Long?,
    heldBalanceSats: Long = 0L,
    maximumInputProofs: Long = CASHU_REQUEST_MAX_INPUT_PROOFS,
): Long {
    // A mint can't issue zero, and the route only funds a mint whose balance
    // falls short, so at least one sat is always minted.
    return cashuRequestTopUpShortfall(
        requestedAmountSats = requestedAmountSats,
        inputFeePpk = inputFeePpk,
        heldBalanceSats = heldBalanceSats,
        maximumInputProofs = maximumInputProofs,
    ).coerceAtLeast(1L)
}

internal fun selectCashuRequestFundingSource(
    mints: List<MintInfo>,
    targetMintUrl: String,
    requiredAmountSats: Long,
): MintInfo? {
    val normalizedTarget = normalizedMintUrlForSelection(targetMintUrl)
    return mints
        .asSequence()
        .filter { normalizedMintUrlForSelection(it.url) != normalizedTarget }
        .filter { PaymentMethodKind.Bolt11 in it.effectiveMeltMethods }
        .filter { it.balance >= requiredAmountSats }
        .sortedWith(compareByDescending<MintInfo> { it.balance }.thenBy { it.name.lowercase() })
        .firstOrNull()
}

internal suspend fun payCashuPaymentRequestAndRefresh(
    encoded: String,
    customAmountSats: Long?,
    preferredMintURL: String?,
    payCashuPaymentRequest: suspend (encoded: String, customAmountSats: Long?, preferredMintURL: String?) -> Unit,
    refreshBalance: suspend () -> Unit,
    loadTransactions: suspend () -> Unit,
) {
    try {
        payCashuPaymentRequest(encoded, customAmountSats, preferredMintURL)
    } finally {
        // Failure may have returned funds or left an unresolved send to display.
        refreshAfterConfirmedSend(refreshBalance, loadTransactions)
    }
}

internal suspend fun refreshAfterConfirmedSend(
    refreshBalance: suspend () -> Unit,
    loadTransactions: suspend () -> Unit,
) {
    for (refresh in listOf(refreshBalance, loadTransactions)) {
        try { refresh() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* The confirmed result remains authoritative. */ }
    }
}
