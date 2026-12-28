package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.quietSizeSpec
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One way a payer can reach this phone, in a centred line under a request's
 * code: a small [glyph] at the line's height (Nearby's rings, the NFC mark),
 * then what it stands for. It has no fill, so the chips below are the only
 * faces to press.
 *
 * With an [onClick] the whole line is one button, and the words that say what
 * pressing it does are underlined ([appendAction]). New words fade through in
 * place and are announced.
 */
@Composable
internal fun ReachLine(
    line: AnnotatedString,
    tag: String,
    modifier: Modifier = Modifier,
    lineModifier: Modifier = Modifier,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
    glyph: @Composable (Modifier) -> Unit,
) {
    val style = detailLineStyle
    // The glyph is the line's height, growing with the text.
    val glyphSize = with(LocalDensity.current) { style.lineHeight.toDp() }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .clip(ReachLineShape)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                )
                .testTag(tag)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                // Room at the ends for the press highlight only: a line with
                // nothing to press has all the width for its words.
                .padding(
                    horizontal = if (onClick != null) CashuTheme.spacing.default else 0.dp,
                    vertical = CashuTheme.spacing.tight,
                ),
            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            glyph(Modifier.size(glyphSize))
            AnimatedContent(
                targetState = line,
                // The old words are gone before the new ones can be read over them.
                transitionSpec = { fadeThrough() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
                label = "reach-line",
            ) { text ->
                // The app's text swaps blur as they go and come, so the two lines read as one.
                AsWideAsItsLines(morphBlur(exitSpec = tween(CashuMotion.SharedAxisOutMs))) { onTextLayout ->
                    Text(
                        text = text,
                        style = style,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        inlineContent = inlineContent,
                        onTextLayout = onTextLayout,
                        modifier = lineModifier,
                    )
                }
            }
        }
    }
}

/**
 * One text, as wide as its longest line. Text that wraps takes all the width
 * it is offered, and the glyph before it would stand apart from the words.
 */
@Composable
private fun AsWideAsItsLines(
    modifier: Modifier = Modifier,
    text: @Composable (onTextLayout: (TextLayoutResult) -> Unit) -> Unit,
) {
    val measured = remember { LineMeasure() }
    Layout(content = { text { measured.lines = it } }, modifier = modifier) { measurables, constraints ->
        // Measuring the text hands over its lines before the next statement.
        val placeable = measurables.single().measure(constraints.copy(minWidth = 0))
        val lines = measured.lines
        val left = lines?.run { (0 until lineCount).minOf(::getLineLeft) }?.let { floor(it).toInt() } ?: 0
        val right = lines?.run { (0 until lineCount).maxOf(::getLineRight) }?.let { ceil(it).toInt() } ?: placeable.width
        layout(constraints.constrainWidth(right - left), placeable.height) { placeable.place(-left, 0) }
    }
}

/** The lines the last measuring made. No state: the pass that writes them reads them. */
private class LineMeasure {
    var lines: TextLayoutResult? = null
}

/** Half of one line's height, so a line that wraps keeps its words clear of the corners. */
private val ReachLineShape = RoundedCornerShape(16.dp)

/** The words of a [ReachLine] that say what pressing it does. */
internal fun AnnotatedString.Builder.appendAction(words: String, ink: Color) {
    withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)) {
        append(words)
    }
}
