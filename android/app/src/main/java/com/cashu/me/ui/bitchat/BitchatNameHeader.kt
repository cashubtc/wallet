package com.cashu.me.ui.bitchat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

private val BreathingDotSize = 8.dp

/**
 * The name this phone shows to phones close by, as a lockup: a short
 * [caption] ("You appear as", "Visible nearby as") over the [name] in a large
 * title style, with Edit beside it. With [breathing] a small ink dot breathes
 * before the caption while the phone is visible. An optional [detail] line
 * sits under the name, appearing and leaving with a quiet expand. TalkBack
 * reads the caption, name and detail as one stop (a polite live region, so a
 * new detail is announced), then Edit.
 */
@Composable
internal fun NearbyNameLockup(
    caption: String,
    name: String,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    breathing: Boolean = false,
    detail: String? = null,
) {
    val spoken = listOfNotNull("$caption $name", detail).joinToString(". ")
    // Keeps the words on screen while the line collapses away.
    val shownDetail = rememberLastNonNull(detail)
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (breathing) {
                    BreathingDot()
                    Spacer(Modifier.width(CashuTheme.spacing.tight))
                }
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = name,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            AnimatedVisibility(
                visible = detail != null,
                enter = fadeIn(quietSpec()) + expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut(quietSpec()) + shrinkVertically(shrinkTowards = Alignment.Top),
            ) {
                Text(
                    text = shownDetail.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = CashuTheme.spacing.micro).testTag("bitchatReceiveConnected"),
                )
            }
        }
        GhostButton(
            text = BitchatCopy.Edit,
            onClick = onEdit,
            context = TextButtonContext.Compact,
            modifier = Modifier.testTag("bitchatEditName"),
        )
    }
}

/**
 * The receiver's card on a Cashu Request: "Visible nearby as" over its name,
 * Edit, and the breathing dot while it is visible. Monochrome: being visible
 * is not a payment state.
 */
@Composable
internal fun NearbyReceiverCard(
    name: String,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    connectedLine: String? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth().testTag("bitchatReceiveIndicator"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        NearbyNameLockup(
            caption = BitchatCopy.VisibleNearbyAs,
            name = name,
            onEdit = onEdit,
            breathing = true,
            detail = connectedLine,
            modifier = Modifier.padding(
                start = CashuTheme.spacing.comfortable,
                end = CashuTheme.spacing.snug,
                top = CashuTheme.spacing.default,
                bottom = CashuTheme.spacing.default,
            ),
        )
    }
}

/** A small ink dot that breathes while this phone is visible; still under reduced motion. */
@Composable
private fun BreathingDot() {
    val still = rememberReducedMotion() || LocalInspectionMode.current
    val alpha = if (still) {
        1f
    } else {
        val transition = rememberInfiniteTransition(label = "nearby-breathing")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(
                // A loop period, not a curve: one breath in, one out.
                animation = tween(CashuMotion.WaitingPulseMs, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "nearby-breathing-alpha",
        )
        value
    }
    Box(
        modifier = Modifier
            .size(BreathingDotSize)
            .graphicsLayer { this.alpha = alpha }
            .background(MaterialTheme.colorScheme.onSurface, CircleShape),
    )
}
