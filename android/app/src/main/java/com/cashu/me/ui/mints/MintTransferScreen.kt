package com.cashu.me.ui.mints

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.MintTransferEligibility
import com.cashu.me.Core.MintTransferEntry
import com.cashu.me.Core.MintTransferRoute
import com.cashu.me.Core.MintTransferRoute.Slot
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.Wallet.WalletMessageSeverity
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.CDK.mintRemovalUrlsMatch
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferException
import com.cashu.me.Models.MintTransferOutcome
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.Models.MintTransferStage
import com.cashu.me.ui.components.settlesBeforePresses
import com.cashu.me.ui.components.AmountFlipDisplay
import com.cashu.me.ui.components.AmountNote
import com.cashu.me.ui.components.AmountNoteStyle
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.EmptyStateSize
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.NumberPadFooter
import com.cashu.me.ui.components.NumberPadMinimumKeyHeight
import com.cashu.me.ui.components.NumberPadPreferredKeyHeight
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.SpinnerRing
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.amountHeroHeight
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.numberPadFooterHeight
import com.cashu.me.ui.send.ConfirmCautionFace
import com.cashu.me.ui.send.ConfirmGlyphSize
import com.cashu.me.ui.send.ConfirmHeroMinHeight
import com.cashu.me.ui.send.PaymentConfirmationAmount
import com.cashu.me.ui.send.UnifiedSendAmountEntry
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.cashu.me.Core.FiatDecimals
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.cashu.me.ui.components.PayFlowTopSpacer
import com.cashu.me.ui.components.LocalStatusDetailRows
import androidx.compose.runtime.CompositionLocalProvider

private enum class TransferStep { Entry, Review }

// Where the app's other layouts switch for large text (MintSelectorRow,
// InspectorRow). iOS switches this screen at `.xxLarge`, a step short of its
// accessibility sizes. From here the pad alone takes most of the screen, so
// everything above it scrolls instead.
private const val LargeTextScale = 1.3f

// Said on the source's line when Max finds its whole balance would not pay the fee.
private const val FeeShortfallText = "too little to cover the fee"

// How far a held back gesture pulls the review the way it will leave, and
// how far it dims, before it lets go to the amount.
private val BackPreviewLean = 24.dp
private const val BackPreviewAlpha = 0.9f

private data class ReviewFailure(
    val message: String,
    val detail: String?,
    /** A shortfall is fixed by a smaller amount, never by asking again. */
    val isShortfall: Boolean,
)

private sealed interface TransferStatus {
    data object Transferring : TransferStatus
    data class Done(val outcome: MintTransferOutcome) : TransferStatus
    data class Failed(
        val text: String,
        val isTerminal: Boolean,
        /** Nothing was spent and the user only needs to look again (iOS `isCaution`). */
        val isCaution: Boolean,
    ) : TransferStatus
}

/** What the review shows: a plan with its fee, or why there is none. */
private data class ReviewContent(
    val plan: MintTransferPlan?,
    /** The plan's quotes lapsed and are being asked for again: its fee and total are pending. */
    val pending: Boolean,
    val failure: ReviewFailure?,
    val requoted: Boolean,
)

/**
 * Move ecash from one held mint to another: choose the two mints and an
 * amount, review the fee, transfer (iOS `MintTransferView` parity). The amount
 * is what arrives; the source pays it plus the network fee.
 */
