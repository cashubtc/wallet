package com.cashu.me.ui.rails

import com.cashu.me.format.AmountDisplayContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.cashu.me.format.AmountFormatter
import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.requests.PaymentRequestParser
import com.cashu.me.rails.cashu.CashuMeltDetail
import com.cashu.me.rails.cashu.CashuQuoteOptions
import com.cashu.me.rails.cashu.MintOnchainFeeTiers
import com.cashu.me.rails.FeeTier
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.onchain.OnchainQuoteDetail
import com.cashu.me.rails.RailQuote
import com.cashu.me.rails.RailQuoteOptions
import com.cashu.me.rails.RouteOption
import com.cashu.me.ui.bitcoin.OnchainReviewSheets
import com.cashu.me.ui.bitcoin.onchainBitcoinReviewModel
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.send.CashuMeltReview
import com.cashu.me.ui.send.GenericRailReview
import com.cashu.me.ui.send.SendPaymentDetailValue
import com.cashu.me.ui.send.SendPaymentDetails
import com.cashu.me.ui.send.bitcoinSendPaymentDetails
import com.cashu.me.ui.send.cashuMeltPaymentDetails
import com.cashu.me.ui.send.genericRailPaymentDetails
import com.cashu.me.ui.send.onchainSendPaymentDetails

/**
 * Everything a rail's review needs from Send that isn't the rail's own
 * (docs/product/onchain-wallet.md §7): the amount, the route row, the
 * plan's notes, and what Send does on Pay, on an option change and on retry.
 */
internal class RailReviewContext(
    /** The amount as entered (or the invoice's). */
    val amountSats: Long,
    /** The destination as Send decoded it, for its "To" row and method. */
    val decoded: PaymentRequestDecodeResult?,
    /**
     * The From route row (§1), naming the source and opening the source list;
     * null where Savings isn't available, so there is nothing to choose from.
     */
    val routeRow: (@Composable () -> Unit)?,
    /** The plan's routing notes (§7), under the rail's own. */
    val routeNotes: List<DetailNote>,
    /** Whether Send may pay the shown quote (the plan's `payable`). */
    val payable: Boolean,
    /** A re-quote of this rail is on its way: fee and total wait for it. */
    val requoting: Boolean,
    /** A payment that failed and returned here, said under the rows. */
    val confirmError: String?,
    val formatter: AmountFormatter,
    /** How amounts read: the unit first, the bitcoin symbol, and fiat when it is on. */
    val display: AmountDisplayContext,
    val onPay: () -> Unit,
    /** Prices this rail again with new options (a fee tier, coins). */
    val onOptionsChange: (RailQuoteOptions) -> Unit,
    /** Plans the payment again (the mint was unreachable…). */
    val onRetry: () -> Unit,
    /** Back to the keypad; null when the destination fixes the amount. */
    val onChangeAmount: (() -> Unit)?,
    /**
     * Opens the mint picker: a Lightning review's mint row, and a Bitcoin
     * review's Mint row, which stands in for the route row only while there
     * is none (no Savings), since the source list is where a mint is chosen
     * otherwise.
     */
    val onPickMint: () -> Unit,
    val canPickMint: Boolean,
    /**
     * The Bitcoin-address review's button when it isn't Send's "Send
     * <amount>" (Move's "Move", or "Try Again" after a failed quote).
     */
    val commit: ReviewCommit? = null,
) {
    val useBitcoinSymbol: Boolean get() = display.useBitcoinSymbol
}

/**
 * The Bitcoin-address review's button in another screen's words. A [retry]
 * button stays enabled while the rows wait, since it asks for them again;
 * otherwise it follows the review's own Send state.
 */
internal class ReviewCommit(
    val title: String,
    val contentDescription: String,
    val tag: String,
    val retry: Boolean,
    val onClick: () -> Unit,
)

/**
 * The selected quote's review: each rail renders its own rows, chosen by the
 * quote's detail, so Send never branches on a rail. A Bitcoin address gets
 * one anatomy for both rails (§8, [BitcoinAddressReview]), each rail
 * supplying its values; [option] is null there while the plan is still being
 * priced, which shows the same rows pending. A rail without rows of its own
 * gets the generic amount, fee and total.
 */
