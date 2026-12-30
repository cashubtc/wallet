package com.cashu.me.ui.bitcoin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.PriceService
import com.cashu.me.model.MintInfo
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.model.TransactionStatus
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.RouteOption
import com.cashu.me.rails.move.SavingsMoveFailure
import com.cashu.me.rails.move.SavingsMoveOutcome
import com.cashu.me.rails.move.SavingsMoveProjection
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.requests.PaymentRequestDecodeResult
import com.cashu.me.settings.SettingsManager
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.TwoFaceScreen
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.rails.BitcoinValueRow
import com.cashu.me.ui.rails.PaymentChoiceRow
import com.cashu.me.ui.rails.PaymentChoiceSheet
import com.cashu.me.ui.rails.RailReview
import com.cashu.me.ui.rails.RailReviewContext
import com.cashu.me.ui.rails.ReviewCommit
import com.cashu.me.ui.rails.RouteSourceCopy
import com.cashu.me.ui.send.AmountFace
import com.cashu.me.ui.theme.statusSwap
import com.cashu.me.wallet.WalletMessageSeverity

/**
 * Settings → Savings → Move: money between Savings and Spending
 * (onchain-wallet.md §10, iOS `SavingsMoveView`). Send's own parts, in Send's
 * order: the amount with "N available · Max", the review's quiet rows (From,
 * To, Arrives, Network fee, Total) with the mint named on the Spending side,
 * and the payment status face.
 */
