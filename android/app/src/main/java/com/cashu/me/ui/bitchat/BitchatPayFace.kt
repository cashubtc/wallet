package com.cashu.me.ui.bitchat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Models.MintInfo
import com.cashu.me.R
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.Core.compatibleMintsForCashuPaymentRequest
import com.cashu.me.Core.selectMintForCashuPaymentRequest
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailQuote
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.send.AmountFace
import com.cashu.me.ui.send.ConfirmCautionFace
import com.cashu.me.ui.send.PayReviewAmountInset
import com.cashu.me.ui.send.PayReviewScaffold
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.send.UnifiedSendAmountEntry
import com.cashu.me.ui.send.UnifiedSendEntryContext
import com.cashu.me.ui.theme.CashuTheme

/** The pay face's two steps; an amountless request starts on [Amount]. */
internal enum class NearbyPayStep { Amount, Confirm }

/** What the payer has chosen so far, held by the sheet so Back can step through it. */
internal data class NearbyPayDraft(
    val step: NearbyPayStep,
    val amountRaw: String = "",
    val mintUrl: String? = null,
)

/** Shown while a back gesture is held: the face leans away and dims a little (Transfer's preview). */
private val BackPreviewLean = 24.dp
private const val BackPreviewAlpha = 0.9f

/**
 * Paying the receiver the Bluetooth session reached, on Send's own faces:
 * Send's amount keypad under a pinned To row when the request leaves the
 * amount open, then Send's review, with the receiver at its top and the Pay
 * button pinned. A receiver that was not remembered has already been checked
 * with the emojis and remembered by now, so the review has nothing more to
 * ask.
 */
@Composable
internal fun BitchatPayFace(
    offer: NearbyPaymentRequest,
    context: BitchatPayContext,
    draft: NearbyPayDraft,
    onDraftChange: (NearbyPayDraft) -> Unit,
    onPay: (amountSats: Long, mintUrl: String) -> Unit,
    onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit,
    submitting: Boolean,
    modifier: Modifier = Modifier,
    backProgress: () -> Float = { 0f },
    leaningStep: NearbyPayStep? = null,
) {
    val summary = remember(offer) { BitchatPresentation.summaryOf(offer) }
    val compatible = remember(summary, context.mints) { compatibleMintsForCashuPaymentRequest(summary, context.mints) }
    val block = BitchatPresentation.payBlock(offer, compatible.size)
    val entryContext = context.entryContext()
    val fixedAmount = offer.amount?.takeIf { it > 0L }
    val enteredSats = UnifiedSendAmountEntry.amountSats(draft.amountRaw, entryContext)
    val amountSats = fixedAmount ?: enteredSats.takeIf { it > 0L }
    // The mint shown never jumps: the chosen one, else the active one, else the fullest.
    val shownMint = selectMintForCashuPaymentRequest(summary, context.mints, draft.mintUrl, context.activeMintUrl, null)
    val payingMint = amountSats?.let {
        selectMintForCashuPaymentRequest(summary, context.mints, draft.mintUrl, context.activeMintUrl, it)
    }
    var mintPickerOpen by remember { mutableStateOf(false) }
    val pickMint = { mintPickerOpen = true }.takeIf { compatible.size > 1 && !submitting }

    Column(modifier = modifier.fillMaxSize()) {
        TwoFaceScreen(
            targetState = if (block != null) null else draft.step,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            forward = { initial, target -> (target?.ordinal ?: -1) >= (initial?.ordinal ?: -1) },
            label = "nearby-pay-step",
        ) { step ->
            val lean = Modifier.graphicsLayer {
                val progress = if (step != null && step == leaningStep) backProgress() else 0f
                translationX = BackPreviewLean.toPx() * progress
                alpha = 1f - (1f - BackPreviewAlpha) * progress
            }
            Column(modifier = lean.fillMaxSize()) {
                // The keypad goes under Send's To row, which leaves it the most room.
                if (step == NearbyPayStep.Amount) {
                    NearbyRecipient(
                        offer = offer,
                        modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                    )
                }
                when (step) {
                    null -> PayBlockedFace(offer, block ?: NearbyPayBlock.NoAcceptedMint)
                    NearbyPayStep.Amount -> AmountFace(
                        amount = draft.amountRaw,
                        onAmountChange = { onDraftChange(draft.copy(amountRaw = it)) },
                        mint = shownMint,
                        balanceText = shownMint?.let { context.formatter.formatWalletSats(it.balance, context.useBitcoinSymbol) },
                        onPickMint = pickMint,
                        onUseMax = {
                            shownMint?.let {
                                onDraftChange(draft.copy(amountRaw = UnifiedSendAmountEntry.maxRawForBalance(it.balance, entryContext)))
                            }
                        },
                        isFindingMax = false,
                        notice = null,
                        maxFeedback = null,
                        amountSats = enteredSats,
                        entryPrimary = entryContext.primary,
                        onFlipEntryPrimary = onFlipEntryPrimary,
                        btcPrice = context.entryBtcPrice,
                        fiatCurrencyCode = context.currencyCode,
                        useBitcoinSymbol = context.useBitcoinSymbol,
                        formatter = context.formatter,
                        onContinue = { onDraftChange(draft.copy(step = NearbyPayStep.Confirm)) },
                    )
                    NearbyPayStep.Confirm -> ConfirmStep(
                        offer = offer,
                        context = context,
                        amountSats = amountSats ?: 0L,
                        shownMint = shownMint,
                        payingMint = payingMint,
                        onPickMint = pickMint,
                        onChangeAmount = if (fixedAmount == null) {
                            { onDraftChange(draft.copy(step = NearbyPayStep.Amount)) }
                        } else {
                            null
                        },
                        submitting = submitting,
                        onPay = onPay,
                    )
                }
            }
        }
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = compatible,
            activeMintUrl = shownMint?.url,
            onSelect = { mint -> mint?.let { onDraftChange(draft.copy(mintUrl = it.url)) } },
            onDismiss = { mintPickerOpen = false },
            unavailableReason = { mint ->
                BitchatCopy.NotEnoughBalance.takeIf { amountSats != null && mint.balance < amountSats }
            },
        )
    }
}

