package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Rails.FeeSelection
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteDetail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteOptions
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SkeletonValue
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.paymentDetailWidth
import com.cashu.me.ui.rails.BitcoinReviewModel
import com.cashu.me.ui.rails.BitcoinReviewState
import com.cashu.me.ui.rails.railShortfallText
import com.cashu.me.ui.rails.RailReviewContext
import com.cashu.me.ui.rails.ReviewNote
import com.cashu.me.ui.rails.SpeedModel
import com.cashu.me.ui.rails.SpeedOption
import com.cashu.me.ui.rails.firstSentence
import com.cashu.me.ui.rails.reviewNote
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.CancellationException

/**
 * Savings' values for the shared Bitcoin-address review (§5, §8): Arrives
 * from the wallet's fee tiers, and the exact fee. The Speed sheet lists all
 * three tiers with their rates, then Custom and Coins ("Automatic" / "N
 * coins"), each opening its own sheet. A choice shows at once; its quote,
 * which pins the inputs Send then signs, follows. Failed fee estimates are
 * said in the note line, with "Try again".
 */
internal fun onchainBitcoinReviewModel(
    result: RailQuoteResult,
    detail: OnchainQuoteDetail,
    context: RailReviewContext,
    state: BitcoinReviewState,
): BitcoinReviewModel {
    fun sats(amount: Long) = context.formatter.formatWalletSats(amount, context.useBitcoinSymbol)
    val pending = state.pendingOptions as? OnchainQuoteOptions
    val options = pending ?: detail.options
    val waiting = context.requoting || pending != null
    val priced = (result as? RailQuoteResult.Quoted)?.quote?.takeUnless { waiting }
    val unpriced = if (waiting) null else "Unavailable"
    fun choose(next: OnchainQuoteOptions) = state.choose(next, detail.options, context)
    val retryRates = { choose(options.copy(ratesAttempt = options.ratesAttempt + 1)) }
    val own = when {
        waiting -> null
        result is RailQuoteResult.Unaffordable -> ReviewNote(
            onchainShortfallText(sats(result.availableSat)),
            NoticeSeverity.Caution,
        )
        result is RailQuoteResult.Failed -> ReviewNote(result.message, NoticeSeverity.Error, "Retry", retryRates)
        // Its first sentence only: "Try again" sits beside it, so the note
        // keeps to its two lines.
        detail.ratesFailed -> feeRatesNote(detail.rates, failed = true)?.let {
            ReviewNote(firstSentence(it), NoticeSeverity.Caution, "Try again", retryRates)
        }
        else -> feeRatesNote(detail.rates, detail.ratesFailed)?.let { ReviewNote(it, NoticeSeverity.Caution) }
    }
    val coins = options.coins
    val arrives = onchainSpeedValue(options.fee, detail.rates, detail.ratesFailed)
    return BitcoinReviewModel(
        amountSat = priced?.amountSat ?: context.amountSats.takeUnless { detail.sendMax } ?: detail.spendableSat,
        speed = SpeedModel(
            selected = (options.fee as? FeeSelection.Tier)?.tier,
            value = arrives.first,
            spokenValue = arrives.second,
            options = FeeTier.fastestFirst.map { tier ->
                SpeedOption(tier, TransactionDisplay.formatFeeRate(detail.rates.rate(tier)))
            },
            footnote = "A higher fee confirms sooner.",
            onSelect = { tier -> choose(options.copy(fee = FeeSelection.Tier(tier))) },
            customRate = (options.fee as? FeeSelection.Custom)?.let { TransactionDisplay.formatFeeRate(it.satPerVb) },
            onCustom = { state.customFeeOpen = true },
            coins = coins?.let { if (it.size == 1) "1 coin" else "${it.size} coins" } ?: "Automatic",
            onCoins = { state.coinControlOpen = true },
        ),
        networkFee = priced?.let { sats(it.feeSat) } ?: unpriced,
        total = priced?.let { sats(it.totalSat) } ?: unpriced,
        note = reviewNote(context, own),
        sendEnabled = priced != null && context.payable,
    )
}

/**
 * The Arrives row's value and how TalkBack says it after "Arrives, ". A tier
 * promises its arrival only on the server's own estimates: on standard rates
 * (the server gave none, or couldn't be reached) the row asks for a rate
 * instead, and the note line says why.
 */
internal fun onchainSpeedValue(selection: FeeSelection, rates: FeeTierRates, ratesFailed: Boolean): Pair<String, String> =
    when (selection) {
        is FeeSelection.Custom -> {
            val rate = TransactionDisplay.formatFeeRate(selection.satPerVb)
            "Custom · $rate" to "custom fee rate, ${rate.removeSuffix(" sat/vB")} sats per virtual byte"
        }
        is FeeSelection.Tier -> if (ratesFailed || rates.isFallback) {
            "Set a fee rate" to "fee rates unavailable. Set a custom fee rate."
        } else {
            selection.tier.arrivalHint to "in ${selection.tier.spokenArrivalHint}"
        }
    }

