package com.cashu.me.ui.send

import androidx.compose.runtime.rememberUpdatedState
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.bitchat.NearbyIcon
import com.cashu.me.ui.components.rememberLastNonNull
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Contactless
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.format.AmountFormatter
import com.cashu.me.quotes.AmountlessMeltBlock
import com.cashu.me.quotes.AmountlessMeltBlockPresentation
import com.cashu.me.mints.CashuPaymentRequestRoute
import com.cashu.me.mints.MintDiscoveryManager
import com.cashu.me.requests.PaymentRequestDecoder
import com.cashu.me.format.PriceService
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.WalletMessageSeverity
import com.cashu.me.wallet.WalletManager
import com.cashu.me.nearby.BitchatPermissions
import com.cashu.me.quotes.presentation
import com.cashu.me.model.MeltPaymentSummary
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltSettlement
import com.cashu.me.model.MintInfo
import com.cashu.me.R
import com.cashu.me.ui.components.AmountText
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.DetailRowGroup
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InlineNoticeHost
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.MethodActionRow
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.MintSelectorDirection
import com.cashu.me.ui.components.AmountEntryMintSelector
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.EmptyStateSize
import com.cashu.me.ui.components.QrCard
import com.cashu.me.ui.components.QuietReveal
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.SpinnerRing
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.KeepSheetUpWhileLocked
import androidx.compose.material3.SheetValue
import com.cashu.me.ui.mints.ConnectMintContext
import com.cashu.me.ui.mints.ConnectMintSheetContent
import com.cashu.me.ui.send.SendFlow.Step
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.statusSwap
import com.cashu.me.ui.theme.withMonoDigits
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * The Send surface (iOS UnifiedSendView): one destination field that infers the
 * rail, a Scan · Ecash · Tap ways-to-send row, then amount → confirm → status.
 * Home's Send button lands here directly — there is no send chooser.
 *
 * Input (and empty states) wrap content so the sheet hugs the field + method
 * buttons — thumb-reachable, matching iOS's content-fit detent. Amount /
 * confirm / status expand to fill the sheet (iOS `.large`).
 */
