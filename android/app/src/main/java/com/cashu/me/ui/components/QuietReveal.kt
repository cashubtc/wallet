package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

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
 * Holds the last non-null [value] for [key] so an exiting [QuietReveal] or
 * [androidx.compose.animation.AnimatedContent] keeps rendering its last
 * content while closing out, without leaking stale state across [key] changes.
 */
@Composable
fun <T> rememberLastNonNull(value: T?, key: Any? = Unit): T? {
    val held = remember(key) { arrayOfNulls<Any>(1) }
    if (value != null) held[0] = value
    @Suppress("UNCHECKED_CAST")
    return value ?: held[0] as? T
}
