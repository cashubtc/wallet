package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp

/**
 * True for rows inside a [DetailRowGroup]. The shared detail rows
 * ([InspectorRow], [DescriptionDetailRow], [ExplorerLinkRow] and the like)
 * then fill the group's width and take its type and measures instead of their own.
 */
internal val LocalInDetailRowGroup = staticCompositionLocalOf { false }

/**
 * Inside a group every row is at least this tall, whether or not it can be
 * tapped: with no lines between them, an even step is what holds the rows
 * together.
 */
internal val DetailRowMinHeight = 48.dp

/**
 * How far a row's words sit in from the group's edges. In a screen's own 16dp
 * margins that is 32dp from its edge, inside the round ends of the full-width
 * buttons.
 */
private val DetailRowInset = 16.dp

/**
 * How wide a group of detail rows grows: the screen's content width, up to a
 * readable column on a tablet or in landscape, where it is centred.
 */
internal val DetailGroupMaxWidth = 560.dp

/** The width of a [DetailRowGroup], for what must line up with one (its notes, a section's header). */
internal fun Modifier.detailGroupWidth(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = DetailGroupMaxWidth)
    .fillMaxWidth()

/**
 * The column a group's words run in, for words outside the rows that share
 * their edge: Send's To line (iOS `paymentDetailColumn`).
 */
internal fun Modifier.detailRowColumn(): Modifier = detailGroupWidth().padding(horizontal = DetailRowInset)

/**
 * What a press on a row fills. The rows have no ground of their own, so the
 * ripple is a rounded one, as the method rows' is; its corners end where the
 * words begin.
 */
internal val DetailRowPressShape = RoundedCornerShape(DetailRowInset)

/**
 * A screen's detail rows: label and value set straight on the page, with no
 * box and no lines, as on iPhone and as Settings and History set theirs. The
 * rows are stacked with no gap in the order [content] emits them. Place it in
 * the screen's 16dp margins; it fills that width up to [DetailGroupMaxWidth].
 * Notes about the rows follow it in [DetailNotes].
 *
 * The group clips what it holds, so a row that opens or closes in place
 * ([QuietReveal]) never shows over what follows.
 */
@Composable
fun DetailRowGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalInDetailRowGroup provides true) {
        Column(modifier = modifier.detailGroupWidth().clipToBounds()) { content() }
    }
}