@Composable
fun UnifiedSendScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    mintDiscoveryManager: MintDiscoveryManager,
    onClose: () -> Unit,
    onScan: () -> Unit,
    onContactless: () -> Unit,
    onSendEcash: () -> Unit,
    onOpenReceiveToken: (String) -> Unit,
    // Pay a nearby Cashu Request over Bitchat BLE.
    onBitchat: () -> Unit = {},
    onReceive: () -> Unit,
    allowCleartextLocalTestMints: Boolean = false,
    prefilledPayload: String? = null,
    onPrefilledConsumed: () -> Unit = {},
    onDismissLockChanged: (Boolean) -> Unit = {},
    onCompactSheetChanged: (Boolean) -> Unit = {},
    // Closes the flow on the History tab, where an unconfirmed payment resolves.
    onViewHistory: (() -> Unit)? = null,
    // Opens Transfer toward the empty mint that can pay this amountless
    // invoice, carrying the invoice so Transfer can hand it back to pay.
    onTransferToMint: ((mintUrl: String, invoice: String) -> Unit)? = null,
    // The sheet is on its way down. Typed input does not route meanwhile.
    sheetClosing: Boolean = false,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val unsupportedCashuRequestUnit =
        stringResource(R.string.send_cashu_request_unsupported_unit)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasNfc = remember(context) {
        context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_NFC) &&
            android.nfc.NfcAdapter.getDefaultAdapter(context) != null
    }
    val hasBle = remember(context) { BitchatPermissions.hasBleHardware(context) }

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var mintPickerOpen by remember { mutableStateOf(false) }

    val amountDisplay = AmountDisplayContext.of(settings, priceState)
    val currentOnOpenReceiveToken by rememberUpdatedState(onOpenReceiveToken)
    val flow = remember {
        SendFlow(
            wallet = walletManager,
            scope = scope,
            walletState = { walletState },
            display = amountDisplay,
            unsupportedUnitMessage = unsupportedCashuRequestUnit,
            openReceiveToken = { token ->
                // The claim page replaces this sheet; take the keyboard along
                // so it does not hang over the home screen until the sheet's
                // window is torn down (see ReceiveEcashScreen.routeInput).
                focusManager.clearFocus()
                keyboardController?.hide()
                currentOnOpenReceiveToken(token)
            },
        )
    }
    val face = flow.face
    val locked = flow.locked
    val status = flow.step as? Step.Status
    val activeMintUrl = flow.activeMintUrl
    val amountlessBlock = flow.amountlessBlock
    val amountlessTransfer: (() -> Unit)? = run {
        val destination = (amountlessBlock as? AmountlessMeltBlock.CapableMintsEmpty)
            ?.transferDestinationUrl ?: return@run null
        val invoice = (locked as? LockedRail.Melt)?.raw ?: return@run null
        val transfer = onTransferToMint ?: return@run null
        { transfer(destination, invoice) }
    }
    val cashuRoute = flow.cashuRoute
    val paymentMintChoices = flow.mintChoices
    val activeMint = flow.mint
    // Only a scanned/deep-linked Cashu Request hides the raw string and swaps
    // the header (iOS CashuPaymentRequestPayView); typed/pasted ones keep the
    // "To" pill like iOS's UnifiedSendView.
    val creqFromScan = (locked as? LockedRail.Creq)?.fromScan == true

    LaunchedEffect(amountDisplay) { flow.displayChanged(amountDisplay) }
    LaunchedEffect(flow.destination, sheetClosing) { flow.settleDestination(sheetClosing) }
    LaunchedEffect(prefilledPayload) {
        val pre = prefilledPayload?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        flow.open(pre)
        onPrefilledConsumed()
    }
    LaunchedEffect(face, activeMintUrl, amountlessBlock) { flow.cancelMax() }
    LaunchedEffect(flow.quoteKey) { flow.loadQuote() }
    LaunchedEffect(face, flow.feeKey) { flow.loadFee() }
    LaunchedEffect(flow.isChoosingTargetMint, flow.requestedMintUrls) { flow.loadTargetMintPreviews() }
    LaunchedEffect(flow.step, walletState.transactions) { flow.applyLedger() }
    LaunchedEffect(flow.awaitedQuoteId) { flow.followSettlement() }

    // Block sheet dismissal while the melt is in flight. The payment would
    // finish without its screen, but a stray swipe must not hide its outcome.
    val paying = flow.isPaying
    LaunchedEffect(paying) { onDismissLockChanged(paying) }

    // Dismissal contract: system back = swipe = abandon to the wallet, so the
    // sheet handles it. The header chevron owns internal step-back (Confirm →
    // Amount → Input). Swallow back only while the melt is in flight.
    BackHandler(enabled = paying) {}

    // Quote preparation uses the same full-screen status layout as submission.
    // Keep operation state separate so cancelling a quote remains safe.
    val visibleStatus = status
        ?: if (flow.isQuotePending) Step.Sending(SendPaymentDetails(emptyList())) else null

    // Compact while the input face is up so Scan/Ecash/Tap sit near the thumb;
    // amount/confirm/status need the full sheet for the keypad and pay scaffold.
    val prefersCompactSheet = face == SendFlow.Face.Input
    LaunchedEffect(prefersCompactSheet) { onCompactSheetChanged(prefersCompactSheet) }
    // The keyboard leaves the moment the input face does, so its exit runs
    // alongside the sheet's growth instead of after it. The outgoing field
    // would otherwise keep focus until its face is disposed, and the keyboard
    // would only start down once the sheet had already settled.
    LaunchedEffect(prefersCompactSheet) {
        if (!prefersCompactSheet) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    Column(
        modifier = Modifier
            // The compact input sheet grows into the full-height payment sheet
            // when a destination resolves (and by a line when a long payload
            // wraps). The Material sheet re-anchors to a new content height
            // with a snap, so the height change is animated here and the sheet
            // follows it frame by frame instead of jumping. Outermost on
            // purpose: placed inside `fillMaxHeight` it would only animate the
            // content while the sheet still saw the full height at once. The
            // sheet host keeps this flow's insets keyboard-blind, so the only
            // IME-driven size here is the input face's own padding. Timed to
            // the shared-axis face swap it accompanies, so the sheet and the
            // faces settle together: a spring's long tail kept the sheet
            // sinking for ~200 ms after the input face had already landed.
            .animateContentSize(
                animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
            )
            .then(
                if (prefersCompactSheet) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.fillMaxHeight()
                },
            )
            .testTag(UiTestTags.SendSheet),
    ) {
        // The sheet chrome lives above the body swap so it never fades out
        // with a face or with the status terminal: the title stays put, the
        // back chevron fades in on the later steps and out while money moves,
        // and the pinned "To" row expands in once a destination is locked and
        // stays through the quote wait and the payment itself.
        val showsConnectMint = face == SendFlow.Face.Input && walletState.mints.isEmpty()
        if (!showsConnectMint) {
            SheetHeader(
                title = if (creqFromScan) "Pay Cashu Request" else "Send",
                navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack
                    .takeIf { status == null && face != SendFlow.Face.Input },
                navigationContentDescription = "Back",
                onNavigationClick = flow::back,
            )
            val recipient = if (face != SendFlow.Face.Input && !creqFromScan) {
                when (locked) {
                    is LockedRail.Melt -> PaymentRequestDecoder.displayRequest(locked.raw, locked.decoded)
                    is LockedRail.Creq -> PaymentRequestDecoder.displayRequest(locked.raw, locked.decoded)
                    null -> PaymentRequestDecoder.middleTruncated(flow.destination)
                }
            } else {
                ""
            }
            // The row takes its space in the same frame the step changes and
            // only fades its ink: the sheet column animates its height as one
            // motion, and a row that animated its own height alongside kept
            // retargeting that animation, which read as a 150ms hesitation
            // before the sheet got going on the way back.
            val toRowVisible = recipient.isNotBlank() &&
                status !is Step.Sent && status !is Step.Failed
            val toRowAlpha by animateFloatAsState(
                targetValue = if (toRowVisible) 1f else 0f,
                animationSpec = tween(200),
                label = "unified-send-to-row",
            )
            if (toRowVisible) {
                ToRow(
                    destination = recipient,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.comfortable)
                        .graphicsLayer { alpha = toRowAlpha },
                )
            }
        }
        // Status terminal replaces the form body under the chrome above,
        // matching the toolbar-owned iOS PaymentStatusView slot.
        // One content key for every status value keeps a single
        // PaymentStatusScreen mounted across Sending → Sent/Failed, so the
        // spinner morphs into the check/X in place; the form ↔ terminal swap
        // itself fades through instead of hard-cutting.
        AnimatedContent(
            targetState = visibleStatus,
            modifier = if (face == SendFlow.Face.Input) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
            },
            transitionSpec = { fadeThrough() },
            label = "unified-send-terminal",
            contentKey = { it != null },
        ) { current ->
            // Whichever side is leaving keeps no live controls while it fades
            // (the confirm face's mint row and amount, under the status screen).
            if (current != null) {
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    val recovery = (current as? Step.Failed)?.failure?.recovery
                    if (recovery != null) {
                        PendingSendRecoveryContent(
                            recovery, walletManager, settingsManager, priceService,
                            // Stopped before sending: back to the entered payment.
                            // After a real attempt, closing keeps it from being paid twice.
                            onDone = { if (recovery.preventedNewSend) flow.returnToReview() else onClose() },
                            modifier = Modifier.weight(1f), onWorkingChanged = flow::recoveryIsWorking,
                        )
                    } else SendStatusTerminal(
                        status = current,
                        formatter = formatter,
                        display = amountDisplay,
                        onClose = onClose,
                        onRetry = flow::retryPayment,
                        onViewHistory = onViewHistory,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else if (face == SendFlow.Face.Input && walletState.mints.isEmpty()) {
                // Same surface the wallet-home "Add mint" CTA opens. It draws its
                // own header so it can swap the title and reveal a back chevron
                // when its URL / discovery steps are pushed — don't add one here.
                // Adding a mint drops this face and the Send input takes over, so
                // there is nothing to do on success.
                ConnectMintSheetContent(
                    walletManager = walletManager,
                    settingsManager = settingsManager,
                    mintDiscoveryManager = mintDiscoveryManager,
                    context = ConnectMintContext.Send,
                    allowCleartextLocalTestMints = allowCleartextLocalTestMints,
                    onMintAdded = {},
                )
            } else {
                Column(
                    modifier = if (face == SendFlow.Face.Input) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier.fillMaxSize()
                    }.then(inertWhileLeaving()),
                ) {
                    // The header and the pinned "To" row sit above this swap
                    // (see the chrome at the top of the sheet), so the
                    // recipient is the step swap's fixed anchor — it never
                    // slides with the faces (iOS parity).
                    TwoFaceScreen(
                        targetState = face,
                        modifier = if (face == SendFlow.Face.Input) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier.weight(1f).fillMaxWidth()
                        },
                        forward = { initial, target -> target.ordinal >= initial.ordinal },
                        label = "unified-send-step",
                    ) { current ->
                        when (current) {
                            SendFlow.Face.Input -> InputFace(
                                hasBalance = walletState.hasAnyBalance,
                                destination = flow.destination,
                                onDestinationChange = flow::typeDestination,
                                onPaste = {
                                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                                    if (clip.isNotEmpty()) flow.paste(clip)
                                },
                                onClear = { flow.typeDestination("") },
                                clipboardHasText = clipboard.hasText(),
                                inputHint = flow.inputHint,
                                hasNfc = hasNfc,
                                hasBle = hasBle,
                                onScan = onScan,
                                onSendEcash = onSendEcash,
                                onContactless = onContactless,
                                onBitchat = onBitchat,
                                onReceive = onReceive,
                            )

                            SendFlow.Face.Amount -> AnimatedContent(
                                targetState = amountlessBlock,
                                transitionSpec = { statusSwap() },
                                label = "unified-send-amountless-block",
                                // Only blocked ↔ keypad swaps; the block's own
                                // details update in place.
                                contentKey = { it != null },
                            ) { block ->
                                // Whichever side is leaving keeps no live controls while
                                // it fades: the keypad under the block, or the block's
                                // Transfer under the keypad.
                                Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                                    if (block != null) {
                                        AmountlessBlockedFace(
                                            presentation = block.presentation(
                                                zero = formatter.formatWalletSats(0L, settings.useBitcoinSymbol),
                                            ),
                                            onTransfer = amountlessTransfer,
                                        )
                                    } else {
                                        AmountFace(
                                            amount = flow.amount,
                                            onAmountChange = flow::type,
                                            mint = activeMint,
                                            balanceText = activeMint?.let {
                                                formatter.formatWalletSats(it.balance, settings.useBitcoinSymbol)
                                            },
                                            // One mint means nothing to choose between, so the row
                                            // drops its chevron and stops opening a picker.
                                            onPickMint = { mintPickerOpen = true }
                                                .takeIf { paymentMintChoices.size > 1 },
                                            onUseMax = flow::useMax,
                                            isFindingMax = flow.isFindingMax,
                                            notice = flow.maxNotice,
                                            maxFeedback = flow.maxFeedback,
                                            onFlipEntryPrimary = {
                                                flow.cancelMax()
                                                settingsManager.setAmountDisplayPrimary(it.rawValue)
                                            },
                                            cashuRequestFeePresentation = (locked as? LockedRail.Creq)?.let {
                                                flow.displayedFeeEstimate.amountEntryPresentation(
                                                    usesNetworkRoute = cashuRoute is CashuPaymentRequestRoute.AcquireThenPay ||
                                                        cashuRoute is CashuPaymentRequestRoute.PayBolt11Fallback,
                                                ) { fee ->
                                                    formatter.formatWalletSats(fee, settings.useBitcoinSymbol)
                                                }
                                            },
                                            onContinue = flow::continueToReview,
                                        )
                                    }
                                }
                            }

                            SendFlow.Face.Confirm -> ConfirmFace(
                                rail = locked,
                                cashuRoute = cashuRoute,
                                amountSats = flow.confirmAmount,
                                mint = activeMint,
                                onPickMint = { mintPickerOpen = true },
                                // One mint means nothing to choose between, so the row
                                // drops its chevron and stops opening a picker.
                                canPickMint = paymentMintChoices.size > 1 &&
                                    (cashuRoute as? CashuPaymentRequestRoute.AcquireThenPay)
                                        ?.addsNewMint != true,
                                quote = flow.meltQuote,
                                cashuRequestFeeEstimate = flow.displayedFeeEstimate,
                                quoteFailure = flow.quoteFailure,
                                onRetryQuote = flow::retryQuote,
                                // Fixed-amount rails have no amount step to return to.
                                onChangeAmount = flow::back.takeIf { flow.canChangeAmount },
                                mintBalance = activeMint?.balance ?: 0L,
                                formatter = formatter,
                                display = amountDisplay,
                                onPay = flow::pay,
                                heldMints = walletState.mints,
                            )
                        }
                    }
                }
            }
        }
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = paymentMintChoices,
            activeMintUrl = activeMintUrl,
            unavailableReason = flow.mintUnavailableReason,
            onSelect = { mint -> flow.selectMint(mint?.url) },
            onDismiss = { mintPickerOpen = false },
        )
    }

    if (flow.isChoosingTargetMint) {
        MintPickerSheet(
            mints = flow.targetMintPreviews,
            activeMintUrl = flow.selectedTargetMintUrl,
            title = "Add a mint to pay",
            mintSubtitle = { "Not in your wallet yet" },
            // Choosing here pays, so it waits for the sheet to go.
            actsAfterClose = true,
            onSelect = { mint -> mint?.let { flow.payThrough(it.url) } },
            onDismiss = flow::closeTargetMints,
        )
    }

    flow.topUp?.let { topUp ->
        // Every invoice gets its own sheet state.
        key(topUp.quote.id) {
            TopUpQuoteSheet(flow = flow, topUp = topUp, formatter = formatter, display = amountDisplay)
        }
    }
}

