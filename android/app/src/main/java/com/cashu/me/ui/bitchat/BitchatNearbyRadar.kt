package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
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
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.ui.components.NameMonogram
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.nearbySizeSpec
import com.cashu.me.ui.theme.nearbySpec
import com.cashu.me.ui.theme.rememberReducedMotion
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.isActive

/** Where each ring sits, as a fraction of the radar's radius (inner, outer). */
private val RingFractions = floatArrayOf(0.5f, 0.9f)

private val RadarMaxWidth = 320.dp
/** You, at the centre: a small ink dot in a soft halo, so you never read as one of the phones. */
private val CentreDotSize = 12.dp
private val CentreHaloSize = 28.dp
private const val CentreHaloAlpha = 0.12f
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

/** How far the sweep's soft wedge trails its edge, in degrees. */
private const val SweepTrailDegrees = 70f
/**
 * The wedge's ink at its edge; it falls off to nothing over [SweepTrailDegrees].
 * Dark ink on a light surface reads far heavier than light ink on black, so
 * light mode uses half the strength for the same faint glow.
 */
private const val SweepEdgeAlpha = 0.12f
private const val SweepEdgeAlphaLight = 0.06f
/** The hairline at the sweep's edge, dark and light. */
private const val SweepLineAlpha = 0.24f
private const val SweepLineAlphaLight = 0.16f
/** How much a phone swells at the top of its ping. */
private const val PingSwell = 0.06f
/** The ripple ring's ink at the top of a ping. */
private const val PingRingAlpha = 0.28f
/** The ripple ring starts just outside the monogram and spreads this much wider. */
private val PingRingStartGap = 4.dp
private val PingRingSpread = 18.dp
private val PingRingStroke = 1.dp
/** Where previews and screenshots catch the sweep: just past one o'clock. */
private const val StillSweepDegrees = 300f

/** Built once: the rings are drawn every frame the sweep turns. */
private val HairlineStroke = Stroke(Stroke.HairlineWidth)

/**
 * The picture above what was found: two hairline rings around you (a dot
 * at the centre), and a monogram with its name for each phone
 * asking to be paid, nearer the centre when its signal is strong. Each angle
 * is a pure function of the peer, so a refresh never moves a phone. A slow
 * sweep turns once every [CashuMotion.NearbySweepMs], and each phone pings
 * as it passes (`BitchatPresentation.radarPing`): it swells a little and a
 * thin ring ripples out from it. Reduced motion hides both.
 *
 * While [connectingRequestId] is connecting the sweep fades out and the other
 * phones step back to [WaitingRowAlpha], as the rows below do.
 *
 * It is decoration: the card or rows below carry names, amounts and taps,
 * so TalkBack hears the radar once, as a count.
 */