@Composable
internal fun RailReview(option: RouteOption?, context: RailReviewContext) {
    val detail = option?.result?.detail
    if (context.decoded is PaymentRequestDecodeResult.Onchain &&
        (detail == null || detail is CashuMeltDetail || detail is OnchainQuoteDetail)
    ) {
        val state = remember { BitcoinReviewState() }
        // A choice shows at once; its quote follows, and the choice settles
        // into the plan's once the re-quote is done.
        LaunchedEffect(context.requoting, detail) {
            if (!context.requoting) state.pendingOptions = null
        }
        val model = when (detail) {
            is CashuMeltDetail -> cashuBitcoinReviewModel(checkNotNull(option).result, detail, context, state)
            is OnchainQuoteDetail -> onchainBitcoinReviewModel(checkNotNull(option).result, detail, context, state)
            else -> pendingBitcoinReviewModel(context)
        }
        // One call site for every rail and the pending state, so a source pick or a
        // re-quote only changes values, which cross-fade in place.
        BitcoinAddressReview(model, context, onSpeed = { state.speedOpen = true })
        if (state.speedOpen && model.speed.canChange) {
            SpeedSheet(model.speed, onDismiss = { state.speedOpen = false })
        }
        if (detail is OnchainQuoteDetail) OnchainReviewSheets(state, detail, context)
        return
    }
    when (detail) {
        is CashuMeltDetail -> CashuMeltReview(checkNotNull(option).result, detail, context)
        else -> option?.let { GenericRailReview(it, context) }
    }
}

/** What the Bitcoin-address review remembers between quotes: a choice not yet priced, and its sheets. */
internal class BitcoinReviewState {
    var pendingOptions by mutableStateOf<RailQuoteOptions?>(null)
    var speedOpen by mutableStateOf(false)
    var customFeeOpen by mutableStateOf(false)
    var coinControlOpen by mutableStateOf(false)

    /** Shows [next] at once and asks for its quote; the same choice again asks nothing. */
    fun choose(next: RailQuoteOptions, current: RailQuoteOptions?, context: RailReviewContext) {
        if (next == (pendingOptions ?: current)) return
        pendingOptions = next
        context.onOptionsChange(next)
    }
}

/**
 * The rows while the plan is being priced: the same anatomy, every value
 * pending. Arrives says so in words; nothing can be chosen yet.
 */
internal fun pendingBitcoinReviewModel(context: RailReviewContext) = BitcoinReviewModel(
    amountSat = context.amountSats,
    speed = SpeedModel(
        selected = null,
        value = CheckingSpeedValue,
        spokenValue = "checking the fee",
        options = emptyList(),
        footnote = "",
        onSelect = {},
    ),
    networkFee = null,
    total = null,
    mint = MintRowModel(name = null).takeIf { context.routeRow == null },
    note = reviewNote(context, own = null),
    sendEnabled = false,
)

/**
 * Spending's values (§8): Arrives from the mint's on-chain fee options (one
 * speed per tier it offers, each with its reserve, for the Speed sheet) and
 * the fee reserve as "Up to". The mint is chosen in the source list; only
 * without a route row (no Savings) does the review name it in a Mint row,
 * which opens the mint picker when another mint can pay.
 */
