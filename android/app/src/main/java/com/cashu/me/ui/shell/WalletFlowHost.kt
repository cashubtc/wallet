package com.cashu.me.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.KeepSheetUpWhileLocked
import com.cashu.me.ui.components.awaitSwapSettled
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade

/**
 * The money flows presented over the shell (iOS `WalletFlow` sheets).
 * These are native M3 modal bottom sheets, not pushed destinations:
 * Receive Ecash and Contactless wrap their content (≈ iOS `.medium` detent),
 * the others fill the sheet (≈ iOS `.large`).
 */
sealed interface WalletFlow {
    data object ReceiveEcash : WalletFlow
    data object ReceiveLightning : WalletFlow
    data object Send : WalletFlow
    data object SendEcash : WalletFlow
    data object Contactless : WalletFlow

    /**
     * Pay a nearby Cashu Request over Bitchat BLE, opened from Send's method
     * rows. Fills the sheet for the radar and review; its permission faces
     * shrink it back through `onCompactSheetChanged`.
     */
    data object BitchatPay : WalletFlow

    /**
     * Connect-a-mint, opened from the wallet-home empty state. Hosted here rather
     * than as a Home-local sheet so its URL step can hand off to the camera
     * through [WalletFlowHandoffCoordinator] — overlays render under the sheet's
     * dialog window, so the sheet has to close first.
     */
    data object ConnectMint : WalletFlow

    /**
     * Move ecash between two held mints (iOS `WalletFlow.transfer`). Fills the
     * sheet like Send Ecash: the keypad needs the height. [openedFromMintUrl]
     * is the mint whose row it was opened from, when it was. [pendingInvoice]
     * is the amountless invoice Send couldn't pay until that mint is funded;
     * a completed transfer hands it back to Send.
     */
    data class Transfer(
        val openedFromMintUrl: String? = null,
        val pendingInvoice: String? = null,
    ) : WalletFlow

    /** Whether the sheet wraps this flow's content rather than filling the screen. */
    val wrapsContent: Boolean
        get() = this != ReceiveLightning && this != SendEcash && this !is Transfer && this != BitchatPay
}

/**
 * A transition from the open flow sheet to a *different* surface.
 *
 * Two-tier rule: swapping content between flows assigns `activeFlow` directly
 * (the sheet stays up and AnimatedContent cross-fades); moving to any other
 * surface — camera overlay, full-screen claim page, a pushed route or tab —
 * parks the destination here so the sheet's hide animation completes before
 * the new surface mounts. Camera overlays render in the activity window,
 * underneath the sheet's dialog window, and a page mounted under a
 * still-dismissing sheet plays two animations at once. The one exception is
 * [WalletFlowHandoffCoordinator.reveal]: a page put in place at once under a
 * full-height sheet, which hides it until it slides off.
 */
internal sealed interface FlowHandoffDestination {
    data class Scanner(val target: ScannerTarget) : FlowHandoffDestination

    data class ReceiveDetail(val token: String) : FlowHandoffDestination
    data class NavRoute(val route: String) : FlowHandoffDestination
    data class NavTab(val tab: TopTab) : FlowHandoffDestination

    /** A flow opened from the screen behind while the last sheet slid away. */
    data class Flow(val flow: WalletFlow) : FlowHandoffDestination
}

/**
 * Defers a [FlowHandoffDestination] until the modal sheet's hide animation has
 * completed. Consume-once; a second [request] before the sheet starts down
 * replaces the first (last wins).
 *
 * Once the sheet is on its way down, whether for a hand-off or a plain close,
 * further requests are dropped: a late result from the flow being closed (a
 * pasted token routed after its typing pause) would otherwise turn the user's
 * close into the claim page. A sheet caught and pulled back up takes them again.
 *
 * While a sheet slides down to open a waiting page, the screen behind takes
 * presses once the first swap's length has passed (see [WalletFlowSheetHost]),
 * and the user's press wins: [cancel] drops the waiting page, and what the
 * press opens there is [park]ed to open once the sheet has gone instead.
 */
