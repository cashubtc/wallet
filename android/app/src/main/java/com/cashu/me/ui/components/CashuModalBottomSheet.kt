package com.cashu.me.ui.components

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import com.cashu.me.ui.theme.CashuTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Native sheet gestures and layout, with spatial motion for dismissal. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CashuModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    ),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    sheetGesturesEnabled: Boolean = true,
    properties: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties,
    onBackdropVisibilityChanged: (Boolean) -> Unit = {},
    /**
     * Insets the sheet pads its content by. The default includes the IME, so
     * the whole sheet rides above the keyboard. A flow whose faces pad for the
     * keyboard themselves passes a set without it, which keeps the sheet's
     * own height keyboard-blind (see WalletFlowSheetHost).
     */
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    /**
     * Whether the content sits on the sheet's own grey rather than the
     * canvas ([LocalOnSheetGround]). Worked out from [containerColor]; a
     * sheet whose colour animates between the two passes where it is going.
     */
    onSheetGround: Boolean = containerColor != MaterialTheme.colorScheme.background,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdropVisibilityChanged by rememberUpdatedState(onBackdropVisibilityChanged)
    // Hidden before the sheet's first show is its starting point, not a close.
    val hasBeenVisible = remember(sheetState) { booleanArrayOf(false) }
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.targetValue }.collect { target ->
            if (target != SheetValue.Hidden) {
                hasBeenVisible[0] = true
                backdropVisibilityChanged(true)
            } else if (hasBeenVisible[0]) {
                // Release depth when dismissal starts, including back and swipes.
                // A cancelled dismissal restores it when the sheet targets visible again.
                backdropVisibilityChanged(false)
            }
        }
    }
    val baseMotion = MaterialTheme.motionScheme
    val sheetMotion = remember(baseMotion) { SheetDismissMotionScheme(baseMotion) }
    // Material3 rebuilds the sheet's dialog, dropping everything composed in
    // it, whenever LocalDensity changes, and text size and display size both
    // change it. The content reads its own window's live density, and the
    // dialog uses this one only for its window elevation, so pin it: a size
    // change then re-lays the open sheet out instead of resetting it.
    val density = LocalDensity.current
    val sheetDensity = remember { Density(density.density, density.fontScale) }
    // Read here so the sheet recomposes as it turns down or back up.
    val closing = hasBeenVisible[0] && sheetState.targetValue == SheetValue.Hidden
    WithMotionScheme(sheetMotion) {
        CompositionLocalProvider(LocalDensity provides sheetDensity) {
            ModalBottomSheet(
                onDismissRequest = onDismissRequest,
                sheetState = sheetState,
                containerColor = containerColor,
                scrimColor = CashuTheme.colors.sheetScrim,
                sheetGesturesEnabled = sheetGesturesEnabled,
                properties = properties,
                contentWindowInsets = contentWindowInsets,
            ) {
                // A sheet on its way down answers no presses. Its content stays
                // live until the window goes, so a row on a flow sheet closing
                // for a hand-off (a pasted token on its way to the claim page)
                // started a second flow, or replaced where the first was going.
                // A sheet caught and pulled back up takes presses again at once.
                // It also leaves the accessibility tree, as a leaving face does
                // (see inertWhileLeaving): a TalkBack double-tap is no press.
                //
                // The guard wraps the content, never the sheet's own modifier:
                // Material lays that modifier out at the top of the window, as
                // tall as the sheet, and only moves what is inside it down to
                // the sheet. There it caught the taps meant for the dim area
                // above a tall sheet, and tapping outside Receive left it open.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .takesPressesWhile(sheetState) {
                            hasBeenVisible[0] && sheetState.targetValue == SheetValue.Hidden
                        }
                        .then(if (closing) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    val columnScope = this
                    // Buttons and content transitions retain the normal effects springs.
                    WithMotionScheme(baseMotion) {
                        CompositionLocalProvider(LocalOnSheetGround provides onSheetGround) {
                            columnScope.content()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Keep the sheet mounted until it has left the screen before selecting or navigating.
 * The first tap wins; cancellation never runs an action on an unfinished dismissal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberSheetDismissAction(sheetState: SheetState): SheetDismissAction {
    val action = remember(sheetState) { SheetDismissAction() }
    val pending = action.pending
    // Start after composition applies the disabled gesture state. Starting hide
    // inside onClick races the native draggable's cancellation when it is disabled.
    LaunchedEffect(sheetState, pending) {
        if (pending != null) {
            try {
                sheetState.hide()
                if (!sheetState.isVisible) pending()
            } finally {
                action.pending = null
            }
        }
    }
    return action
}

/**
 * Turns a sheet on its way down back up when [locked] engages before it has
 * gone, from wherever it is. A close the sheet then refused at its end (money
 * started moving during the slide) left it hidden with its window still over
 * the screen, taking every tap until a second Back.
 *
 * A rise that has started finishes even if the lock clears on the way up (a
 * payer's phone pulled away a moment after connecting): stopping it there left
 * the sheet frozen part-way down the screen. A rise cut short by a settle the
 * lock itself set off (a drag cancelled as gestures switched off) tries again
 * once that settle has stopped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeepSheetUpWhileLocked(sheetState: SheetState, locked: Boolean) {
    val currentLocked by rememberUpdatedState(locked)
    LaunchedEffect(sheetState) {
        // Null while there is nothing to turn back; otherwise whether the sheet
        // is still moving, so the end of an interrupting settle counts too.
        snapshotFlow {
            if (currentLocked && sheetState.targetValue == SheetValue.Hidden) {
                sheetState.isAnimationRunning
            } else {
                null
            }
        }.collect { turnBack ->
            if (turnBack != null) {
                try {
                    sheetState.show()
                } catch (cancelled: CancellationException) {
                    // A finger holding the sheet outranks this; once it lets go
                    // the sheet either refuses the close or settles and stops,
                    // and the flow above asks again.
                    currentCoroutineContext().ensureActive()
                }
            }
        }
    }
}

@Stable
class SheetDismissAction internal constructor() {
    internal var pending by mutableStateOf<(() -> Unit)?>(null)
    val isDismissing: Boolean get() = pending != null

    operator fun invoke(afterDismiss: () -> Unit) {
        if (!isDismissing) pending = afterDismiss
    }

    /**
     * A picker's choice: [choice] applies on the tap, so the screen behind
     * shows it while the sheet slides away (iOS), then [afterDismiss] runs
     * once the sheet has gone. A tap after the first is ignored, as with
     * [invoke].
     */
    fun choose(choice: () -> Unit, afterDismiss: () -> Unit) {
        if (isDismissing) return
        choice()
        pending = afterDismiss
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WithMotionScheme(scheme: MotionScheme, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme,
        motionScheme = scheme,
        shapes = MaterialTheme.shapes,
        typography = MaterialTheme.typography,
        content = content,
    )
}

/**
 * Material3 1.5.0-alpha23 uses fastEffectsSpec for hideMotionSpec in BottomSheet.kt.
 * That alpha spring makes a full-height translation appear to snap away. Reuse
 * the spatial dismissal already established by the wallet's payment sheets,
 * over once the sheet is off the screen ([UntilArrival]).
 * Remove this override when Material3 uses a spatial spec for sheet dismissal.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class SheetDismissMotionScheme(private val base: MotionScheme) : MotionScheme by base {
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = UntilArrival(base.slowSpatialSpec())
}

/**
 * [spring], over the moment it first reaches its target.
 *
 * A sheet closing on a bouncy spring passes the bottom of the screen in 0.3 s,
 * then settles below it, out of sight, for most of another second. Everything
 * waiting for the sheet to go waited for that too: the scanner or page it was
 * closing for, and the screen behind, which took no touches. The part that
 * shows is the spring's own.
 */
internal class UntilArrival<T>(private val spring: FiniteAnimationSpec<T>) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<T, V>,
    ): VectorizedFiniteAnimationSpec<V> = Vectorized(spring.vectorize(converter))

    private class Vectorized<V : AnimationVector>(
        private val spring: VectorizedFiniteAnimationSpec<V>,
    ) : VectorizedFiniteAnimationSpec<V> by spring {
        override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long {
            val settled = spring.getDurationNanos(initialValue, targetValue, initialVelocity)
            // A sheet's offset is one number; anything else keeps its spring whole.
            val from = (initialValue as? AnimationVector1D)?.value ?: return settled
            val to = (targetValue as? AnimationVector1D)?.value ?: return settled
            return (0L..settled step StepNanos).firstOrNull { time ->
                val at = (spring.getValueFromNanos(time, initialValue, targetValue, initialVelocity) as AnimationVector1D).value
                if (to >= from) at >= to else at <= to
            } ?: settled
        }
    }

    private companion object {
        /** A millisecond, well inside a frame. */
        const val StepNanos = 1_000_000L
    }
}
