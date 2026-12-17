package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Rails.FeeRateRules
import com.cashu.me.Core.Rails.FeeSelection
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainSendPreview
import com.cashu.me.Core.Rails.Onchain.OnchainUtxo
import com.cashu.me.Core.Rails.Onchain.SpeedUpAvailability
import com.cashu.me.Core.Rails.Onchain.speedUpAvailability
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.Rails.RailSendResult
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Highest custom rate accepted; anything above is almost surely a typo. */
internal const val MaximumCustomFeeRate = 1_000.0

/**
 * A typed sat/vB rate, or why it can't be used. [minimumRate] above the relay
 * floor is Speed up's: the lowest rate that can replace the payment.
 */
internal fun parseCustomFeeRate(raw: String, minimumRate: Double = FeeTierRates.MinimumRate): Result<Double> {
    // Whole sat/vB, as on iOS: the lowest usable rate rounds up to one.
    val value = raw.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toDoubleOrNull()
        ?: return Result.failure(IllegalArgumentException("Enter a whole number of sat/vB."))
    val lowest = kotlin.math.ceil(minimumRate)
    if (value < lowest) {
        val message = if (minimumRate > FeeTierRates.MinimumRate) {
            "To speed this up, choose at least ${TransactionDisplay.formatFeeRate(lowest)}."
        } else {
            "The lowest fee rate is 1 sat/vB."
        }
        return Result.failure(IllegalArgumentException(message))
    }
    if (value > MaximumCustomFeeRate) {
        return Result.failure(IllegalArgumentException("That fee rate is unusually high. Check it."))
    }
    return Result.success(FeeTierRates.normalizedRate(value))
}

/** "Custom" one tap deeper than the fee tiers: a typed sat/vB rate. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomFeeSheet(
    initialRate: Double?,
    onDone: (Double) -> Unit,
    onDismiss: () -> Unit,
    minimumRate: Double = FeeTierRates.MinimumRate,
    rates: FeeTierRates? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    var text by remember {
        mutableStateOf(initialRate?.let { kotlin.math.ceil(maxOf(it, minimumRate)).toLong().toString() }.orEmpty())
    }
    val parsed = parseCustomFeeRate(text, minimumRate)
    val footerText = if (rates != null) {
        "Current network rates: Slow ${TransactionDisplay.formatFeeRate(rates.slow)}, " +
            "Normal ${TransactionDisplay.formatFeeRate(rates.normal)}, " +
            "Fast ${TransactionDisplay.formatFeeRate(rates.fast)}. " +
            "Miners take the fee; it isn't refunded."
    } else {
        "A higher rate confirms sooner. Miners take the fee; it isn't refunded."
    }
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                FlowSheetTitle(title = "Custom fee")
                CashuTextField(
                    value = text,
                    onValueChange = { next -> text = next.filter(Char::isDigit).take(4) },
                    label = "Fee rate (sat/vB)",
                    singleLine = true,
                    isError = text.isNotBlank() && parsed.isFailure,
                    supportingText = if (text.isNotBlank()) parsed.exceptionOrNull()?.message else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag(CustomFeeFieldTag),
                )
                SettingsFooterText(
                    text = footerText,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                )
                PrimaryButton(
                    text = "Use this fee",
                    enabled = parsed.isSuccess,
                    onClick = { parsed.getOrNull()?.let { rate -> dismiss { onDone(rate) } } },
                )
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
}

/**
 * Coin control (§5): the wallet's coins with amount, confirmations and
 * address, multi-select; frozen coins are listed but can't be picked.
 * "Automatic" hands coin selection back to the wallet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CoinControlSheet(
    rail: OnchainPaymentRail,
    selected: List<OnchainOutpoint>?,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onDone: (List<OnchainOutpoint>?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    val haptics = rememberWalletHaptics()
    var coins by remember { mutableStateOf<List<OnchainUtxo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf(selected?.map { it.id }?.toSet() ?: emptySet()) }
    LaunchedEffect(Unit) {
        try {
            coins = rail.utxos()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            error = (failure as? OnchainWalletException)?.message ?: "Couldn't load your coins."
        }
    }
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                FlowSheetTitle(title = "Coins")
                val list = coins
                when {
                    error != null -> InlineNotice(
                        text = error.orEmpty(),
                        severity = NoticeSeverity.Error,
                        modifier = Modifier.padding(CashuTheme.spacing.comfortable),
                    )
                    list == null -> Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) { LoadingIndicator(modifier = Modifier.size(40.dp)) }
                    list.isEmpty() -> SettingsFooterText("No coins yet. Coins appear once Bitcoin arrives at this wallet.")
                    else -> LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(list, key = { it.outpoint.id }) { coin ->
                            CoinRow(
                                coin = coin,
                                checked = coin.outpoint.id in picked,
                                // Frozen coins and unconfirmed coins from others can't be spent.
                                enabled = coin.isSpendable,
                                formatter = formatter,
                                useBitcoinSymbol = useBitcoinSymbol,
                                onCheckedChange = { on ->
                                    haptics.perform(WalletHaptic.Selection)
                                    picked = if (on) picked + coin.outpoint.id else picked - coin.outpoint.id
                                },
                            )
                        }
                    }
                }
                val chosen = list.orEmpty().filter { it.outpoint.id in picked && it.isSpendable }
                Column(
                    modifier = Modifier.padding(CashuTheme.spacing.comfortable),
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                ) {
                    PrimaryButton(
                        text = if (chosen.isEmpty()) {
                            "Choose coins"
                        } else {
                            "Use ${formatter.formatWalletSats(chosen.sumOf { it.amountSat }, useBitcoinSymbol)}"
                        },
                        enabled = chosen.isNotEmpty(),
                        onClick = { dismiss { onDone(chosen.map { it.outpoint }) } },
                    )
                    GhostButton(
                        text = "Automatic",
                        onClick = { dismiss { onDone(null) } },
                        context = TextButtonContext.Screen,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CoinRow(
    coin: OnchainUtxo,
    checked: Boolean,
    enabled: Boolean,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Checkbox(checked = checked && enabled, onCheckedChange = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = formatter.formatWalletSats(coin.amountSat, useBitcoinSymbol),
                style = MaterialTheme.typography.bodyLarge.withMonoDigits(),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
            Text(
                text = coinSubtitle(coin),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            )
        }
    }
}

/**
 * "Frozen · 3 confirmations · tb1qxy…7k2m9p"; "Spendable once confirmed" for coins from others.
 * The Coins screen leaves "Frozen" out: its Frozen switch already says it.
 */