/** The on-chain review's sheets, each opened from the Speed sheet: Custom fee and coin control. */
@Composable
internal fun OnchainReviewSheets(
    state: BitcoinReviewState,
    detail: OnchainQuoteDetail,
    context: RailReviewContext,
) {
    val options = (state.pendingOptions as? OnchainQuoteOptions) ?: detail.options
    val onchainRail = LocalPaymentRails.current?.onchain
    if (state.customFeeOpen) {
        CustomFeeSheet(
            initialRate = (options.fee as? FeeSelection.Custom)?.satPerVb ?: detail.rates.normal,
            onDone = { rate ->
                state.customFeeOpen = false
                state.choose(options.copy(fee = FeeSelection.Custom(rate)), detail.options, context)
            },
            onDismiss = { state.customFeeOpen = false },
        )
    }
    if (state.coinControlOpen && onchainRail != null) {
        CoinControlSheet(
            rail = onchainRail,
            selected = options.coins,
            formatter = context.formatter,
            useBitcoinSymbol = context.useBitcoinSymbol,
            onDone = { picked ->
                state.coinControlOpen = false
                state.choose(options.copy(coins = picked), detail.options, context)
            },
            onDismiss = { state.coinControlOpen = false },
        )
    }
}

/** Savings' shortfall (§5, §7 `nothingCanPay`): "Not enough in Savings. N sat available". */
internal fun onchainShortfallText(available: String): String =
    railShortfallText(com.cashu.me.Core.Rails.PaymentPrivacy.Standard, available)

/**
 * Loads the fee tiers. A failure falls back to [FeeTierRates.Fallback] (and
 * calls [onFailed]) so a payment can still go out, always with the note from
 * [feeRatesNote] saying these are not estimates.
 */
internal suspend fun loadFeeRates(
    rail: OnchainPaymentRail,
    forceRefresh: Boolean,
    onFailed: () -> Unit,
): FeeTierRates = try {
    rail.feeTierRates(forceRefresh = forceRefresh)
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Throwable) {
    onFailed()
    FeeTierRates.Fallback
}

/** Why the tiers aren't the server's estimates, or null when they are. */
internal fun feeRatesNote(rates: FeeTierRates?, failed: Boolean): String? = when {
    rates == null -> null
    failed -> "Couldn't load network fee estimates, so standard rates are shown. Check the fee or try again."
    rates.isFallback -> "This Bitcoin server gives no fee estimates, so standard rates are shown. Check the fee before sending."
    else -> null
}

/** "~1 hr · 2 sat/vB" once the rate is known; the arrival hint alone before. */
internal fun feeSelectionHint(selection: FeeSelection, rates: FeeTierRates?): String = when (selection) {
    is FeeSelection.Tier -> rates?.let { "${selection.tier.arrivalHint} · ${TransactionDisplay.formatFeeRate(it.rate(selection.tier))}" }
        ?: selection.tier.arrivalHint
    is FeeSelection.Custom -> "Custom · ${TransactionDisplay.formatFeeRate(selection.satPerVb)}"
}

/**
 * The Fee block: "Network fee" with Custom at its end, a Material segmented
 * picker with the three tiers, then the chosen tier's arrival, rate and
 * computed fee. Nothing shows a rate before [rates] loads. [ratesNote] says
 * when the tiers are standard rates rather than estimates.
 */
@Composable
internal fun FeePicker(
    rates: FeeTierRates?,
    ratesNote: String?,
    selection: FeeSelection,
    feeSat: Long?,
    quoteLoading: Boolean,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    onSelect: (FeeSelection) -> Unit,
    onCustom: () -> Unit,
    onRetry: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .paymentDetailWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Network fee",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            GhostButton(
                text = if (selection is FeeSelection.Custom) "Change custom fee" else "Custom",
                onClick = onCustom,
                context = TextButtonContext.Compact,
                enabled = rates != null,
            )
        }
        val tiers = FeeTier.entries
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().testTag(OnchainFeePickerTag)) {
            tiers.forEachIndexed { index, tier ->
                val selected = (selection as? FeeSelection.Tier)?.tier == tier
                SegmentedButton(
                    selected = selected,
                    onClick = { onSelect(FeeSelection.Tier(tier)) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = tiers.size),
                    enabled = rates != null,
                    // The line under the picker announces the chosen tier's
                    // arrival, rate and fee, so the segment reads its title only.
                    label = { Text(tier.title, maxLines = 1) },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            Text(
                text = feeSelectionHint(selection, rates),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            val shownFee = feeSat.takeUnless { quoteLoading }
            SkeletonValue(
                loading = shownFee == null,
                modifier = Modifier.semantics { if (shownFee == null) stateDescription = "Calculating" },
            ) {
                val fee = shownFee ?: 0L
                val fiat = btcPrice?.let { formatter.formatFiat(fee, it, currencyCode) }
                Text(
                    text = formatter.formatWalletSats(fee, useBitcoinSymbol) + (fiat?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.End,
                )
            }
        }
        if (ratesNote != null) {
            InlineNotice(text = ratesNote, severity = NoticeSeverity.Caution)
            if (onRetry != null) GhostButton(text = "Try again", onClick = onRetry, context = TextButtonContext.Compact)
        }
    }
}

/** The on-chain Review's hero sits higher and shorter than the mint review's. */
internal const val OnchainReviewTopFraction = 0.05f
internal val OnchainReviewHeroMinHeight = 148.dp

internal const val OnchainSendSubmitTag = "cashu.send.onchain.submit"
internal const val OnchainSendInsufficientTag = "cashu.send.onchain.insufficient"
internal const val OnchainFeePickerTag = "cashu.send.onchain.fee"