/**
 * One [PaymentStatusScreen] for every send status: staying mounted across
 * Sending → Sent/Failed lets the spinner morph into the check/X in place and
 * the title crossfade (iOS PaymentStatusView), instead of remounting a fresh
 * terminal per outcome.
 */
@Composable
private fun SendStatusTerminal(
    status: Step.Status,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onViewHistory: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // An async-accepted (NUT-05) melt — typical for on-chain — isn't settled
    // yet: the mint took the payment and pays out in the background, so say
    // "processing", not "sent" (iOS parity).
    val settlementPending = (status as? Step.Sent)
        ?.result?.settlement == MeltSettlement.Pending
    // A terminal outcome (already paid) can't be retried — offer Done;
    // anything else returns to the confirm step.
    val failure = (status as? Step.Failed)?.failure?.message
    // The mint hasn't confirmed the payment: nothing to retry, and History is
    // where it resolves.
    val awaitingMint = failure?.awaitsMintConfirmation == true
    val viewHistory = onViewHistory?.takeIf { awaitingMint }
    // In the slot under the title while the payment runs and once it has
    // gone through; the Amount row stands in for it otherwise.
    val amountInSlot = status is Step.Sending || (status is Step.Sent && !settlementPending)
    val successAmount = if (amountInSlot) {
        status.details.rows.firstOrNull { it.key == SendPaymentDetailKey.Amount }
            ?.takeIf { it.value is SendPaymentDetailValue.Sats || it.value is SendPaymentDetailValue.Text }
            ?.let { formatPaymentDetail(it, formatter, display) }
    } else null
    PaymentStatusScreen(
        modifier = modifier,
        successAmount = successAmount,
        phase = when (status) {
            is Step.Sending -> PaymentStatusPhase.Processing
            is Step.Sent -> PaymentStatusPhase.Success
            is Step.Failed -> PaymentStatusPhase.Failure
        },
        title = when (status) {
            is Step.Sending -> "Processing…"
            is Step.Sent -> if (settlementPending) "Payment processing" else "Payment sent"
            is Step.Failed -> status.failure.message.title ?: "Payment failed"
        },
        detail = when {
            failure != null -> failure.text
            settlementPending ->
                "This payment isn't settled yet. The wallet keeps checking " +
                    "with the mint, and your balance will update automatically."
            else -> null
        },
        settlementPending = settlementPending,
        awaitingMint = awaitingMint,
        doneLabel = when {
            viewHistory != null -> "View in history"
            failure != null && !failure.isTerminal -> "Try Again"
            else -> "Done"
        },
        onDone = when (status) {
            is Step.Sending -> null
            is Step.Sent -> onClose
            is Step.Failed -> viewHistory ?: {
                if (status.failure.message.isTerminal) onClose() else onRetry()
            }
        },
        rows = { SendPaymentDetailRows(status.details, formatter, display, showAmount = successAmount == null) },
        // A payment the mint refunded can be tried again on a fresh quote or
        // left alone, so it offers both: Try Again above, Done under it.
        failureAlternativeLabel = "Done",
        onFailureAlternative = onClose.takeIf { failure?.retryNeedsFreshQuote == true },
    )
}