internal fun cashuBitcoinReviewModel(
    result: RailQuoteResult,
    detail: CashuMeltDetail,
    context: RailReviewContext,
    state: BitcoinReviewState,
): BitcoinReviewModel {
    fun sats(amount: Long) = context.formatter.formatWalletSats(amount, context.useBitcoinSymbol)
    val pending = state.pendingOptions as? CashuQuoteOptions
    val waiting = context.requoting || pending != null
    val meltQuote = detail.meltQuote?.takeUnless { waiting }
    val selected = pending?.feeTier ?: detail.selectedTier
    val current = CashuQuoteOptions(selectedMintUrl = detail.mintUrl, feeTier = detail.selectedTier)
    val unpriced = if (waiting) null else "Unavailable"
    val own = when (result) {
        is RailQuoteResult.Quoted -> null
        is RailQuoteResult.Unaffordable -> ReviewNote(
            railShortfallText(PaymentPrivacy.Private, sats(result.availableSat)),
            NoticeSeverity.Caution,
        )
        is RailQuoteResult.Failed -> ReviewNote(result.message, NoticeSeverity.Error, "Retry", context.onRetry)
    }
    // One speed per tier the mint offers, with the reserve a quote for that
    // tier takes, fastest first.
    val offered = detail.meltQuote?.onchainFeeOptions.orEmpty()
    val options = FeeTier.fastestFirst.mapNotNull { tier ->
        MintOnchainFeeTiers.option(offered, tier)?.let { SpeedOption(tier, "Fee up to ${sats(it.feeReserve)}") }
    }
    return BitcoinReviewModel(
        amountSat = meltQuote?.amount ?: context.amountSats,
        speed = SpeedModel(
            selected = selected,
            value = selected?.arrivalHint
                ?: if (detail.meltQuote == null && waiting) CheckingSpeedValue else UnknownSpeedValue,
            spokenValue = selected?.let { "in ${it.spokenArrivalHint}" }
                ?: if (detail.meltQuote == null && waiting) "checking the mint's fee" else "not known",
            options = options,
            footnote = "Your mint sets these fees.",
            onSelect = { tier -> state.choose(current.copy(feeTier = tier), current, context) },
        ),
        networkFee = meltQuote?.let { "Up to ${sats(it.feeReserve)}" } ?: unpriced,
        total = meltQuote?.let { "${sats(it.totalAmount)} + mint fees" } ?: unpriced,
        mint = MintRowModel(
            name = detail.mint?.name ?: detail.mintUrl?.let(::mintHost) ?: "Unavailable",
            onClick = context.onPickMint.takeIf { context.canPickMint },
        ).takeIf { context.routeRow == null },
        note = reviewNote(context, own),
        sendEnabled = result is RailQuoteResult.Quoted && context.payable && !waiting,
    )
}

/**
 * The note line's one note (§8), most pressing first: a payment that failed
 * and came back here, the plan's routing note, then the rail's own shortfall
 * or failure (whose action, such as Retry, the routing note keeps).
 */
internal fun reviewNote(context: RailReviewContext, own: ReviewNote?): ReviewNote? {
    context.confirmError?.let { return ReviewNote(it, NoticeSeverity.Error) }
    context.routeNotes.firstOrNull()?.let { return ReviewNote(it.text, it.severity, own?.actionLabel, own?.onAction) }
    return own
}

/** The status rows Send carries from Pay to the receipt, in the rail's own words. */
internal fun railPaymentDetails(
    quote: RailQuote,
    amountSats: Long,
    decoded: PaymentRequestDecodeResult?,
): SendPaymentDetails {
    // A Bitcoin address reads the same whichever source pays it (§8):
    // Amount, To, Network fee, Total, From ("Spending · <mint>" / "Savings").
    val address = (decoded as? PaymentRequestDecodeResult.Onchain)?.address
        ?.let(PaymentRequestParser::normalizeBitcoinRequest)
    val detail = quote.detail
    if (address != null && detail is CashuMeltDetail) {
        return bitcoinSendPaymentDetails(
            address = address,
            amount = quote.amountSat,
            networkFee = SendPaymentDetailValue.Sats(quote.feeSat, isUpperBound = true),
            total = SendPaymentDetailValue.Sats(quote.totalSat, excludesMintFees = true),
            from = RouteSourceCopy.spending(detail.mint?.name),
        )
    }
    if (address != null && detail is OnchainQuoteDetail) {
        return bitcoinSendPaymentDetails(
            address = address,
            amount = quote.amountSat,
            networkFee = SendPaymentDetailValue.Sats(quote.feeSat),
            total = SendPaymentDetailValue.Sats(quote.totalSat),
            from = RouteSourceCopy.Savings,
        )
    }
    return railOwnPaymentDetails(quote, amountSats, decoded)
}

private fun railOwnPaymentDetails(
    quote: RailQuote,
    amountSats: Long,
    decoded: PaymentRequestDecodeResult?,
): SendPaymentDetails = when (val detail = quote.detail) {
    is CashuMeltDetail -> cashuMeltPaymentDetails(detail, decoded, amountSats)
    is OnchainQuoteDetail -> detail.sendQuote?.let(::onchainSendPaymentDetails)
        ?: onchainSendPaymentDetails(detail.address, quote.amountSat, quote.feeSat)
    else -> genericRailPaymentDetails(quote)
}

internal const val MintRowLabel = "Mint"
internal const val ArrivesRowLabel = "Arrives"

/** The Arrives row while rates or the mint's quote are on their way. */
internal const val CheckingSpeedValue = "Checking…"

/** The Arrives row when the mint didn't say how long its option takes. */
internal const val UnknownSpeedValue = "—"

private fun mintHost(url: String): String =
    runCatching { java.net.URI.create(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url
