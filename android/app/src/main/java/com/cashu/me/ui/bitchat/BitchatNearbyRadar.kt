package com.cashu.me.ui.bitchat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.components.RowAvatarSize
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where each ring sits, as a fraction of the radar's radius (inner, outer). */
private val RingFractions = floatArrayOf(0.5f, 0.9f)

private val RadarMaxWidth = 280.dp
private val CentreDotSize = 12.dp

/**
 * The picture above the Nearby list: two hairline rings around you, and a
 * monogram for each phone asking to be paid, nearer the centre when its
 * signal is strong. Each angle is a pure function of the peer, so a refresh
 * never moves a dot. While scanning, one quiet pulse leaves the centre every
 * [CashuMotion.WaitingPulseMs]; under reduced motion it rests.
 *
 * It is decoration: the rows below carry names, amounts and taps, so
 * TalkBack hears the radar once, as a count.
 */
@Composable
internal fun BitchatNearbyRadar(
    requests: List<NearbyPaymentRequest>,
    modifier: Modifier = Modifier,
    scanning: Boolean = true,
) {
    val reducedMotion = rememberReducedMotion()
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val placements = remember(requests) { BitchatPresentation.radarPlacements(requests) }
    val byId = remember(requests) { requests.associateBy { it.requestId } }
    val summary = BitchatCopy.radarSummary(requests.size)

    val pulse = if (scanning && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "nearby-radar")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                // A loop period, not a curve: the ring travels at an even pace.
                animation = tween(CashuMotion.WaitingPulseMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "nearby-radar-pulse",
        )
        progress
    } else {
        null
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
            RingFractions.forEach { fraction ->
                drawCircle(color = ringColor, radius = radius * fraction, style = Stroke(Stroke.HairlineWidth))
            }
            val dot = CentreDotSize.toPx() / 2f
            pulse?.let { progress ->
                val outer = radius * RingFractions.last()
                drawCircle(
                    color = ink,
                    radius = dot + (outer - dot) * progress,
                    style = Stroke(Stroke.HairlineWidth),
                    alpha = 0.4f * (1f - progress),
                )
            }
            drawCircle(color = ink, radius = dot)
        }

        RadarNodeLayer(placements = placements, byId = byId, reducedMotion = reducedMotion)
    }
}

@Composable
private fun RadarNodeLayer(
    placements: List<RadarPlacement>,
    byId: Map<String, NearbyPaymentRequest>,
    reducedMotion: Boolean,
) {
    // Positions are unit vectors scaled by ring, so they hold across sizes and
    // spring to the other ring when a receiver's signal changes.
    val positions = remember { mutableMapOf<String, Animatable<Offset, AnimationVector2D>>() }
    val shown = placements.filter { byId.containsKey(it.requestId) }
    // Receivers already there when the radar opens are simply there; only
    // later arrivals fade in.
    val presentAtOpen = remember { byId.keys.toSet() }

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
                        arrivesAtOnce = reducedMotion || placement.requestId in presentAtOpen,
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

/** A receiver's dot: its monogram, arriving with a fade and a small grow on a spring. */
@Composable
private fun RadarNode(name: String, arrivesAtOnce: Boolean) {
    val appear = remember { Animatable(if (arrivesAtOnce) 1f else 0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))
    }
    NameMonogram(
        name = name,
        size = RowAvatarSize,
        modifier = Modifier.graphicsLayer {
            alpha = appear.value
            val scale = 0.92f + 0.08f * appear.value
            scaleX = scale
            scaleY = scale
        },
    )
}
