package com.cashu.me.ui.send

import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltPaymentSummary
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.PaymentStatusFacts
import java.net.URI

/** The rail the unified destination field locked onto. */
internal sealed interface LockedRail {
    val raw: String

    data class Melt(
        override val raw: String,
        val decoded: PaymentRequestDecodeResult,
        val knownAmount: Long?,
    ) : LockedRail

    data class Creq(
        override val raw: String,
        val decoded: PaymentRequestDecodeResult.CashuPaymentRequest,
        val knownAmount: Long?,
        // Arrived pre-formed (scan/deep link) vs. typed/pasted — iOS shows the
        // raw request string only in the latter case (mirrors UnifiedSendView).
        val fromScan: Boolean = false,
    ) : LockedRail
}

/**
 * What a payment costs, as far as its status knows. A fee that isn't known yet
 * is never a fee of zero.
 */
internal sealed interface SendPaymentFee {
    /** The mint's own charge, still being worked out. */
    data object Checking : SendPaymentFee

    /** The money moves over Lightning first, which costs something once it has. */
    data object ToFollow : SendPaymentFee

    data object Unavailable : SendPaymentFee

    /** [isNetwork] over Lightning or Bitcoin; a mint's own charge is just a fee. */
    data class Sats(
        val amount: Long,
        val isUpperBound: Boolean = false,
        val isNetwork: Boolean = true,
    ) : SendPaymentFee
}

/**
 * Immutable snapshot of a payment's facts, carried by processing, success and
 * failure. The status screen says them in lines ([facts]).
 *
 * Which facts there are is settled when Pay is tapped. They may become more
 * precise (a fallback's fee and mint resolve, a settled melt replaces its
 * reserve with the fee paid), so the lines never jump between phases. A fee
 * that settles at zero stays here, and nothing is said of it.
 */
internal data class SendPaymentDetails(
    val amountSats: Long,
    val fee: SendPaymentFee,
    /** Who is paid, where that says something. An invoice names nobody. */
    val to: String? = null,
    val mintName: String? = null,
    /** How a Cashu Request is paid; null for a melt. */
    val route: CashuPaymentRequestRoute? = null,
    val memo: String? = null,
    /** A Cashu Request asks for its amount, whatever the melt that funds it moved. */
    val isRequest: Boolean = false,
) {
    fun withNetworkFeeUpperBound(amountSats: Long): SendPaymentDetails =
        copy(fee = SendPaymentFee.Sats(amountSats, isUpperBound = true))

    fun withMintName(name: String): SendPaymentDetails = copy(mintName = name)

    fun withMeltResult(result: MeltPaymentResult): SendPaymentDetails {
        val summary = MeltPaymentSummary(result)
        return copy(
            amountSats = if (isRequest) amountSats else summary.amount,
            fee = summary.fee?.let { SendPaymentFee.Sats(it, isUpperBound = summary.isUpperBound) }
                ?: SendPaymentFee.Unavailable,
        )
    }

    /** Once paid, a mint's charge that was still being worked out: what the [estimate] found, or unavailable. */
    fun settlingMintFee(estimate: CashuRequestFeeEstimate): SendPaymentDetails = when {
        fee != SendPaymentFee.Checking -> this
        else -> copy(fee = estimate.paymentFee(usesNetworkRoute = false).takeIf { it != SendPaymentFee.Checking }
            ?: SendPaymentFee.Unavailable)
    }

    fun resolvingFailed(): SendPaymentDetails = when (fee) {
        SendPaymentFee.Checking, SendPaymentFee.ToFollow -> copy(fee = SendPaymentFee.Unavailable)
        SendPaymentFee.Unavailable, is SendPaymentFee.Sats -> this
    }

    fun facts(format: (Long) -> String): PaymentStatusFacts = PaymentStatusFacts(
        amount = format(amountSats),
        to = to,
        from = mintName,
        fee = fee.words(format),
        notes = listOfNotNull(DetailWords.routeTaken(route)),
        memo = memo,
    )
}