@Composable
fun MintTransferScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onClose: () -> Unit,
    openedFromMintUrl: String? = null,
    onDismissLockChanged: (Boolean) -> Unit = {},
    // Opened from Send to fund a mint for an invoice: a completed transfer
    // offers to go back and pay it.
    onPayInvoice: (() -> Unit)? = null,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val walletHaptics = rememberWalletHaptics()
    val reducedMotion = rememberReducedMotion()

    var step by remember { mutableStateOf(TransferStep.Entry) }
    var route by remember { mutableStateOf<MintTransferRoute?>(null) }
    var amount by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf<Slot?>(null) }

    // The quote pair a Max tap produced. While it is held the amount field
    // shows its amount, and review reuses it rather than quoting again.
    var maxPlan by remember { mutableStateOf<MintTransferPlan?>(null) }
    var isFindingMax by remember { mutableStateOf(false) }
    var maxJob by remember { mutableStateOf<Job?>(null) }
    // Identifies the latest Max request, so a superseded one that returns late
    // cannot clear the spinner of the one that replaced it.
    var maxRequest by remember { mutableIntStateOf(0) }
    var entryNotice by remember { mutableStateOf<AmountNote?>(null) }
    // A source Max found too small to pay any fee (its url and the balance it
    // held then). It stays said on that mint's line until its balance changes.
    var feeShortfall by remember { mutableStateOf<Pair<String, Long>?>(null) }

    var plan by remember { mutableStateOf<MintTransferPlan?>(null) }
    var reviewFailure by remember { mutableStateOf<ReviewFailure?>(null) }
    var quoteJob by remember { mutableStateOf<Job?>(null) }
    // A commit found its quotes lapsed and asked again. The review then says
    // the fee changed, so the button did not seem simply to do nothing.
    var requoted by remember { mutableStateOf(false) }
    // The lapsed plan while its replacement is quoted. Its amount and mints
    // stay on the review, so the commit does not blink through the spinner.
    var requotingFrom by remember { mutableStateOf<MintTransferPlan?>(null) }
    // The running or finished transfer. While it is set the status screen
    // covers the faces; null shows them again.
    var status by remember { mutableStateOf<TransferStatus?>(null) }
    // The leg the running transfer has reached; null until the wallet reports one.
    var stage by remember { mutableStateOf<MintTransferStage?>(null) }

    // How far a held system back gesture has pulled the review. Read only in
    // the draw phase.
    var backProgress by remember { mutableFloatStateOf(0f) }
    var backSettle by remember { mutableStateOf<Job?>(null) }
    val backSettleSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    // Whether the review face is composed: shown, or still sliding out.
    var reviewOnScreen by remember { mutableStateOf(false) }

    val mints = walletState.mints
    fun mint(url: String): MintInfo? = mints.firstOrNull { mintRemovalUrlsMatch(it.url, url) }
    // A mint the wallet no longer holds is named by its address, never shown
    // as a raw URL (iOS `MintInfo.displayName`).
    fun mintName(url: String): String = mintDisplayName(url, mints)

    LaunchedEffect(mints.size) {
        if (route == null) {
            route = MintTransferRoute.initial(
                mints = mints,
                activeMintUrl = walletState.activeMint?.url,
                openedFromMintUrl = openedFromMintUrl,
            )
        }
    }

    val entryFiatPrice = priceState.btcPrice.takeIf { settings.showFiatBalance && it > 0 }
    val entryContext = UnifiedSendAmountEntry.context(
        preferredPrimary = settings.amountDisplayPrimary,
        btcPrice = entryFiatPrice ?: 0.0,
        fiatCurrencyCode = priceState.currencyCode,
    )
    var previousEntryContext by remember { mutableStateOf(entryContext) }
    LaunchedEffect(entryContext.primary, entryContext.btcPrice) {
        if (previousEntryContext.primary != entryContext.primary) {
            amount = UnifiedSendAmountEntry.convert(amount, previousEntryContext, entryContext)
        }
        previousEntryContext = entryContext
    }

    val sourceMint = route?.let { mint(it.sourceMintUrl) }
    val destinationMint = route?.let { mint(it.destinationMintUrl) }
    // A Max amount is the quote's, exactly. Fiat entry is too coarse to carry
    // it through the keypad string.
    val amountSats = maxPlan?.amount ?: UnifiedSendAmountEntry.amountSats(amount, entryContext)
    val entryState = if (sourceMint != null && destinationMint != null) {
        MintTransferEntry.validation(amountSats, sourceMint, destinationMint)
    } else {
        MintTransferEntry.Empty
    }
    // With only two mints there is nothing to pick: the arrow is the control.
    val canChooseMint = mints.size > 2
    val canSwap = sourceMint != null && destinationMint != null &&
        MintTransferEligibility.eligible(source = destinationMint, destination = sourceMint)

    fun sats(value: Long) = formatter.formatWalletSats(value, settings.useBitcoinSymbol)

    // A problem with a mint is said on that mint's line in the route; the
    // notice under the amount is kept for the amount (iOS parity).
    fun sourceProblem(source: MintInfo): String? = when {
        entryState == MintTransferEntry.Blocked(MintTransferEligibility.Blocker.SourceCannotSend) ->
            "can't send over Lightning"
        feeShortfall?.let { (url, balance) ->
            mintRemovalUrlsMatch(url, source.url) && balance == source.balance
        } == true -> FeeShortfallText
        else -> null
    }
    val destinationProblem = if (
        entryState == MintTransferEntry.Blocked(MintTransferEligibility.Blocker.DestinationCannotReceive)
    ) {
        "can't receive over Lightning"
    } else {
        null
    }

    // Quotes that were never executed exist at both mints; tell the wallet to
    // forget them. Committed plans are untouched by a discard. Runs on a scope
    // of its own because this composable's is already cancelled when it leaves.
    fun discard(abandoned: MintTransferPlan) {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            walletManager.discardMintTransferPlan(abandoned)
        }
    }

    fun dropMaxPlan() {
        val abandoned = maxPlan ?: return
        maxPlan = null
        discard(abandoned)
    }

    val latestPlan by rememberUpdatedState(plan)
    val latestMaxPlan by rememberUpdatedState(maxPlan)
    DisposableEffect(Unit) {
        onDispose {
            listOfNotNull(latestPlan, latestMaxPlan).distinctBy { it.id }.forEach(::discard)
        }
    }

    val processing = status is TransferStatus.Transferring
    LaunchedEffect(processing) { onDismissLockChanged(processing) }

    fun changeRoute(newRoute: MintTransferRoute) {
        if (newRoute == route) return
        maxJob?.cancel()
        maxRequest += 1
        isFindingMax = false
        // A Max quote was sized for the old pair; a typed amount is kept.
        if (maxPlan != null) {
            dropMaxPlan()
            amount = ""
        }
        entryNotice = null
        route = newRoute
    }

    fun swap() {
        val current = route ?: return
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        changeRoute(current.swapped)
    }

    fun choose(slot: Slot) {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        picking = slot
    }

    fun useMax() {
        val current = route ?: return
        if (isFindingMax) return
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        dropMaxPlan()
        entryNotice = null
        isFindingMax = true
        maxRequest += 1
        val request = maxRequest
        maxJob = scope.launch {
            try {
                val quoted = walletManager.prepareMaxMintTransfer(current.sourceMintUrl, current.destinationMintUrl)
                // The native quote cannot be cancelled. If the mints changed or
                // the sheet closed while it ran, the result is not wanted.
                if (route != current) {
                    discard(quoted)
                    return@launch
                }
                // Max then reads "Using Max" until the amount changes, which
                // says why it came out under the balance.
                maxPlan = quoted
                amount = UnifiedSendAmountEntry.rawForSats(quoted.amount, entryContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (shortfall: MintTransferException.NothingToTransfer) {
                // The fee alone outweighs this mint's balance: a fact about the
                // mint, said on its line, where the balance stops offering a
                // maximum.
                mint(current.sourceMintUrl)?.let { feeShortfall = it.url to it.balance }
                // A warning, as on iOS: Reject is kept for payment outcomes.
                walletHaptics.perform(WalletHaptic.Warning)
            } catch (error: Throwable) {
                val message = error.walletMessage
                // The note under the amount holds one line: what broke. Tapping
                // Max again is the retry, so the advice goes unsaid (TalkBack
                // still hears it).
                entryNotice = AmountNote(message.headline, message.severity.toNoticeSeverity(), spoken = message.text)
            } finally {
                if (maxRequest == request) isFindingMax = false
            }
        }
    }

    fun failure(error: Throwable): ReviewFailure {
        if (error is MintTransferException.InsufficientBalance) {
            return ReviewFailure(
                message = "Not enough balance.",
                detail = "This mint holds ${sats(error.available)}; " +
                    "the transfer reserves up to ${sats(error.required)}.",
                isShortfall = true,
            )
        }
        return ReviewFailure(
            message = error.userFacingWalletMessage,
            detail = null,
            isShortfall = error.isInsufficientBalance,
        )
    }

    // [replacing] is a lapsed plan to keep on screen, fee pending, while its
    // replacement is quoted; without one the review waits on the spinner.
    fun requestQuote(current: MintTransferRoute, quoteAmount: Long, replacing: MintTransferPlan? = null) {
        quoteJob?.cancel()
        plan = null
        requotingFrom = replacing
        reviewFailure = null
        quoteJob = scope.launch {
            try {
                val quoted = walletManager.prepareMintTransfer(
                    current.sourceMintUrl,
                    current.destinationMintUrl,
                    quoteAmount,
                )
                if (step != TransferStep.Review || status != null) {
                    discard(quoted)
                    return@launch
                }
                plan = quoted
                requotingFrom = null
                // The fee the commit was turned back for has just changed
                // (iOS `.warning`).
                if (requoted) walletHaptics.perform(WalletHaptic.Warning)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                requoted = false
                requotingFrom = null
                reviewFailure = failure(error)
            }
        }
    }

    fun review() {
        val current = route ?: return
        if (entryState != MintTransferEntry.Ready) return
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        reviewFailure = null
        // A review that last left on a back gesture would arrive still leaning.
        // One still sliding out is that same face turning back, so it rights
        // itself from where it is instead of jumping upright.
        backSettle?.cancel()
        if (reviewOnScreen && backProgress > 0f) {
            backSettle = scope.launch {
                animate(backProgress, 0f, animationSpec = backSettleSpec) { value, _ -> backProgress = value }
            }
        } else {
            backProgress = 0f
        }
        val held = maxPlan
        if (held != null && !held.isExpired()) {
            // Already quoted: nothing to wait for.
            plan = held
            step = TransferStep.Review
            return
        }
        // Read before the Max quote is dropped: the amount is its amount.
        val quoteAmount = amountSats
        dropMaxPlan()
        plan = null
        step = TransferStep.Review
        requestQuote(current, quoteAmount)
    }

    fun backToEntry() {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        quoteJob?.cancel()
        // A Max quote stays held so Continue is instant again; a typed one is
        // specific to this visit.
        plan?.takeIf { it.id != maxPlan?.id }?.let(::discard)
        plan = null
        requotingFrom = null
        reviewFailure = null
        requoted = false
        step = TransferStep.Entry
    }

    fun retryQuote() {
        val current = route ?: return
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        requestQuote(current, amountSats)
    }

    fun transfer() {
        // The first press moved the sheet to the status screen; the review is
        // still fading out under it and must not start a second transfer.
        if (status != null) return
        val current = plan ?: return
        val currentRoute = route ?: return
        if (current.isExpired()) {
            // The quotes lapsed while the review was open. Quote again and show
            // the fee that now applies instead of failing the commit, and say
            // so: the button did not simply fail to respond. The amount and
            // mints hold still meanwhile; only the fee and total wait.
            if (maxPlan?.id == current.id) maxPlan = null
            discard(current)
            requoted = true
            requestQuote(currentRoute, current.amount, replacing = current)
            return
        }
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        // The plan is spent whatever happens next.
        if (maxPlan?.id == current.id) maxPlan = null
        requoted = false
        stage = null
        status = TransferStatus.Transferring
        scope.launch {
            status = try {
                TransferStatus.Done(
                    walletManager.executeMintTransfer(current) { reached ->
                        // Reported from the wallet's own scope; state is written here.
                        scope.launch { stage = reached }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val message = error.walletMessage
                TransferStatus.Failed(
                    text = message.text,
                    isTerminal = message.isTerminal,
                    isCaution = message.severity == WalletMessageSeverity.Caution,
                )
            }
        }
    }

    // The failed plan's quotes are gone or spoken for, so trying again means
    // quoting again. A typed amount can be re-quoted as it stands; a maximum
    // has to be found afresh.
    fun retryTransfer() {
        val failed = plan ?: return
        val currentRoute = route ?: return
        plan = null
        requoted = false
        status = null
        if (failed.mode == MintTransferPlan.Mode.Max) {
            amount = ""
            step = TransferStep.Entry
        } else {
            backProgress = 0f
            step = TransferStep.Review
            requestQuote(currentRoute, failed.amount)
        }
    }

    // System back on the review returns to the amount, previewed while the
    // gesture is held: the face leans the way the backward slide will carry it
    // off, from either edge, so preview and commit read as one motion, and it
    // dims a touch. This deliberately differs from UnifiedSendScreen, whose
    // back abandons the sheet from any face, and follows UX_SPEC.md ("system
    // back unwinds faces before the sheet closes"). On Entry back keeps
    // closing the sheet.
    PredictiveBackHandler(enabled = step == TransferStep.Review && status == null) { gesture ->
        backSettle?.cancel()
        // A gesture that catches the review still settling leans on from
        // where it is, rather than snapping upright for its first frame.
        val leanFrom = backProgress
        try {
            gesture.collect { event ->
                if (!reducedMotion) backProgress = leanFrom + (1f - leanFrom) * event.progress
            }
            // The review keeps its lean as it leaves; the next one starts at rest.
            backToEntry()
        } catch (cancelled: CancellationException) {
            // Let go without committing: the review settles back where it was.
            backSettle = scope.launch {
                animate(backProgress, 0f, animationSpec = backSettleSpec) { value, _ -> backProgress = value }
            }
            throw cancelled
        }
    }
    // Swallow back while money moves.
    BackHandler(enabled = processing) {}

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .testTag(UiTestTags.MintTransferScreen),
    ) {
        // The status screen covers the faces and fades through, like Send's
        // terminal: no sideways move into or out of it (DESIGN.md §6 #6).
        // One content key for every status keeps a single PaymentStatusScreen
        // mounted from Transferring to Done/Failed, so the spinner morphs in place.
        AnimatedContent(
            targetState = status,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = { statusSwap() },
            label = "mint-transfer-terminal",
            contentKey = { it != null },
        ) { shownStatus ->
            if (shownStatus != null) {
                // The plan this screen is about. Try Again clears it while the
                // screen is still fading out, and the rows must fade with it.
                val shownPlan = remember { plan }
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    FlowSheetTitle(title = "Transfer")
                    StatusFace(
                        status = shownStatus,
                        stage = stage,
                        plan = shownPlan,
                        mintName = ::mintName,
                        formatter = formatter,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        onDone = onClose,
                        onRetry = ::retryTransfer,
                        onPayInvoice = onPayInvoice,
                    )
                }
            } else {
                // Whichever side is leaving keeps no live controls while it
                // fades (the review's swap, mints and Max under the status screen).
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    // One header for both steps: SheetHeader fades its chevron
                    // in and out, whereas swapping it for FlowSheetTitle popped
                    // the chevron in one frame on Continue and on Back.
                    SheetHeader(
                        title = "Transfer",
                        navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack
                            .takeIf { step == TransferStep.Review },
                        navigationContentDescription = "Back",
                        onNavigationClick = ::backToEntry,
                    )
                    TwoFaceScreen(
                        targetState = step,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        forward = { initial, target -> target.ordinal >= initial.ordinal },
                        label = "mint-transfer-step",
                    ) { current ->
                        when (current) {
                            TransferStep.Entry -> when {
                                mints.size < 2 -> EmptyState(
                                    title = "Add another mint",
                                    supporting = "A transfer moves ecash between two of your mints.",
                                    icon = Icons.Outlined.SwapHoriz,
                                    // Sheet scale: FullScreen is for tabs.
                                    size = EmptyStateSize.Section,
                                )
                                mints.all { it.balance == 0L } -> EmptyState(
                                    title = "Nothing to transfer yet",
                                    supporting = "Receive some ecash before you can move it between mints.",
                                    icon = Icons.Outlined.SwapHoriz,
                                    size = EmptyStateSize.Section,
                                )
                                sourceMint != null && destinationMint != null -> EntryFace(
                                    source = sourceMint,
                                    destination = destinationMint,
                                    amount = amount,
                                    onAmountChange = {
                                        amount = it
                                        dropMaxPlan()
                                        entryNotice = null
                                    },
                                    amountSats = amountSats,
                                    entryPrimary = entryContext.primary,
                                    onFlipEntryPrimary = { settingsManager.setAmountDisplayPrimary(it.rawValue) },
                                    btcPrice = entryFiatPrice,
                                    fiatCurrencyCode = priceState.currencyCode,
                                    useBitcoinSymbol = settings.useBitcoinSymbol,
                                    entryState = entryState,
                                    notice = entryNotice,
                                    // "Use Max" would be wrong advice for a mint with no
                                    // maximum to offer.
                                    isWholeBalance = sourceProblem(sourceMint) == null &&
                                        MintTransferEntry.isWholeBalance(
                                            entry = entryState,
                                            amount = amountSats,
                                            source = sourceMint,
                                            holdsMaxQuote = maxPlan != null,
                                        ),
                                    sourceBalanceText = sats(sourceMint.balance),
                                    destinationBalanceText = sats(destinationMint.balance),
                                    sourceProblem = sourceProblem(sourceMint),
                                    destinationProblem = destinationProblem,
                                    isFindingMax = isFindingMax,
                                    isUsingMax = maxPlan != null,
                                    // Gated on a spendable balance: an empty mint has no maximum.
                                    onUseMax = ::useMax.takeIf {
                                        sourceMint.balance > 0 &&
                                            entryState != MintTransferEntry.Blocked(MintTransferEligibility.Blocker.SourceCannotSend)
                                    },
                                    onChooseSource = { choose(Slot.Source) }.takeIf { canChooseMint },
                                    onChooseDestination = { choose(Slot.Destination) }.takeIf { canChooseMint },
                                    onSwap = ::swap.takeIf { canSwap },
                                    onContinue = ::review,
                                )
                            }

                            TransferStep.Review -> {
                                DisposableEffect(Unit) {
                                    reviewOnScreen = true
                                    onDispose { reviewOnScreen = false }
                                }
                                val live = ReviewContent(
                                    plan = plan ?: requotingFrom,
                                    pending = plan == null && requotingFrom != null,
                                    failure = reviewFailure,
                                    requoted = requoted,
                                )
                                // The review leaving for the amount keeps what it
                                // last showed. backToEntry clears the plan as the
                                // slide starts, which would otherwise fade the
                                // outgoing face to the spinner (the status screen
                                // holds its plan the same way).
                                val leaving = step != TransferStep.Review
                                val lastShown = remember { mutableStateOf(live) }
                                SideEffect { if (!leaving) lastShown.value = live }
                                ReviewFace(
                                    content = if (leaving) lastShown.value else live,
                                    mintName = ::mintName,
                                    formatter = formatter,
                                    useBitcoinSymbol = settings.useBitcoinSymbol,
                                    preferredPrimary = settings.amountDisplayPrimary,
                                    showFiat = settings.showFiatBalance,
                                    btcPrice = priceState.btcPrice,
                                    currencyCode = priceState.currencyCode,
                                    onChangeAmount = ::backToEntry,
                                    onRetryQuote = ::retryQuote,
                                    onTransfer = ::transfer,
                                    modifier = Modifier.graphicsLayer {
                                        // Toward where TwoFaceScreen's backward
                                        // shared-axis slide takes it on commit.
                                        translationX = BackPreviewLean.toPx() * backProgress
                                        alpha = 1f - (1f - BackPreviewAlpha) * backProgress
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    picking?.let { slot ->
        MintPickerSheet(
            mints = mints,
            activeMintUrl = when (slot) {
                Slot.Source -> sourceMint?.url
                Slot.Destination -> destinationMint?.url
            },
            title = if (slot == Slot.Source) "Transfer from" else "Transfer to",
            // Every held mint is listed, so one that can't take this end
            // says why (iOS `MintTransferMintPicker` parity).
            unavailableReason = { mint ->
                when (slot) {
                    Slot.Source ->
                        if (MintTransferEligibility.canSend(mint)) null else "Can't send over Lightning"
                    Slot.Destination ->
                        if (MintTransferEligibility.canReceive(mint)) null else "Can't receive over Lightning"
                }
            },
            // Applied on the tap, so the route shows the new mint while the
            // sheet slides away; the sheet closes itself through onDismiss.
            onSelect = { picked ->
                if (picked != null) route?.let { changeRoute(it.choosing(picked.url, slot)) }
            },
            onDismiss = { picking = null },
        )
    }
}

private fun WalletMessageSeverity.toNoticeSeverity(): NoticeSeverity = when (this) {
    WalletMessageSeverity.Error -> NoticeSeverity.Error
    WalletMessageSeverity.Caution -> NoticeSeverity.Caution
    WalletMessageSeverity.Info -> NoticeSeverity.Info
}

// Internal so the screenshot test can render it.
@Composable
internal fun EntryFace(
    source: MintInfo,
    destination: MintInfo,
    amount: String,
    onAmountChange: (String) -> Unit,
    amountSats: Long,
    entryPrimary: com.cashu.me.Core.AmountDisplayPrimary,
    onFlipEntryPrimary: (com.cashu.me.Core.AmountDisplayPrimary) -> Unit,
    btcPrice: Double?,
    fiatCurrencyCode: String,
    useBitcoinSymbol: Boolean,
    entryState: MintTransferEntry,
    notice: AmountNote?,
    isWholeBalance: Boolean,
    sourceBalanceText: String,
    destinationBalanceText: String,
    sourceProblem: String?,
    destinationProblem: String?,
    isFindingMax: Boolean,
    isUsingMax: Boolean,
    onUseMax: (() -> Unit)?,
    onChooseSource: (() -> Unit)?,
    onChooseDestination: (() -> Unit)?,
    onSwap: (() -> Unit)?,
    onContinue: () -> Unit,
) {
    val overBalance = entryState == MintTransferEntry.OverBalance
    // Notes about the amount only. A problem with a mint is said on that
    // mint's line in the route.
    val note: AmountNote? = when {
        // The source row states what is available, so the note does not repeat it.
        overBalance -> AmountNote("Insufficient balance", NoticeSeverity.Caution)
        notice != null -> notice
        // The fee is paid from the source on top of the amount, so the whole
        // balance cannot arrive. Said here, not after a quote has been asked
        // for, with the one control that fixes it.
        isWholeBalance -> AmountNote("Not enough left for the fee. Use Max.", NoticeSeverity.Caution)
        else -> null
    }
    // Dims over the balance with a fade, as Send Ecash's amount does.
    val amountColor by animateColorAsState(
        targetValue = if (overBalance) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = quietSpec(),
        label = "amount-color",
    )
    // A note takes the conversion line under the amount.
    val amountDisplay: @Composable (AmountScale, Modifier) -> Unit = { scale, displayModifier ->
        AmountFlipDisplay(
            amountSats = amountSats,
            primary = entryPrimary,
            onFlip = onFlipEntryPrimary,
            btcPrice = btcPrice,
            currencyCode = fiatCurrencyCode,
            useBitcoinSymbol = useBitcoinSymbol,
            modifier = displayModifier,
            entryRaw = amount,
            entryScale = scale,
            primaryAccessibilityPrefix = "Transfer amount",
            color = amountColor,
            note = note,
            holdsNoteLine = true,
        )
    }
    // In the scrolling layout a note answers what was just typed or tapped,
    // which may have left the amount out of view.
    val amountInView = remember { BringIntoViewRequester() }
    val textMeasurer = rememberTextMeasurer()
    val routeBlock: @Composable (Boolean) -> Unit = { showsDestinationBalance ->
        MintTransferRouteBlock(
            source = source,
            destination = destination,
            sourceBalanceText = sourceBalanceText,
            destinationBalanceText = destinationBalanceText,
            sourceProblem = sourceProblem,
            destinationProblem = destinationProblem,
            showsDestinationBalance = showsDestinationBalance,
            isFindingMax = isFindingMax,
            isUsingMax = isUsingMax,
            onUseMax = onUseMax,
            onChooseSource = onChooseSource,
            onChooseDestination = onChooseDestination,
            onSwap = onSwap,
        )
    }
    val largeText = LocalDensity.current.fontScale >= LargeTextScale
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // The pad and the two mints are fixed; the amount takes what is left.
        // The pad is measured first and grows its keys to 64dp whenever it
        // has the room, so the budget starts from its full height.
        // The mints need two 16dp captions with their 4dp gaps, two name lines
        // (each 48dp target overhangs its caption, so a row claims only its
        // line), the 24dp source balance, the 48dp swap row and the 8dp gap
        // above the pad: 120dp plus the name lines, 168dp at ordinary text.
        // The destination's balance adds 24dp and is kept only while the
        // amount can still sit at Hero beside it. On a shorter screen it goes
        // first, then the amount steps down a rung, then the keys give up
        // height to keep the compact amount, so none of them crowd each other.
        val density = LocalDensity.current
        val nameLine = with(density) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
        val mintsHeight = 120.dp + nameLine * 2
        val room = maxHeight - numberPadFooterHeight(NumberPadPreferredKeyHeight)
        // The rungs below budget the conversion line, which a note takes. A
        // note that wraps takes its extra lines from the amount, which steps
        // down rather than meeting the mints. Measured in the note's own style.
        val noteStyle = AmountNoteStyle
        val noteLines = note?.let {
            val textWidth = maxWidth - CashuTheme.spacing.comfortable * 2
            textMeasurer.measure(
                text = it.text,
                style = noteStyle,
                constraints = Constraints(maxWidth = with(density) { textWidth.roundToPx() }.coerceAtLeast(0)),
            ).lineCount
        } ?: 1
        val noteLineHeight = with(density) { noteStyle.lineHeight.toDp() }
        // The amount box's own gap under the amount, and the lines a wrapping
        // note adds.
        val amountExtras = noteLineHeight * (noteLines - 1) + CashuTheme.spacing.snug
        // What each rung takes: its line, the gap and the conversion line
        // under it. Measured, not guessed, so the largest rung that fits is
        // the one shown (iOS picks the same way with ViewThatFits).
        val heroNeed = amountHeroHeight(AmountScale.Hero) + CashuTheme.spacing.default + noteLineHeight
        val confirmNeed = amountHeroHeight(AmountScale.Confirm) + CashuTheme.spacing.default + noteLineHeight
        val compactRoom = amountHeroHeight(AmountScale.Compact) + CashuTheme.spacing.default + noteLineHeight
        val showsDestinationBalance = room - mintsHeight - 24.dp - amountExtras >= heroNeed
        val besideMints = if (showsDestinationBalance) mintsHeight + 24.dp else mintsHeight
        val heroRoom = room - besideMints - amountExtras
        val heroScale = when {
            heroRoom >= heroNeed -> AmountScale.Hero
            heroRoom >= confirmNeed -> AmountScale.Confirm
            else -> AmountScale.Compact
        }
        // Below that the keys shrink toward their 48dp minimum so the compact
        // amount keeps its room. Where even that leaves too little, the amount
        // and the mints scroll above the pad, as at large text.
        val footerCap = maxHeight - besideMints - amountExtras - compactRoom
        val scrolls = largeText || footerCap < numberPadFooterHeight(NumberPadMinimumKeyHeight)
        val footerModifier = if (heroRoom < compactRoom) Modifier.heightIn(max = footerCap) else Modifier
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = CashuTheme.spacing.comfortable),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (scrolls) {
                // The amount and the mints scroll above the pad rather than
                // being squeezed until they overlap (iOS parity). The amount
                // takes the compact rung; the destination keeps its balance.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = CashuTheme.spacing.snug),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    amountDisplay(AmountScale.Compact, Modifier.bringIntoViewRequester(amountInView))
                    LaunchedEffect(note?.text) {
                        if (note != null) amountInView.bringIntoView()
                    }
                    Spacer(Modifier.height(CashuTheme.spacing.default))
                    routeBlock(true)
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // Keeps the amount's lines off the first mint's
                        // caption on a short screen.
                        .padding(bottom = CashuTheme.spacing.snug),
                    contentAlignment = Alignment.Center,
                ) {
                    amountDisplay(heroScale, Modifier)
                }
                routeBlock(showsDestinationBalance)
            }
            Spacer(Modifier.height(CashuTheme.spacing.snug))
            NumberPadFooter(
                amount = amount,
                onAmountChange = onAmountChange,
                buttonText = "Continue",
                onButtonClick = onContinue,
                decimals = if (entryPrimary == com.cashu.me.Core.AmountDisplayPrimary.Fiat) FiatDecimals.of(fiatCurrencyCode) else 0,
                buttonEnabled = entryState == MintTransferEntry.Ready && !isFindingMax,
                modifier = if (scrolls) Modifier else footerModifier,
                // Arrives where Change Amount was tapped on the review face.
                buttonModifier = Modifier.testTag(UiTestTags.MintTransferContinue).settlesBeforePresses(),
            )
        }
    }
}

@Composable
private fun ReviewFace(
    content: ReviewContent,
    mintName: (String) -> String,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    preferredPrimary: String,
    showFiat: Boolean,
    btcPrice: Double,
    currencyCode: String,
    onChangeAmount: () -> Unit,
    onRetryQuote: () -> Unit,
    onTransfer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Same skeleton as the status terminal: fixed top fraction, a hero band
    // that swaps amount / spinner / caution face in place, rows beneath, and
    // the CTA pinned at the bottom.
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
                    // Room after the last line, as iOS PayFlowScaffold: scrolled to the end, it stops short of the buttons.
                    .padding(bottom = CashuTheme.spacing.section),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PayFlowTopSpacer(scaffoldHeight)
                // The quote landing (or failing) fades the hero and rows in
                // place, as on iOS. The state rides in the target so the
                // outgoing face keeps its content while it fades. A plan
                // quoted again keeps its key: only its fee and total change.
                AnimatedContent(
                    targetState = content,
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                    transitionSpec = {
                        statusSwap().using(null)
                    },
                    label = "mint-transfer-review",
                    contentKey = { shown ->
                        when {
                            shown.failure != null -> 2
                            shown.plan != null -> 1
                            else -> 0
                        }
                    },
                ) { shown ->
                    val shownPlan = shown.plan
                    val shownFailure = shown.failure
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = ConfirmHeroMinHeight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            when {
                                shownFailure != null -> ConfirmCautionFace(
                                    message = shownFailure.message,
                                    detail = shownFailure.detail,
                                )
                                shownPlan != null -> PaymentConfirmationAmount(
                                    amount = shownPlan.amount,
                                    unit = "sat",
                                    preferredPrimary = preferredPrimary,
                                    showFiat = showFiat,
                                    btcPrice = btcPrice,
                                    currencyCode = currencyCode,
                                    useBitcoinSymbol = useBitcoinSymbol,
                                    formatter = formatter,
                                )
                                else -> SpinnerRing(
                                    size = ConfirmGlyphSize,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        if (shownPlan != null && shownFailure == null) {
                            // The snug gap under the hero, as Send's confirm and
                            // the status screen have: the status screen's rows
                            // land exactly on these at commit.
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = CashuTheme.spacing.snug),
                            ) {
                                // In the status screen's row style, as they
                                // become its rows.
                                CompositionLocalProvider(LocalStatusDetailRows provides true) {
                                    TransferDetailRow(label = "From", value = mintName(shownPlan.sourceMintUrl))
                                    TransferDetailRow(label = "To", value = mintName(shownPlan.destinationMintUrl))
                                    // Pending while the quote is asked for again;
                                    // the new values fade in where these were.
                                    TransferDetailRow(
                                        label = "Network fee",
                                        value = formatter.formatWalletSats(shownPlan.feeUpperBound, useBitcoinSymbol),
                                        valueMonospaced = true,
                                        loading = shown.pending,
                                    )
                                    TransferDetailRow(
                                        label = "Total",
                                        value = formatter.formatWalletSats(shownPlan.total, useBitcoinSymbol),
                                        valueMonospaced = true,
                                        loading = shown.pending,
                                    )
                                }
                            }
                        }
                    }
                }
                // The commit found its quotes lapsed and this is the fee that
                // applies now: said under the rows whose fee it is about, in
                // their column, as iOS places it. The note's own polite live
                // region announces it.
                DetailNotes(
                    notes = listOfNotNull(
                        DetailNote(
                            text = "The fee was updated. Check it and transfer again.",
                            severity = NoticeSeverity.Info,
                        ).takeIf {
                            content.requoted && content.plan != null && !content.pending && content.failure == null
                        },
                    ),
                )
            }
            // The button fades with the hero, keyed on which button it is.
            AnimatedContent(
                targetState = content,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = {
                    statusSwap().using(null)
                },
                label = "mint-transfer-review-action",
                contentKey = { shown ->
                    when {
                        shown.failure != null && shown.failure.isShortfall -> 3
                        shown.failure != null -> 2
                        shown.plan != null -> 1
                        else -> 0
                    }
                },
            ) { shown ->
                val shownPlan = shown.plan
                val shownFailure = shown.failure
                // Each of these arrives where Continue (or the button before
                // it) was just tapped, so it settles before it takes a press.
                when {
                    shownFailure != null && shownFailure.isShortfall -> SecondaryButton(
                        text = "Change Amount",
                        onClick = onChangeAmount,
                        modifier = Modifier.settlesBeforePresses(),
                    )
                    shownFailure != null -> SecondaryButton(
                        text = "Retry Quote",
                        onClick = onRetryQuote,
                        modifier = Modifier.settlesBeforePresses(),
                    )
                    // Names the amount that arrives. Tonal, like Continue: moving
                    // between your own mints is no payment (iOS parity). Held
                    // off, as it was, while a lapsed quote is replaced.
                    shownPlan != null -> SecondaryButton(
                        text = "Transfer ${formatter.formatWalletSats(shownPlan.amount, useBitcoinSymbol)}",
                        onClick = onTransfer,
                        enabled = !shown.pending,
                        modifier = Modifier.testTag(UiTestTags.MintTransferSubmit).settlesBeforePresses(),
                    )
                    // The hero spinner owns the wait; the button's footprint is
                    // reserved so nothing moves when the quote lands.
                    else -> SecondaryButton(
                        text = " ",
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {},
                    )
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun StatusFace(
    status: TransferStatus,
    stage: MintTransferStage?,
    plan: MintTransferPlan?,
    mintName: (String) -> String,
    formatter: AmountFormatter,
    useBitcoinSymbol: Boolean,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    onPayInvoice: (() -> Unit)?,
) {
    val outcome = (status as? TransferStatus.Done)?.outcome
    val settling = outcome as? MintTransferOutcome.Settling
    val sourceName = plan?.let { mintName(it.sourceMintUrl) } ?: "The mint"
    val destinationName = plan?.let { mintName(it.destinationMintUrl) } ?: "The mint"
    val detail = when (status) {
        // Where the ecash is while it moves. It is between two custodians
        // here; the line says which one holds it.
        TransferStatus.Transferring -> when (stage) {
            MintTransferStage.Paying, null -> "Leaving $sourceName"
            MintTransferStage.Issuing -> "Arriving at $destinationName"
        }
        is TransferStatus.Done -> when (settling?.leg) {
            MintTransferOutcome.Leg.Issuance ->
                "$destinationName is still issuing your ecash. It will arrive automatically."
            MintTransferOutcome.Leg.Payment -> "Still leaving $sourceName. Your funds are safe."
            null -> null
        }
        is TransferStatus.Failed -> status.text
    }
    val successAmount = if (outcome is MintTransferOutcome.Completed) {
        formatter.formatWalletSats(outcome.amount, useBitcoinSymbol)
    } else {
        null
    }
    PaymentStatusScreen(
        phase = when (status) {
            TransferStatus.Transferring -> PaymentStatusPhase.Processing
            is TransferStatus.Done -> PaymentStatusPhase.Success
            is TransferStatus.Failed -> PaymentStatusPhase.Failure
        },
        title = when (status) {
            TransferStatus.Transferring -> "Transferring…"
            is TransferStatus.Done -> if (settling != null) "Transfer processing" else "Transfer complete"
            is TransferStatus.Failed -> "Transfer failed"
        },
        detail = detail,
        // The stage line is inside the title band's polite live region, so a
        // new leg is announced as well as faded in.
        fadesProcessingDetail = true,
        settlementPending = settling != null,
        successAmount = successAmount,
        // A terminal outcome can't be retried; anything else re-quotes.
        doneLabel = if (status is TransferStatus.Failed && !status.isTerminal) "Try Again" else "Done",
        onDone = when (status) {
            TransferStatus.Transferring -> null
            is TransferStatus.Done -> onDone
            is TransferStatus.Failed -> {
                { if (status.isTerminal) onDone() else onRetry() }
            }
        },
        caution = status is TransferStatus.Failed && status.isCaution,
        // Only once the ecash has arrived: a settling transfer hasn't funded
        // the mint the invoice needs yet.
        successActionLabel = "Pay invoice".takeIf { onPayInvoice != null },
        onSuccessAction = onPayInvoice.takeIf { outcome is MintTransferOutcome.Completed },
        rowsContinueFromReview = true,
        rows = plan?.let { shown ->
            {
                // The review's rows, in its order and words, so nothing under
                // the title moves at commit. At success the amount is the
                // hero, the fee becomes the fee paid and the total the review
                // reserved leaves, the rows above holding still (iOS parity).
                TransferDetailRow(label = "From", value = mintName(shown.sourceMintUrl))
                TransferDetailRow(label = "To", value = mintName(shown.destinationMintUrl))
                val feeText = if (outcome is MintTransferOutcome.Completed) {
                    // A receipt records what happened; a zero fee is omitted.
                    val fee = outcome.feePaid
                    when {
                        fee == null -> "Unavailable"
                        fee == 0L -> null
                        else -> formatter.formatWalletSats(fee, useBitcoinSymbol)
                    }
                } else {
                    formatter.formatWalletSats(shown.feeUpperBound, useBitcoinSymbol)
                }
                // The reserve gives way to the fee paid with a fade, not a cut.
                AnimatedContent(
                    targetState = feeText,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = { statusSwap() },
                    label = "mint-transfer-fee",
                ) { shownFee ->
                    if (shownFee != null) {
                        TransferDetailRow(label = "Network fee", value = shownFee, valueMonospaced = true)
                    }
                }
                AnimatedVisibility(
                    visible = successAmount == null,
                    enter = fadeIn(tween(CashuMotion.StatusFadeInMs)) + expandVertically(),
                    exit = fadeOut(tween(CashuMotion.StatusFadeOutMs)) + shrinkVertically(),
                ) {
                    TransferDetailRow(
                        label = "Total",
                        value = formatter.formatWalletSats(shown.total, useBitcoinSymbol),
                        valueMonospaced = true,
                    )
                }
            }
        },
    )
}

/**
 * One TalkBack stop per row: the label is read with its value, not before it.
 * A [loading] value is a skeleton that the value fades in over.
 */
@Composable
private fun TransferDetailRow(
    label: String,
    value: String,
    valueMonospaced: Boolean = false,
    loading: Boolean = false,
) {
    InspectorRow(
        label = label,
        value = value,
        valueMonospaced = valueMonospaced,
        loading = loading,
        modifier = Modifier.semantics(mergeDescendants = true) {
            if (loading) stateDescription = "Calculating"
        },
    )
}