@Composable
internal fun BitchatNearbyRadar(
    requests: List<NearbyPaymentRequest>,
    modifier: Modifier = Modifier,
    scanning: Boolean = true,
    connectingRequestId: String? = null,
) {
    val reducedMotion = rememberReducedMotion()
    val still = LocalInspectionMode.current
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val lightSurface = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val sweepEdgeAlpha = if (lightSurface) SweepEdgeAlphaLight else SweepEdgeAlpha
    val sweepLineAlpha = if (lightSurface) SweepLineAlphaLight else SweepLineAlpha
    val placements = remember(requests) { BitchatPresentation.radarPlacements(requests) }
    val byId = remember(requests) { requests.associateBy { it.requestId } }
    val summary = BitchatCopy.radarSummary(requests.size)
    val sweeping = scanning && !reducedMotion
    // The sweep rests while a phone is connecting, fading out rather than
    // vanishing, and comes back if the connection is cancelled.
    val showSweep = sweeping && connectingRequestId == null
    val sweepAlpha = remember { Animatable(if (showSweep) 1f else 0f) }
    LaunchedEffect(showSweep) {
        sweepAlpha.animateTo(if (showSweep) 1f else 0f, nearbySpec())
    }

    // Degrees clockwise from three o'clock, the way the placements and the
    // gradient both measure. Read only while drawing and placing, so the
    // turn never recomposes anything. It carries on from where it rested.
    val sweep = remember { mutableFloatStateOf(StillSweepDegrees) }
    LaunchedEffect(sweeping, still, showSweep) {
        if (!sweeping || still) return@LaunchedEffect
        val from = sweep.floatValue
        val start = withFrameMillis { it }
        while (isActive) {
            withFrameMillis { now ->
                sweep.floatValue = (from + (now - start) * 360f / CashuMotion.NearbySweepMs) % 360f
            }
            // Once it has faded out there is nothing to turn.
            if (!showSweep && sweepAlpha.value == 0f) break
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
        Spacer(
            modifier = Modifier.fillMaxSize().drawWithCache {
                val radius = min(size.width, size.height) / 2f
                val outer = radius * RingFractions.last()
                // Built once per size and ink; the fade is applied as alpha
                // when drawing, so a turning sweep allocates nothing.
                // Fraction 1 of the gradient is the edge; the wedge falls off
                // with the square of the distance behind it.
                val tail = 1f - SweepTrailDegrees / 360f
                val sweepBrush = Brush.sweepGradient(
                    0f to Color.Transparent,
                    tail to Color.Transparent,
                    (1f - 0.75f * (1f - tail)) to ink.copy(alpha = sweepEdgeAlpha * 0.0625f),
                    (1f - 0.5f * (1f - tail)) to ink.copy(alpha = sweepEdgeAlpha * 0.25f),
                    (1f - 0.25f * (1f - tail)) to ink.copy(alpha = sweepEdgeAlpha * 0.5625f),
                    1f to ink.copy(alpha = sweepEdgeAlpha),
                    center = size.center,
                )
                val sweepLine = ink.copy(alpha = sweepLineAlpha)
                val halo = ink.copy(alpha = CentreHaloAlpha)
                val haloRadius = CentreHaloSize.toPx() / 2f
                val dotRadius = CentreDotSize.toPx() / 2f
                onDrawBehind {
                    val visibility = sweepAlpha.value
                    if (sweeping && visibility > 0f) {
                        rotate(sweep.floatValue) {
                            drawCircle(brush = sweepBrush, radius = outer, alpha = visibility)
                            drawLine(
                                color = sweepLine,
                                start = center,
                                end = Offset(center.x + outer, center.y),
                                strokeWidth = Stroke.HairlineWidth,
                                alpha = visibility,
                            )
                        }
                    }
                    RingFractions.forEach { fraction ->
                        drawCircle(color = ringColor, radius = radius * fraction, style = HairlineStroke)
                    }
                    // You: a dot in a soft halo where the sweep turns from.
                    drawCircle(color = halo, radius = haloRadius)
                    drawCircle(color = ink, radius = dotRadius)
                }
            },
        )

        RadarNodeLayer(
            placements = placements,
            byId = byId,
            reducedMotion = reducedMotion,
            connectingRequestId = connectingRequestId,
            ping = { placement ->
                if (!sweeping) {
                    RadarPing.None
                } else {
                    // How far the sweep has gone past this phone, clockwise.
                    val behind = ((sweep.floatValue - placement.angleDegrees) % 360f + 360f) % 360f
                    BitchatPresentation.radarPing(behind, strength = sweepAlpha.value)
                }
            },
        )
    }
}

/** A phone that has stopped asking to be paid, kept until it has faded out. */
private class DepartingNode(val placement: RadarPlacement, val request: NearbyPaymentRequest)

@Composable
private fun RadarNodeLayer(
    placements: List<RadarPlacement>,
    byId: Map<String, NearbyPaymentRequest>,
    reducedMotion: Boolean,
    connectingRequestId: String?,
    ping: (RadarPlacement) -> RadarPing,
) {
    // Positions are unit vectors scaled by ring, so they hold across sizes and
    // spring to the other ring when a receiver's signal changes.
    val positions = remember { mutableMapOf<String, Animatable<Offset, AnimationVector2D>>() }
    val shown = placements.filter { byId.containsKey(it.requestId) }
    // Receivers already there when the radar opens are simply there; only
    // later arrivals fade in.
    val presentAtOpen = remember { byId.keys.toSet() }
    val crowded = shown.size > NamedNodeLimit

    // A phone that leaves fades out where it was, the reverse of its arrival.
    // Plain maps, updated when the phones change; a finished fade bumps
    // [departuresDone] so the node is dropped.
    val lastShown = remember { LinkedHashMap<String, DepartingNode>() }
    val departing = remember { LinkedHashMap<String, DepartingNode>() }
    var departuresDone by remember { mutableIntStateOf(0) }
    val entries = remember(shown, byId, departuresDone) {
        val shownIds = shown.mapTo(HashSet()) { it.requestId }
        lastShown.keys.filter { it !in shownIds }.forEach { id -> departing[id] = lastShown.getValue(id) }
        shownIds.forEach { departing.remove(it) }
        lastShown.clear()
        shown.forEach { lastShown[it.requestId] = DepartingNode(it, byId.getValue(it.requestId)) }
        shown.map { DepartingNode(it, byId.getValue(it.requestId)) to false } + departing.values.map { it to true }
    }

    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            entries.forEach { (entry, leaving) ->
                val placement = entry.placement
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
                            position.animateTo(target, nearbySpec())
                        }
                    }
                    RadarNode(
                        name = entry.request.displayName,
                        crowded = crowded,
                        arrivesAtOnce = reducedMotion || placement.requestId in presentAtOpen,
                        leaving = leaving,
                        dimmed = connectingRequestId != null && connectingRequestId != placement.requestId,
                        onGone = {
                            if (departing.remove(placement.requestId) != null) departuresDone++
                        },
                        ping = { ping(placement) },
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
                val placement = entries.getOrNull(index)?.first?.placement ?: return@forEachIndexed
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
 * A phone on the radar: its monogram with its name under it, arriving with a
 * fade and a small grow on a spring and leaving the same way in reverse
 * ([leaving]), then calling [onGone]. Past four phones ([crowded]) the
 * monogram eases down to the smaller size and the name fades out. As the
 * sweep passes it pings ([ping]): a small swell and a thin ring rippling out.
 * While another phone is connecting it steps back ([dimmed]).
 */
@Composable
private fun RadarNode(
    name: String,
    crowded: Boolean,
    arrivesAtOnce: Boolean,
    leaving: Boolean,
    dimmed: Boolean,
    onGone: () -> Unit,
    ping: () -> RadarPing,
) {
    val appear = remember { Animatable(if (arrivesAtOnce) 1f else 0f) }
    LaunchedEffect(leaving) {
        if (leaving) {
            appear.animateTo(0f, nearbySpec())
            onGone()
        } else {
            appear.animateTo(1f, nearbySpec())
        }
    }
    val dim by animateFloatAsState(if (dimmed) WaitingRowAlpha else 1f, nearbySpec(), label = "radar-node-dim")
    // Drawn at full size and scaled, so the shrink eases instead of snapping.
    val shrink by animateFloatAsState(
        if (crowded) CrowdedNodeAvatarSize / NodeAvatarSize else 1f,
        nearbySpec(),
        label = "radar-node-size",
    )
    val ringColor = MaterialTheme.colorScheme.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.graphicsLayer {
            alpha = appear.value * dim
            val scale = 0.92f + 0.08f * appear.value
            scaleX = scale
            scaleY = scale
        },
    ) {
        NameMonogram(
            name = name,
            size = NodeAvatarSize,
            modifier = Modifier
                .graphicsLayer {
                    val swell = shrink * (1f + PingSwell * ping().envelope)
                    scaleX = swell
                    scaleY = swell
                }
                .drawWithCache {
                    val ringStroke = Stroke(width = PingRingStroke.toPx())
                    val startDiameter = size.minDimension + PingRingStartGap.toPx()
                    val spread = PingRingSpread.toPx()
                    onDrawBehind {
                        val current = ping()
                        if (current.envelope > 0f) {
                            drawCircle(
                                color = ringColor,
                                radius = (startDiameter + spread * current.ring) / 2f,
                                style = ringStroke,
                                alpha = PingRingAlpha * current.envelope,
                            )
                        }
                    }
                },
        )
        AnimatedVisibility(
            visible = !crowded,
            enter = fadeIn(nearbySpec()) + expandVertically(nearbySizeSpec()),
            exit = fadeOut(nearbySpec()) + shrinkVertically(nearbySizeSpec()),
        ) {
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