internal class WalletFlowHandoffCoordinator {
    private var pending by mutableStateOf<FlowHandoffDestination?>(null)

    /** The sheet is sliding off a page that is already in place ([reveal]). */
    private var revealing by mutableStateOf(false)

    /** Whether the flow sheet is on its way down. Kept by the sheet's host. */
    var sheetClosing by mutableStateOf(false)

    /**
     * Counts closes caught and pulled back up. The flow sees this even when
     * the sheet comes back within the frame it started down, which
     * [sheetClosing] alone can miss.
     */
    var sheetReturns by mutableIntStateOf(0)
        private set

    /** Whether the sheet is on its way down to open a waiting page, or off one. */
    val handingOff: Boolean get() = sheetClosing && (pending != null || revealing)

    fun request(destination: FlowHandoffDestination, close: () -> Unit) {
        if (sheetClosing) return
        pending = destination
        close()
    }

    /**
     * Shows a page the flow leads straight to (the invoice just made on
     * Receive's keypad) without a stop on the screen behind: [open] puts it in
     * place under the sheet, with no transition of its own, and the sheet
     * slides off it. For a full-height sheet only, which hides it until then.
     */
    fun reveal(open: () -> Unit, close: () -> Unit) {
        if (sheetClosing) return
        revealing = true
        open()
        close()
    }

    /**
     * The sheet is showing, or showing again. A close caught on its way down
     * and pulled back up never ends, so the page waiting on it is dropped
     * instead of opening at the next close, whenever that comes; the flow
     * asks again (Receive routes its token after the usual pause).
     */
    fun sheetShown() {
        if (!sheetClosing) return
        pending = null
        revealing = false
        sheetClosing = false
        sheetReturns++
    }

    /** A press on the screen behind the closing sheet: the waiting page is dropped. */
    fun cancel() {
        if (sheetClosing) pending = null
    }

    /**
     * Something the user opened from the screen behind while the sheet slides
     * away. It opens once the sheet has gone, in place of anything waiting.
     */
    fun park(destination: FlowHandoffDestination) {
        pending = destination
    }

    fun completeDismissal(dispatch: (FlowHandoffDestination) -> Unit) {
        revealing = false
        pending.also { pending = null }?.let(dispatch)
    }
}

