package com.cashu.me.ui.send

import androidx.compose.runtime.Immutable
import com.cashu.me.ui.components.DetailWords
import kotlinx.coroutines.CancellationException

internal data class CashuRequestFeeEstimateKey(
    val request: String,
    val amountSats: Long,
    val mintUrl: String,
)

internal sealed interface CashuRequestFeeEstimate {
    val key: CashuRequestFeeEstimateKey?

    data object Unrequested : CashuRequestFeeEstimate {
        override val key: CashuRequestFeeEstimateKey? = null
    }

    data class Loading(
        override val key: CashuRequestFeeEstimateKey,
    ) : CashuRequestFeeEstimate

    data class NoFee(
        override val key: CashuRequestFeeEstimateKey,
    ) : CashuRequestFeeEstimate

    data class Amount(
        override val key: CashuRequestFeeEstimateKey,
        val sats: Long,
    ) : CashuRequestFeeEstimate

    data class Unavailable(
        override val key: CashuRequestFeeEstimateKey,
    ) : CashuRequestFeeEstimate
}

/**
 * The estimate as the fee a payment carries. A route that funds or adds a mint
 * first pays a Lightning fee that is only known once the money has moved, so it
 * says there will be one. Null while there is nothing to price.
 */
internal fun CashuRequestFeeEstimate.paymentFee(usesNetworkRoute: Boolean): SendPaymentFee? = when {
    usesNetworkRoute -> SendPaymentFee.ToFollow
    else -> when (this) {
        CashuRequestFeeEstimate.Unrequested -> null
        is CashuRequestFeeEstimate.Loading -> SendPaymentFee.Checking
        is CashuRequestFeeEstimate.NoFee -> SendPaymentFee.Sats(0L, isNetwork = false)
        is CashuRequestFeeEstimate.Amount -> SendPaymentFee.Sats(sats, isNetwork = false)
        is CashuRequestFeeEstimate.Unavailable -> SendPaymentFee.Unavailable
    }
}

/**
 * What a payment will cost, for the line right above the button that makes it
 * ([com.cashu.me.ui.components.DetailCostLine]). No [text] when it costs
 * nothing more than its amount, or when there is no amount yet.
 */
@Immutable
internal data class PaymentCost(val text: String?, val isPending: Boolean = false)

/** The cost of paying [amountSats] to a Cashu Request, with a total once the fee is an amount. */
internal fun CashuRequestFeeEstimate.cost(
    usesNetworkRoute: Boolean,
    amountSats: Long,
    format: (Long) -> String,
): PaymentCost {
    val fee = paymentFee(usesNetworkRoute)
    val total = (fee as? SendPaymentFee.Sats)?.let {
        runCatching { Math.addExact(amountSats, it.amount) }.getOrNull()
    }
    return PaymentCost(
        text = DetailWords.cost(fee?.words(format), total = total?.let(format)),
        isPending = fee == SendPaymentFee.Checking,
    )
}

internal suspend fun resolveCashuRequestFeeEstimate(
    key: CashuRequestFeeEstimateKey,
    estimate: suspend (amountSats: Long, mintUrl: String) -> Long,
): CashuRequestFeeEstimate =
    try {
        val fee = estimate(key.amountSats, key.mintUrl)
        require(fee >= 0L) { "Cashu Request fee estimate cannot be negative." }
        if (fee == 0L) {
            CashuRequestFeeEstimate.NoFee(key)
        } else {
            CashuRequestFeeEstimate.Amount(key, fee)
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        CashuRequestFeeEstimate.Unavailable(key)
    }

/**
 * Accept a preview only while its request, amount, and mint are still current.
 * This is an explicit backstop in addition to `LaunchedEffect` cancellation.
 */
internal fun CashuRequestFeeEstimate.acceptIfCurrent(
    result: CashuRequestFeeEstimate,
): CashuRequestFeeEstimate =
    if (this is CashuRequestFeeEstimate.Loading && key == result.key) result else this
