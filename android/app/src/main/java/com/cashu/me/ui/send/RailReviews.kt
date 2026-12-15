package com.cashu.me.ui.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.scrollEndDivider
import com.cashu.me.ui.rails.RailReviewContext
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme

/**
 * The ecash rail's review (§7): today's mint confirm face, fed by the plan's
 * quote instead of fetching its own. Mint selector, fee reserve wording and
 * the shortfall recoveries are unchanged.
 */
@Composable
internal fun CashuMeltReview(
    result: RailQuoteResult,
    detail: CashuMeltDetail,
    context: RailReviewContext,
) {
    val decoded = remember(detail.request, context.decoded) {
        context.decoded ?: PaymentRequestDecoder.decode(detail.request)
    }
    ConfirmFace(
        routeRow = context.routeRow,
        rail = LockedRail.Melt(detail.request, decoded, knownAmount = null),
        cashuRoute = null,
        amountSats = context.amountSats,
        mint = detail.mint,
        onPickMint = context.onPickMint,
        canPickMint = context.canPickMint,
        quote = detail.meltQuote,
        cashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested,
        // A plan always ends in a quote or a reason; never an endless spinner.
        quoteError = detail.error ?: (result as? RailQuoteResult.Failed)?.message,
        quoteErrorInsufficient = detail.errorInsufficient,
        onRetryQuote = context.onRetry,
        onChangeAmount = context.onChangeAmount,
        confirmError = context.confirmError,
        mintBalance = detail.mintBalance,
        formatter = context.formatter,
        useBitcoinSymbol = context.useBitcoinSymbol,
        preferredPrimary = context.preferredPrimary,
        showFiat = context.showFiat,
        btcPrice = context.btcPrice,
        currencyCode = context.currencyCode,
        onPay = context.onPay,
        routeNotes = context.routeNotes,
        payable = context.payable && !context.requoting,
    )
}

/** The mint's rows from Pay to the receipt (unchanged from before rails). */
internal fun cashuMeltPaymentDetails(
    detail: CashuMeltDetail,
    decoded: PaymentRequestDecodeResult?,
    amountSats: Long,
): SendPaymentDetails = buildSendPaymentDetails(
    rail = LockedRail.Melt(detail.request, decoded ?: PaymentRequestDecoder.decode(detail.request), knownAmount = null),
    cashuRoute = null,
    amountSats = amountSats,
    mint = detail.mint,
    meltQuote = detail.meltQuote,
)

/**
 * A rail without rows of its own (§7: "a third rail fits without UI
 * changes"): the amount, its fee and total, the route row and the notes.
 */
@Composable
internal fun GenericRailReview(option: RouteOption, context: RailReviewContext) {
    val quote = option.quote
    val formatter = context.formatter
    val scroll = rememberScrollState()
    fun sats(amount: Long) = formatter.formatWalletSats(amount, context.useBitcoinSymbol)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val scaffoldHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .padding(bottom = CashuTheme.spacing.section),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                Spacer(Modifier.height(scaffoldHeight * ConfirmTopFraction))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = ConfirmHeroMinHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    when (val result = option.result) {
                        is RailQuoteResult.Quoted -> PaymentConfirmationAmount(
                            amount = result.quote.amountSat,
                            unit = "sat",
                            preferredPrimary = context.preferredPrimary,
                            showFiat = context.showFiat,
                            btcPrice = context.btcPrice,
                            currencyCode = context.currencyCode,
                            useBitcoinSymbol = context.useBitcoinSymbol,
                            formatter = formatter,
                        )
                        is RailQuoteResult.Unaffordable -> ConfirmCautionFace(
                            message = "Not enough balance.",
                            detail = "${sats(result.availableSat)} available.",
                        )
                        is RailQuoteResult.Failed -> ConfirmCautionFace(message = result.message)
                    }
                }
                Column(modifier = Modifier.fillMaxWidth().padding(top = CashuTheme.spacing.snug)) {
                    context.routeRow?.invoke()
                    if (quote != null) {
                        InspectorRow(
                            label = "Network fee",
                            value = if (quote.feeIsUpperBound) "Up to ${sats(quote.feeSat)}" else sats(quote.feeSat),
                            valueMonospaced = true,
                        )
                        InspectorRow(label = "Total", value = sats(quote.totalSat), valueMonospaced = true)
                    }
                }
                DetailNotes(
                    notes = context.routeNotes +
                        listOfNotNull(context.confirmError?.let { DetailNote(it, NoticeSeverity.Error) }),
                )
                }
            }
            PrimaryButton(
                text = quote?.let { "Pay ${sats(it.amountSat)}" } ?: "Pay",
                onClick = context.onPay,
                enabled = quote != null && context.payable && !context.requoting,
                modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit),
            )
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

/** A generic rail's rows: amount, fee and total. */
internal fun genericRailPaymentDetails(quote: RailQuote): SendPaymentDetails = SendPaymentDetails(
    listOf(
        SendPaymentDetailRow(SendPaymentDetailKey.Amount, "Amount", SendPaymentDetailValue.Sats(quote.amountSat), valueMonospaced = true),
        SendPaymentDetailRow(
            SendPaymentDetailKey.NetworkFee,
            "Network fee",
            SendPaymentDetailValue.Sats(quote.feeSat, isUpperBound = quote.feeIsUpperBound),
            valueMonospaced = true,
        ),
        SendPaymentDetailRow(SendPaymentDetailKey.Total, "Total", SendPaymentDetailValue.Sats(quote.totalSat), valueMonospaced = true),
    ),
)