internal fun coinSubtitle(coin: OnchainUtxo, sayFrozen: Boolean = true): String = listOfNotNull(
    "Frozen".takeIf { sayFrozen && coin.isFrozen },
    "Spendable once confirmed".takeIf { coin.isUntrustedPending && !coin.isFrozen },
    TransactionDisplay.onchainConfirmationsText(coin.confirmations),
    coin.address?.let(TransactionDisplay::middleTruncated),
).joinToString(" · ")

/**
 * Speed up (§4, RBF): replaces an unconfirmed outgoing payment with one at a
 * higher fee rate. The new fee is priced from an unsigned replacement before
 * anything is signed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedUpSheet(
    rail: OnchainPaymentRail,
    txid: String,
    currentFeeRate: Double?,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    btcPrice: Double?,
    currencyCode: String,
    onDone: (RailSendResult) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    val scope = rememberCoroutineScope()
    // Every choice must replace the payment: at least its rate plus the
    // relay increment, even when the estimates are flat (mutinynet).
    // The caller keeps the rail syncing while this is open: once the payment
    // confirms (or is replaced elsewhere) the sheet says so quietly instead
    // of offering a Speed up that can only fail.
    val railState by rail.state.collectAsState()
    val originalRate = currentFeeRate
        ?: railState.transactions.firstOrNull { it.txid == txid }?.feeRateSatPerVb
    val minimumRate = FeeRateRules.minimumSpeedUpRate(originalRate)
    var rates by remember { mutableStateOf<FeeTierRates?>(null) }
    var ratesFailed by remember { mutableStateOf(false) }
    var ratesAttempt by remember { mutableIntStateOf(0) }
    var selection by remember { mutableStateOf<FeeSelection>(FeeSelection.Tier(FeeTier.Fast)) }
    var preview by remember { mutableStateOf<OnchainSendPreview?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var customOpen by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    val availability = railState.speedUpAvailability(txid)
    val settled = availability != SpeedUpAvailability.Available && !sending && !finished

    LaunchedEffect(ratesAttempt) {
        ratesFailed = false
        rates = loadFeeRates(rail, forceRefresh = true) { ratesFailed = true }
            .forSpeedUp(originalRate)
    }
    LaunchedEffect(rates, selection, settled) {
        if (settled) return@LaunchedEffect
        val tiers = rates ?: return@LaunchedEffect
        preview = null
        previewError = null
        try {
            preview = rail.previewSpeedUp(txid, tiers.rate(selection))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            previewError = speedUpErrorText(error)
        }
    }

    CashuModalBottomSheet(
        onDismissRequest = { if (!sending) onDismiss() },
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing && !sending,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                FlowSheetTitle(title = "Speed up")
                if (settled) {
                    SettingsFooterText(
                        text = speedUpSettledText(availability),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                        modifier = Modifier
                            .testTag(SpeedUpSettledTag)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    PrimaryButton(text = "Done", onClick = { dismiss { onDismiss() } })
                } else {
                    SettingsFooterText(
                        text = "Sends this payment again with a higher fee, so it confirms sooner. " +
                            "The amount and recipient stay the same.",
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    )
                    originalRate?.let { rate ->
                        SettingsFooterText(
                            text = "Current fee rate: ${TransactionDisplay.formatFeeRate(rate)}.",
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                        )
                    }
                    FeePicker(
                        rates = rates,
                        ratesNote = feeRatesNote(rates, ratesFailed),
                        selection = selection,
                        feeSat = preview?.feeSat,
                        quoteLoading = preview == null && previewError == null,
                        formatter = formatter,
                        useBitcoinSymbol = useBitcoinSymbol,
                        btcPrice = btcPrice,
                        currencyCode = currencyCode,
                        onSelect = { selection = it },
                        onCustom = { customOpen = true },
                        onRetry = { ratesAttempt += 1 }.takeIf { ratesFailed },
                        tiers = listOf(FeeTier.Normal, FeeTier.Fast),
                    )
                    DetailNotes(notes = listOfNotNull(previewError?.let { DetailNote(it, NoticeSeverity.Error) }))
                    PrimaryButton(
                        text = "Speed up",
                        loading = sending,
                        enabled = preview != null && !sending,
                        onClick = {
                            val tiers = rates ?: return@PrimaryButton
                            sending = true
                            previewError = null
                            scope.launch {
                                try {
                                    val result = rail.speedUp(txid, tiers.rate(selection), maxFeeSat = preview?.feeSat)
                                    // The original is now replaced: don't flip to the settled face.
                                    finished = true
                                    dismiss { onDone(result) }
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (error: Throwable) {
                                    previewError = speedUpErrorText(error)
                                } finally {
                                    sending = false
                                }
                            }
                        },
                        modifier = Modifier.testTag(SpeedUpSubmitTag),
                    )
                }
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
    if (customOpen) {
        CustomFeeSheet(
            initialRate = (selection as? FeeSelection.Custom)?.satPerVb ?: rates?.fast,
            rates = rates?.takeUnless { ratesFailed || it.isFallback },
            onDone = { rate ->
                customOpen = false
                selection = FeeSelection.Custom(rate)
            },
            onDismiss = { customOpen = false },
            minimumRate = minimumRate ?: FeeTierRates.MinimumRate,
        )
    }
}

/** The quiet face once Speed up no longer applies. */
internal fun speedUpSettledText(availability: SpeedUpAvailability): String = when (availability) {
    SpeedUpAvailability.Confirmed -> "Already confirmed. This payment doesn't need a higher fee."
    else -> "This payment can't be sped up anymore."
}

/** Speed up's failures in plain words; BDK's fee errors name the rate that works. */
internal fun speedUpErrorText(error: Throwable): String = when (error) {
    is OnchainWalletException -> error.message.orEmpty()
    else -> "This payment can't be sped up right now. Try again."
}

internal const val SpeedUpSettledTag = "cashu.history.onchain.speed-up.settled"
internal const val CustomFeeFieldTag = "cashu.send.onchain.custom-fee"
internal const val SpeedUpSubmitTag = "cashu.history.onchain.speed-up"