@Composable
internal fun SendPaymentDetailRows(
    details: SendPaymentDetails,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
    showAmount: Boolean = true,
) {
    details.rows.filter { showAmount || it.key != SendPaymentDetailKey.Amount }.forEach { row ->
        key(row.key) {
            if (row.key in SendPaymentFeeKeys) {
                // A fee of zero has no row. A reserve that settles at zero
                // closes its row, keeping the last fee it showed meanwhile.
                val charged = !row.isZeroFee
                val shown = rememberLastNonNull(row.takeIf { charged })
                QuietReveal(visible = charged) {
                    shown?.let { SendPaymentDetailInspectorRow(it, formatter, display) }
                }
            } else {
                SendPaymentDetailInspectorRow(row, formatter, display)
            }
        }
    }
}

@Composable
private fun SendPaymentDetailInspectorRow(
    row: SendPaymentDetailRow,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
) {
    val loading = row.value == SendPaymentDetailValue.Pending
    InspectorRow(
        label = row.label,
        value = formatPaymentDetail(row, formatter, display),
        modifier = if (loading) {
            Modifier.semantics { stateDescription = "Loading" }
        } else {
            Modifier
        },
        valueMonospaced = row.valueMonospaced,
        loading = loading,
    )
}

private fun formatPaymentDetail(
    row: SendPaymentDetailRow,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
): String = when (val detailValue = row.value) {
    SendPaymentDetailValue.Pending -> ""
    SendPaymentDetailValue.Unavailable -> "Unavailable"
    is SendPaymentDetailValue.Text -> detailValue.text
    is SendPaymentDetailValue.Sats -> {
        val formatted = formatter.formatWalletSats(detailValue.amount, display.useBitcoinSymbol)
        when {
            detailValue.excludesMintFees -> "$formatted + mint fees"
            detailValue.isUpperBound -> "Up to $formatted"
            else -> formatted
        }
    }
}

