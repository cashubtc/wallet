package com.cashu.me.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp

/** The group's outer corners: the first segment's top and the last one's bottom. */
private val SegmentOuterCorner = 24.dp

/** Where two segments meet: Material's extra-small corner. */
private val SegmentInnerCorner = 4.dp

/**
 * Material 3 Expressive's segmented list, as Android's Settings draws it:
 * every child of [content] is one segment on [containerColor],
 * [ListItemDefaults.SegmentedGap] apart, with large outer corners (the first
 * segment's top, the last one's bottom) and small ones where two meet. Each
 * segment is clipped to its shape, so a pressed row's ripple, and a row that
 * opens or closes, stay inside it.
 *
 * A child with no height is no segment: a row that has closed leaves no gap
 * or outline behind, and with no rows the group draws nothing. A row that
 * opens or closes in place (its own `AnimatedVisibility`) brings its gap with
 * it, and its neighbours round their corners as it goes, so the outline
 * follows what is in the group with no animation of its own.
 *
 * The fill is the group's, not the rows', so a row whose words cross-fade or
 * fade in keeps a solid segment under them.
 */
@Composable
fun SegmentedGroup(
    containerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // Written as the segments are placed and read only when they are drawn,
    // so the fill always matches the clip of the frame it is drawn in.
    val drawn = remember { DrawnSegments() }
    Layout(
        content = content,
        modifier = modifier.drawBehind {
            drawn.segments.forEach { segment ->
                val outline = segment.shape().createOutline(
                    Size(size.width, segment.height.toFloat()),
                    layoutDirection,
                    this,
                )
                translate(top = segment.top.toFloat()) { drawOutline(outline, containerColor) }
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
        val segments = segmentBounds(
            heights = placeables.map { it.height },
            gap = ListItemDefaults.SegmentedGap.roundToPx(),
            outer = SegmentOuterCorner.toPx(),
            inner = SegmentInnerCorner.toPx(),
        )
        val height = segments.lastOrNull()?.let { it.top + it.height } ?: 0
        layout(width, constraints.constrainHeight(height)) {
            drawn.segments = segments
            var next = 0
            placeables.forEachIndexed { index, placeable ->
                val segment = segments.getOrNull(next)?.takeIf { it.index == index }
                if (segment == null) {
                    // Closed: placed where the next segment starts, with nothing to draw.
                    placeable.placeRelative(0, segments.getOrNull(next)?.top ?: height)
                } else {
                    next += 1
                    val shape = segment.shape()
                    placeable.placeRelativeWithLayer(0, segment.top) {
                        this.shape = shape
                        clip = true
                    }
                }
            }
        }
    }
}

/** What [SegmentedGroup] drew last: one entry per segment it holds. */
private class DrawnSegments {
    var segments by mutableStateOf(emptyList<SegmentBounds>())
}

/**
 * One segment of a [SegmentedGroup], in pixels: the child at [index], [top]
 * from the group's top, and the radius of its top and bottom corners.
 */
@Immutable
internal data class SegmentBounds(
    val index: Int,
    val top: Int,
    val height: Int,
    val topCorner: Float,
    val bottomCorner: Float,
) {
    fun shape() = RoundedCornerShape(
        topStart = topCorner,
        topEnd = topCorner,
        bottomEnd = bottomCorner,
        bottomStart = bottomCorner,
    )
}

/**
 * Stacks children of [heights] into segments, [gap] apart, skipping any with
 * no height. The first segment's top and the last one's bottom take the
 * [outer] corner, and corners where two segments meet the [inner] one.
 *
 * A segment opening or closing is shorter than the gap and the corners for a
 * while, so the gap before a segment is never more than either neighbour's
 * height, and a corner beside a short neighbour rounds towards [outer] as
 * that neighbour shrinks away. The outline then grows and shrinks with its
 * rows, with no step when one comes or goes.
 */
internal fun segmentBounds(heights: List<Int>, gap: Int, outer: Float, inner: Float): List<SegmentBounds> {
    val shown = heights.indices.filter { heights[it] > 0 }
    val segments = ArrayList<SegmentBounds>(shown.size)
    var y = 0
    shown.forEachIndexed { k, index ->
        val height = heights[index]
        val above = shown.getOrNull(k - 1)?.let { heights[it] }
        val below = shown.getOrNull(k + 1)?.let { heights[it] }
        if (above != null) y += minOf(gap, height, above)
        segments += SegmentBounds(
            index = index,
            top = y,
            height = height,
            topCorner = above?.let { (outer - it).coerceIn(inner, outer) } ?: outer,
            bottomCorner = below?.let { (outer - it).coerceIn(inner, outer) } ?: outer,
        )
        y += height
    }
    return segments
}
