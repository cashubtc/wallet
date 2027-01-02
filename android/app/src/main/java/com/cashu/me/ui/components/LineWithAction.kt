package com.cashu.me.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle

/**
 * A status line that is also a button: grey [words], then the part a press is
 * about in ink, semibold and underlined ("Nearby is off. Turn on Bluetooth",
 * "NFC is off. Open Settings"). The whole line takes the press.
 */
@Composable
internal fun lineWithAction(words: String, action: String): AnnotatedString {
    val ink = MaterialTheme.colorScheme.onSurface
    return buildAnnotatedString {
        append(words)
        append(" ")
        withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)) {
            append(action)
        }
    }
}