/** The room between the empty wallet's line and its Receive button, as on iOS. */
private val EmptyReceiveGap = 32.dp

@Composable
private fun InputFace(
    hasBalance: Boolean,
    destination: String,
    onDestinationChange: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    clipboardHasText: Boolean,
    inputHint: String?,
    hasNfc: Boolean,
    hasBle: Boolean,
    onScan: () -> Unit,
    onSendEcash: () -> Unit,
    onContactless: () -> Unit,
    onBitchat: () -> Unit,
    onReceive: () -> Unit,
) {
    // The no-mints case never reaches here — UnifiedSendScreen swaps the whole
    // body (header included) for the connect-a-mint surface.
    when {
        !hasBalance -> {
            // An empty wallet, in the shape of Home's "No Activity Yet", as iOS
            // draws it: the ecash note from the Ecash rows (what is missing), a
            // title and one line, then Receive. Receive only moves to another
            // sheet, so it is the quiet filled button, never the solid main
            // one. Compact (no fillMaxHeight) so the sheet hugs it.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = CashuTheme.spacing.section)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmptyState(
                    icon = Icons.Outlined.Payments,
                    title = "Nothing to Send Yet",
                    supporting = "Receive some ecash before you can send.",
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                    modifier = Modifier.padding(top = CashuTheme.spacing.section),
                )
                SecondaryButton(
                    text = "Receive",
                    onClick = onReceive,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.loose)
                        .padding(top = EmptyReceiveGap),
                )
            }
            return
        }
    }
    // Wrap-content — no fillMaxSize / weight spacer — so the sheet settles just
    // below Scan · Ecash · Tap instead of stretching full-screen.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = 52.dp)
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CashuTextField(
            value = destination,
            onValueChange = onDestinationChange,
            // Outermost size animation on the field itself: the method rows
            // below slide as a long destination wraps instead of hopping a
            // line while only the sheet's edge eases (see ReceiveEcashScreen).
            modifier = Modifier
                .animateContentSize(
                    animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
                )
                // No padding of its own, as on Receive: iOS leaves 12pt under the
                // title and 24pt to the rows.
                .fillMaxWidth()
                .testTag(UiTestTags.SendDestination),
            placeholder = "Address, invoice, or Cashu Request",
            singleLine = false,
            maxLines = 4,
            // Everything this field takes is plain ASCII on one logical line:
            // the keyboard opens on Latin letters and corrects nothing, and its
            // enter key closes it instead of adding a stray line break.
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            // Paste is an M3 trailing affordance. The Paste ↔ Clear swap
            // cross-fades (no hard cut) as input state changes.
            trailingIcon = if (destination.isNotBlank() || clipboardHasText) {
                {
                    AnimatedContent(
                        targetState = destination.isNotBlank(),
                        transitionSpec = {
                            quietFade()
                        },
                        label = "input-trailing",
                    ) { hasInput ->
                        // Paste and Clear take each other's spot, so each one
                        // settles first: a double tap on Paste must not clear.
                        if (hasInput) {
                            IconButton(onClick = onClear, modifier = Modifier.settlesBeforePresses()) {
                                Icon(Icons.Outlined.Cancel, contentDescription = "Clear")
                            }
                        } else {
                            GhostButton(
                                context = TextButtonContext.Compact,
                                text = "Paste",
                                onClick = onPaste,
                                modifier = Modifier.settlesBeforePresses(),
                            )
                        }
                    }
                }
            } else null,
        )
        InlineNoticeHost(
            text = inputHint,
            severity = NoticeSeverity.Caution,
            contentModifier = Modifier.padding(top = CashuTheme.spacing.default),
        )
        Spacer(Modifier.height(CashuTheme.spacing.section))
        Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default)) {
            MethodActionRow(
                icon = Icons.Outlined.QrCodeScanner,
                title = "Scan",
                subtitle = "Scan an invoice, address, or request",
                accessibilityLabel = "Scan. Scan QR code",
                onClick = onScan,
            )
            MethodActionRow(
                icon = Icons.Outlined.Payments,
                title = "Ecash",
                subtitle = "Create ecash to share",
                accessibilityLabel = "Ecash. Create ecash",
                onClick = onSendEcash,
            )
            MethodActionRow(
                icon = NearbyIcon,
                title = BitchatCopy.MethodTitle,
                subtitle = BitchatCopy.MethodSubtitle,
                accessibilityLabel = BitchatCopy.MethodAccessibility,
                onClick = onBitchat,
                enabled = hasBle,
                status = if (hasBle) null else BitchatCopy.MethodUnavailable,
                modifier = Modifier.testTag("sendMethodBitchat"),
            )
            MethodActionRow(
                icon = Icons.Outlined.Contactless,
                title = "Tap",
                subtitle = "Pay contactlessly with NFC",
                accessibilityLabel = "Tap. Contactless, tap to pay nearby",
                onClick = onContactless,
                enabled = hasNfc,
                status = if (hasNfc) null else "Unavailable",
            )
        }
    }
}

