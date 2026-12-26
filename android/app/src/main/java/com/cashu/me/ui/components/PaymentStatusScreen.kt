package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountParts
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.ui.theme.successGrowSpec
import com.cashu.me.ui.theme.AmountScale
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

// Exact geometry shared with iOS PaymentStatusView / PayFlowScaffold.
private val StatusIconSlotSize = 72.dp
private val StatusGlyphSize = 64.dp
// Room for the 64sp amount; a message of up to three lines fits in it too.
private val StatusSlotMinHeight = 80.dp
private val StatusDescriptionHorizontalPadding = 32.dp

/**
 * Where a pay flow's hero starts, as a share of the window's height from its
 * top (iOS `PayFlowAnchor.screenFraction`). It is where a sheet with a
 * title put the hero when the inset was 16% of the space under the header, so
 * sheets stay where they were and full screens move down to meet them: the
 * status icon and the amount sit on one line in a sheet and full screen.
 */
internal const val PayFlowScreenAnchorFraction = 0.26f

/**
 * The older inset, a share of the face's own height, for a face that doesn't
 * run to the bottom of the window, where the window's height says nothing
 * about where it starts.
 */
internal const val PayFlowFallbackTopFraction = 0.16f

private val PayFlowMinTopInset = 16.dp

/**
 * The space above a pay flow's hero, for a face [height] tall whose bottom
 * edge sits [bottomGap] above the bottom of a window [windowHeight] tall (all
 * in the same unit). The face then starts `windowHeight - height - bottomGap`
 * from the window's top, and the hero at the screen anchor. A face that starts
 * low in the window (a part-height sheet) keeps the older share of its own
 * height.
 */
internal fun payFlowTopInset(height: Float, bottomGap: Float, windowHeight: Float, minInset: Float): Float {
    val fallback = height * PayFlowFallbackTopFraction
    if (windowHeight <= 0f) return fallback
    val faceTop = windowHeight - height - bottomGap
    // A window's height in dp can round to a pixel less than the face that fills it.
    if (faceTop < -1f || faceTop > windowHeight * 0.25f) return fallback
    return maxOf(minInset, windowHeight * PayFlowScreenAnchorFraction - faceTop)
}

/**
 * The space above a pay flow's hero (iOS `PayFlowScaffold`), for a face
 * [containerHeight] tall. Measured in layout units only: the window's height,
 * the face's height and the bottom insets its hosts already padded for (a
 * sheet pads for the navigation bar, a full screen leaves it to the face).
 * Never the face's position on screen, which follows a sheet as it slides or
 * is dragged.
 *
 * An [accessory], such as who a payment goes to, sits at the top of that space
 * and may [reach] this far into what comes under it. It only pushes the hero
 * down when it needs more room than both (a long name in large type, a small
 * phone).
 */
@Composable
internal fun PayFlowTopSpacer(
    containerHeight: Dp,
    reach: Dp = 0.dp,
    accessory: @Composable () -> Unit = {},
) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val density = LocalDensity.current
    // Set when the modifier attaches, before the first measure, and read in
    // measure only, so the first frame already has it.
    val consumedBottom = remember { mutableIntStateOf(0) }
    Layout(
        content = accessory,
        modifier = Modifier
            .fillMaxWidth()
            .onConsumedWindowInsetsChanged { consumed ->
                consumedBottom.intValue = consumed.getBottom(density)
            },
    ) { measurables, constraints ->
        val inset = payFlowTopInset(
            height = containerHeight.toPx(),
            bottomGap = consumedBottom.intValue.toFloat(),
            windowHeight = windowHeight.toFloat(),
            minInset = PayFlowMinTopInset.toPx(),
        ).roundToInt()
        val shown = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val taken = (shown.maxOfOrNull { it.height } ?: 0) - reach.roundToPx()
        layout(constraints.maxWidth, maxOf(inset, taken)) {
            shown.forEach { it.place((constraints.maxWidth - it.width) / 2, 0) }
        }
    }
}

