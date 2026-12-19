package com.cashu.me.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * True for rows inside a [DetailRowGroup]. The shared detail rows
 * ([InspectorRow], [DescriptionDetailRow], [ExplorerLinkRow] and the like)
 * then fill their segment and take the group's measures instead of their own.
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

/**
 * A screen's detail rows in one grouped box ([SegmentedGroup], as Settings
 * draws its lists): every row [content] emits is its own segment, in the order
 * it emits them, and a row it leaves out takes no room. Place it where the
 * rows were, in the screen's 16dp margins; it fills that width up to
 * [DetailGroupMaxWidth]. Notes about the rows follow it in [DetailNotes].
 *
 * Each row must be one child: a helper that stacks several rows in a
 * `Column` makes them one segment, so it should emit them one by one.
 *
 * On the canvas the segments are `surfaceContainer`; on a sheet's own grey
 * ([LocalOnSheetGround]) that would all but vanish, so they take
 * `surfaceContainerHighest` there.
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
    CompositionLocalProvider(LocalInDetailRowGroup provides true) {
        SegmentedGroup(
            containerColor = fill,
            modifier = modifier.detailGroupWidth(),
            content = content,
        )
    }
}
