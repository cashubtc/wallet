package com.cashu.me.ui.bitchat

import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.nearby.BitchatPaymentCoordinator
import com.cashu.me.bitchat.crypto.NearbyEmojiCode
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.PaymentSuccessGlyph
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.materializeBlur
import com.cashu.me.ui.components.rememberBounceScale
import com.cashu.me.ui.theme.successGrowSpec
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.atSize
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The emoji is a picture, not text: 96dp at every text size (docs/product/nearby-pairing.md). */
private val EmojiSize = 96.dp
private const val EmojiLeading = 1.2f
/** Room for a two-word label under each emoji on the circle. */
private val EmojiTileWidth = 120.dp
private val OrbitMaxSize = 360.dp

/** The status screen's success glyph footprint (64dp in its 72dp slot). */
private val MatchedCheckSize = 72.dp

/** The gather runs this long before the check takes the emojis' place (iOS 280 ms). */
private const val CheckAfterGatherMs = 280L

/** How long the payer sees the emojis gather into the check before the amount. */
private const val PayerGatherHoldMs = 650L
private const val PayerReducedHoldMs = 300L

/** How long the receiver shows "Matched" before its request comes back. */
private const val ReceiverMatchedHoldMs = 1_400L

/**
 * The four emojis of the check on a circle, in code order clockwise from the
 * top, each with its label under it. They turn very slowly (one turn every
 * [BitchatPresentation.OrbitPeriodMs], from the wall clock, so two phones side
 * by side agree) and stay upright. Each springs in
 * [CashuMotion.NearbyEmojiStaggerMs] after the one before, with a light tick;
 * on [matched] they gather into a check mark with the success haptic.
 *
 * The emojis are 96dp everywhere, so the circle only appears when its tiles
 * clear each other at every point of the turn. Under reduced motion, on a
 * narrow phone or with large text it is a still grid in code order: two by
 * two, or one column when a label's longest word would not fit half the
 * width. TalkBack hears the four labels.
 */
