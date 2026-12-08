package com.cashu.me.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

// Hairline (0.5dp) matches iOS Color(.separator) at @2x — finer than M3's 1dp default.
private val HairlineThickness = 0.5.dp

/**
 * Single hairline used to separate rows on canvas screens (History, Settings root, Mints).
 * 28dp leading inset (spacing.page) aligns with the icon column by default;
 * trailing inset matches row content padding so the line doesn't kiss the screen edge.
 */
@Composable
fun CanvasDivider(
    modifier: Modifier = Modifier,
    leadingInset: Dp = 28.dp,
    trailingInset: Dp = CashuTheme.spacing.comfortable,
) {
    HorizontalDivider(
        thickness = HairlineThickness,
        color = CashuTheme.colors.canvasDivider,
        modifier = modifier.padding(start = leadingInset, end = trailingInset),
    )
}

/**
 * Material's sign that content runs on under fixed buttons, as its dialogs
 * and lifted app bars give it: a full-width hairline along the bottom of the
 * scroll area while there's more below it. It fades out over the last
 * [ScrollFadeBand] of scrolling, so the end of the content meets the buttons
 * plainly. Drawn over the content, so it never moves the layout, and read
 * while drawing, so scrolling only redraws. iOS shows the content itself
 * running on behind its buttons, under the system's soft scroll edge effect
 * (`PayFlowScaffold`).
 *
 * Apply this to the scroll container's parent, around the [state]'s scroll.
 */
fun Modifier.scrollEndDivider(state: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    val remaining = (state.maxValue - state.value).toFloat()
    val alpha = (remaining / ScrollFadeBand.toPx()).coerceIn(0f, 1f)
    if (alpha <= 0f) return@drawWithContent
    val y = size.height - HairlineThickness.toPx() / 2
    drawLine(
        color = color.copy(alpha = color.alpha * alpha),
        start = Offset(0f, y),
        end = Offset(size.width, y),
        strokeWidth = HairlineThickness.toPx(),
    )
}
