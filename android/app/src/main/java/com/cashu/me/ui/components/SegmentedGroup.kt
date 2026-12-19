package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

/** The group's outer corners: the first segment's top and the last one's bottom. */
private val SegmentOuterCorner = 24.dp

/** Where two segments meet: Material's extra-small corner. */
private val SegmentInnerCorner = 4.dp

/** What [SegmentedGroup]'s content lambda declares, in order. */
class SegmentedGroupScope internal constructor() {
    internal val segments = mutableListOf<SegmentEntry>()

    /**
     * One segment, drawn by [content] in the [Shape] its place in the group
     * gives it. A segment that is not [visible] keeps its slot, so it can
     * open and close in place; [key] must stay the same across states.
     */
    fun segment(key: Any, visible: Boolean = true, content: @Composable (Shape) -> Unit) {
        segments += SegmentEntry(key, visible, content)
    }
}

internal class SegmentEntry(val key: Any, val visible: Boolean, val content: @Composable (Shape) -> Unit)

/** The place a segment last held, kept while it closes. */
private class SegmentPlace(var index: Int, var count: Int)

/**
 * Material 3 Expressive's segmented list: one group of [SegmentItem]s on
 * `surfaceContainer`, [ListItemDefaults.SegmentedGap] apart, whose outer
 * corners are large and whose inner corners are small. A segment that comes
 * or goes opens or closes its height on the quiet spring with a fade, and its
 * neighbours round or square their corners on the same spring as they become
 * the first or last, so the group's outline always follows what is in it.
 *
 * [animate] false lands every change in place, for what settles while the
 * screen is still arriving (see [rememberEntranceSettled]). Reduced motion
 * keeps the fades and drops the height and corner movement.
 */
@Composable
fun SegmentedGroup(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    content: SegmentedGroupScope.() -> Unit,
) {
    val scope = SegmentedGroupScope().apply(content)
    val shown = scope.segments.filter { it.visible }
    val moves = animate && !rememberReducedMotion()
    Column(modifier = modifier.fillMaxWidth()) {
        scope.segments.forEach { entry ->
            key(entry.key) {
                val index = shown.indexOf(entry).takeIf { it >= 0 }
                SegmentSlot(entry = entry, index = index, count = shown.size, animate = animate, moves = moves)
            }
        }
    }
}

@Composable
private fun SegmentSlot(entry: SegmentEntry, index: Int?, count: Int, animate: Boolean, moves: Boolean) {
    // A leaving segment keeps the corners it had, so it closes in its own shape
    // while its neighbours take the group's outline over.
    val place = remember { SegmentPlace(index ?: 0, count.coerceAtLeast(1)) }
    if (index != null) {
        place.index = index
        place.count = count
    }
    val first = place.index == 0
    val last = place.index == place.count - 1
    val spec: AnimationSpec<Dp> = if (moves) quietSpec() else snap()
    val top by animateDpAsState(if (first) SegmentOuterCorner else SegmentInnerCorner, spec, label = "segment-top")
    val bottom by animateDpAsState(if (last) SegmentOuterCorner else SegmentInnerCorner, spec, label = "segment-bottom")
    val gap by animateDpAsState(if (first) 0.dp else ListItemDefaults.SegmentedGap, spec, label = "segment-gap")
    QuietReveal(visible = entry.visible, animate = animate) {
        Box(modifier = Modifier.padding(top = gap)) {
            entry.content(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
        }
    }
}

/**
 * A block that arrives or leaves in place: its height opens or closes from
 * the top on [quietSizeSpec] while it fades on [quietSpec]. Reduced motion
 * fades only; [animate] false shows and hides it at once.
 */
@Composable
fun QuietReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val moves = animate && !rememberReducedMotion()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = when {
            !animate -> EnterTransition.None
            moves -> fadeIn(quietSpec()) + expandVertically(quietSizeSpec(), expandFrom = Alignment.Top)
            else -> fadeIn(quietSpec())
        },
        exit = when {
            !animate -> ExitTransition.None
            moves -> fadeOut(quietSpec()) + shrinkVertically(quietSizeSpec(), shrinkTowards = Alignment.Top)
            else -> fadeOut(quietSpec())
        },
    ) {
        Column(content = content)
    }
}

/**
 * False while the screen is still arriving (the length of a face swap,
 * [com.cashu.me.ui.theme.CashuMotion.SharedAxisDurationMs]), then true. State
 * that a screen's own start-up settles (a transport switching on as the page
 * opens) lands in place during that time instead of animating in behind the
 * page's entrance.
 */
@Composable
fun rememberEntranceSettled(): Boolean {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        awaitSwapSettled()
        settled = true
    }
    return settled
}

/**
 * One segment of a [SegmentedGroup]: Material's [SegmentedListItem] on
 * `surfaceContainer` in the [shape] the group hands it, always one TalkBack
 * stop. With [onClick] the whole segment is the button, with Material's
 * ripple clipped to its shape. The click is a modifier rather than the
 * clickable overload, so a segment that gains or loses its action keeps its
 * content (and whatever is cross-fading in it) instead of being rebuilt.
 */
@Composable
fun SegmentItem(
    shape: Shape,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    overlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val shapes = ListItemDefaults.shapes(
        shape = shape,
        selectedShape = shape,
        pressedShape = shape,
        focusedShape = shape,
        hoveredShape = shape,
        draggedShape = shape,
    )
    val interaction = if (onClick != null) {
        Modifier
            .clip(shape)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SegmentMinHeight)
            .then(interaction),
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        content = content,
    )
}

/** Above the 48 dp touch target, as Material's one-line list item. */
private val SegmentMinHeight = 56.dp
