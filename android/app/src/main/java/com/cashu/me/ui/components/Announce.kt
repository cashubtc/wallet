package com.cashu.me.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Has TalkBack say [text] now. A polite live region speaks only when its
 * words change, so a re-check that comes back with the same result as the
 * one already on screen would otherwise pass in silence. Call this only in
 * that case, so a changed result isn't spoken twice.
 */
@Composable
fun rememberAccessibilityAnnouncer(): (String) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { text ->
            // Still the one way to repeat an unchanged result on demand.
            @Suppress("DEPRECATION")
            view.announceForAccessibility(text)
        }
    }
}
