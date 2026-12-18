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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.withMonoDigits
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where each ring sits, as a fraction of the radar's radius (inner → outer). */
private val RingFractions = floatArrayOf(0.34f, 0.63f, 0.9f)

/** One pulse travels from the anchor to the outer ring in this long (a loop period, not a curve). */
private const val RadarPulsePeriodMs = 2800

private val RadarMaxWidth = 320.dp
private val NodeMonogramSize = 44.dp
private val NodeLabelMaxWidth = 96.dp
private val TrustDotSize = 10.dp
private val AnchorDotSize = 12.dp
private val AnchorHaloSize = 28.dp
private val HairlineWidth = 1.dp

/**
 * The Nearby view: hairline proximity rings around the payer, with every
 * receiver whose Cashu Request is on the air drawn where the mesh says it is.
 * Direct, strong links sit on the inner ring; relayed receivers sit outside.
 * Each node's angle is a pure function of its peer, so a refresh never moves
 * it. One quiet pulse leaves the anchor on a loop while scanning, and rests
 * under reduced motion.
 *
 * TalkBack reads the list under the radar instead: the canvas is summarised
 * as a single description so the same receiver is never announced twice.
 */
@Composable
internal fun BitchatNearbyRadar(
    requests: List<NearbyPaymentRequest>,
    amountLabel: (NearbyPaymentRequest) -> String?,
    onSelect: (NearbyPaymentRequest) -> Unit,
    modifier: Modifier = Modifier,
    scanning: Boolean = true,
) {
    val reducedMotion = rememberReducedMotion()
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val pulseColor = MaterialTheme.colorScheme.onSurface
    val placements = remember(requests) { BitchatPresentation.radarPlacements(requests) }
    val byId = remember(requests) { requests.associateBy { it.requestId } }
    val summary = when (requests.size) {
        0 -> "Looking for nearby requests"
        1 -> "1 request nearby"
        else -> "${requests.size} requests nearby"
    }

    val pulse = if (scanning && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "bitchat-radar")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(RadarPulsePeriodMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "bitchat-radar-pulse",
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
            val hairline = HairlineWidth.toPx()
            RingFractions.forEachIndexed { index, fraction ->
                drawCircle(
                    color = ringColor,
                    radius = radius * fraction,
                    style = Stroke(width = hairline),
                    // The outer ring is the faintest: distance reads as fading.
                    alpha = 1f - index * 0.22f,
                )
            }
            pulse?.let { progress ->
                val anchor = AnchorHaloSize.toPx() / 2f
                val outer = radius * RingFractions.last()
                drawCircle(
                    color = pulseColor,
                    radius = anchor + (outer - anchor) * progress,
                    style = Stroke(width = hairline * 1.5f),
                    alpha = 0.16f * (1f - progress),
                )
            }
        }

        RadarAnchor()

        RadarNodeLayer(
            placements = placements,
            byId = byId,
            amountLabel = amountLabel,
            onSelect = onSelect,
            reducedMotion = reducedMotion,
        )
    }
}

@Composable
private fun RadarAnchor() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Keeps the dot itself on the radar's centre; the label hangs below it.
        Spacer(Modifier.height(CashuTheme.spacing.loose))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(AnchorHaloSize)) {
            Box(
                Modifier
                    .size(AnchorHaloSize)
                    .border(HairlineWidth, MaterialTheme.colorScheme.outline, CircleShape),
            )
            Box(
                Modifier
                    .size(AnchorDotSize)
                    .background(MaterialTheme.colorScheme.onSurface, CircleShape),
            )
        }
        Text(
            text = "You",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.height(CashuTheme.spacing.loose),
        )
    }
}