/**
 * What is known about a payment. The amount shows large; the rest is said in
 * lines under it, worded as the review and the receipt word it ([DetailWords]).
 * iOS: `PaymentStatusView.Facts`.
 *
 * @param amount formatted, with its unit. Null while it isn't known.
 * @param to who is paid, or the mint that takes the money in.
 * @param from the mint that pays.
 * @param fee what it cost on top. Null once that is known to be nothing.
 * @param notes anything else worth a line, such as how it was paid.
 * @param memo what the payer or the payee wrote.
 */
@Immutable
data class PaymentStatusFacts(
    val amount: String? = null,
    val to: String? = null,
    val from: String? = null,
    val fee: DetailFee? = null,
    val notes: List<String> = emptyList(),
    val memo: String? = null,
) {
    /**
     * The lines under the amount, or under a message shown in its place; the
     * amount then leads the first line. A payment that didn't go through cost
     * nothing, so its fee is left out.
     */
    fun lines(amountIsShown: Boolean, failed: Boolean): List<String> = DetailWords.parties(
        amount = amount?.takeUnless { amountIsShown || it.isBlank() },
        to = to,
        from = from,
        fee = fee.takeUnless { failed },
    ) + notes

    companion object {
        val None = PaymentStatusFacts()
    }
}

/**
 * Whether the slot under the status title holds the amount: while the
 * payment runs (unless a [detail] line narrates it) and once it has gone
 * through. A failure or a settlement still running puts its words there
 * instead, and the amount leads the first line under them.
 */
internal fun statusSlotShowsAmount(
    phase: PaymentStatusPhase,
    settlementPending: Boolean = false,
    detail: String? = null,
): Boolean = when (phase) {
    PaymentStatusPhase.Processing -> detail == null
    PaymentStatusPhase.Success -> !settlementPending
    PaymentStatusPhase.Failure -> false
}

// Beat 1 of the staged celebration entrance: how long a mounted-at-success
// terminal waits before the check materializes, so the parent swap's fade has
// mostly cleared and the glyph (plus its haptic) owns the moment.
private const val CelebrationEntranceDelayMs = 100L
private val SpinnerSize = 64.dp

enum class PaymentStatusPhase { Processing, Success, Failure }

/** The one glyph the status hero shows for a phase and its qualifiers. */
private enum class StatusGlyph { Spinner, Clock, Check, Caution, Cross }

private fun statusGlyph(
    phase: PaymentStatusPhase,
    settlementPending: Boolean,
    awaitingMint: Boolean,
    caution: Boolean,
): StatusGlyph = when (phase) {
    PaymentStatusPhase.Processing -> StatusGlyph.Spinner
    PaymentStatusPhase.Success -> if (settlementPending) StatusGlyph.Clock else StatusGlyph.Check
    PaymentStatusPhase.Failure -> when {
        awaitingMint -> StatusGlyph.Clock
        caution -> StatusGlyph.Caution
        else -> StatusGlyph.Cross
    }
}

/**
 * The shared full-screen terminal for every pay flow (iOS PaymentStatusView):
 * processing → success/failure on the bare canvas. The glyph slot morphs
 * 64dp spinner (custom [SpinnerRing]) → green check / red X with a smooth
 * fade + scale-in from 0.9. The success check carries the one celebration
 * beat — a single bounce and a blur-to-sharp materialize; nothing else
 * springs, and failure stays deliberately still.
 * Success/failure require an explicit Done tap; processing shows no actions.
 *
 * Every face is the same stack at the same place on the screen
 * ([PayFlowTopSpacer]): the icon, the title, then either the amount or the
 * [detail] message, with the rest of the [facts] in short centred lines under
 * it. The amount and lines are up from the first processing frame, so a
 * payment landing changes only the icon and the title; see
 * [statusSlotShowsAmount] for when the slot holds the amount. A [detail] that
 * changes while processing (the leg a transfer is on) fades through in place.
 */
