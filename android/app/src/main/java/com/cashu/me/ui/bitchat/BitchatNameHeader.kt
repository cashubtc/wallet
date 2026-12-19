package com.cashu.me.ui.bitchat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.rememberReducedMotion

private val BreathingDotSize = 8.dp

/**
 * The name this phone shows to phones close by, as a lockup: a short
 * [caption] ("You appear as") over the [name] in a large title style, with
 * Edit beside it. TalkBack reads the caption and name as one stop, then Edit.
 */
@Composable
internal fun NearbyNameLockup(
    caption: String,
    name: String,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics { contentDescription = "$caption $name" },
        ) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NearbyName(name)
        }
        GhostButton(
            text = BitchatCopy.Edit,
            onClick = onEdit,
            context = TextButtonContext.Compact,
            modifier = Modifier.testTag("bitchatEditName"),
        )
    }
}

/** This phone's Nearby name in the lockup's title style, at most two lines. */
@Composable
internal fun NearbyName(name: String, modifier: Modifier = Modifier) {
    Text(
        text = name,
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * A small ink dot that breathes while this phone is visible; still under
 * reduced motion, and when [breathes] is false (a payer is connected).
 */
@Composable
internal fun BreathingDot(breathes: Boolean = true) {
    val still = !breathes || rememberReducedMotion() || LocalInspectionMode.current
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
