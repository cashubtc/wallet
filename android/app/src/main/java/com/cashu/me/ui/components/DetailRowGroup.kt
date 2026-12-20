package com.cashu.me.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuTheme

/**
 * True for rows inside a [DetailRowGroup]. The shared detail rows
 * ([InspectorRow], [DescriptionDetailRow], [ExplorerLinkRow] and the like)
 * then fill the box's width and take the group's measures instead of their own.
 */
internal val LocalInDetailRowGroup = staticCompositionLocalOf { false }

/** Inside a group every row is at least this tall, on every screen. */
internal val DetailRowMinHeight = 48.dp

/**
 * How wide a group of detail rows grows: the screen's content width, so the
 * box lines up with the full-width buttons, up to a readable column on a
 * tablet or in landscape, where it is centred.
 */
internal val DetailGroupMaxWidth = 560.dp

/** The width of a [DetailRowGroup], for what must line up with one (its notes, a section's header). */
internal fun Modifier.detailGroupWidth(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = DetailGroupMaxWidth)
    .fillMaxWidth()

/** The box's four corners. */
private val DetailGroupShape = RoundedCornerShape(24.dp)

/**
 * A row that opens or closes takes its divider with it over this much of its
 * height, so two dividers never meet and none is left at the box's edge.
 * Half a row: a row on show is never shorter than [DetailRowMinHeight].
 */
private val DividerFadeHeight = DetailRowMinHeight / 2

/**
 * A screen's detail rows in one grouped box, as iOS draws its grouped rows:
 * one rounded box, its rows stacked with no gap in the order [content] emits
 * them, a hairline between two rows that starts at the row text (16dp in) and
 * runs to the box's end edge. A row it leaves out takes no room and has no
 * divider. Place it where the rows were, in the screen's 16dp margins; it fills
 * that width up to [DetailGroupMaxWidth]. Notes about the rows follow it in
 * [DetailNotes].
 *
 * Each row must be one child: a helper that stacks several rows in a
 * `Column` makes them one row with no divider between them, so it should emit
 * them one by one.
 *
 * A row that opens or closes in place (its own `AnimatedVisibility`, as
 * [QuietReveal] is) brings its divider with it: the divider fades with the
 * row's height ([rowDividers]), so none is doubled or left dangling. The box
 * clips what it holds, so a pressed row's ripple and a row on its way in or
 * out stop at its edge.
 *
 * On the canvas the box is `surfaceContainer`; on a sheet's own grey
 * ([LocalOnSheetGround]) that would all but vanish, so it takes
 * `surfaceContainerHighest` there. The fill is the box's, not the rows', so a
 * row whose words cross-fade keeps a solid ground under them.
 */
@Composable
fun DetailRowGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val fill = if (LocalOnSheetGround.current) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val dividerColor = CashuTheme.colors.detailRowDivider
    val dividerInset = CashuTheme.spacing.comfortable
    // Written as the rows are placed and read only when they are drawn, so the
    // dividers always sit on the rows of the frame they are drawn in.
    val drawn = remember { DrawnDividers() }
    CompositionLocalProvider(LocalInDetailRowGroup provides true) {
        Layout(
            content = content,
            modifier = modifier
                .detailGroupWidth()
                .clip(DetailGroupShape)
                .drawWithContent {
                    drawRect(fill)
                    drawContent()
                    val inset = dividerInset.toPx()
                    val start = if (layoutDirection == LayoutDirection.Rtl) 0f else inset
                    drawn.dividers.forEach { divider ->
                        // One pixel, the hairline iOS draws its separators with.
                        drawRect(
                            color = dividerColor,
                            topLeft = Offset(start, divider.top.toFloat()),
                            size = Size(size.width - inset, 1f),
                            alpha = divider.alpha,
                        )
                    }
                },
        ) { measurables, constraints ->
            val rowConstraints = if (constraints.hasBoundedWidth) {
                Constraints(
                    minWidth = constraints.maxWidth,
                    maxWidth = constraints.maxWidth,
                    maxHeight = constraints.maxHeight,
                )
            } else {
                constraints.copy(minWidth = 0, minHeight = 0)
            }
            val placeables = measurables.map { it.measure(rowConstraints) }
            val width = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                (placeables.maxOfOrNull { it.width } ?: 0).coerceAtLeast(constraints.minWidth)
            }
            val heights = placeables.map { it.height }
            val dividers = rowDividers(heights, fadeHeight = DividerFadeHeight.toPx())
            layout(width, constraints.constrainHeight(heights.sum())) {
                drawn.dividers = dividers
                var top = 0
                placeables.forEach { placeable ->
                    placeable.placeRelative(0, top)
                    top += placeable.height
                }
            }
        }
    }
}

/** What a [DetailRowGroup] drew last: its dividers. */
private class DrawnDividers {
    var dividers by mutableStateOf(emptyList<RowDivider>())
}

/**
 * One hairline of a [DetailRowGroup], in pixels: [top] from the box's top (the
 * top of the row under it), drawn at [alpha].
 */
@Immutable
internal data class RowDivider(val top: Int, val alpha: Float)

/**
 * The dividers between rows of [heights] stacked with no gap: one where each
 * row on show meets the one on show before it, none above the first or below
 * the last. A row with no height is not on show.
 *
 * A row shorter than [fadeHeight] is opening or closing, and the divider above
 * it fades by how far it is open. The divider under it fades too only when no
 * row above it is open, as for a closing first row. So a closing row's two
 * dividers never meet as two lines (the one under it stays and becomes its
 * neighbours'), and a closing first or last row leaves no divider at the
 * box's edge.
 */
internal fun rowDividers(heights: List<Int>, fadeHeight: Float): List<RowDivider> {
    val dividers = ArrayList<RowDivider>()
    var top = 0
    // How open the most open row so far is; null before the first row on show.
    var openAbove: Float? = null
    heights.forEach { height ->
        if (height > 0) {
            val open = if (fadeHeight > 0f) (height / fadeHeight).coerceAtMost(1f) else 1f
            openAbove?.let { above -> dividers += RowDivider(top = top, alpha = minOf(open, above)) }
            openAbove = maxOf(openAbove ?: 0f, open)
        }
        top += height
    }
    return dividers
}