@Composable
fun PaymentStatusScreen(
    phase: PaymentStatusPhase,
    title: String,
    facts: PaymentStatusFacts = PaymentStatusFacts.None,
    detail: String? = null,
    modifier: Modifier = Modifier,
    doneLabel: String = "Done",
    onDone: (() -> Unit)? = null,
    // The mint accepted the payment for asynchronous settlement (NUT-05) and
    // pays out in the background. The success face then must not claim
    // completion: the glyph becomes a pending clock instead of the green
    // check, with no celebration bounce (iOS parity).
    settlementPending: Boolean = false,
    // The payment left the wallet but the mint hasn't confirmed its outcome,
    // so the funds are held, not lost. The failure face then must not claim
    // failure: the glyph becomes the same pending clock (iOS parity).
    awaitingMint: Boolean = false,
    // A failure that spent nothing and only asks the user to look again (a
    // quote that lapsed, a mint that can't take part): the orange triangle
    // instead of the red X, with the warning haptic rather than Reject (iOS
    // `isCaution`). Failure only.
    caution: Boolean = false,
    // An action above Done once the flow has succeeded (Transfer's "Pay
    // invoice"). Setting the label reserves its slot in every phase so the
    // hero never shifts when it appears; it shows only at success, and only
    // while [onSuccessAction] is non-null.
    successActionLabel: String? = null,
    onSuccessAction: (() -> Unit)? = null,
    // A text action under a failure's main button, for a way out beside Try
    // Again (Send's "Done" after a refunded payment). Failure only, and only
    // while [onFailureAlternative] is non-null.
    failureAlternativeLabel: String? = null,
    onFailureAlternative: (() -> Unit)? = null,
    doneModifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val walletHaptics = rememberWalletHaptics()
    val inspectionMode = LocalInspectionMode.current
    val reducedMotion = rememberReducedMotion()
    // Celebration-mount gate (DESIGN.md §6 animation 6): a terminal MOUNTED
    // already at Success — a payment landing while a waiting face was up —
    // stages its entrance: glyph beat at ~100ms, title band, then lines + Done.
    // Failure and settlement-pending mounts stay deliberately still, and the
    // morph path (mounted at Processing) keeps its phase-driven choreography.
    val mountedCelebrating = remember { phase == PaymentStatusPhase.Success && !settlementPending }
    val staged = mountedCelebrating && !reducedMotion && !inspectionMode
    var entered by remember { mutableStateOf(!staged) }
    LaunchedEffect(Unit) {
        if (!entered) {
            // Beat 1 lands after the parent swap's fade has mostly cleared;
            // the success haptic fires WITH the check, not before it.
            kotlinx.coroutines.delay(CelebrationEntranceDelayMs)
            entered = true
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        }
    }
    // A waiting face that resolves later (a pending payment the mint settles
    // or fails) gets the outcome's haptic too, within the same phase family.
    LaunchedEffect(phase, settlementPending, awaitingMint) {
        when (phase) {
            // On a staged celebration mount the haptic belongs to beat 1 above.
            PaymentStatusPhase.Success -> if (!staged) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            PaymentStatusPhase.Failure -> if (caution) {
                walletHaptics.perform(WalletHaptic.Warning)
            } else {
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
            }
            PaymentStatusPhase.Processing -> Unit
        }
    }
    // Screen entrance: the terminal fades + settles in over the form instead of
    // hard-cutting (callers mount it as a full replacement of the send body).
    var appeared by remember { mutableStateOf(inspectionMode) }
    LaunchedEffect(Unit) { appeared = true }
    val entranceAlpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = quietSpec(),
        label = "status-entrance-alpha",
    )
    val entranceScale by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.96f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "status-entrance-scale",
    )
    // Lines + Done arrive last. On the morph the 120ms delay rides the phase
    // flip (unchanged); on a celebration mount the old phase-keyed value
    // initialized at target so the delay never ran — keying on `entered`
    // makes beat 3 real. Failure mounts still initialize at target
    // (deliberately still).
    val terminalAlpha by animateFloatAsState(
        targetValue = if (phase != PaymentStatusPhase.Processing && entered) 1f else 0f,
        animationSpec = tween(durationMillis = 220, delayMillis = if (staged) 200 else 120),
        label = "status-details-alpha",
    )
    // No background here: the terminal inherits its host surface (sheet
    // container or full-screen Surface), so phases never shift the canvas color.
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (mountedCelebrating) {
                    // Celebration mounts: the parent swap fade owns the
                    // whole-screen alpha — a second root fade + 0.96 scale
                    // here buried the glyph beat under a double exposure.
                    Modifier
                } else {
                    Modifier.graphicsLayer {
                        alpha = entranceAlpha
                        scaleX = if (reducedMotion) 1f else entranceScale
                        scaleY = if (reducedMotion) 1f else entranceScale
                    }
                },
            ),
    ) {
        val scaffoldHeight = maxHeight
        // The theme already carries a light/dark error pair; hand-rolling one off
        // background luminance made this the only screen with its own red.
        val failureTint = MaterialTheme.colorScheme.error
        val hasAction = phase != PaymentStatusPhase.Processing && onDone != null

        Column(modifier = Modifier.fillMaxSize()) {
            // A long failure message or memo can run on under the buttons;
            // while it does, a hairline over the buttons says so.
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollEndDivider(scroll, CashuTheme.colors.canvasDivider)
                    .verticalScroll(scroll)
                    // Room after the last line, as iOS PayFlowScaffold: scrolled to the end, it stops short of the buttons.
                    .padding(bottom = CashuTheme.spacing.section),
            ) {
                PayFlowTopSpacer(scaffoldHeight)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Keyed on the glyph, not the phase: a waiting clock that
                    // later resolves to the check or the X stays in one phase
                    // family, and keying on the phase alone cut between them.
                    val glyph = statusGlyph(phase, settlementPending, awaitingMint, caution)
                    AnimatedContent(
                        targetState = glyph,
                        transitionSpec = {
                            // Only completed payments get overshoot. Failure and pending
                            // settle without bounce; reduced motion keeps the fade alone.
                            val enter = if (reducedMotion || targetState == StatusGlyph.Spinner) {
                                fadeIn(tween(CashuMotion.StatusFadeInMs))
                            } else {
                                fadeIn(tween(CashuMotion.StatusFadeInMs)) + scaleIn(
                                    animationSpec = spring(
                                        dampingRatio = if (targetState == StatusGlyph.Check) {
                                            0.7f
                                        } else {
                                            Spring.DampingRatioNoBouncy
                                        },
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                    initialScale = 0.9f,
                                )
                            }
                            enter togetherWith fadeOut(tween(CashuMotion.StatusFadeOutMs))
                        },
                        label = "payment-status-glyph",
                    ) { current ->
                        Box(
                            modifier = Modifier.size(StatusIconSlotSize).testTag("payment-status-icon"),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (current) {
                                StatusGlyph.Spinner -> SpinnerRing(
                                    size = SpinnerSize,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                // Async settlement, or a payment the mint hasn't
                                // confirmed: not the celebration beat and not a
                                // failure. A pending clock, entering like the
                                // failure glyph, with no bounce.
                                StatusGlyph.Clock -> StatusCircleGlyph(
                                    kind = StatusGlyphKind.Pending,
                                    contentDescription = "Pending",
                                    tint = CashuTheme.colors.pending,
                                    modifier = Modifier.size(StatusGlyphSize),
                                )
                                StatusGlyph.Check -> {
                                    // Two delivery paths for one §6 recipe:
                                    // the morph bounces off the phase change;
                                    // a celebration MOUNT stages off `entered`
                                    // (AnimatedContent never animates its
                                    // initial content), with alpha/grow twins
                                    // of the morph's enter spec and the blur
                                    // held for beat 1.
                                    val bounce = if (mountedCelebrating) {
                                        rememberBounceScale(trigger = entered, bounceOnEntry = false)
                                    } else {
                                        rememberBounceScale(trigger = current, bounceOnEntry = true)
                                    }
                                    val glyphAlpha by animateFloatAsState(
                                        targetValue = if (entered) 1f else 0f,
                                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                                        label = "status-glyph-alpha",
                                    )
                                    val glyphGrow by animateFloatAsState(
                                        targetValue = if (entered) 1f else 0.92f,
                                        animationSpec = successGrowSpec(),
                                        label = "status-glyph-grow",
                                    )
                                    PaymentSuccessGlyph(
                                        modifier = Modifier
                                            .graphicsLayer {
                                                val bounceScale = bounce.value
                                                val grow = if (mountedCelebrating) glyphGrow else 1f
                                                scaleX = bounceScale * grow
                                                scaleY = bounceScale * grow
                                                alpha = if (mountedCelebrating) glyphAlpha else 1f
                                            }
                                            .materializeBlur(
                                                delayMillis = if (staged) CelebrationEntranceDelayMs.toInt() else 0,
                                            ),
                                    )
                                }
                                // The review's caution glyph (ConfirmCautionFace),
                                // entering like the failure X: no bounce.
                                StatusGlyph.Caution -> Icon(
                                    imageVector = Icons.Rounded.Warning,
                                    contentDescription = "Warning",
                                    tint = CashuTheme.colors.onPendingContainer,
                                    modifier = Modifier.size(StatusGlyphSize),
                                )
                                StatusGlyph.Cross -> StatusCircleGlyph(
                                    kind = StatusGlyphKind.Failure,
                                    contentDescription = "Failed",
                                    tint = failureTint,
                                    modifier = Modifier.size(StatusGlyphSize),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(CashuTheme.spacing.comfortable))
                    // Beat 2: the title band settles in after the check has
                    // landed. The layer is a no-op outside celebration mounts.
                    val titleProgress by animateFloatAsState(
                        targetValue = if (entered) 1f else 0f,
                        animationSpec = tween(240, delayMillis = 120, easing = FastOutSlowInEasing),
                        label = "status-title-band",
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            }
                            .graphicsLayer {
                                if (mountedCelebrating) {
                                    alpha = titleProgress
                                    translationY = 8.dp.toPx() * (1f - titleProgress)
                                }
                            },
                    ) {
                        AnimatedContent(
                            targetState = title,
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                            transitionSpec = { fadeThrough() },
                            label = "payment-status-title",
                        ) { currentTitle ->
                            Text(
                                text = currentTitle,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = CashuTheme.spacing.page),
                            )
                        }
                        Spacer(Modifier.height(CashuTheme.spacing.snug))
                        // One place for whichever is shown, so an amount giving
                        // way to a message cross-fades on the spot, each with
                        // its own lines, and nothing slides.
                        AnimatedContent(
                            targetState = statusSlot(facts, phase, detail, settlementPending, awaitingMint),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = StatusSlotMinHeight),
                            contentAlignment = Alignment.TopCenter,
                            transitionSpec = { fadeThrough().using(null) },
                            contentKey = { it.key },
                            label = "payment-status-slot",
                        ) { shown ->
                            StatusSlotContent(
                                slot = shown,
                                // A failure's message is selectable, so the
                                // mint's words can be copied into a support
                                // message.
                                selectable = phase == PaymentStatusPhase.Failure,
                                // Beat 3 of a celebration mount: the lines
                                // settle in last. Opacity only, never blur:
                                // some of them are money.
                                linesModifier = Modifier.graphicsLayer {
                                    if (mountedCelebrating) alpha = terminalAlpha
                                },
                            )
                        }
                    }
                }
            }

            // Between the hairline and the buttons, as in the reviews.
            Spacer(Modifier.height(CashuTheme.spacing.default))
            // iOS always reserves the footer footprint, including while processing,
            // so the anchored hero never shifts when the CTA appears.
            if (successActionLabel != null) {
                val showsSuccessAction = phase == PaymentStatusPhase.Success && onSuccessAction != null
                PrimaryButton(
                    text = successActionLabel,
                    onClick = onSuccessAction ?: {},
                    enabled = showsSuccessAction,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.comfortable)
                        // iOS stacks the success action and Done 12pt apart.
                        .padding(bottom = CashuTheme.spacing.default)
                        .graphicsLayer { alpha = if (showsSuccessAction) terminalAlpha else 0f }
                        .then(if (showsSuccessAction) Modifier else Modifier.clearAndSetSemantics {}),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = CashuTheme.spacing.comfortable),
            ) {
                PrimaryButton(
                    text = if (hasAction) doneLabel else " ",
                    onClick = onDone ?: {},
                    enabled = hasAction,
                    modifier = Modifier
                        .padding(horizontal = CashuTheme.spacing.comfortable)
                        .graphicsLayer { alpha = if (hasAction) terminalAlpha else 0f }
                        .then(if (hasAction) Modifier else Modifier.clearAndSetSemantics {})
                        .then(doneModifier),
                )
                // Grows in under the main button rather than appearing in a
                // held slot, so every face without it keeps its button where
                // it was. A waiting face that resolves to a refunded failure
                // eases its button up to make room.
                AnimatedVisibility(
                    visible = phase == PaymentStatusPhase.Failure &&
                        failureAlternativeLabel != null && onFailureAlternative != null,
                    modifier = Modifier.fillMaxWidth(),
                    enter = fadeIn(tween(CashuMotion.StatusFadeInMs)) +
                        expandVertically(expandFrom = Alignment.Top),
                    exit = fadeOut(tween(CashuMotion.StatusFadeOutMs)) +
                        shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // A second choice under the main button is the quiet
                        // filled button (Change Amount, Retry Quote, Copy), as
                        // iOS's flatSheetSecondaryButton; 12dp apart, as the
                        // success action and Done stack.
                        Spacer(Modifier.height(CashuTheme.spacing.default))
                        SecondaryButton(
                            text = failureAlternativeLabel.orEmpty(),
                            onClick = { onFailureAlternative?.invoke() },
                            modifier = Modifier
                                .padding(horizontal = CashuTheme.spacing.comfortable)
                                .graphicsLayer { alpha = terminalAlpha },
                        )
                    }
                }
            }
        }
    }
}

