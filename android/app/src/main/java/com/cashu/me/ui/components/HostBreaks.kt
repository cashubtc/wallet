package com.cashu.me.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * [text] with somewhere to wrap inside each web address it holds: a
 * zero-width space before each dot and after each hyphen between letters, so
 * "mint.northwind-industries-holdings.example.com" wraps as
 * "mint.northwind-industries-" / "holdings" / ".example.com" rather than
 * mid-word ("industr" / "ies"). Android's line breaker otherwise splits a long
 * host wherever the line runs out. A sentence's own full stops, and the dots in
 * numbers ("1.4.0", "2.5"), are left alone.
 *
 * For drawing only: copy, semantics and tests keep the plain text
 * ([plainTextSemantics]).
 */
internal fun withHostBreaks(text: String): String {
    var out: StringBuilder? = null
    for (index in text.indices) {
        val char = text[index]
        val breakBefore = char == '.' &&
            index > 0 && text[index - 1].isLetterOrDigit() &&
            index + 1 < text.length && text[index + 1].isLetter()
        val breakAfter = char == '-' &&
            index > 0 && text[index - 1].isLetter() &&
            index + 1 < text.length && text[index + 1].isLetter()
        if (breakBefore || breakAfter) {
            val builder = out ?: StringBuilder(text.length + 8).also {
                it.append(text, 0, index)
                out = it
            }
            if (breakBefore) builder.append(ZeroWidthSpace)
            builder.append(char)
            if (breakAfter) builder.append(ZeroWidthSpace)
        } else {
            out?.append(char)
        }
    }
    return out?.toString() ?: text
}

/**
 * [withHostBreaks] for a sentence: an address that [fits] on a line of its own
 * stays whole, and only a longer one is given somewhere to wrap. Offered to a
 * short one, the breaks split it where a space would do: "From mint.minibits" /
 * ".cash, ₿2 network fee".
 */
internal fun withHostBreaks(text: String, fits: (String) -> Boolean): String {
    if (withHostBreaks(text) === text) return text
    return text.split(' ').joinToString(" ") { word ->
        val broken = withHostBreaks(word)
        if (broken === word || fits(word)) word else broken
    }
}

/**
 * [text] as the centred lines' column draws it in [style], measuring any
 * address in it against the column ([detailLineWidth]). [reserved] is room
 * something beside the words takes.
 */
@Composable
internal fun detailLineText(text: String, style: TextStyle, reserved: Dp = 0.dp): String {
    // Most lines hold no address, and nothing is measured for them.
    if (withHostBreaks(text) === text) return text
    val measurer = rememberTextMeasurer()
    val room = detailLineWidth() - with(LocalDensity.current) { reserved.roundToPx() }
    return remember(text, style, room, measurer) {
        withHostBreaks(text) { word -> measurer.measure(word, style, softWrap = false, maxLines = 1).size.width <= room }
    }
}

private const val ZeroWidthSpace = '\u200B'

/**
 * Keeps a [Text][androidx.compose.material3.Text] drawn with [withHostBreaks]
 * reading as [plain] to TalkBack and to tests: set on the Text's own modifier,
 * it takes the place of the drawn text's semantics. When [drawn] is unchanged
 * (no break points inserted), the text's default semantics already match.
 */
internal fun Modifier.plainTextSemantics(plain: String, drawn: String = ""): Modifier =
    if (drawn === plain) this else this.semantics { text = AnnotatedString(plain) }