@Composable
private fun RadarNodeLayer(
    placements: List<RadarPlacement>,
    byId: Map<String, NearbyPaymentRequest>,
    amountLabel: (NearbyPaymentRequest) -> String?,
    onSelect: (NearbyPaymentRequest) -> Unit,
    reducedMotion: Boolean,
) {
    // Positions are unit vectors scaled by ring, so they hold across sizes and
    // spring to a new ring when a receiver's signal changes.
    val positions = remember { mutableMapOf<String, Animatable<Offset, AnimationVector2D>>() }
    val monogramPx = with(LocalDensity.current) { NodeMonogramSize.roundToPx() }

    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            placements.forEach { placement ->
                val request = byId[placement.requestId] ?: return@forEach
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
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            )
                        }
                    }
                    RadarNode(
                        request = request,
                        amountLabel = amountLabel(request),
                        onClick = { onSelect(request) },
                        reducedMotion = reducedMotion,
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
            val shown = placements.filter { byId.containsKey(it.requestId) }
            placeables.forEachIndexed { index, placeable ->
                val placement = shown.getOrNull(index) ?: return@forEachIndexed
                val unit = positions[placement.requestId]?.value ?: placement.unitOffset()
                // The monogram's centre lands on the ring; its labels hang below.
                val x = (width / 2f + unit.x * radius - placeable.width / 2f).roundToInt()
                val y = (height / 2f + unit.y * radius - monogramPx / 2f).roundToInt()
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

@Composable
private fun RadarNode(
    request: NearbyPaymentRequest,
    amountLabel: String?,
    onClick: () -> Unit,
    reducedMotion: Boolean,
) {
    // A receiver arrives with the standard block arrival: fade and a small
    // grow on a spring with no bounce, landing at once under reduced motion.
    val appear = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow))
    }
    Column(
        modifier = Modifier
            .graphicsLayer {
                alpha = appear.value
                val scale = 0.92f + 0.08f * appear.value
                scaleX = scale
                scaleY = scale
            }
            .widthIn(max = NodeLabelMaxWidth)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = NodeMonogramSize / 2 + 4.dp),
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BitchatMonogram(name = request.displayName, trust = request.trustState, size = NodeMonogramSize)
        Spacer(Modifier.height(CashuTheme.spacing.micro))
        Text(
            text = request.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Text(
                text = amountLabel ?: "Any",
                style = MaterialTheme.typography.labelMedium.withMonoDigits(),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.snug, vertical = 2.dp),
            )
        }
    }
}

/**
 * A receiver's monogram: the first character of its name on a tonal disc,
 * with a small trust dot at the top edge (green for a remembered key, orange
 * for a name that matches a saved contact's under a different key).
 */
@Composable
internal fun BitchatMonogram(
    name: String,
    trust: PeerTrustState,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(size)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = androidx.compose.foundation.BorderStroke(HairlineWidth, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = BitchatPresentation.monogram(name),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
        val dotColor = when (trust) {
            is PeerTrustState.Remembered -> CashuTheme.colors.received
            is PeerTrustState.PossibleImpersonation -> CashuTheme.colors.pending
            PeerTrustState.New -> null
        }
        if (dotColor != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(TrustDotSize)
                    .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                    .padding(1.dp)
                    .background(dotColor, CircleShape),
            )
        }
    }
}

/**
 * The trust line under a receiver's name: "Remembered" in the received ink,
 * "New" in secondary ink, or the impersonation caution with its glyph (the
 * words in caution ink, never red).
 */
@Composable
internal fun BitchatTrustLabel(
    trust: PeerTrustState,
    modifier: Modifier = Modifier,
) {
    val tag = BitchatPresentation.trustTag(trust)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.micro),
    ) {
        when (tag.tone) {
            BitchatTrustTone.Remembered -> {
                Box(
                    Modifier
                        .size(6.dp)
                        .background(CashuTheme.colors.received, CircleShape),
                )
                Text(
                    text = tag.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = CashuTheme.colors.onReceivedContainer,
                )
            }
            BitchatTrustTone.New -> Text(
                text = tag.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BitchatTrustTone.Caution -> {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = CashuTheme.colors.onPendingContainer,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = tag.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = CashuTheme.colors.cautionText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