@Composable
private fun ConfirmStep(
    offer: NearbyPaymentRequest,
    context: BitchatPayContext,
    amountSats: Long,
    shownMint: MintInfo?,
    payingMint: MintInfo?,
    onPickMint: (() -> Unit)?,
    onChangeAmount: (() -> Unit)?,
    submitting: Boolean,
    onPay: (amountSats: Long, mintUrl: String) -> Unit,
) {
    val formatter = context.formatter
    val amountLabel = BitchatPresentation.formatAmount(amountSats, offer.unit, formatter, context.useBitcoinSymbol)
    val shortfall = payingMint == null
    val sideMargin = Modifier.padding(horizontal = CashuTheme.spacing.comfortable)
    PayReviewScaffold(
        topAccessory = { NearbyRecipientHero(offer = offer) },
        content = {
            Spacer(Modifier.height(PayReviewAmountInset))
            if (shortfall) {
                // Send's balance caution: nothing is spent, so the orange glyph.
                ConfirmCautionFace(
                    message = BitchatCopy.NotEnoughBalance,
                    detail = shownMint?.let {
                        BitchatCopy.mintHolds(formatter.formatWalletSats(it.balance, context.useBitcoinSymbol))
                    },
                )
            } else {
                PaymentConfirmationAmount(
                    amount = amountSats,
                    unit = offer.unit,
                    preferredPrimary = context.preferredPrimary,
                    showFiat = context.showFiat,
                    btcPrice = context.btcPrice,
                    currencyCode = context.currencyCode,
                    useBitcoinSymbol = context.useBitcoinSymbol,
                    formatter = formatter,
                    modifier = sideMargin,
                )
            }
            val mint = payingMint ?: shownMint
            if (mint != null) {
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                AmountEntryMintSelector(
                    direction = MintSelectorDirection.Source,
                    mint = mint,
                    modifier = sideMargin,
                    onPickMint = onPickMint,
                    enabled = !submitting,
                )
            }
            val memo = offer.description?.trim().orEmpty()
            if (!shortfall && memo.isNotEmpty()) {
                DetailLines { DetailQuote(memo, label = BitchatCopy.Memo) }
            }
        },
        footer = {
            when {
                shortfall && onChangeAmount != null -> SecondaryButton(
                    text = BitchatCopy.ChangeAmount,
                    onClick = onChangeAmount,
                    modifier = Modifier.settlesBeforePresses(),
                )
                shortfall -> Unit
                // A Cashu Request's Pay is the quiet filled button, as in Send.
                else -> SecondaryButton(
                    text = BitchatCopy.pay(amountLabel),
                    onClick = {
                        val mint = payingMint ?: return@SecondaryButton
                        onPay(amountSats, mint.url)
                    },
                    enabled = !submitting && amountSats > 0L,
                    modifier = Modifier.testTag("bitchatSend").settlesBeforePresses(),
                )
            }
        },
    )
}

/**
 * The review of a request this wallet can't pay: who asks, and why not where
 * the amount would be.
 */
@Composable
private fun PayBlockedFace(offer: NearbyPaymentRequest, block: NearbyPayBlock) {
    val unsupportedUnit = stringResource(R.string.send_cashu_request_unsupported_unit)
    PayReviewScaffold(
        topAccessory = { NearbyRecipientHero(offer = offer) },
        content = {
            Spacer(Modifier.height(PayReviewAmountInset))
            when (block) {
                NearbyPayBlock.UnsupportedUnit -> ConfirmCautionFace(message = BitchatCopy.CantPay, detail = unsupportedUnit)
                NearbyPayBlock.NoAcceptedMint -> ConfirmCautionFace(
                    message = BitchatCopy.NoAcceptedMint,
                    detail = BitchatCopy.NoAcceptedMintDetail,
                )
            }
        },
        footer = {},
    )
}

/** The keypad's sats/fiat context, as Send builds it. */
internal fun BitchatPayContext.entryContext(): UnifiedSendEntryContext = UnifiedSendAmountEntry.context(
    preferredPrimary = preferredPrimary,
    btcPrice = entryBtcPrice ?: 0.0,
    fiatCurrencyCode = currencyCode,
)

/** The price fiat entry may use: only when fiat is shown and a price is known. */
internal val BitchatPayContext.entryBtcPrice: Double?
    get() = btcPrice?.takeIf { showFiat && it > 0 }
