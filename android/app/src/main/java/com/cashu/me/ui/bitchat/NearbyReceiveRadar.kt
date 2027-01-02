package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.lineWithAction
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** The size the rings are drawn at; they are shown at the line's height and scaled. */
private val DrawnSize = 84.dp

/** The rings, as fractions of the picture's width. */
private val RingFractions = floatArrayOf(0.5f, 0.95f)
private val RingWidth = 0.75.dp
private const val RingAlphaOff = 0.16f
private const val RingAlphaLive = 0.26f

/** You: the pay radar's 12 dp ink dot over a 28 dp halo of the same ink. */
private val YouDotSize = 12.dp
private val YouHaloSize = 28.dp
private const val YouHaloAlpha = 0.12f

/** You, while payers can't see this phone. */
private const val YouOffAlpha = 0.45f

/** Each ring leaving you: from 10 dp out to the outer ring over 2.6 s, two half a period apart. */
private const val PulsePeriodMs = 2600
private val PulseStart = 10.dp
private const val PulsePeak = 0.55f

/** Each ring fades in over this share of its run, so it grows out of you. */
private const val PulseFadeIn = 0.08f

/** The payer, up and to the right on the outer ring, on a ground of the page's colour. */
private const val PayerDegrees = -35f
private val PayerDotSize = 8.dp
private val PayerGroundSize = 14.dp

/** How the rings look. */
internal enum class NearbyRingsFace { Off, Visible, Connected }

/**
 * Nearby on the Cashu Request page, under the QR: one line saying whether
 * payers can see this phone, with the pay screen's radar before it at the
 * line's height (two hairline rings with you at the centre), so the QR keeps
 * its full size. Visible, a ring leaves you every 1.3 s; once a payer connects
 * they show as a dot on the outer ring, as the pay radar shows them, and their
 * name takes the line.
 *
 * The rings and the line are one button whenever a tap has something to do:
 * while you are visible it opens your name to edit, underlined so it reads as
 * yours to change; while Bluetooth needs permission or is off (or Location, on
 * older Android), with the rings dim and still, it fixes that ("Nearby is off.
 * Allow Bluetooth"). While a payer is connected the name can't change under
 * them, so it does nothing. The face changes in place, so the page never
 * jumps. iOS draws the same (`NearbyReceiveRadar`).
 */
@Composable
internal fun NearbyReceiveRadar(
    look: NearbyReceiveLook,
    name: String,
    connectedLine: String?,
    actions: NearbyReceiveActions,
    modifier: Modifier = Modifier,
) {
    val off = look != NearbyReceiveLook.Visible
    val face = when {
        off -> NearbyRingsFace.Off
        connectedLine != null -> NearbyRingsFace.Connected
        else -> NearbyRingsFace.Visible
    }
    val actionLabel = when (look) {
        NearbyReceiveLook.BluetoothOff -> BitchatCopy.TurnOnBluetoothValue
        NearbyReceiveLook.LocationOff -> BitchatCopy.TurnOnLocationValue
        else -> BitchatCopy.AllowBluetoothValue
    }
    val actionHint = when (look) {
        NearbyReceiveLook.BluetoothOff -> BitchatCopy.TurnOnBluetooth
        NearbyReceiveLook.LocationOff -> BitchatCopy.TurnOnLocation
        else -> BitchatCopy.AllowBluetooth
    }
    val onFix = when (look) {
        NearbyReceiveLook.NeedsPermission -> actions.onEnableBluetooth
        else -> actions.onOpenBluetoothSettings
    }
    val line: AnnotatedString = when {
        off -> lineWithAction(BitchatCopy.NearbyOff, actionLabel)
        connectedLine != null -> AnnotatedString(connectedLine)
        else -> lineWithAction(BitchatCopy.VisibleNearbyAs, name)
    }
    val lineStyle = MaterialTheme.typography.bodyMedium
    // The rings are the line's height, growing with the text.
    val ringsSize = with(LocalDensity.current) { lineStyle.lineHeight.toDp() }
    val lineText: @Composable () -> Unit = {
        AnimatedContent(
            targetState = line,
            // The old words are gone before the new ones can be read over them.
            transitionSpec = { fadeThrough() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
            label = "nearby-radar-line",
        ) { text ->
            Text(
                text = text,
                style = lineStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // The app's text swaps blur as they go and come, so the two lines read as one.
                modifier = morphBlur(exitSpec = tween(CashuMotion.SharedAxisOutMs)).then(
                    if (connectedLine != null) Modifier.testTag("bitchatReceiveConnected") else Modifier,
                ),
            )
        }
    }
    val tap = when (face) {
        NearbyRingsFace.Off -> Modifier
            .testTag("bitchatNearbySetup")
            .clickable(onClickLabel = actionHint, role = Role.Button, onClick = onFix)
        NearbyRingsFace.Visible -> Modifier
            .testTag("bitchatEditName")
            .clickable(onClickLabel = BitchatCopy.Edit, role = Role.Button, onClick = actions.onEditName)
        NearbyRingsFace.Connected -> Modifier.testTag("bitchatReceiveIndicator")
    }
    Box(
        modifier = modifier.fillMaxWidth().padding(bottom = CashuTheme.spacing.micro),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .then(tap)
                .then(
                    if (off) Modifier else Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                )
                .padding(horizontal = CashuTheme.spacing.snug),
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NearbyReceiveRings(face = face, modifier = Modifier.size(ringsSize))
            lineText()
        }
    }
}