/**
 * Single ModalBottomSheet hosting whichever flow is active. Keeping one sheet
 * (instead of one per flow) lets Send → Send Ecash swap content inside the
 * open sheet rather than tearing the window down and re-presenting.
 *
 * [dismissLocked] blocks swipe/scrim/back dismissal while money is moving
 * (a payment mid-melt must not lose its UI to an accidental drag).
 *
 * Content receives a `close` lambda that plays the hide animation before
 * clearing the flow — callbacks must use it instead of clearing state
 * directly, or the sheet vanishes with a hard cut.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalletFlowSheetHost(
    flow: WalletFlow?,
    dismissLocked: Boolean,
    onBackdropVisibilityChanged: (Boolean) -> Unit,
    onDismissed: () -> Unit,
    snackbarHostState: SnackbarHostState,
    compactContent: Boolean = flow?.wrapsContent != false,
    // The sheet is closing to open a page (WalletFlowHandoffCoordinator).
    handingOff: Boolean = false,
    content: @Composable (flow: WalletFlow, close: () -> Unit) -> Unit,
) {
    if (flow == null) return
    val locked by rememberUpdatedState(dismissLocked)
    val backdropVisibilityChanged by rememberUpdatedState(onBackdropVisibilityChanged)
    // Stable lambda: rememberModalBottomSheetState keys its saver on it.
    val confirmValueChange = remember {
        { value: SheetValue ->
            val canChange = value != SheetValue.Hidden || !locked
            if (canChange && value == SheetValue.Hidden) {
                // This is the earliest common point for scrim taps, back,
                // swipes, and programmatic closes. Release the blur before
                // the sheet starts travelling instead of waiting for a later
                // snapshot observation or the completed dismissal callback.
                backdropVisibilityChanged(false)
            }
            canChange
        }
    }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = confirmValueChange,
    )
    val dismiss = rememberSheetDismissAction(sheetState)
    KeepSheetUpWhileLocked(sheetState, locked = dismissLocked)
    val close: () -> Unit = { dismiss(onDismissed) }
    // Held from the moment a hand-off starts the sheet down until it has gone,
    // so a press that cancels the waiting page doesn't lock the screen again.
    var handOffHide by remember { mutableStateOf(false) }
    if (!dismiss.isDismissing) handOffHide = false else if (handingOff) handOffHide = true
    // The compact and full-height sheets wear different grounds; a flow that
    // grows from one into the other (Send, once a destination resolves) used
    // to switch colour in the same frame it grew.
    val containerColor by animateColorAsState(
        targetValue = if (compactContent) CashuTheme.colors.compactSheetContainer
            else MaterialTheme.colorScheme.background,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "wallet-sheet-container",
    )
    // Send is keyboard-blind at the sheet level: its input face pads for the
    // IME itself, and its full-height faces must measure against the whole
    // window even while the keyboard is still on its way out. With the IME in
    // the sheet's insets, the full-height column grew again as the keyboard
    // left, and the bottom-anchored sheet dipped and climbed while its
    // animated height caught up.
    val sheetInsets = BottomSheetDefaults.modalWindowInsets
    val imeInsets = WindowInsets.ime
    // Receive's token field has the same shape: keyboard-aware sheet insets
    // snapped the compact sheet to the top in one frame before the keyboard
    // had even started to slide; its content pads for the keyboard itself.
    val keyboardBlind = flow == WalletFlow.Send || flow == WalletFlow.ReceiveEcash
    CashuModalBottomSheet(
        onDismissRequest = { if (!dismissLocked) onDismissed() },
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing && !dismissLocked,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !dismissLocked,
            shouldDismissOnClickOutside = !dismissLocked,
        ),
        containerColor = containerColor,
        // Where the colour is going, not where it is mid-way: a QR card picks
        // its outline from it, and should not change it as it settles.
        onSheetGround = compactContent,
        onBackdropVisibilityChanged = onBackdropVisibilityChanged,
        contentWindowInsets = { if (keyboardBlind) sheetInsets.exclude(imeInsets) else sheetInsets },
    ) {
        PassesTouchesThroughWhile(handOffHide)
        CompactSheetContent {
            Box(modifier = Modifier.fillMaxWidth()) {
                AnimatedContent(
                    targetState = flow,
                    transitionSpec = {
                        quietFade()
                    },
                    label = "wallet-flow",
                ) { current ->
                    // The flow being replaced keeps no live buttons while it fades.
                    Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                        content(current, close)
                    }
                }
                // Errors remain local to the active flow; confirmation
                // toasts use the app-level pass-through overlay window.
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

/**
 * A sheet sliding down to open a waiting page (the scanner, the claim page)
 * lets presses through to the screen behind it, so a tap there reaches what
 * it lands on and the waiting page is cancelled. One sliding off a page that
 * is already in place does too, so the page answers from the start. Only its
 * programmatic hand-off closes do this; those turn the sheet's gestures off
 * first, so no drag is ever under way. The sheet's own hide, Back, and
 * accessibility are untouched: the window stays focused, and its content
 * already left the accessibility tree when it started down.
 *
 * For the first swap's length the window still takes presses, as a control
 * arriving where the user just tapped does: the screen behind arrives under
 * the finger, and the second tap of a double tap on Scan would otherwise
 * land on whatever lies under the Scan row.
 */
@Composable
private fun PassesTouchesThroughWhile(active: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    var passing by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        passing = false
        if (active) {
            awaitSwapSettled()
            passing = true
        }
    }
    DisposableEffect(window, passing) {
        val passThrough = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (passing) window?.addFlags(passThrough) else window?.clearFlags(passThrough)
        onDispose { }
    }
}