/** What the slot under the title holds. */
private enum class StatusSlotKind { Amount, Step, Message }

/** The amount, a processing step or a message, with the facts it leaves to say. */
@Immutable
private data class StatusSlot(
    val kind: StatusSlotKind,
    val amount: String?,
    val message: String?,
    val lines: List<String>,
    val memo: String?,
) {
    /** One message replacing another fades like a change of kind; an amount and a step stay put. */
    val key: Any get() = if (kind == StatusSlotKind.Message) kind to message else kind
}

private fun statusSlot(
    facts: PaymentStatusFacts,
    phase: PaymentStatusPhase,
    detail: String?,
    settlementPending: Boolean,
    awaitingMint: Boolean,
): StatusSlot {
    val showsAmount = statusSlotShowsAmount(phase, settlementPending, detail) && !facts.amount.isNullOrBlank()
    // One the mint hasn't confirmed may still go through.
    val failed = phase == PaymentStatusPhase.Failure && !awaitingMint
    return StatusSlot(
        kind = when {
            showsAmount -> StatusSlotKind.Amount
            phase == PaymentStatusPhase.Processing && detail != null -> StatusSlotKind.Step
            else -> StatusSlotKind.Message
        },
        amount = facts.amount,
        message = detail,
        lines = facts.lines(amountIsShown = showsAmount, failed = failed),
        memo = facts.memo.takeUnless { failed },
    )
}