/**
 * The receive side's radar: the pay radar's two hairline rings, small, with
 * you as its ink dot at the centre. Off, the rings and you are dim and still.
 * Visible, a ring of ink leaves you and fades every 1.3 s (two rings, each
 * taking 2.6 s, half a period apart): the pay radar sweeps because the payer
 * is looking, these rings go out because you are being found. Connected, the
 * rings rest and the payer shows as a dot on the outer ring: movement is for
 * looking, stillness for found. Reduced motion keeps every face and drops the
 * rings that leave you.
 */
@Composable
internal fun NearbyReceiveRings(face: NearbyRingsFace, modifier: Modifier = Modifier) {
    val still = rememberReducedMotion() || LocalInspectionMode.current
    val fade = tween<Float>(CashuMotion.StatusFadeInMs)
    val on by animateFloatAsState(if (face == NearbyRingsFace.Off) 0f else 1f, fade, label = "nearby-rings-on")
    val pulseStrength by animateFloatAsState(if (face == NearbyRingsFace.Visible) 1f else 0f, fade, label = "nearby-rings-pulse")
    val payer by animateFloatAsState(if (face == NearbyRingsFace.Connected) 1f else 0f, fade, label = "nearby-rings-payer")
    // The loop runs only while the rings show, fading out included. The
    // pulses count from the moment you turn visible, so the first ring leaves
    // you then and the second follows half a period later.
    val pulseMillis: State<Long>? = if (!still && pulseStrength > 0f) {
        produceState(0L) {
            var start = -1L
            while (true) {
                withInfiniteAnimationFrameMillis { now ->
                    if (start < 0) start = now
                    value = now - start
                }
            }
        }
    } else {
        null
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val ground = MaterialTheme.colorScheme.background

    Canvas(modifier = modifier) {
        val c = center
        val width = size.minDimension
        // The drawing at 84 dp, scaled to this size; the dots keep a floor so
        // they still read at a line's height, and your halo stays inside the
        // inner ring.
        val scale = width / DrawnSize.toPx()
        val youDot = maxOf(5.dp.toPx(), YouDotSize.toPx() * scale)
        val youHalo = minOf(maxOf(10.dp.toPx(), YouHaloSize.toPx() * scale), width * RingFractions.first() - 1.5.dp.toPx())
        // Smaller than you at every size, as on the pay radar's own scale.
        val payerDot = maxOf(4.dp.toPx(), PayerDotSize.toPx() * scale)
        val payerGround = maxOf(7.dp.toPx(), PayerGroundSize.toPx() * scale)
        val outer = width * RingFractions.last() / 2f
        val ringAlpha = RingAlphaOff + (RingAlphaLive - RingAlphaOff) * on
        val hairline = Stroke(RingWidth.toPx())
        for (fraction in RingFractions) {
            drawCircle(ink.copy(alpha = ringAlpha), radius = width * fraction / 2f, center = c, style = hairline)
        }
        pulseMillis?.value?.let { millis ->
            val start = PulseStart.toPx() * scale
            val laps = millis / PulsePeriodMs.toFloat()
            for (index in 0 until 2) {
                val run = laps - index * 0.5f
                if (run < 0f) continue
                val p = run % 1f
                drawCircle(
                    ink.copy(alpha = pulseAlpha(p) * pulseStrength),
                    radius = start + (outer - start) * pulseReach(p),
                    center = c,
                    style = Stroke(1.dp.toPx()),
                )
            }
        }
        drawCircle(ink.copy(alpha = YouHaloAlpha * (0.4f + 0.6f * on)), radius = youHalo / 2f, center = c)
        drawCircle(ink.copy(alpha = YouOffAlpha + (1f - YouOffAlpha) * on), radius = youDot / 2f, center = c)
        if (payer > 0f) {
            val radians = Math.toRadians(PayerDegrees.toDouble())
            val at = Offset(c.x + cos(radians).toFloat() * outer, c.y + sin(radians).toFloat() * outer)
            drawCircle(ground.copy(alpha = payer), radius = payerGround / 2f, center = at)
            drawCircle(ink.copy(alpha = payer), radius = payerDot / 2f, center = at)
        }
    }
}

/** A ring's strength at [phase]: it fades in over the first 8% and is mostly gone by the time it slows. */
internal fun pulseAlpha(phase: Float): Float {
    val rise = (phase / PulseFadeIn).coerceIn(0f, 1f)
    val fadeIn = rise * rise * (3f - 2f * rise)
    return PulsePeak * fadeIn * (1f - phase) * (1f - phase)
}

/** How far out a ring is at [phase]: a cubic ease-out. */
internal fun pulseReach(phase: Float): Float = 1f - (1f - phase).pow(3)
