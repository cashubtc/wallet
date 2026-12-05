package com.cashu.me.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString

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

private const val ZeroWidthSpace = '\u200B'

/**
 * Keeps a [Text][androidx.compose.material3.Text] drawn with [withHostBreaks]
 * reading as [plain] to TalkBack and to tests: set on the Text's own modifier,
 * it takes the place of the drawn text's semantics. When [drawn] is unchanged
 * (no break points inserted), the text's default semantics already match.
 */
internal fun Modifier.plainTextSemantics(plain: String, drawn: String = ""): Modifier =
    if (drawn === plain) this else this.semantics { text = AnnotatedString(plain) }