@Composable
private fun ConfirmFace(
    rail: LockedRail?,
    cashuRoute: CashuPaymentRequestRoute?,
    amountSats: Long,
    mint: MintInfo?,
    onPickMint: () -> Unit,
    canPickMint: Boolean,
    quote: MeltQuoteInfo?,
    cashuRequestFeeEstimate: CashuRequestFeeEstimate,
    // A failure that shows the mint action was the mint refusing for balance —
    // gets a real recovery CTA, never a futile Retry Quote.
    quoteFailure: SendFailure?,
    onRetryQuote: () -> Unit,
    // Returns to the amount keypad; null when the invoice fixes the amount
    // (no amount step behind this confirm).
    onChangeAmount: (() -> Unit)?,
    mintBalance: Long,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
    onPay: () -> Unit,
    heldMints: List<MintInfo> = emptyList(),
) {
    val isMelt = rail is LockedRail.Melt
    // Sat requests read like every other amount (the wallet's formatter and
    // bitcoin-symbol setting); another unit reads as an amount of that currency.
    val cashuAmountLabel = (rail as? LockedRail.Creq)?.decoded?.summary
        ?.takeUnless { it.isSatUnit }
        ?.let { summary ->
            summary.amount?.let { formatter.mintUnitText(it, summary.unit ?: "sat", display.useBitcoinSymbol) }
        }
    val amountUnit = (rail as? LockedRail.Creq)?.decoded?.summary?.unit ?: "sat"
    val creqDescription = (rail as? LockedRail.Creq)?.decoded?.summary?.description
    val total = quote?.totalAmount ?: amountSats
    val insufficient = isMelt && quote != null && total > mintBalance
    val canPayCashuRequest = isCashuRequestPayEnabled(cashuRoute)
    val unsupportedCashuRequestUnit =
        stringResource(R.string.send_cashu_request_unsupported_unit)
    val lightningFallback =
        stringResource(R.string.send_cashu_request_lightning_fallback)
    val quoteLoading = isMelt && quote == null && quoteFailure == null
    val quoteFailed = isMelt && quote == null && quoteFailure != null
    val quoteFailedForBalance = quoteFailure?.showsMintAction == true
    // Both shortfall shapes — the mint refusing the quote for balance, and a
    // landed quote the balance can't cover — share one recovery CTA (iOS
    // parity): re-fetching the same quote can never fix either.
    val shortfall = insufficient || (quoteFailed && quoteFailedForBalance)
    // Status-terminal skeleton (PaymentStatusScreen parity): the hero at the
    // screen anchor, a hero band that swaps amount / spinner / caution face in
    // place, details beneath, CTA pinned at the bottom. The From selector
    // floats over the anchored column (iOS topAccessory) so its presence
    // never shifts the hero; the pinned "To" row sits above this whole face.
    PayReviewScaffold(
        hero = {
            when {
                // One centered spinner — the same wait animation, size, and
                // position the status terminal uses. No skeleton rows.
                quoteLoading -> SpinnerRing(
                    size = ConfirmGlyphSize,
                    color = MaterialTheme.colorScheme.primary,
                )
                // Preflight failure wears the status faces' anatomy: glyph +
                // centered message where the amount sits, never a corner notice.
                quoteFailed -> ConfirmCautionFace(
                    message = quoteFailure?.message?.text.orEmpty(),
                    detail = if (quoteFailedForBalance && mint != null) {
                        "You have ${formatter.formatWalletSats(mintBalance, display.useBitcoinSymbol)} in ${mint.name}."
                    } else {
                        null
                    },
                )
                // A quote that exceeds the mint's balance is the same user
                // situation as a refused quote — the same face, not a banner
                // (iOS renders the identical treatment).
                insufficient -> ConfirmCautionFace(
                    message = "Not enough balance.",
                    detail = "This mint holds ${formatter.formatWalletSats(mintBalance, display.useBitcoinSymbol)}; " +
                        "the payment reserves up to ${formatter.formatWalletSats(total, display.useBitcoinSymbol)}.",
                )
                else -> PaymentConfirmationAmount(
                    amount = amountSats,
                    unit = amountUnit,
                    display = display,
                    formatter = formatter,
                )
            }
            if (!quoteLoading && mint != null) {
                Spacer(Modifier.height(CashuTheme.spacing.snug))
                AmountEntryMintSelector(
                    direction = MintSelectorDirection.Source,
                    mint = mint,
                    onPickMint = onPickMint.takeIf { canPickMint },
                )
            }
        },
        details = {
            if (!quoteLoading && !quoteFailed && !insufficient) {
                DetailRowGroup(modifier = Modifier.padding(top = CashuTheme.spacing.snug)) {
                    if (isMelt) {
                        // No To row here: the pinned To row above already shows the
                        // address, and a second copy only made the review longer.
                        quote?.let {
                            val summary = MeltPaymentSummary(it)
                            InspectorRow(
                                label = "Network fee",
                                value = "Up to ${formatter.formatWalletSats(it.feeReserve, display.useBitcoinSymbol)}",
                                valueMonospaced = true,
                            )
                            InspectorRow(
                                label = summary.totalLabel,
                                value = summary.total?.let { total ->
                                    "${formatter.formatWalletSats(total, display.useBitcoinSymbol)} + mint fees"
                                } ?: "Unavailable",
                                valueMonospaced = true,
                            )
                        }
                    } else {
                        InspectorRow(
                            label = "Amount",
                            value = cashuAmountLabel
                                ?: formatter.formatWalletSats(amountSats, display.useBitcoinSymbol),
                            valueMonospaced = true,
                        )
                        if (mint != null) {
                            InspectorRow(
                                label = "Mint",
                                value = mint.name,
                            )
                        }
                        if (!creqDescription.isNullOrBlank()) {
                            InspectorRow(label = "Memo", value = creqDescription)
                        }
                        val feePresentation = cashuRequestFeeEstimate.reviewPresentation(
                            usesNetworkRoute = cashuRoute is CashuPaymentRequestRoute.AcquireThenPay ||
                                cashuRoute is CashuPaymentRequestRoute.PayBolt11Fallback,
                        ) { fee ->
                            formatter.formatWalletSats(fee, display.useBitcoinSymbol)
                        }
                        // The skeleton while the estimate loads; a fee known to
                        // be zero closes the row, keeping its last words as it goes.
                        val shownFee = rememberLastNonNull(feePresentation)
                        QuietReveal(visible = feePresentation != null) {
                            shownFee?.let { fee ->
                                InspectorRow(
                                    label = "Fee",
                                    value = fee.value,
                                    valueMonospaced = fee.valueMonospaced,
                                    loading = fee.loading,
                                    modifier = if (fee.loading) {
                                        Modifier.semantics { stateDescription = "Loading" }
                                    } else {
                                        Modifier
                                    },
                                )
                            }
                        }
                        when (val route = cashuRoute) {
                            is CashuPaymentRequestRoute.PayWithEcash -> {
                                InspectorRow(label = "Route", value = "Pay from ${route.mint.name}")
                            }
                            is CashuPaymentRequestRoute.PayBolt11Fallback -> {
                                InspectorRow(label = "Route", value = "Use Lightning fallback")
                            }
                            is CashuPaymentRequestRoute.AcquireThenPay -> {
                                InspectorRow(
                                    label = "Route",
                                    value = if (route.addsNewMint) "Add requested mint" else "Fund target mint",
                                )
                            }
                            CashuPaymentRequestRoute.MissingAmount,
                            is CashuPaymentRequestRoute.UnsupportedUnit,
                            null -> Unit
                        }
                    }
                }
                // The route's note follows the rows, in their column (iOS
                // `DetailNotes`).
                val routeNote = when (cashuRoute) {
                    is CashuPaymentRequestRoute.UnsupportedUnit -> DetailNote(
                        text = unsupportedCashuRequestUnit,
                        severity = NoticeSeverity.Caution,
                    )
                    CashuPaymentRequestRoute.MissingAmount -> DetailNote(
                        text = "This Cashu Request does not include an amount. Enter an amount before paying.",
                        severity = NoticeSeverity.Caution,
                    )
                    is CashuPaymentRequestRoute.AcquireThenPay -> {
                        val noMintCanFund = cashuRoute.targetMintUrl == null && cashuRoute.mintUrls.isEmpty()
                        DetailNote(
                            text = when {
                                noMintCanFund ->
                                    "This request does not name a mint and no wallet mint can fund it."
                                cashuRoute.addsNewMint ->
                                    "The requested mint will be added and funded before payment."
                                else ->
                                    "The target mint will be funded before payment."
                            },
                            severity = if (noMintCanFund) NoticeSeverity.Caution else NoticeSeverity.Info,
                        )
                    }
                    is CashuPaymentRequestRoute.PayBolt11Fallback -> DetailNote(
                        text = lightningFallback,
                        severity = NoticeSeverity.Info,
                    )
                    is CashuPaymentRequestRoute.PayWithEcash,
                    null -> null
                }
                DetailNotes(notes = listOfNotNull(routeNote))
                if (cashuRoute is CashuPaymentRequestRoute.AcquireThenPay && !cashuRoute.addsNewMint && canPickMint) {
                    GhostButton(context = TextButtonContext.Compact, text = "Choose another mint", onClick = onPickMint)
                }
            }
        },
        footer = {
            // CTA slot. During the quote fetch the footprint is reserved invisibly
            // (status-terminal parity) — the hero spinner owns the wait, so no
            // second spinner in the button.
            // Every button here arrives where Continue (or the button before it)
            // was just tapped, so each one settles before it takes a press.
            when {
                quoteLoading -> PrimaryButton(
                    text = " ",
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .graphicsLayer { alpha = 0f }
                        .clearAndSetSemantics {},
                )
                // A balance shortfall gets the recovery that actually works:
                // re-enter an amount that leaves room for the fee, or — when the
                // invoice fixes the amount — a mint that can cover it (picking
                // re-fetches the quote). Neither state offers a futile retry.
                // A recovery is a second choice, not the payment, so it is the
                // quiet filled button, as on Transfer's review and iOS.
                shortfall && onChangeAmount != null -> SecondaryButton(
                    text = "Change Amount",
                    onClick = onChangeAmount,
                    modifier = Modifier.settlesBeforePresses(),
                )
                shortfall && canPickMint -> SecondaryButton(
                    text = "Choose Another Mint",
                    onClick = onPickMint,
                    modifier = Modifier.settlesBeforePresses(),
                )
                // Retry only where it can work (network, mint down).
                quoteFailed && !quoteFailedForBalance -> SecondaryButton(
                    text = "Retry Quote",
                    onClick = onRetryQuote,
                    modifier = Modifier.settlesBeforePresses(),
                )
                !isMelt -> SecondaryButton(
                    text = cashuRequestPayButtonText(
                        route = cashuRoute,
                        fallback = "Pay ${cashuAmountLabel ?: formatter.formatWalletSats(amountSats, display.useBitcoinSymbol)}",
                        heldMints = heldMints,
                    ),
                    onClick = onPay,
                    modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit).settlesBeforePresses(),
                    enabled = canPayCashuRequest && quoteFailure == null,
                )
                else -> PrimaryButton(
                    text = cashuRequestPayButtonText(
                        route = cashuRoute,
                        fallback = "Pay ${cashuAmountLabel ?: formatter.formatWalletSats(amountSats, display.useBitcoinSymbol)}",
                        heldMints = heldMints,
                    ),
                    onClick = onPay,
                    modifier = Modifier.testTag(UiTestTags.SendPaymentSubmit).settlesBeforePresses(),
                    enabled = quote != null && !insufficient && quoteFailure == null,
                )
            }
        },
    )
}

