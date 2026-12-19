package com.cashu.me.ui.bitchat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where each ring sits, as a fraction of the radar's radius (inner, outer). */
private val RingFractions = floatArrayOf(0.5f, 0.9f)

private val RadarMaxWidth = 320.dp
/** You, at the centre, as the monogram of your name. */
private val CentreAvatarSize = 44.dp
/** Other phones: larger than a row's avatar, with the name under it. */
private val NodeAvatarSize = 52.dp
private val NodeLabelMaxWidth = 96.dp
/**
 * Past this many phones the radar drops the names and draws smaller
 * monograms, so a busy room stays legible; the rows below carry every name.
 */
private const val NamedNodeLimit = 4
private val CrowdedNodeAvatarSize = 40.dp
/**
 * The names on the radar stop growing here. They repeat the rows below in
 * full and TalkBack hears the radar as a count, so capping them keeps large
 * text from stacking names on top of each other without hiding anything.
 */
private const val NodeLabelMaxFontScale = 1.3f

/** How far behind the sweep's edge a phone is still glowing, in degrees. */
private const val PulseTrailDegrees = 70f
private const val PulseScale = 0.1f
/** Where previews and screenshots catch the sweep: just past one o'clock. */
private const val StillSweepDegrees = 300f

/**
 * The picture above what was found: two hairline rings around you (your
 * monogram at the centre), and a monogram with its name for each phone
 * asking to be paid, nearer the centre when its signal is strong. Each angle
 * is a pure function of the peer, so a refresh never moves a phone. A slow
 * sweep turns once every [CashuMotion.NearbySweepMs], and each phone pulses
 * softly as it passes; reduced motion hides both.
 *
 * It is decoration: the card or rows below carry names, amounts and taps,
 * so TalkBack hears the radar once, as a count.
 */
@Composable
internal fun BitchatNearbyRadar(
    requests: List<NearbyPaymentRequest>,
    modifier: Modifier = Modifier,
    localName: String = "",
    scanning: Boolean = true,
) {
    val reducedMotion = rememberReducedMotion()
    val still = LocalInspectionMode.current
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val placements = remember(requests) { BitchatPresentation.radarPlacements(requests) }
    val byId = remember(requests) { requests.associateBy { it.requestId } }
    val summary = BitchatCopy.radarSummary(requests.size)
    val sweeping = scanning && !reducedMotion

    // Degrees clockwise from three o'clock, the way the placements and the
    // gradient both measure. Read only while drawing and placing, so the
    // turn never recomposes anything.
    val sweep = remember { mutableFloatStateOf(StillSweepDegrees) }
    LaunchedEffect(sweeping, still) {
        if (!sweeping || still) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (isActive) {
            withFrameMillis { now ->
                sweep.floatValue = (StillSweepDegrees + (now - start) * 360f / CashuMotion.NearbySweepMs) % 360f
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = RadarMaxWidth)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clearAndSetSemantics { contentDescription = summary },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = min(size.width, size.height) / 2f
            val outer = radius * RingFractions.last()
            if (sweeping) {
                val edge = sweep.floatValue
                rotate(edge) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            0f to Color.Transparent,
                            0.78f to Color.Transparent,
                            1f to ink.copy(alpha = 0.12f),
                            center = center,
                        ),
                        radius = outer,
                    )
                    drawLine(
                        color = ink.copy(alpha = 0.22f),
                        start = center,
                        end = Offset(center.x + outer, center.y),
                        strokeWidth = Stroke.HairlineWidth,
                    )
                }
            }
            RingFractions.forEach { fraction ->
                drawCircle(color = ringColor, radius = radius * fraction, style = Stroke(Stroke.HairlineWidth))
            }
        }

        NameMonogram(name = localName.ifBlank { " " }, size = CentreAvatarSize)

        RadarNodeLayer(
            placements = placements,
            byId = byId,
            reducedMotion = reducedMotion,
            pulse = { placement ->
                if (!sweeping) {
                    0f
                } else {
                    // How far the sweep has gone past this phone, clockwise.
                    val behind = ((sweep.floatValue - placement.angleDegrees) % 360f + 360f) % 360f
                    (1f - behind / PulseTrailDegrees).coerceIn(0f, 1f)
                }
            },
        )
    }
}

