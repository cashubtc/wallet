package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import kotlin.math.roundToInt

/** The widest a screen's lines, chips and notes run: a tablet, or landscape. */
internal val DetailColumnMaxWidth = 560.dp

/** The lines' own side margin, inside the screen's. */
private val DetailLineSidePadding = 24.dp

/**
 * A line opening or closing in place carries this much of its gap with it for
 * its height so far, and has the whole gap from here up: a little less than one
 * line of text at the smallest text size.
 */
private val DetailLineOpenHeight = 14.dp

/**
 * The lines' type. They are centred, so one that wraps breaks into lines of
 * about the same length and leaves no word on its own.
 */
internal val detailLineStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading)

/** The column the centred lines sit in. Chips and notes after them share it. */
internal fun Modifier.detailColumn(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = DetailColumnMaxWidth)
    .fillMaxWidth()

/** [detailColumn] with the lines' side margin. */
internal fun Modifier.detailLineColumn(): Modifier = detailColumn().padding(horizontal = DetailLineSidePadding)

/** How wide the lines' column is in this window, in pixels, inside a screen's own margins. */
@Composable
internal fun detailLineWidth(): Int {
    val window = LocalWindowInfo.current.containerSize.width
    val margins = CashuTheme.spacing.comfortable * 2
    return with(LocalDensity.current) {
        (window - margins.roundToPx()).coerceAtMost(DetailColumnMaxWidth.roundToPx()) -
            (DetailLineSidePadding * 2).roundToPx()
    }
}

/**
 * A payment's facts, said in short centred lines where a review puts its
 * "From" line: no labels, no box and no hairlines. What can be changed or
 * opened sits on a [DetailChip] under them. iOS: `DetailLines`.
 *
 *     DetailLines(topGap = CashuTheme.spacing.comfortable) {
 *         DetailLine("Paid Dec 25 at 6:04 PM")
 *         DetailLine("From Demo mint, ₿2 network fee")
 *         DetailQuote("Flat white")
 *     }
 *
 * Each line must be one child. One that comes and goes sits in a [QuietReveal]
 * and opens or closes together with the gap above it. With nothing to say it
 * takes no room, and neither does its [topGap].
 */
@Composable
fun DetailLines(
    modifier: Modifier = Modifier,
    topGap: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val gap = CashuTheme.spacing.tight
    val quoteGap = CashuTheme.spacing.default
    Layout(content = content, modifier = modifier.detailLineColumn()) { measurables, constraints ->
        val lineConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val quotes = measurables.map { it.parentData === DetailQuoteLine }
        val lines = measurables.map { it.measure(lineConstraints) }
        val tops = detailLineTops(
            heights = lines.map { it.height },
            quotes = quotes,
            topGap = topGap.toPx(),
            gap = gap.toPx(),
            quoteGap = quoteGap.toPx(),
            openHeight = DetailLineOpenHeight.toPx(),
        )
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (lines.maxOfOrNull { it.width } ?: 0).coerceAtLeast(constraints.minWidth)
        }
        layout(width, constraints.constrainHeight(tops.last())) {
            lines.forEachIndexed { index, line -> line.place((width - line.width) / 2, tops[index]) }
        }
    }
}

/**
 * Where each line starts, and last where the stack ends, in pixels. [gap]
 * stands between two lines, and [quoteGap] on either side of a quote: what a
 * person wrote stands a little apart from what the wallet says. [topGap] comes
 * before the first line on show.
 *
 * A line shorter than [openHeight] is opening or closing, and has its gap in
 * proportion, so nothing below it steps when it arrives or leaves.
 */
internal fun detailLineTops(
    heights: List<Int>,
    quotes: List<Boolean>,
    topGap: Float,
    gap: Float,
    quoteGap: Float,
    openHeight: Float,
): List<Int> {
    fun openness(height: Int) = (height / openHeight).coerceIn(0f, 1f)
    val tops = ArrayList<Int>(heights.size + 1)
    var y = topGap * (heights.maxOfOrNull(::openness) ?: 0f)
    // How open the most open line so far is; 0 before the first one on show.
    var openAbove = 0f
    var quoteAbove = false
    heights.forEachIndexed { index, height ->
        val open = openness(height)
        y += (if (quotes[index] || quoteAbove) quoteGap else gap) * minOf(open, openAbove)
        tops += y.roundToInt()
        y += height
        if (height > 0) {
            openAbove = maxOf(openAbove, open)
            quoteAbove = quotes[index]
        }
    }
    tops += y.roundToInt()
    return tops
}

/** Marks a [DetailLines] child as a person's or a mint's own words. */
private object DetailQuoteLine : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = DetailQuoteLine
}

/** For a quote inside another block (a [QuietReveal]): it keeps the room around it. */
internal fun Modifier.detailQuoteLine(): Modifier = then(DetailQuoteLine)

