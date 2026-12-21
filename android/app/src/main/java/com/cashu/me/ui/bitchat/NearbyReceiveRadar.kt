package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

private val FieldHeight = 84.dp

/**
 * On a short screen the rings shrink to this and sit before the line, so the
 * request's rows still clear Copy and New Request (iOS does the same on an
 * iPhone SE).
 */
private val InlineSize = 22.dp

/** Below this window height the rings go inline. */
private val InlineBelowWindowHeight = 740.dp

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
private const val PingPeriodMs = 1600
private val PingReach = 28.dp
private const val PingPeak = 0.35f

/** How the rings look. */
internal enum class NearbyRingsFace { Off, Visible, Connected }

/**
 * Nearby on the Cashu Request page, under the QR: the pay screen's radar,
 * small (two hairline rings with you at the centre), and one line under it
 * saying whether payers can see this phone. Visible, a ring leaves you every
 * 1.3 s; once a payer connects they show as a dot on the outer ring, as the pay
 * radar shows them, and their name takes the line. While Bluetooth needs
 * permission or is off (or Location, on older Android) the rings are dim and
 * still, and the picture and the line are one button that fixes it ("Nearby
 * is off. Allow Bluetooth"). The face changes in place, so the page never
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
    val ink = MaterialTheme.colorScheme.onSurface
    val line: AnnotatedString = when {
        off -> buildAnnotatedString {
            append(BitchatCopy.NearbyOff)
            append(" ")
            withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)) {
                append(actionLabel)
            }
        }
        connectedLine != null -> AnnotatedString(connectedLine)
        else -> buildAnnotatedString {
            append(BitchatCopy.VisibleNearbyAs)
            append(" ")
            withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold)) { append(name) }
        }
    }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val inline = windowHeight > 0.dp && windowHeight < InlineBelowWindowHeight
    val lineText: @Composable () -> Unit = {
        AnimatedContent(
            targetState = line,
            transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
            label = "nearby-radar-line",
        ) { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                // The app's text swaps blur through the crossfade, so the two lines read as one.
                modifier = morphBlur().then(
                    if (connectedLine != null) Modifier.testTag("bitchatReceiveConnected") else Modifier,
                ),
            )
        }
    }
    val holder = modifier
        .fillMaxWidth()
        .then(
                if (off) {
                    Modifier
                        .clickable(onClickLabel = actionHint, role = Role.Button, onClick = onFix)
                        .testTag("bitchatNearbySetup")
                } else {
                    Modifier
                        .testTag("bitchatReceiveIndicator")
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                },
            )
    if (inline) {
        Row(
            modifier = holder.padding(bottom = CashuTheme.spacing.micro),
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NearbyReceiveRings(face = face, modifier = Modifier.size(InlineSize))
            lineText()
        }
    } else {
        Column(
            modifier = holder.padding(bottom = CashuTheme.spacing.default),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            NearbyReceiveRings(face = face, modifier = Modifier.size(FieldHeight))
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
 * rings rest and the payer shows as a dot on the outer ring with a slow ping.
 * Reduced motion keeps every face and drops the rings and the ping.
 */
@Composable
internal fun NearbyReceiveRings(face: NearbyRingsFace, modifier: Modifier = Modifier) {
    val still = rememberReducedMotion() || LocalInspectionMode.current
    val fade = tween<Float>(CashuMotion.StatusFadeInMs)
    val on by animateFloatAsState(if (face == NearbyRingsFace.Off) 0f else 1f, fade, label = "nearby-rings-on")
    val pulseStrength by animateFloatAsState(if (face == NearbyRingsFace.Visible) 1f else 0f, fade, label = "nearby-rings-pulse")
    val payer by animateFloatAsState(if (face == NearbyRingsFace.Connected) 1f else 0f, fade, label = "nearby-rings-payer")
    // Each loop runs only while its part shows, fading out included. The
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
    val pingPhase: State<Float>? = if (!still && payer > 0f) {
        rememberInfiniteTransition(label = "nearby-rings-ping").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(PingPeriodMs, easing = LinearEasing), RepeatMode.Restart),
            label = "nearby-rings-ping-phase",
        )
    } else {
        null
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val ground = MaterialTheme.colorScheme.background

    Canvas(modifier = modifier) {
        val c = center
        val width = size.minDimension
        // The drawing at 84 dp, scaled to this size; the dots keep a floor so
        // the small inline form still reads.
        val scale = width / FieldHeight.toPx()
        val youDot = maxOf(5.dp.toPx(), YouDotSize.toPx() * scale)
        val youHalo = maxOf(10.dp.toPx(), YouHaloSize.toPx() * scale)
        val payerDot = maxOf(5.dp.toPx(), PayerDotSize.toPx() * scale)
        val payerGround = maxOf(8.dp.toPx(), PayerGroundSize.toPx() * scale)
        val pingReach = maxOf(14.dp.toPx(), PingReach.toPx() * scale)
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
            val dot = payerDot
            pingPhase?.value?.let { p ->
                val eased = 1f - (1f - p).pow(4)
                drawCircle(
                    ink.copy(alpha = PingPeak * (1f - p) * payer),
                    radius = (dot + (pingReach - dot) * eased) / 2f,
                    center = at,
                    style = Stroke(1.dp.toPx()),
                )
            }
            drawCircle(ground.copy(alpha = payer), radius = payerGround / 2f, center = at)
            drawCircle(ink.copy(alpha = payer), radius = dot / 2f, center = at)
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
