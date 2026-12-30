package com.cashu.me.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.rememberReducedMotion

// Material 3 shared axis X: both faces travel 30dp in the same direction while
// the outgoing fades out quickly (90ms) and the incoming fades in over the
// remainder (210ms, delayed past the outgoing fade).
private const val SharedAxisDurationMillis = 300
private const val OutgoingFadeMillis = 90
private const val IncomingFadeMillis = 210
private val SharedAxisSlideDistance = 30.dp

/**
 * In-screen face swap used by Send/Receive flows, animated with the Material 3
 * shared axis X pattern (forward = travel toward Start, backward = toward End).
 *
 * Direction is inferred from a caller-provided [forward] predicate evaluated on
 * (initial, target). Default: any transition that increases the step ordinal is
 * forward — callers that don't have an ordinal can supply `{ _, _ -> true }`.
 *
 * Reduced motion collapses the slide to a plain cross-fade.
 */
@Composable
fun <T> TwoFaceScreen(
    targetState: T,
    modifier: Modifier = Modifier,
    forward: (initial: T, target: T) -> Boolean = { _, _ -> true },
    label: String = "two-face",
    /**
     * Faces with the same anatomy (a Bitcoin address either way, §8) swap
     * with a cross-fade in place instead of the shared-axis slide.
     */
    crossFade: (initial: T, target: T) -> Boolean = { _, _ -> false },
    content: @Composable (T) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val slidePx = with(LocalDensity.current) { SharedAxisSlideDistance.roundToPx() }
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            val swap = if (reducedMotion || crossFade(initialState, targetState)) {
                fadeIn(tween(SharedAxisDurationMillis))
                    .togetherWith(fadeOut(tween(SharedAxisDurationMillis)))
            } else {
                sharedAxisX(
                    slidePx = slidePx,
                    forward = forward(initialState, targetState),
                )
            }
            // The faces never animate their container's size. Where the host
            // constrains them (weight(1f)) it is moot; where it lets them wrap
            // (Send's compact input face), the host animates the sheet height
            // itself, and a second size spring here made that animation chase
            // this one's slow tail for ~700 ms on the way back.
            swap.using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        label = label,
        content = {
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) { content(it) }
        },
    )
}

/**
 * A face on its way out stops taking presses the moment it starts to leave.
 * AnimatedContent keeps the outgoing face composed, and hit-testable, until its
 * exit ends, so a quick second tap landed on a button the user had already left
 * and fired it again. Only the press is taken: a drag that starts there still
 * reaches the sheet, and a face the user turns back to takes presses again at once.
 *
 * A taken press stops there: Compose hands it to the topmost content only. In
 * AnimatedContent that is always the face being shown, which it moves to the top
 * of the stack even when the user turns back to a face still leaving, so the
 * presses this takes are only ones that land where the arriving face has nothing.
 * NavHost is different: a popped page stays on top of the one it uncovers, so
 * pages also step out of layout once they have faded out (see `page` in
 * CashuNavHost), and the page underneath takes the press.
 *
 * Only a leaving face carries the press catcher. One on a face being shown
 * would make its whole area a press target, and presses on its empty parts
 * would stop there instead of reaching what lies beneath (onboarding's ASCII
 * field, which bends under the finger).
 *
 * A leaving face is also out of the accessibility tree. TalkBack and switch
 * access press a control through its semantics, not the screen, so the focus
 * left on a button the user had just used answered a second double-tap.
 */
@Composable
internal fun AnimatedVisibilityScope.inertWhileLeaving(): Modifier {
    val faceTransition = transition
    if (faceTransition.targetState == EnterExitState.Visible) return Modifier
    return Modifier
        .takesPressesWhile(faceTransition) {
            faceTransition.targetState != EnterExitState.Visible
        }
        .clearAndSetSemantics {}
}

/**
 * A control that arrives in the spot the user just tapped takes no press for
 * the length of a face swap ([CashuMotion.SharedAxisDurationMs]), so the second
 * tap of a double tap lands on nothing instead of on what replaced the first
 * button (Review Import, then Import). It looks and reads as usual meanwhile:
 * the press is taken, the control is not disabled.
 *
 * The wait starts when the control first composes, and again whenever [key]
 * changes, for a control that stays put while its job changes (a button that
 * relabels in place). A face the user turns back to mid-swap is the one they
 * left, already settled, so it takes presses at once.
 */
@Composable
fun Modifier.settlesBeforePresses(key: Any? = Unit): Modifier {
    var settling by remember(key) { mutableStateOf(true) }
    LaunchedEffect(key) {
        awaitSwapSettled()
        settling = false
    }
    return if (settling) takesPressesWhile(key) { true } else this
}

/**
 * Suspends for the length of a face swap ([CashuMotion.SharedAxisDurationMs]),
 * counted on the frame clock the swap itself runs on, so a test clock that
 * steps the swap steps this wait with it.
 */
internal suspend fun awaitSwapSettled() {
    val start = withFrameMillis { it }
    while (withFrameMillis { it } - start < CashuMotion.SharedAxisDurationMs) Unit
}

/**
 * Takes every press that lands on this node or its children while [inert]
 * holds, read at the moment of the press, so nothing inside answers it. Only
 * the press is taken: a drag that starts there still moves what it would have.
 */
internal fun Modifier.takesPressesWhile(key: Any?, inert: () -> Boolean): Modifier = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (inert()) {
                event.changes.forEach { if (it.changedToDownIgnoreConsumed()) it.consume() }
            }
        }
    }
}

private fun sharedAxisX(slidePx: Int, forward: Boolean): ContentTransform {
    // Forward: incoming starts +30dp (from End) and settles at 0 while the
    // outgoing continues to -30dp — one continuous leftward motion. Backward
    // mirrors it rightward.
    val enterOffset = if (forward) slidePx else -slidePx
    val exitOffset = if (forward) -slidePx else slidePx
    return (
        slideInHorizontally(
            animationSpec = tween(SharedAxisDurationMillis, easing = FastOutSlowInEasing),
            initialOffsetX = { enterOffset },
        ) + fadeIn(
            tween(
                durationMillis = IncomingFadeMillis,
                delayMillis = OutgoingFadeMillis,
                easing = LinearOutSlowInEasing,
            ),
        )
    ).togetherWith(
        slideOutHorizontally(
            animationSpec = tween(SharedAxisDurationMillis, easing = FastOutSlowInEasing),
            targetOffsetX = { exitOffset },
        ) + fadeOut(
            tween(durationMillis = OutgoingFadeMillis, easing = FastOutLinearInEasing),
        ),
    )
}
