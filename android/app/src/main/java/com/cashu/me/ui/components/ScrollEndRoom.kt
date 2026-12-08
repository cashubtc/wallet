package com.cashu.me.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp

/**
 * For a column inside a vertical scroll that fills the screen when it fits
 * ([minHeight], so its weighted spacers place everything as before) and adds
 * [room] after its last line once it runs longer. Scrolled to the end, that
 * line then stops short of the buttons below instead of sitting on them,
 * while a page that fits is unchanged. iOS gives its pay screens the same
 * room (`PayFlowScaffold.endRoom`).
 */
fun Modifier.minHeightWithEndRoom(minHeight: Dp, room: Dp): Modifier = layout { measurable, constraints ->
    val min = minHeight.roundToPx().coerceAtMost(constraints.maxHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = maxOf(min, constraints.minHeight)))
    val extra = if (placeable.height > min) room.roundToPx() else 0
    layout(placeable.width, placeable.height + extra) { placeable.place(0, 0) }
}