@Composable
private fun RadarNodeLayer(
    placements: List<RadarPlacement>,
    byId: Map<String, NearbyPaymentRequest>,
    reducedMotion: Boolean,
    pulse: (RadarPlacement) -> Float,
) {
    // Positions are unit vectors scaled by ring, so they hold across sizes and
    // spring to the other ring when a receiver's signal changes.
    val positions = remember { mutableMapOf<String, Animatable<Offset, AnimationVector2D>>() }
    val shown = placements.filter { byId.containsKey(it.requestId) }
    // Receivers already there when the radar opens are simply there; only
    // later arrivals fade in.
    val presentAtOpen = remember { byId.keys.toSet() }
    val crowded = shown.size > NamedNodeLimit

    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            shown.forEach { placement ->
                val request = byId.getValue(placement.requestId)
                key(placement.requestId) {
                    val target = placement.unitOffset()
                    val position = remember { Animatable(target, Offset.VectorConverter) }
                    positions[placement.requestId] = position
                    DisposableEffect(placement.requestId) {
                        onDispose { positions.remove(placement.requestId) }
                    }
                    LaunchedEffect(target, reducedMotion) {
                        if (reducedMotion) {
                            position.snapTo(target)
                        } else {
                            position.animateTo(
                                target,
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                            )
                        }
                    }
                    RadarNode(
                        name = request.displayName,
                        crowded = crowded,
                        arrivesAtOnce = reducedMotion || placement.requestId in presentAtOpen,
                        pulse = { pulse(placement) },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        layout(width, height) {
            val radius = min(width, height) / 2f
            placeables.forEachIndexed { index, placeable ->
                val placement = shown.getOrNull(index) ?: return@forEachIndexed
                val unit = positions[placement.requestId]?.value ?: placement.unitOffset()
                val x = (width / 2f + unit.x * radius - placeable.width / 2f).roundToInt()
                val y = (height / 2f + unit.y * radius - placeable.height / 2f).roundToInt()
                placeable.place(
                    x.coerceIn(0, (width - placeable.width).coerceAtLeast(0)),
                    y.coerceIn(0, (height - placeable.height).coerceAtLeast(0)),
                )
            }
        }
    }
}

private fun RadarPlacement.unitOffset(): Offset {
    val radians = Math.toRadians(angleDegrees.toDouble())
    val fraction = RingFractions[ring.coerceIn(0, RingFractions.lastIndex)]
    return Offset((cos(radians) * fraction).toFloat(), (sin(radians) * fraction).toFloat())
}

/**
 * A phone on the radar: its monogram with its name under it (just the smaller
 * monogram when [crowded]), arriving with a fade and a small grow on a spring,
 * and swelling a little as the sweep passes.
 */
@Composable
private fun RadarNode(name: String, crowded: Boolean, arrivesAtOnce: Boolean, pulse: () -> Float) {
    val appear = remember { Animatable(if (arrivesAtOnce) 1f else 0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.graphicsLayer {
            alpha = appear.value
            val scale = 0.92f + 0.08f * appear.value
            scaleX = scale
            scaleY = scale
        },
    ) {
        NameMonogram(
            name = name,
            size = if (crowded) CrowdedNodeAvatarSize else NodeAvatarSize,
            modifier = Modifier.graphicsLayer {
                val swell = 1f + PulseScale * pulse()
                scaleX = swell
                scaleY = swell
            },
        )
        if (!crowded) {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(NodeLabelMaxFontScale)),
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = NodeLabelMaxWidth).padding(top = CashuTheme.spacing.micro),
                )
            }
        }
    }
}