@Composable
internal fun NearbyEmojiOrbit(
    code: List<Int>,
    matched: Boolean,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberReducedMotion()
    // Previews and screenshots draw the resting state: nothing fading in from nothing.
    val still = LocalInspectionMode.current
    val emojis = remember(code) { BitchatPresentation.emojis(code) }
    val description = remember(code) { BitchatPresentation.emojiDescription(code) }
    val haptics = LocalHapticFeedback.current
    val glyphStyle = MaterialTheme.typography.displayLarge.atSize(
        with(LocalDensity.current) { EmojiSize.toSp() },
        leading = EmojiLeading,
    )
    val gridGap = CashuTheme.spacing.comfortable

    val entrance = remember(code) { List(emojis.size) { Animatable(if (still || reducedMotion) 1f else 0f) } }
    val entranceSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(code) {
        if (still) return@LaunchedEffect
        if (reducedMotion) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            return@LaunchedEffect
        }
        entrance.forEachIndexed { index, appear ->
            launch {
                delay(index * CashuMotion.NearbyEmojiStaggerMs.toLong())
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                appear.animateTo(1f, entranceSpec)
            }
        }
    }

    val gatherSpec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    val gather by animateFloatAsState(
        targetValue = if (matched) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else gatherSpec,
        label = "nearby-emoji-gather",
    )
    // The check arrives once the emojis have mostly gathered, with the success
    // haptic, as the payment status screen's check does. Mounted already
    // matched (and in previews), it is simply there.
    val checkShown = remember(code) { MutableTransitionState(matched) }
    LaunchedEffect(matched) {
        if (!matched || checkShown.targetState) return@LaunchedEffect
        if (!still && !reducedMotion) delay(CheckAfterGatherMs)
        checkShown.targetState = true
        if (!still) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }

    var turn by remember { mutableFloatStateOf(if (still || reducedMotion) 0f else BitchatPresentation.orbitAngleDegrees(System.currentTimeMillis())) }
    LaunchedEffect(still, reducedMotion) {
        if (still || reducedMotion) return@LaunchedEffect
        while (isActive) {
            withFrameMillis { turn = BitchatPresentation.orbitAngleDegrees(System.currentTimeMillis()) }
        }
    }

    Layout(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = OrbitMaxSize)
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = if (matched) BitchatCopy.Matched else description }
            .testTag("nearbyEmojiCode"),
        content = {
            emojis.forEachIndexed { index, emoji ->
                EmojiTile(
                    emoji = emoji,
                    glyphStyle = glyphStyle,
                    modifier = Modifier.graphicsLayer {
                        val appear = entrance[index].value
                        val remaining = 1f - gather
                        val scale = (0.6f + 0.4f * appear) * (0.25f + 0.75f * remaining)
                        scaleX = scale
                        scaleY = scale
                        alpha = (appear * remaining).coerceIn(0f, 1f)
                    },
                )
            }
            MatchedCheck(visibleState = checkShown, reducedMotion = reducedMotion)
        },
    ) { measurables, constraints ->
        val side = constraints.maxWidth
        val tileMeasurables = measurables.take(emojis.size)
        val check = measurables.last().measure(Constraints())
        val orbitTileWidth = EmojiTileWidth.roundToPx()
        // Each tile's footprint on the circle: square enough that a rotation never matters.
        val extent = tileMeasurables.maxOfOrNull {
            max(min(it.maxIntrinsicWidth(Constraints.Infinity), orbitTileWidth), it.maxIntrinsicHeight(orbitTileWidth))
        } ?: 0
        val orbitRadius = ((side - extent) / 2f).coerceAtLeast(0f)
        // Neighbours are a quarter turn apart, so their centres are radius × √2 apart.
        val orbitFits = !reducedMotion && orbitRadius * Sqrt2 >= extent
        if (orbitFits) {
            val tiles = tileMeasurables.map { it.measure(Constraints(maxWidth = orbitTileWidth)) }
            layout(side, side) {
                val centre = side / 2f
                val reach = orbitRadius * (1f - gather)
                tiles.forEachIndexed { index, tile ->
                    // Clockwise from the top: 0° is twelve o'clock.
                    val radians = Math.toRadians((BitchatPresentation.orbitSlotDegrees(index, turn) - 90f).toDouble())
                    val x = centre + reach * cos(radians).toFloat() - tile.width / 2f
                    val y = centre + reach * sin(radians).toFloat() - tile.height / 2f
                    tile.place(x.roundToInt(), y.roundToInt())
                }
                check.place((centre - check.width / 2f).roundToInt(), (centre - check.height / 2f).roundToInt())
            }
        } else {
            val columns = if (tileMeasurables.all { it.minIntrinsicWidth(Constraints.Infinity) <= side / 2 }) 2 else 1
            val cellWidth = side / columns
            val tiles = tileMeasurables.map { it.measure(Constraints(maxWidth = cellWidth)) }
            val gap = gridGap.roundToPx()
            val rows = tiles.chunked(columns)
            val rowHeights = rows.map { row -> row.maxOf { it.height } }
            val gridHeight = rowHeights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
            val height = max(gridHeight, check.height)
            layout(side, height) {
                val centreX = side / 2f
                val centreY = height / 2f
                var top = (height - gridHeight) / 2
                rows.forEachIndexed { rowIndex, row ->
                    row.forEachIndexed { column, tile ->
                        val homeX = column * cellWidth + (cellWidth - tile.width) / 2f
                        val homeY = top + (rowHeights[rowIndex] - tile.height) / 2f
                        val x = homeX + (centreX - tile.width / 2f - homeX) * gather
                        val y = homeY + (centreY - tile.height / 2f - homeY) * gather
                        tile.place(x.roundToInt(), y.roundToInt())
                    }
                    top += rowHeights[rowIndex] + gap
                }
                check.place((centreX - check.width / 2f).roundToInt(), (centreY - check.height / 2f).roundToInt())
            }
        }
    }
}

private const val Sqrt2 = 1.4142135f