@Composable
private fun StatusSlotContent(slot: StatusSlot, selectable: Boolean, linesModifier: Modifier) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (slot.kind) {
            StatusSlotKind.Amount -> Box(
                modifier = Modifier
                    .heightIn(min = StatusSlotMinHeight)
                    .padding(horizontal = CashuTheme.spacing.page),
                contentAlignment = Alignment.TopCenter,
            ) {
                AmountHero(
                    parts = AmountParts.parse(slot.amount.orEmpty()),
                    scale = AmountScale.Hero,
                    color = MaterialTheme.colorScheme.onSurface,
                    animated = false,
                    accessibilityPrefix = "Amount",
                )
            }
            // Each step replaces the last in place, faded through so two
            // steps never read at once.
            StatusSlotKind.Step -> AnimatedContent(
                targetState = slot.message.orEmpty(),
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
                transitionSpec = { fadeThrough().using(null) },
                label = "payment-status-step",
            ) { step -> StatusMessage(step) }
            // No line limit: this is often a mint's own sentence, and its end
            // says what happened to the money. The screen scrolls, so a long
            // one grows the slot and pushes the lines down instead of being
            // cut.
            StatusSlotKind.Message -> slot.message?.let { message ->
                Selectable(selectable = selectable) { StatusMessage(message) }
            }
        }
        DetailLines(
            modifier = linesModifier,
            topGap = when {
                slot.kind == StatusSlotKind.Amount -> CashuTheme.spacing.snug
                slot.message != null -> CashuTheme.spacing.comfortable
                else -> 0.dp
            },
        ) {
            slot.lines.forEach { DetailLine(it) }
            slot.memo?.let { DetailQuote(it, label = "Memo") }
        }
    }
}

