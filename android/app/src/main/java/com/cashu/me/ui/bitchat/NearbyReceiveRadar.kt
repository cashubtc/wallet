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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

private val FieldHeight = 84.dp
private val AvatarSize = 44.dp

/** The page's ring around you, so the dots stop short of the monogram. */
private val AvatarRing = 4.dp

/** You, while payers can't see this phone. */
private const val OffAvatarAlpha = 0.45f

private val DotSpacing = 11.dp
private val DotRadius = 1.3.dp

/** Dot ink when off, and when payers can see this phone. */
private const val OffDotAlpha = 0.2f
private const val LiveDotAlpha = 0.4f

/** Each ring: from 20 dp out by 180 dp, its light 22 dp either side. */
private const val RingPeriodMs = 2600
private val RingStart = 20.dp
private val RingTravel = 180.dp
private val RingBand = 22.dp
private const val RingPeak = 0.9f

/** How the dots behind you look. */
internal enum class NearbyDotFieldFace { Off, Ripples, Still }

/**
 * Nearby on the Cashu Request page, under the QR: a field of dots with you at
 * the centre, and one line under it saying whether payers can see this phone.
 * Visible, rings of light spread out from you every 1.3 s; once a payer
 * connects the field holds still and their name takes the line. While
 * Bluetooth needs permission or is off (or Location, on older Android) the
 * field is still and dim, and the field and the line are one button that
 * fixes it ("Nearby is off. Allow Bluetooth"). The face changes in place, so
 * the page never jumps. iOS draws the same (`NearbyReceiveRadar`).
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
        off -> NearbyDotFieldFace.Off
        connectedLine != null -> NearbyDotFieldFace.Still
        else -> NearbyDotFieldFace.Ripples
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
    val avatarAlpha by animateFloatAsState(
        targetValue = if (off) OffAvatarAlpha else 1f,
        animationSpec = tween(CashuMotion.StatusFadeInMs),
        label = "nearby-radar-avatar",
    )

    Column(
        modifier = modifier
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
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(FieldHeight),
            contentAlignment = Alignment.Center,
        ) {
            NearbyDotField(face = face, modifier = Modifier.matchParentSize())
            Box(
                modifier = Modifier
                    .graphicsLayer { alpha = avatarAlpha }
                    .background(MaterialTheme.colorScheme.background, CircleShape)
                    .padding(AvatarRing),
            ) {
                NameMonogram(name = name, size = AvatarSize)
            }
        }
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
                modifier = if (connectedLine != null) Modifier.testTag("bitchatReceiveConnected") else Modifier,
            )
        }
    }
}

/**
 * The radar's off face on its own, dim and still, with [icon] at the centre
 * (radio waves, struck through once Bluetooth is off): the Nearby setup
 * face's picture, so the payer's sheet asks for Bluetooth with the same field
 * the Cashu Request shows. [ringColor] is the ground the sheet is drawn on,
 * so the dots stop short of the glyph. iOS draws the same.
 */
@Composable
internal fun NearbyOffField(icon: ImageVector, ringColor: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(FieldHeight)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        NearbyDotField(face = NearbyDotFieldFace.Off, modifier = Modifier.matchParentSize())
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(ringColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

/**
 * The dots behind you, 11 dp apart, fading out towards the field's edges.
 * Off, they are dim and still. Visible, two rings of full ink spread from the
 * centre and fade, each taking 2.6 s, half a period apart. Connected, they
 * hold still at the visible strength. Reduced motion keeps the visible
 * strength and drops the rings.
 */
@Composable
internal fun NearbyDotField(face: NearbyDotFieldFace, modifier: Modifier = Modifier) {
    val ripples = face == NearbyDotFieldFace.Ripples && !rememberReducedMotion() && !LocalInspectionMode.current
    val phase: State<Float>? = if (ripples) {
        val transition = rememberInfiniteTransition(label = "nearby-radar-rings")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            // A loop period, not a curve: each ring eases out as it spreads.
            animationSpec = infiniteRepeatable(tween(RingPeriodMs, easing = LinearEasing), RepeatMode.Restart),
            label = "nearby-radar-phase",
        )
    } else {
        null
    }
    val base by animateFloatAsState(
        targetValue = if (face == NearbyDotFieldFace.Off) OffDotAlpha else LiveDotAlpha,
        animationSpec = tween(CashuMotion.StatusFadeInMs),
        label = "nearby-radar-dots",
    )
    val ink = MaterialTheme.colorScheme.onSurface
    val rings = remember { FloatArray(4) }

    Canvas(modifier = modifier) {
        val spacing = DotSpacing.toPx()
        val radius = DotRadius.toPx()
        val columns = (size.width / spacing).toInt()
        val rows = (size.height / spacing).toInt()
        if (columns <= 0 || rows <= 0) return@Canvas
        val originX = (size.width - (columns - 1) * spacing) / 2
        val originY = (size.height - (rows - 1) * spacing) / 2
        val cx = size.width / 2
        val cy = size.height / 2
        // Two rings, half a period apart: radius and strength for each.
        val now = phase?.value
        var ringCount = 0
        if (now != null) {
            for (index in 0 until 2) {
                val p = (now + index * 0.5f) % 1f
                val eased = 1f - (1f - p).pow(4)
                rings[index * 2] = RingStart.toPx() + RingTravel.toPx() * eased
                rings[index * 2 + 1] = RingPeak * (1f - eased)
            }
            ringCount = 2
        }
        val band = RingBand.toPx()
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val x = originX + column * spacing
                val y = originY + row * spacing
                val dx = x - cx
                val dy = y - cy
                // Full strength in the middle, gone by the field's edge.
                val reach = sqrt((dx / (size.width * 0.6f)).pow(2) + (dy / (size.height * 0.7f)).pow(2))
                val edgeFade = if (reach < 0.3f) 1f else (1f - (reach - 0.3f) / 0.7f).coerceAtLeast(0f)
                var alpha = base * edgeFade
                val distance = sqrt(dx * dx + dy * dy)
                for (i in 0 until ringCount) {
                    val light = (1f - abs(distance - rings[i * 2]) / band).coerceAtLeast(0f)
                    alpha += (1f - alpha) * light * rings[i * 2 + 1]
                }
                if (alpha <= 0.01f) continue
                drawCircle(color = ink.copy(alpha = alpha.coerceIn(0f, 1f)), radius = radius, center = Offset(x, y))
            }
        }
    }
}