@Composable
private fun EmojiTile(
    emoji: NearbyEmojiCode.Emoji,
    glyphStyle: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.widthIn(min = EmojiSize),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = emoji.glyph, style = glyphStyle, textAlign = TextAlign.Center, maxLines = 1)
        Text(
            text = emoji.label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The check the emojis gather into: the payment status screen's success
 * check, drawn in ink rather than the payment green since nothing has been
 * paid yet, entering as it does there (fade and a [successGrowSpec] grow from
 * 0.9, one bounce, blur to sharp). Reduced motion keeps the fade alone. Its box holds
 * the glyph's size whether or not it shows, so the layout never moves.
 */
@Composable
private fun MatchedCheck(
    visibleState: MutableTransitionState<Boolean>,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(MatchedCheckSize), contentAlignment = Alignment.Center) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = if (reducedMotion) {
                fadeIn(tween(CashuMotion.StatusFadeInMs))
            } else {
                fadeIn(tween(CashuMotion.StatusFadeInMs)) + scaleIn(
                    animationSpec = successGrowSpec(),
                    initialScale = 0.9f,
                )
            },
            exit = fadeOut(tween(CashuMotion.StatusFadeOutMs)),
            label = "nearby-matched-check",
        ) {
            val bounce = rememberBounceScale(trigger = Unit, bounceOnEntry = !visibleState.isIdle)
            // Previews and screenshots never run the blur's clock, so they
            // draw the check at rest: sharp, as a phone shows it once landed.
            val still = LocalInspectionMode.current
            PaymentSuccessGlyph(
                contentDescription = BitchatCopy.Matched,
                // Ink, not the payment green: nothing has been paid yet.
                ink = true,
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = bounce.value
                        scaleY = bounce.value
                    }
                    .then(if (still) Modifier else Modifier.materializeBlur()),
            )
        }
    }
}

/**
 * The payer's "Check the emojis" face inside the Nearby sheet, the first time
 * this phone pays [request]: the four emojis, "{name} should show the same
 * four.", and the decision. "They match" gathers the emojis into the check,
 * then [onMatch] remembers the receiver and moves on to the amount; "They
 * don't match" ([onStop]) ends the session with nothing sent or saved. A
 * phone that borrows a saved receiver's name gets the caution line above.
 */
@Composable
internal fun BitchatVerifyFace(
    request: NearbyPaymentRequest,
    code: List<Int>,
    onMatch: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    initiallyMatched: Boolean = false,
) {
    var matched by remember(code) { mutableStateOf(initiallyMatched) }
    val reducedMotion = rememberReducedMotion()
    val still = LocalInspectionMode.current
    val currentOnMatch by rememberUpdatedState(onMatch)
    LaunchedEffect(matched) {
        if (!matched || still) return@LaunchedEffect
        delay(if (reducedMotion) PayerReducedHoldMs else PayerGatherHoldMs)
        currentOnMatch()
    }
    val impersonated = BitchatPresentation.impersonatedName(request.trustState)
    // Once matched, as on the receiver's face: the title reads "Matched" and
    // the caution, the prompt and both buttons fade out in place, so nothing
    // moves before the pay step takes the sheet.
    val promptAlpha by animateFloatAsState(if (matched) 0f else 1f, quietSpec(), label = "nearby-payer-prompt")
    Column(modifier = modifier.fillMaxSize().testTag("bitchatVerify")) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(CashuTheme.spacing.snug))
            AnimatedContent(targetState = matched, transitionSpec = { quietFade() }, label = "nearby-payer-title") { done ->
                CheckTitle(text = if (done) BitchatCopy.Matched else BitchatCopy.CheckTitle)
            }
            impersonated?.let { saved ->
                // Answered once matched: it fades with the prompt, keeping its
                // place so nothing moves (iOS lets it go the same way).
                CautionLine(
                    text = BitchatCopy.notTheSaved(saved),
                    modifier = Modifier
                        .padding(top = CashuTheme.spacing.snug)
                        .graphicsLayer { alpha = promptAlpha }
                        .then(if (matched) Modifier.clearAndSetSemantics { } else Modifier),
                )
            }
            Spacer(Modifier.height(CashuTheme.spacing.default))
            NearbyEmojiOrbit(code = code, matched = matched)
            Spacer(Modifier.height(CashuTheme.spacing.default))
            Text(
                text = BitchatCopy.checkPayer(request.displayName),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .graphicsLayer { alpha = promptAlpha }
                    .then(if (matched) Modifier.clearAndSetSemantics { } else Modifier),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.comfortable)
                .graphicsLayer { alpha = promptAlpha }
                .then(if (matched) Modifier.clearAndSetSemantics { } else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            PrimaryButton(
                text = BitchatCopy.TheyMatch,
                onClick = { matched = true },
                enabled = !matched,
                modifier = Modifier.fillMaxWidth().testTag("bitchatTheyMatch"),
            )
            GhostButton(
                text = BitchatCopy.TheyDontMatch,
                onClick = onStop,
                context = TextButtonContext.Screen,
                enabled = !matched,
                modifier = Modifier.testTag("bitchatTheyDontMatch"),
            )
        }
    }
}

