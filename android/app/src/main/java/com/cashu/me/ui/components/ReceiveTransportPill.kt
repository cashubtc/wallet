package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion

private const val PillResizeMillis = 220
private const val PillLineFadeOutMillis = 90
private const val PillLineFadeInMillis = 150
private const val PillLineFadeInDelayMillis = 60
private val PillGlyphSize = 18.dp

/**
 * The calm line under a Cashu Request's QR that says how else it can be paid
 * (NFC, Nearby): a glyph and one line of text on a small tonal surface that
 * turns the pending tint while a payer is on the line. The surface resizes
 * and the line cross-fades when what it says changes, the same way for every
 * transport, so two pills stacked under one request move as one.
 *
 * [line] keys the cross-fade; [lineContent] draws it (usually [ReceiveTransportLine]).
 * With [onClick] the whole pill is one button: TalkBack hears
 * [accessibilityLabel] and the press runs [onClick]. Without it, an
 * [accessibilityLabel] still replaces what the line would read.
 */
@Composable
internal fun <T> ReceiveTransportPill(
    line: T,
    icon: ImageVector,
    active: Boolean,
    modifier: Modifier = Modifier,
    surfaceTestTag: String? = null,
    contentTestTag: String? = null,
    onClick: (() -> Unit)? = null,
    accessibilityLabel: String? = null,
    label: String = "receive-transport-pill",
    lineContent: @Composable (T) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val containerColor by animateColorAsState(
        targetValue = if (active) CashuTheme.colors.pendingContainer else MaterialTheme.colorScheme.surfaceContainer,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "$label-color",
    )
    val shape = MaterialTheme.shapes.small
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val tagged = surfaceTestTag?.let { Modifier.testTag(it) } ?: Modifier
        val sized = if (reducedMotion) {
            tagged
        } else {
            tagged.animateContentSize(
                animationSpec = tween(durationMillis = PillResizeMillis, easing = FastOutSlowInEasing),
                alignment = Alignment.Center,
            )
        }
        val surfaceModifier = if (onClick != null) {
            sized
                .clip(shape)
                .clickable(role = Role.Button, onClick = onClick)
                .clearAndSetSemantics {
                    role = Role.Button
                    accessibilityLabel?.let { contentDescription = it }
                    onClick(label = null) {
                        onClick()
                        true
                    }
                }
        } else if (accessibilityLabel != null) {
            sized.clearAndSetSemantics { contentDescription = accessibilityLabel }
        } else {
            sized
        }
        Surface(
            modifier = surfaceModifier,
            shape = shape,
            color = containerColor,
        ) {
            Row(
                modifier = (contentTestTag?.let { Modifier.testTag(it) } ?: Modifier)
                    .padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.snug,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (active) CashuTheme.colors.onPendingContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(PillGlyphSize),
                )
                AnimatedContent(
                    targetState = line,
                    transitionSpec = {
                        if (reducedMotion) {
                            (EnterTransition.None togetherWith ExitTransition.None).using(null)
                        } else {
                            (
                                fadeIn(
                                    tween(
                                        durationMillis = PillLineFadeInMillis,
                                        delayMillis = PillLineFadeInDelayMillis,
                                        easing = LinearOutSlowInEasing,
                                    ),
                                ) togetherWith fadeOut(
                                    tween(
                                        durationMillis = PillLineFadeOutMillis,
                                        easing = FastOutLinearInEasing,
                                    ),
                                )
                            ).using(null)
                        }
                    },
                    contentAlignment = Alignment.Center,
                    label = "$label-content",
                ) { shown ->
                    lineContent(shown)
                }
            }
        }
    }
}

/** The pill's line of text, in its one style. */
@Composable
internal fun ReceiveTransportLine(text: AnnotatedString) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** [ReceiveTransportLine] for plain text. */
@Composable
internal fun ReceiveTransportLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}
