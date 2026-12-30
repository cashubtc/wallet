package com.cashu.me.Core.CDK

import com.cashu.me.Models.MeltPreparationFees
import kotlinx.coroutines.CancellationException

/** Shown when the mint's on-chain quote is for another address or amount than the one asked for. */
const val ONCHAIN_QUOTE_MISMATCH_MESSAGE = "The mint quote doesn't match the requested Bitcoin payout."

/**
 * Whether an on-chain melt quote pays [address] exactly [amount]. Bech32
 * addresses are case-insensitive, so a mint that answers in the other case
 * still matches; base58 addresses must match exactly. iOS
 * `LightningService.onchainQuoteMatches` parity.
 */
internal fun onchainQuoteMatches(quoteRequest: String?, quoteAmount: Long, address: String, amount: Long): Boolean {
    if (quoteRequest == null || quoteAmount != amount) return false
    if (quoteRequest == address) return true
    val bech32 = listOf("bc1", "tb1", "bcrt1").any { address.startsWith(it, ignoreCase = true) }
    return bech32 && quoteRequest.equals(address, ignoreCase = true)
}

/** Throws [CdkGatewayUnavailable] unless every quote pays [address] exactly [amount]. */
internal fun <Q> requireMatchingOnchainQuotes(
    quotes: List<Q>,
    address: String,
    amount: Long,
    request: (Q) -> String?,
    quoteAmount: (Q) -> Long,
) {
    if (quotes.any { !onchainQuoteMatches(request(it), quoteAmount(it), address, amount) }) {
        throw CdkGatewayUnavailable(ONCHAIN_QUOTE_MISMATCH_MESSAGE)
    }
}

/**
 * The fee change a reviewed melt's preparation shows, or null when it charges
 * what was reviewed (or nothing was reviewed).
 */
internal fun reviewedFeeChange(reviewed: MeltPreparationFees?, actual: MeltPreparationFees): MeltInputFeeChangedException? {
    if (reviewed == null || reviewed == actual) return null
    return MeltInputFeeChangedException(expected = reviewed.total, actual = actual.total)
}

/**
 * After a failed preparation, find the operation CDK may have persisted on
 * the quote before the call returned and hand it to [recoverReservation]. A
 * failed read can't establish that no reservation was left, so it is unresolved.
 * Returns the owner, or null when the quote is not reserved.
 */
internal suspend fun recoverInterruptedMeltPreparation(
    quoteId: String,
    reservationOwner: suspend () -> String?,
    recoverReservation: suspend (String) -> Unit,
): String? {
    val owner = try {
        reservationOwner()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw MeltPaymentRecoveryException(quoteId, null, unresolved = true)
    }
    owner?.let { recoverReservation(it) }
    return owner
}

/**
 * Prepare a melt to learn its input and swap fees, then release it; nothing is
 * sent. A failed preparation's leftover reservation, or one a failed release
 * kept, goes to recovery before the failure is rethrown.
 */
internal suspend fun <P> previewMeltPreparation(
    quoteId: String,
    prepare: suspend () -> P,
    fees: (P) -> MeltPreparationFees,
    operationId: (P) -> String,
    release: suspend (P) -> Unit,
    reservationOwner: suspend () -> String?,
    recoverReservation: suspend (String) -> Unit,
): MeltPreparationFees {
    val prepared = try {
        prepare()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        recoverInterruptedMeltPreparation(quoteId, reservationOwner, recoverReservation)
        throw failure
    }
    val reviewed = fees(prepared)
    try {
        release(prepared)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        recoverReservation(operationId(prepared))
        throw failure
    }
    return reviewed
}