@Composable
private fun CheckTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = modifier.semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
        },
    )
}

/**
 * The receiver's side of the check, over its Cashu Request: the same four
 * emojis while the payer compares them. Only the payer decides a match; this
 * phone can only stop. Once matched it reads "Matched" as the emojis gather.
 */
@Composable
internal fun BitchatReceiveVerifyContent(
    senderName: String?,
    code: List<Int>,
    matched: Boolean,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val promptAlpha by animateFloatAsState(if (matched) 0f else 1f, quietSpec(), label = "nearby-verify-prompt")
    Column(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag("bitchatReceiveVerify"),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(top = CashuTheme.spacing.page, bottom = CashuTheme.spacing.section),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(targetState = matched, transitionSpec = { quietFade() }, label = "nearby-verify-title") { done ->
                CheckTitle(text = if (done) BitchatCopy.Matched else BitchatCopy.CheckTitle)
            }
            Spacer(Modifier.height(CashuTheme.spacing.section))
            NearbyEmojiOrbit(code = code, matched = matched)
            Spacer(Modifier.height(CashuTheme.spacing.default))
            Text(
                text = BitchatCopy.checkReceiver(senderName),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .graphicsLayer { alpha = promptAlpha }
                    .then(if (matched) Modifier.clearAndSetSemantics { } else Modifier),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = CashuTheme.spacing.comfortable)
                .graphicsLayer { alpha = promptAlpha }
                .then(if (matched) Modifier.clearAndSetSemantics { } else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            GhostButton(
                text = BitchatCopy.TheyDontMatch,
                onClick = onStop,
                context = TextButtonContext.Screen,
                enabled = !matched,
                modifier = Modifier.testTag("bitchatReceiveTheyDontMatch"),
            )
        }
    }
}

/** What the receiver's check overlay is showing; outlives the phase so "Matched" can linger. */
private data class ShownCheck(val code: List<Int>, val senderName: String?, val matched: Boolean)

/**
 * Raises [BitchatReceiveVerifyContent] over the Cashu Request while a payer
 * that has not remembered this phone compares the emojis, and holds "Matched"
 * for a moment once they confirm. A Dialog window, like the receive overlay,
 * so it stands above an activity sheet as well as a page. Back counts as
 * "They don't match".
 */
@Composable
fun BitchatReceiveVerifyOverlay(coordinator: BitchatPaymentCoordinator) {
    val state by coordinator.receiveState.collectAsState()
    var shown by remember { mutableStateOf<ShownCheck?>(null) }
    val code = state.emojiCode
    LaunchedEffect(state.phase, state.matched, code, state.senderNickname) {
        val current = shown
        when {
            state.phase == BitchatReceivePhase.Verifying && code != null ->
                shown = ShownCheck(code, state.senderNickname, matched = false)
            state.phase == BitchatReceivePhase.Connected && state.matched && current != null && !current.matched -> {
                shown = current.copy(matched = true)
                delay(ReceiverMatchedHoldMs)
                shown = null
            }
            state.phase == BitchatReceivePhase.Connected && state.matched && current?.matched == true -> Unit
            else -> shown = null
        }
    }
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = shown != null
    val last = rememberLastNonNull(shown)
    if (last == null || !(transitionState.currentState || transitionState.targetState)) return
    Dialog(
        onDismissRequest = { if (shown?.matched == false) coordinator.stopReceiveEmojiCheck() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        // Once it starts to leave, touches belong to the request underneath.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val leaving = !transitionState.targetState
        DisposableEffect(window, leaving) {
            val passThrough = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            if (leaving) window?.addFlags(passThrough) else window?.clearFlags(passThrough)
            onDispose { }
        }
        AnimatedVisibility(visibleState = transitionState, enter = fadeIn(quietSpec()), exit = fadeOut(quietSpec())) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                BitchatReceiveVerifyContent(
                    senderName = last.senderName,
                    code = last.code,
                    matched = last.matched,
                    onStop = coordinator::stopReceiveEmojiCheck,
                )
            }
        }
    }
}