@Composable
fun SavingsMoveScreen(
    direction: SavingsMoveDirection,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onClose: () -> Unit,
    /** Closes the sheet and opens History; null where the host can't. */
    onViewHistory: (() -> Unit)?,
    onDismissLockChanged: (Boolean) -> Unit = {},
) {
    val rails = LocalPaymentRails.current
    val service = rails?.moves
    if (rails == null || service == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    // The balances and History the screen reads: the source's balance on the
    // keypad, and whether the move's row is done yet on the status screen.
    val unified by rails.unifiedWalletState.collectAsState()
    rails.statuses.collectAsState().value
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()
    val amountDisplay = AmountDisplayContext.of(settings, priceState)
    fun sats(value: Long) = formatter.formatWalletSats(value, settings.useBitcoinSymbol)

    val flow = remember {
        SavingsMoveFlow(
            direction = direction,
            service = service,
            scope = scope,
            display = amountDisplay,
            formatSats = { formatter.formatWalletSats(it, settingsManager.state.value.useBitcoinSymbol) },
        )
    }
    LaunchedEffect(unified.mints.size) { flow.open() }
    LaunchedEffect(amountDisplay) { flow.displayChanged(amountDisplay) }
    DisposableEffect(Unit) { onDispose { flow.abandon() } }
    LaunchedEffect(flow.isMoving) { onDismissLockChanged(flow.isMoving) }
    // Back on the review returns to the amount; nothing interrupts a move.
    BackHandler(enabled = flow.step == SavingsMoveFlow.Step.Review && !flow.isMoving) { flow.backToEntry() }
    BackHandler(enabled = flow.isMoving) {}

    var choosingMint by remember { mutableStateOf(false) }
    val title = direction.actionTitle

    Column(modifier = Modifier.fillMaxHeight().testTag(SavingsMoveTags.Screen)) {
        AnimatedContent(
            targetState = flow.step == SavingsMoveFlow.Step.Status,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = { statusSwap() },
            label = "savings-move-terminal",
        ) { showsStatus ->
            if (showsStatus) {
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    SheetHeader(title = title)
                    val recordId = flow.recordId
                    val isDone = recordId != null && unified.transactions
                        .firstOrNull { it.id == SavingsMoveProjection.rowId(recordId) }
                        ?.status == TransactionStatus.Completed
                    MoveStatusFace(
                        flow = flow,
                        isDone = isDone,
                        sats = ::sats,
                        onClose = onClose,
                        onViewHistory = onViewHistory,
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().then(inertWhileLeaving())) {
                    SheetHeader(
                        title = title,
                        navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack
                            .takeIf { flow.step == SavingsMoveFlow.Step.Review },
                        navigationContentDescription = "Back",
                        onNavigationClick = flow::backToEntry,
                    )
                    TwoFaceScreen(
                        targetState = flow.step,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        forward = { initial, target -> target.ordinal >= initial.ordinal },
                        label = "savings-move-step",
                    ) { step ->
                        when (step) {
                            SavingsMoveFlow.Step.Entry -> {
                                val available = flow.availableSat
                                AmountFace(
                                    amount = flow.amount,
                                    onAmountChange = flow::type,
                                    // Send's line for a Bitcoin address: what the source can move.
                                    mint = MintInfo(
                                        url = "move:${direction.raw}",
                                        name = if (direction == SavingsMoveDirection.ToSpending) {
                                            RouteSourceCopy.Savings
                                        } else {
                                            RouteSourceCopy.spending(flow.mint?.name)
                                        },
                                        balance = available,
                                    ),
                                    balanceText = sats(available),
                                    onPickMint = null,
                                    onUseMax = flow::useMax,
                                    isFindingMax = flow.isFindingMax,
                                    notice = flow.entryNotice,
                                    maxFeedback = null,
                                    onFlipEntryPrimary = { settingsManager.setAmountDisplayPrimary(it.rawValue) },
                                    cashuRequestFeePresentation = null,
                                    onContinue = flow::continueToReview,
                                    insufficientNote = flow.shortfallNote,
                                    anotherRailCanPay = false,
                                    balanceLineOnly = true,
                                )
                            }
                            SavingsMoveFlow.Step.Review, SavingsMoveFlow.Step.Status -> MoveReview(
                                flow = flow,
                                formatter = formatter,
                                display = amountDisplay,
                                sats = ::sats,
                                onChooseMint = { choosingMint = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (choosingMint && flow.step == SavingsMoveFlow.Step.Review) {
        MoveMintSheet(flow = flow, sats = ::sats, onDismiss = { choosingMint = false })
    }
}

/**
 * The shared Bitcoin-address review (§8) with the move's own route rows:
 * From and To, Savings on one side and "Spending · <mint>" on the other,
 * whose chevron picks another mint when there is one. Arrives, Network fee
 * and Total are the paying rail's own.
 */
@Composable
private fun MoveReview(
    flow: SavingsMoveFlow,
    formatter: AmountFormatter,
    display: AmountDisplayContext,
    sats: (Long) -> String,
    onChooseMint: () -> Unit,
) {
    val plan = flow.plan
    val option = plan?.let {
        RouteOption(
            railId = it.railId,
            privacy = if (it.direction == SavingsMoveDirection.ToSpending) PaymentPrivacy.Standard else PaymentPrivacy.Private,
            result = it.result,
        )
    }
    val spending = RouteSourceCopy.spending(flow.mint?.name)
    val chooseMint = onChooseMint.takeIf { flow.canChooseMint }
    val routeRow: @Composable () -> Unit = {
        when (flow.direction) {
            SavingsMoveDirection.ToSpending -> {
                MoveRouteRow(label = "From", value = RouteSourceCopy.Savings, tag = SavingsMoveTags.From, onClick = null)
                MoveRouteRow(
                    label = "To",
                    value = spending,
                    tag = SavingsMoveTags.To,
                    onClick = chooseMint,
                    actionLabel = "choose the mint that receives it",
                )
            }
            SavingsMoveDirection.ToSavings -> {
                MoveRouteRow(
                    label = "From",
                    value = spending,
                    tag = SavingsMoveTags.From,
                    onClick = chooseMint,
                    actionLabel = "choose the mint that pays it out",
                )
                MoveRouteRow(label = "To", value = RouteSourceCopy.Savings, tag = SavingsMoveTags.To, onClick = null)
            }
        }
    }
    // One note line, most pressing first: the mint's limits, then why the
    // move couldn't be priced; the rail's own problem follows from its rows.
    val note = flow.limitProblem?.let { DetailNote(it, NoticeSeverity.Caution) }
        ?: flow.planFailure?.let { DetailNote(it.message, it.noticeSeverity) }
    val needsRetry = flow.planFailure != null || plan?.result is RailQuoteResult.Failed
    val amount = flow.reviewAmount
    val commit = if (needsRetry) {
        ReviewCommit(
            title = "Try Again",
            contentDescription = "Try again",
            tag = SavingsMoveTags.Commit,
            retry = true,
            onClick = flow::requestPlan,
        )
    } else {
        ReviewCommit(
            title = "Move",
            contentDescription = "Move ${sats(amount)}",
            tag = SavingsMoveTags.Commit,
            retry = false,
            onClick = flow::move,
        )
    }
    RailReview(
        option = option,
        context = RailReviewContext(
            amountSats = amount,
            decoded = PaymentRequestDecodeResult.Onchain(plan?.address.orEmpty()),
            routeRow = routeRow,
            routeNotes = listOfNotNull(note),
            payable = flow.canMove,
            requoting = flow.isPlanning,
            confirmError = null,
            formatter = formatter,
            display = display,
            onPay = flow::move,
            onOptionsChange = flow::updateOptions,
            onRetry = flow::requestPlan,
            onChangeAmount = flow::backToEntry,
            onPickMint = onChooseMint,
            canPickMint = false,
            commit = commit,
        ),
    )
}

@Composable
private fun MoveRouteRow(
    label: String,
    value: String,
    tag: String,
    onClick: (() -> Unit)?,
    actionLabel: String? = null,
) {
    BitcoinValueRow(
        label = label,
        value = value,
        tag = tag,
        onClick = onClick,
        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight.takeIf { onClick != null },
        monospaced = false,
        contentDescription = "$label, ${value.replace(" · ", ", ")}",
        onClickLabel = actionLabel.takeIf { onClick != null },
        role = Role.Button.takeIf { onClick != null },
        reserveTrailingSlot = true,
    )
}

/** The mints a move can use, as the source list shows sources (§9). */
@Composable
private fun MoveMintSheet(flow: SavingsMoveFlow, sats: (Long) -> String, onDismiss: () -> Unit) {
    val toSavings = flow.direction == SavingsMoveDirection.ToSavings
    PaymentChoiceSheet(
        title = if (toSavings) "Move from" else "Move to",
        rows = flow.eligibleMints.mapIndexed { index, mint ->
            val title = RouteSourceCopy.spending(mint.name)
            val supporting = if (toSavings) "${sats(mint.balance)} available" else RouteSourceCopy.ReceiveSpendingSupporting
            PaymentChoiceRow(
                id = mint.url,
                title = title,
                supporting = supporting,
                selected = com.cashu.me.rails.move.SavingsMoveService.sameMint(mint.url, flow.mintUrl.orEmpty()),
                enabled = !toSavings || mint.balance > 0,
                contentDescription = "${title.replace(" · ", ", ")}, $supporting",
                tag = "savings-move-mint.$index",
            )
        },
        onPick = flow::chooseMint,
        onDismiss = onDismiss,
        tag = SavingsMoveTags.Mints,
    )
}

/**
 * The payment status face (§8): "Moving…" while it runs, then the pending
 * clock titled "Moving to Spending" until the money can be spent where it
 * went ("Moved to Spending"). A Savings broadcast with no answer is
 * "Checking Payment" with Check Again; a move that sent nothing is "Move
 * Failed" with Try Again.
 */
@Composable
private fun MoveStatusFace(
    flow: SavingsMoveFlow,
    isDone: Boolean,
    sats: (Long) -> String,
    onClose: () -> Unit,
    onViewHistory: (() -> Unit)?,
) {
    val outcome = flow.outcome
    val plan = flow.plan
    val quote = plan?.quote
    val failure = (outcome as? SavingsMoveOutcome.Failed)?.failure
    val checking = outcome is SavingsMoveOutcome.Checking
    val awaits = checking || failure?.awaitsConfirmation == true
    val pendingMessage = when (flow.direction) {
        SavingsMoveDirection.ToSpending -> "Your ecash arrives once the Bitcoin network confirms the payment."
        SavingsMoveDirection.ToSavings -> "Your Bitcoin is in Savings once the network confirms it."
    }
    val viewHistory = onViewHistory?.let { open -> { onClose(); open() } }
    PaymentStatusScreen(
        phase = when (outcome) {
            null -> PaymentStatusPhase.Processing
            is SavingsMoveOutcome.Moving -> PaymentStatusPhase.Success
            else -> PaymentStatusPhase.Failure
        },
        title = when (outcome) {
            null -> "Moving…"
            is SavingsMoveOutcome.Moving -> if (isDone) flow.direction.doneTitle else flow.direction.pendingTitle
            is SavingsMoveOutcome.Checking -> CheckingTitle
            is SavingsMoveOutcome.Failed -> "Move Failed"
        },
        detail = when (outcome) {
            null -> null
            is SavingsMoveOutcome.Moving -> pendingMessage.takeUnless { isDone }
            is SavingsMoveOutcome.Checking -> OnchainWalletException.PossiblySent(outcome.txid).message
            is SavingsMoveOutcome.Failed -> outcome.failure.message
        },
        settlementPending = outcome is SavingsMoveOutcome.Moving && !isDone,
        awaitingMint = awaits,
        caution = failure != null && failure.severity != WalletMessageSeverity.Error,
        successAmount = quote?.let { sats(it.amountSat) }.takeIf { outcome == null },
        doneLabel = when {
            failure != null && !awaits -> "Try Again"
            awaits && failure != null && viewHistory != null -> "View in History"
            else -> "Done"
        },
        onDone = when {
            outcome == null -> null
            failure != null && !awaits -> flow::retry
            awaits && failure != null && viewHistory != null -> viewHistory
            else -> onClose
        },
        successActionLabel = "View in History".takeIf { viewHistory != null },
        onSuccessAction = viewHistory,
        failureAlternativeLabel = when {
            checking -> CheckAgainAction
            failure != null -> "Done"
            else -> null
        },
        onFailureAlternative = when {
            checking -> flow::checkAgain.takeIf { !flow.isMoving }
            failure != null && (!awaits || viewHistory != null) -> onClose
            else -> null
        },
        rows = if (plan != null && quote != null) {
            {
                val spending = RouteSourceCopy.spending(flow.mint?.name)
                val toSpending = plan.direction == SavingsMoveDirection.ToSpending
                if (outcome != null) InspectorRow(label = "Amount", value = sats(quote.amountSat), valueMonospaced = true)
                InspectorRow(label = "From", value = if (toSpending) RouteSourceCopy.Savings else spending)
                InspectorRow(label = "To", value = if (toSpending) spending else RouteSourceCopy.Savings)
                InspectorRow(
                    label = "Network fee",
                    value = if (quote.feeIsUpperBound) "Up to ${sats(quote.feeSat)}" else sats(quote.feeSat),
                    valueMonospaced = true,
                )
                InspectorRow(label = "Total", value = sats(quote.totalSat), valueMonospaced = true)
            }
        } else {
            null
        },
        modifier = Modifier.testTag(SavingsMoveTags.Status),
    )
}

private val SavingsMoveFailure.noticeSeverity: NoticeSeverity
    get() = when (severity) {
        WalletMessageSeverity.Error -> NoticeSeverity.Error
        WalletMessageSeverity.Caution -> NoticeSeverity.Caution
        WalletMessageSeverity.Info -> NoticeSeverity.Info
    }

/** The words iOS uses for a Savings broadcast with no answer (`OnchainSendCopy`). */
private const val CheckingTitle = "Checking Payment"
private const val CheckAgainAction = "Check Again"

/** Test tags of the Move screens. */
object SavingsMoveTags {
    const val Screen = "savings-move-screen"
    const val From = "savings-move-from"
    const val To = "savings-move-to"
    const val Commit = "savings-move-commit"
    const val Mints = "savings-move-mints"
    const val Status = "savings-move-status"
}