@Composable
private fun StatusMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StatusDescriptionHorizontalPadding),
    )
}

private enum class StatusGlyphKind { Success, Failure, Pending }

/**
 * The status screen's success check at its size, shared with the Nearby emoji
 * check's "Matched" so both are one mark. [modifier] follows the size, so a
 * caller's entrance layers wrap the sized glyph. The caller owns the entrance
 * (fade, grow, bounce, blur).
 *
 * A payment's check is green ([CashuTheme.colors.received]) with a white mark.
 * Something done that moved no money (the emoji check) passes [ink]: the
 * circle in `onSurface` with the mark cut out of it, as iOS draws
 * `checkmark.circle.fill` in `.primary`, so it reads in light and dark alike.
 */
@Composable
internal fun PaymentSuccessGlyph(
    modifier: Modifier = Modifier,
    contentDescription: String = "Success",
    ink: Boolean = false,
) {
    StatusCircleGlyph(
        kind = StatusGlyphKind.Success,
        contentDescription = contentDescription,
        tint = if (ink) MaterialTheme.colorScheme.onSurface else CashuTheme.colors.received,
        cutOutMark = ink,
        modifier = Modifier.size(StatusGlyphSize).then(modifier),
    )
}

/**
 * SF Symbols-style filled status glyph. Compose's Material check/cancel/clock
 * vectors use square stroke ends, while iOS `checkmark.circle.fill`,
 * `xmark.circle.fill` and `clock.fill` use rounded caps. Drawing the strokes
 * explicitly keeps Android's silhouette, line weight, and negative space
 * aligned with iOS.
 */