/**
 * One fact in words, in the secondary ink. New words cross-fade in place.
 * Amounts in it are spoken as words, never as a bare ₿ ([DetailWords.spoken]).
 *
 * @param spoken what TalkBack says, when it is more than the words shown.
 * @param trailingIcon a glyph after the words, for a state worth marking. It
 *   sits in the text, so on a line that wraps it ends the sentence.
 * @param isPending the fact is still being worked out: a small spinner leads
 *   the words.
 * @param isCaution something is in the way; the words take caution's ink.
 */
@Composable
fun DetailLine(
    text: String,
    modifier: Modifier = Modifier,
    spoken: String? = null,
    trailingIcon: ImageVector? = null,
    isPending: Boolean = false,
    isCaution: Boolean = false,
) {
    val ink = if (isCaution) CashuTheme.colors.cautionText else MaterialTheme.colorScheme.onSurfaceVariant
    AnimatedContent(
        targetState = DetailLineWords(text, isPending, trailingIcon, ink),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = spoken ?: DetailWords.spoken(text)
        },
        contentAlignment = Alignment.TopCenter,
        transitionSpec = { quietFade().using(null) },
        contentKey = { it.text to it.isPending },
        label = "detail-line",
    ) { shown ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (shown.isPending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(DetailLineSpinnerSize).clearAndSetSemantics {},
                    color = shown.ink,
                    strokeWidth = DetailLineSpinnerStroke,
                )
            }
            DetailLineText(shown, Modifier.weight(1f, fill = false))
        }
    }
}

@Immutable
private data class DetailLineWords(
    val text: String,
    val isPending: Boolean,
    val trailingIcon: ImageVector?,
    val ink: Color,
)

private val DetailLineSpinnerSize = 12.dp
private val DetailLineSpinnerStroke = 1.5.dp

@Composable
private fun DetailLineText(line: DetailLineWords, modifier: Modifier = Modifier) {
    // A mint known by its host wraps inside it only when it has to.
    val drawn = detailLineText(
        text = line.text,
        style = detailLineStyle,
        reserved = if (line.isPending) DetailLineSpinnerSize + CashuTheme.spacing.tight else 0.dp,
    )
    val icon = line.trailingIcon
    val glyph = "glyph"
    Text(
        text = buildAnnotatedString {
            append(drawn)
            if (icon != null) {
                append('\u00A0')
                appendInlineContent(glyph, alternateText = " ")
            }
        },
        modifier = modifier.plainTextSemantics(line.text),
        inlineContent = if (icon == null) emptyMap() else mapOf(
            glyph to InlineTextContent(Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.TextCenter)) {
                Icon(imageVector = icon, contentDescription = null, tint = line.ink)
            },
        ),
        style = detailLineStyle,
        color = line.ink,
        textAlign = TextAlign.Center,
    )
}

/**
 * What a payment costs, in the one line right above the button that spends it
 * ([DetailWords.cost]). Place it over the button with nothing between: it
 * brings the gap, and with nothing to say takes no room. Its words change in
 * place as the fee is worked out, and it closes when the payment turns out to
 * cost nothing. The button never moves. iOS: `DetailCostLine`.
 *
 * @param note something to read before it, such as that the fee has changed.
 *   Announced when it appears.
 * @param holdsPlace keeps the line's room while there is nothing to say, so a
 *   keypad above it holds still.
 */
@Composable
fun DetailCostLine(
    text: String?,
    modifier: Modifier = Modifier,
    note: String? = null,
    isPending: Boolean = false,
    holdsPlace: Boolean = false,
) {
    val shownText = rememberLastNonNull(text).orEmpty()
    val shownNote = rememberLastNonNull(note).orEmpty()
    Column(modifier = modifier.fillMaxWidth()) {
        QuietReveal(visible = note != null) {
            DetailLines(modifier = Modifier.padding(bottom = CashuTheme.spacing.tight)) {
                DetailLine(shownNote, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        Box {
            if (holdsPlace) {
                DetailLines(
                    modifier = Modifier
                        .padding(bottom = CashuTheme.spacing.comfortable)
                        .alpha(0f)
                        .clearAndSetSemantics {},
                ) { DetailLine(" ") }
            }
            QuietReveal(visible = text != null) {
                DetailLines(modifier = Modifier.padding(bottom = CashuTheme.spacing.comfortable)) {
                    DetailLine(shownText, isPending = isPending)
                }
            }
        }
    }
}

/** Room above something that may draw nothing, and then takes none itself. */
internal fun Modifier.topGapUnlessEmpty(gap: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val room = if (placeable.height > 0) gap.roundToPx() else 0
    layout(placeable.width, placeable.height + room) { placeable.placeRelative(0, room) }
}