/** The fee as the screens say it, null once it is known that there is none. */
internal fun SendPaymentFee.words(format: (Long) -> String): DetailFee? = when (this) {
    SendPaymentFee.Checking -> DetailFee.Checking
    SendPaymentFee.ToFollow -> DetailFee.ToFollow
    SendPaymentFee.Unavailable -> DetailFee.Unavailable
    is SendPaymentFee.Sats -> when {
        // Even a bound of zero is said: it is an estimate, not a promise.
        isUpperBound -> DetailFee.UpTo(format(amount))
        amount == 0L -> null
        else -> DetailFee.Amount(format(amount), isNetwork = isNetwork)
    }
}

/** The facts of the payment Pay was tapped for, on every rail. */
internal fun buildSendPaymentDetails(
    rail: LockedRail,
    cashuRoute: CashuPaymentRequestRoute?,
    amountSats: Long,
    mint: MintInfo?,
    meltQuote: MeltQuoteInfo?,
    cashuFeeEstimate: CashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested,
    heldMints: List<MintInfo> = emptyList(),
): SendPaymentDetails = when (rail) {
    is LockedRail.Melt -> SendPaymentDetails(
        amountSats = meltQuote?.amount ?: amountSats,
        fee = meltQuote?.let { SendPaymentFee.Sats(it.feeReserve, isUpperBound = true) } ?: SendPaymentFee.Checking,
        to = meltPayee(rail),
        mintName = meltMintName(mint, meltQuote),
    )
    is LockedRail.Creq -> SendPaymentDetails(
        amountSats = amountSats,
        fee = cashuFeeEstimate.paymentFee(usesNetworkRoute = cashuRoute.usesNetwork) ?: SendPaymentFee.Unavailable,
        mintName = cashuRequestPayingMintName(cashuRoute, mint, heldMints),
        route = cashuRoute,
        memo = rail.decoded.summary.description?.trim()?.takeIf { it.isNotEmpty() },
        isRequest = true,
    )
}

/** Whether paying the request moves money over Lightning on the way. */
internal val CashuPaymentRequestRoute?.usesNetwork: Boolean
    get() = this is CashuPaymentRequestRoute.PayBolt11Fallback || this is CashuPaymentRequestRoute.AcquireThenPay

/** A Lightning address, or a Bitcoin address in the review's fixed 8…6 cut. */
private fun meltPayee(rail: LockedRail.Melt): String? = when (rail.decoded) {
    is PaymentRequestDecodeResult.LightningAddress,
    is PaymentRequestDecodeResult.Onchain -> PaymentRequestDecoder.displayRequest(rail.raw, rail.decoded)
    else -> null
}

private fun meltMintName(mint: MintInfo?, quote: MeltQuoteInfo?): String? {
    val held = mint?.name?.takeIf { it.isNotBlank() }
    val quoteMintUrl = quote?.mintUrl?.takeIf { it.isNotBlank() } ?: return held
    return held?.takeIf { sameMintUrl(mint.url, quoteMintUrl) } ?: mintDisplayName(quoteMintUrl)
}

/** Null while a fallback's quote hasn't settled on a mint yet. */
private fun cashuRequestPayingMintName(
    route: CashuPaymentRequestRoute?,
    mint: MintInfo?,
    heldMints: List<MintInfo>,
): String? = when (route) {
    is CashuPaymentRequestRoute.PayWithEcash -> route.mint.name
    is CashuPaymentRequestRoute.AcquireThenPay -> route.targetMintUrl?.let { cashuRequestMintLabel(it, heldMints) }
    is CashuPaymentRequestRoute.PayBolt11Fallback -> null
    is CashuPaymentRequestRoute.UnsupportedUnit,
    CashuPaymentRequestRoute.MissingAmount,
    null -> mint?.name?.takeIf { it.isNotBlank() }
}

private fun mintDisplayName(url: String): String =
    runCatching { URI(url).host }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: url

private fun sameMintUrl(left: String, right: String): Boolean =
    com.cashu.me.Models.MintUrlIdentity.comparisonKey(left) == com.cashu.me.Models.MintUrlIdentity.comparisonKey(right)