@Composable
private fun StatusCircleGlyph(
    kind: StatusGlyphKind,
    contentDescription: String,
    tint: Color,
    modifier: Modifier = Modifier,
    // The mark cut out of the circle (the ground shows through) instead of
    // drawn in white over it.
    cutOutMark: Boolean = false,
) {
    Canvas(
        modifier = modifier
            .then(
                if (cutOutMark) {
                    Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                } else {
                    Modifier
                },
            )
            .semantics {
                this.contentDescription = contentDescription
            },
    ) {
        drawCircle(color = tint)
        val strokeWidth = 6.dp.toPx()
        val markBlend = if (cutOutMark) BlendMode.Clear else BlendMode.SrcOver
        when (kind) {
            StatusGlyphKind.Success -> {
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.29f, size.height * 0.52f),
                    end = Offset(size.width * 0.44f, size.height * 0.67f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                    blendMode = markBlend,
                )
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.44f, size.height * 0.67f),
                    end = Offset(size.width * 0.72f, size.height * 0.34f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                    blendMode = markBlend,
                )
            }
            StatusGlyphKind.Failure -> {
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.34f, size.height * 0.34f),
                    end = Offset(size.width * 0.66f, size.height * 0.66f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.66f, size.height * 0.34f),
                    end = Offset(size.width * 0.34f, size.height * 0.66f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
            }
            StatusGlyphKind.Pending -> {
                // Clock hands at 12 and 3 (iOS `clock.fill` parity).
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.5f, size.height * 0.5f),
                    end = Offset(size.width * 0.5f, size.height * 0.28f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = Color.White,
                    start = Offset(size.width * 0.5f, size.height * 0.5f),
                    end = Offset(size.width * 0.68f, size.height * 0.5f),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