/**
 * An amountless invoice nothing held can pay (iOS `amountlessBlockedStep`):
 * the confirm face's caution anatomy in the amount step's place, so no keypad
 * offers an amount that can't be paid. Its one action, when a held mint can
 * fund one that pays these, opens Transfer.
 */
@Composable
private fun AmountlessBlockedFace(
    presentation: AmountlessMeltBlockPresentation,
    onTransfer: (() -> Unit)?,
) {
    PayReviewScaffold(
        hero = {
            ConfirmCautionFace(message = presentation.headline, detail = presentation.detail)
        },
        footer = {
            val actionTitle = presentation.actionTitle
            if (actionTitle != null && onTransfer != null) {
                // The confirm face's shortfall recovery button.
                SecondaryButton(text = actionTitle, onClick = onTransfer)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopUpQuoteSheet(
    flow: SendFlow,
    topUp: SendTopUp,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
) {
    val phase = topUp.phase
    val payingRequest = phase == SendTopUp.Phase.PayingRequest
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        // Only a close is refused while paying; the sheet may always come back up.
        confirmValueChange = { it != SheetValue.Hidden || flow.topUp?.phase != SendTopUp.Phase.PayingRequest },
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    // The mint can report the top-up paid while a close is already sliding the
    // sheet away; the request payment then starts and the close is refused at
    // its end, which left the sheet hidden over Send, taking every tap.
    KeepSheetUpWhileLocked(sheetState, locked = payingRequest)

    LaunchedEffect(topUp.quote.id, flow.topUpAttempt) {
        if (flow.followTopUp()) dismiss(flow::closeTopUp)
    }

    CashuModalBottomSheet(
        // The request is already paid: a close while the sheet is on its way
        // down still leaves the receipt in place.
        onDismissRequest = { if (flow.topUp?.phase != SendTopUp.Phase.PayingRequest) flow.closeTopUp() },
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing && !payingRequest,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !payingRequest,
            shouldDismissOnClickOutside = !payingRequest,
        ),
    ) {
        BackHandler(enabled = payingRequest) {}
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            Text(
                text = "Top up mint",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            topUp.quote.amount?.let { amount ->
                AmountText(
                    text = formatter.formatWalletSats(amount, display.useBitcoinSymbol),
                    style = MaterialTheme.typography.headlineSmall.withMonoDigits(),
                )
            }
            QrCard(
                content = topUp.quote.request,
                shareSubject = "Top-up request",
                staticOnly = true,
                confirmationMessage = "Copied payment request",
            )
            Text(
                text = "Pay this invoice to fund the mint and complete the Cashu Request.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (phase != SendTopUp.Phase.AwaitingPayment) {
                Text(
                    text = when (phase) {
                        SendTopUp.Phase.AwaitingPayment -> ""
                        SendTopUp.Phase.PayingRequest -> "Payment received — paying request…"
                        is SendTopUp.Phase.Failed -> "Cashu Request payment is not complete."
                        SendTopUp.Phase.Done -> "Payment sent"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            (phase as? SendTopUp.Phase.Failed)?.failure?.message?.let {
                InlineNotice(
                    text = it.text,
                    severity = if (it.severity == WalletMessageSeverity.Caution) NoticeSeverity.Caution else NoticeSeverity.Error,
                )
            }
            when (phase) {
                SendTopUp.Phase.AwaitingPayment -> PrimaryButton(text = "Done", onClick = flow::closeTopUp)
                SendTopUp.Phase.PayingRequest -> PrimaryButton(
                    text = "Completing payment…",
                    onClick = {},
                    enabled = false,
                )
                is SendTopUp.Phase.Failed -> PrimaryButton(
                    text = "Try Again",
                    onClick = flow::retryTopUp,
                )
                SendTopUp.Phase.Done -> PrimaryButton(text = "Sent", onClick = {}, enabled = false)
            }
        }
    }
}
