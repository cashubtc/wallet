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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.RailSendQuote
import com.cashu.me.Core.Rails.RailSendRequest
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
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.CancellationException

/** The on-chain Review's quote, as it loads. */
internal sealed interface OnchainQuoteState {
    data object Loading : OnchainQuoteState
    data class Ready(val quote: RailSendQuote) : OnchainQuoteState
    data class Insufficient(val availableSat: Long) : OnchainQuoteState
    data class Failed(val message: String) : OnchainQuoteState
}

/**
 * Send → Review with Private off (§5): the payment goes on-chain from this
 * wallet. A Slow / Normal / Fast segmented picker (and "Custom" one tap
 * deeper) prices it live from an unsigned transaction; Total and Coins follow.
 * A shortfall disables Send and says so where the amount is, while the Private
 * row above stays usable so the user can switch back to the mint.
 */
@Composable
internal fun OnchainSendReview(
    rail: OnchainPaymentRail,
    address: String,
    amountSat: Long,
    sendMax: Boolean,
    privacyRow: (@Composable () -> Unit)?,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    onSend: (RailSendQuote) -> Unit,
    modifier: Modifier = Modifier,
) {
    var fee by remember { mutableStateOf<FeeSelection>(FeeSelection.Tier(FeeTier.Normal)) }
    var coins by remember { mutableStateOf<List<OnchainOutpoint>?>(null) }
    // Null until the server's estimates arrive: no rate is shown before then.
    var rates by remember { mutableStateOf<FeeTierRates?>(null) }
    var ratesFailed by remember { mutableStateOf(false) }
    var ratesAttempt by remember { mutableIntStateOf(0) }
    var quote by remember { mutableStateOf<OnchainQuoteState>(OnchainQuoteState.Loading) }
    var customFeeOpen by remember { mutableStateOf(false) }
    val railState by rail.state.collectAsState()
    var coinControlOpen by remember { mutableStateOf(false) }
    // Send is tapped once: the screen swaps to the status face, but a second
    // tap in between must not start a second payment.
    var submitted by remember { mutableStateOf(false) }

    LaunchedEffect(ratesAttempt) {
        ratesFailed = false
        rates = loadFeeRates(rail, forceRefresh = ratesAttempt > 0) { ratesFailed = true }
    }
    LaunchedEffect(rates, fee, coins, amountSat, sendMax, address) {
        if (rates == null) return@LaunchedEffect
        quote = OnchainQuoteState.Loading
        quote = try {
            OnchainQuoteState.Ready(
                rail.prepareSend(
                    RailSendRequest(
                        destination = PaymentDestination.BitcoinAddress(address),
                        amountSat = amountSat,
                        sendMax = sendMax,
                        fee = fee,
                        coins = coins,
                    ),
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (shortfall: OnchainWalletException.InsufficientFunds) {
            OnchainQuoteState.Insufficient(rail.state.value.balance.spendableSat)
        } catch (error: Throwable) {
            OnchainQuoteState.Failed(
                (error as? OnchainWalletException)?.message ?: OnchainWalletException.Failed().message.orEmpty(),
            )
        }
    }

    val ready = (quote as? OnchainQuoteState.Ready)?.quote?.takeUnless { submitted }
    val insufficient = quote as? OnchainQuoteState.Insufficient
    val shownAmount = ready?.amountSat ?: amountSat.takeUnless { sendMax } ?: railState.balance.spendableSat

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val scaffoldHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Shorter than the mint review's hero: the fee picker, Total
                // and Coins must all fit above Send on a phone-size screen at
                // the default font scale, without scrolling.
                Spacer(Modifier.height(scaffoldHeight * OnchainReviewTopFraction))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OnchainReviewHeroMinHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    PaymentConfirmationAmount(
                        amount = shownAmount,
                        unit = "sat",
                        preferredPrimary = preferredPrimary,
                        showFiat = showFiat,
                        btcPrice = btcPrice,
                        currencyCode = currencyCode,
                        useBitcoinSymbol = useBitcoinSymbol,
                        formatter = formatter,
                    )
                    // The amount row's inline error: what is short, and what there is.
                    if (insufficient != null) {
                        Spacer(Modifier.height(CashuTheme.spacing.snug))
                        InlineNotice(
                            text = "Not enough on-chain balance. " +
                                "${formatter.formatWalletSats(insufficient.availableSat, useBitcoinSymbol)} available",
                            severity = NoticeSeverity.Error,
                            centered = true,
                            modifier = Modifier.testTag(OnchainSendInsufficientTag),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = CashuTheme.spacing.snug),
                ) {
                    // The recipient is the sheet's pinned "To" row above.
                    privacyRow?.invoke()
                    FeePicker(
                        rates = rates,
                        ratesNote = feeRatesNote(rates, ratesFailed),
                        selection = fee,
                        feeSat = ready?.feeSat,
                        quoteLoading = quote is OnchainQuoteState.Loading,
                        formatter = formatter,
                        useBitcoinSymbol = useBitcoinSymbol,
                        btcPrice = btcPrice.takeIf { showFiat },
                        currencyCode = currencyCode,
                        onSelect = { fee = it },
                        onCustom = { customFeeOpen = true },
                        onRetry = { ratesAttempt += 1 }.takeIf { ratesFailed },
                    )
                    InspectorRow(
                        label = "Total",
                        value = ready?.let { formatter.formatWalletSats(it.totalSat, useBitcoinSymbol) }.orEmpty(),
                        valueMonospaced = true,
                        loading = ready == null && insufficient == null && quote !is OnchainQuoteState.Failed,
                        modifier = Modifier.semantics {
                            if (ready == null) stateDescription = "Calculating"
                        },
                    )
                    InspectorRow(
                        label = "Coins",
                        value = coins?.let { if (it.size == 1) "1 coin" else "${it.size} coins" } ?: "Automatic",
                        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        onClick = { coinControlOpen = true },
                    )
                }
                DetailNotes(
                    notes = listOfNotNull(
                        (quote as? OnchainQuoteState.Failed)?.let { DetailNote(it.message, NoticeSeverity.Error) },
                    ),
                )
            }
            PrimaryButton(
                text = ready?.let { "Send ${formatter.formatWalletSats(it.amountSat, useBitcoinSymbol)}" } ?: "Send",
                onClick = {
                    val reviewed = ready ?: return@PrimaryButton
                    submitted = true
                    onSend(reviewed)
                },
                enabled = ready != null,
                modifier = Modifier.testTag(OnchainSendSubmitTag),
            )
            Spacer(Modifier.navigationBarsPadding())
        }
    }

    if (customFeeOpen) {
        CustomFeeSheet(
            initialRate = (fee as? FeeSelection.Custom)?.satPerVb ?: rates?.normal,
            onDone = { rate ->
                customFeeOpen = false
                fee = FeeSelection.Custom(rate)
            },
            onDismiss = { customFeeOpen = false },
        )
    }
    if (coinControlOpen) {
        CoinControlSheet(
            rail = rail,
            selected = coins,
            formatter = formatter,
            useBitcoinSymbol = useBitcoinSymbol,
            onDone = { picked ->
                coinControlOpen = false
                coins = picked
            },
            onDismiss = { coinControlOpen = false },
        )
    }
}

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
