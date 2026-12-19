package com.cashu.me.ui.receive.nfc

import com.cashu.me.ui.components.findActivity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.Core.NfcReceive.CashuNfcHostApduService
import com.cashu.me.Core.NfcReceive.NfcReceiveCoordinator
import com.cashu.me.Core.NfcReceive.NfcReceivePhase
import com.cashu.me.Core.NfcReceive.NfcReceiveState
import com.cashu.me.Models.CashuRequest
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.SegmentItem
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.receive.isNfcTransferActive
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec
import androidx.compose.runtime.getValue

@Composable
fun NfcReceiveLifecycle(
    coordinator: NfcReceiveCoordinator,
    request: CashuRequest,
    settlementMintUrl: String?,
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Payment history is updated immediately before the coordinator publishes
    // Success. Key the HCE session only to signed-request fields so that update
    // cannot dispose the processing overlay and expose the QR screen for a frame.
    DisposableEffect(
        activity,
        lifecycle,
        coordinator,
        request.id,
        request.encoded,
        request.amount,
        request.unit,
        request.mints,
        request.memo,
        settlementMintUrl,
    ) {
        val adapter = NfcAdapter.getDefaultAdapter(context)
        val component = ComponentName(context, CashuNfcHostApduService::class.java)
        fun resume() {
            coordinator.activate(request, settlementMintUrl)
            if (coordinator.isAdvertising && activity != null && adapter?.isEnabled == true) {
                runCatching { CardEmulation.getInstance(adapter).setPreferredService(activity, component) }
                if (Build.VERSION.SDK_INT >= 35) {
                    runCatching {
                        adapter.setDiscoveryTechnology(activity, NfcAdapter.FLAG_READER_DISABLE, NfcAdapter.FLAG_LISTEN_KEEP)
                    }
                }
            }
        }
        fun pause() {
            if (activity != null && adapter != null) {
                runCatching { CardEmulation.getInstance(adapter).unsetPreferredService(activity) }
                if (Build.VERSION.SDK_INT >= 35) runCatching { adapter.resetDiscoveryTechnology(activity) }
            }
            coordinator.deactivate()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE -> pause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        onDispose {
            lifecycle.removeObserver(observer)
            pause()
        }
    }
}

/** What the Tap segment on a Cashu Request shows. [Hidden] draws nothing. */
internal enum class TapReceiveLook { Ready, NeedsAmount, NfcOff, NeedsDefaultMint, Hidden }

/**
 * The Tap segment's look for an NFC [NfcReceivePhase], mapped from the phase
 * alone, never from the coordinator's message. Null for
 * [NfcReceivePhase.Inactive], which is the gap between two sessions (the
 * request was just edited, or the app is coming back to the front): the
 * segment keeps what it showed. A transfer in progress keeps the ready look,
 * under the full-screen overlay.
 */
internal fun NfcReceivePhase.tapReceiveLook(): TapReceiveLook? = when (this) {
    NfcReceivePhase.Unavailable -> TapReceiveLook.Hidden
    NfcReceivePhase.Disabled -> TapReceiveLook.NfcOff
    NfcReceivePhase.NeedsAmount -> TapReceiveLook.NeedsAmount
    NfcReceivePhase.NeedsDefaultMint -> TapReceiveLook.NeedsDefaultMint
    NfcReceivePhase.Inactive -> null
    NfcReceivePhase.Waiting,
    NfcReceivePhase.Connected,
    NfcReceivePhase.Receiving,
    NfcReceivePhase.Validating,
    NfcReceivePhase.Redeeming,
    NfcReceivePhase.Converting,
    NfcReceivePhase.Success,
    NfcReceivePhase.Failure -> TapReceiveLook.Ready
}

/**
 * The look before this screen's first session has started, from what the
 * hardware allows ([NfcReceiveCoordinator.availability]) and whether the
 * request has an amount, so the page opens with the segment it will keep.
 */
internal fun tapReceiveLookBeforeSession(availability: NfcReceivePhase, hasAmount: Boolean): TapReceiveLook =
    when (availability) {
        NfcReceivePhase.Unavailable -> TapReceiveLook.Hidden
        NfcReceivePhase.Disabled -> TapReceiveLook.NfcOff
        else -> if (hasAmount) TapReceiveLook.Ready else TapReceiveLook.NeedsAmount
    }

/** The line under "Receive by tap" for each look. */
internal fun TapReceiveLook.supportingLine(): String = when (this) {
    TapReceiveLook.Ready, TapReceiveLook.Hidden -> TapReceiveCopy.Ready
    TapReceiveLook.NeedsAmount -> TapReceiveCopy.NeedsAmount
    TapReceiveLook.NfcOff -> TapReceiveCopy.NfcOff
    TapReceiveLook.NeedsDefaultMint -> TapReceiveCopy.NeedsDefaultMint
}

/** The Tap segment's words. Short list lines, no closing period, as Receive's method rows. */
internal object TapReceiveCopy {
    const val Title = "Receive by tap"
    const val Ready = "Ask the sender to hold their phone near yours"
    const val NeedsAmount = "Add an amount to turn it on"
    const val NfcOff = "Turn on NFC to use it"
    const val NeedsDefaultMint = "Choose a default mint to use it"
}

/**
 * The Tap segment's look for this request, following [coordinator]. Between
 * two sessions it keeps the look it had; before the first it starts from the
 * hardware and the request. [TapReceiveLook.Hidden] when tap isn't [offered].
 */
@Composable
internal fun rememberTapReceiveLook(
    coordinator: NfcReceiveCoordinator,
    offered: Boolean,
    hasAmount: Boolean,
): TapReceiveLook {
    val state by coordinator.state.collectAsState()
    val held = remember { arrayOfNulls<TapReceiveLook>(1) }
    val look = state.phase.tapReceiveLook()
        ?: held[0]
        ?: tapReceiveLookBeforeSession(coordinator.availability(), hasAmount)
    held[0] = look
    return if (offered) look else TapReceiveLook.Hidden
}

/** Opens the system's NFC switch, or the wireless settings where a phone has no NFC page. */
internal fun Context.openNfcSettings() {
    runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}

/**
 * "Receive by tap" on a Cashu Request: a 40 dp badge with the NFC glyph, in
 * ink when a tap would work and in secondary ink otherwise, and a line that
 * says what to do. The line cross-fades and the badge re-tints when the look
 * changes. [onClick] makes the whole segment the way to fix it (add an amount,
 * turn NFC on). While closing, it keeps the last look it showed.
 */
@Composable
internal fun TapReceiveSegment(
    look: TapReceiveLook,
    shape: Shape,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val shown = remember { arrayOf(look) }
    if (look != TapReceiveLook.Hidden) shown[0] = look
    val current = shown[0]
    val ready = current == TapReceiveLook.Ready
    val glyphTint by animateColorAsState(
        targetValue = if (ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = quietSpec(),
        label = "tap-badge-tint",
    )
    SegmentItem(
        shape = shape,
        onClick = onClick,
        modifier = modifier
            .testTag(TapReceiveSegmentTag)
            .semantics { liveRegion = LiveRegionMode.Polite },
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(TapBadgeSize)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Nfc,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(TapGlyphSize),
                )
            }
        },
        supportingContent = {
            AnimatedContent(
                targetState = current.supportingLine(),
                transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
                label = "tap-line",
            ) { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = morphBlur(),
                )
            }
        },
    ) {
        Text(
            text = TapReceiveCopy.Title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

internal const val TapReceiveSegmentTag = "nfcReceiveSegment"
private val TapBadgeSize = 40.dp
private val TapGlyphSize = 24.dp

@Composable
fun NfcReceiveOverlay(
    coordinator: NfcReceiveCoordinator,
    successAmountLabel: String?,
    successMintName: String?,
    onSuccessDone: () -> Unit,
) {
    val state by coordinator.state.collectAsState()
    val visible = state.phase in setOf(
        NfcReceivePhase.Connected,
        NfcReceivePhase.Receiving,
        NfcReceivePhase.Validating,
        NfcReceivePhase.Redeeming,
        NfcReceivePhase.Converting,
        NfcReceivePhase.Success,
        NfcReceivePhase.Failure,
    )
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(state.phase) {
        if (state.phase == NfcReceivePhase.Connected) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = visible
    // Host inside a full-screen Dialog so the overlay always renders above
    // ActivityDetailSheet's ModalBottomSheet window when opened from History.
    if (transitionState.currentState || transitionState.targetState) {
        Dialog(
            onDismissRequest = {
                when (state.phase) {
                    NfcReceivePhase.Success -> onSuccessDone()
                    NfcReceivePhase.Failure -> coordinator.clearResult()
                    else -> Unit
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = !state.phase.isNfcTransferActive(),
                dismissOnClickOutside = false,
            ),
        ) {
            // The window outlives the overlay's fade-out, full screen; once it
            // starts to leave, taps and Back go to the screen it uncovers.
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            val leaving = !transitionState.targetState
            DisposableEffect(window, leaving) {
                val passThrough = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                if (leaving) window?.addFlags(passThrough) else window?.clearFlags(passThrough)
                onDispose { }
            }
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(quietSpec()),
                exit = fadeOut(quietSpec()),
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    NfcReceiveOverlayContent(
                        state = state,
                        successAmountLabel = successAmountLabel,
                        successMintName = successMintName,
                        onSuccessDone = onSuccessDone,
                        onRetry = coordinator::clearResult,
                    )
                }
            }
        }
    }
}

@Composable
internal fun NfcReceiveOverlayContent(
    state: NfcReceiveState,
    successAmountLabel: String?,
    successMintName: String?,
    onSuccessDone: () -> Unit,
    onRetry: () -> Unit,
) {
    // Keep one status screen mounted throughout the transfer. The spinner,
    // title and receipt share the same slots, including the keep-together beat.
    val phase = state.phase
    val transferInProgress = phase == NfcReceivePhase.Connected || phase == NfcReceivePhase.Receiving
    PaymentStatusScreen(
        phase = when (phase) {
            NfcReceivePhase.Success -> PaymentStatusPhase.Success
            NfcReceivePhase.Failure -> PaymentStatusPhase.Failure
            else -> PaymentStatusPhase.Processing
        },
        title = when (phase) {
            NfcReceivePhase.Connected, NfcReceivePhase.Receiving -> "Keep phones together"
            NfcReceivePhase.Success -> "Payment Received!"
            NfcReceivePhase.Failure -> "Payment failed"
            NfcReceivePhase.Validating -> "Checking payment"
            NfcReceivePhase.Redeeming -> "Securing ecash"
            NfcReceivePhase.Converting -> "Moving to your default mint"
            else -> "Processing…"
        },
        detail = when {
            transferInProgress -> "Do not move either phone until the transfer finishes."
            phase == NfcReceivePhase.Failure -> state.message ?: "The payment could not be received."
            phase == NfcReceivePhase.Success -> null
            else -> "Transfer complete — you can move the phones apart."
        },
        successAmount = successAmountLabel,
        doneLabel = if (phase == NfcReceivePhase.Failure) "Try Again" else "Done",
        onDone = when (phase) {
            NfcReceivePhase.Success -> onSuccessDone
            NfcReceivePhase.Failure -> onRetry
            else -> null
        },
        rows = if (phase == NfcReceivePhase.Success) {
            {
                CashuRequestReceiptRows(
                    amountLabel = null,
                    mintName = successMintName,
                )
            }
        } else {
            null
        },
    )
}
