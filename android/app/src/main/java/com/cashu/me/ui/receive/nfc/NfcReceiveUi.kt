package com.cashu.me.ui.receive.nfc

import com.cashu.me.ui.components.findActivity
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Nfc
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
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
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.receive.isNfcTransferActive
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

private const val NfcIndicatorResizeMillis = 220
private const val NfcIndicatorFadeOutMillis = 90
private const val NfcIndicatorFadeInMillis = 150
private const val NfcIndicatorFadeInDelayMillis = 60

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

@Composable
fun NfcReceiveIndicator(coordinator: NfcReceiveCoordinator, modifier: Modifier = Modifier) {
    val state by coordinator.state.collectAsState()
    NfcReceiveIndicatorContent(state = state, modifier = modifier)
}

@Composable
internal fun NfcReceiveIndicatorContent(state: NfcReceiveState, modifier: Modifier = Modifier) {
    val reducedMotion = rememberReducedMotion()
    val active = state.phase in setOf(
        NfcReceivePhase.Waiting,
        NfcReceivePhase.Connected,
        NfcReceivePhase.Receiving,
        NfcReceivePhase.Validating,
        NfcReceivePhase.Redeeming,
        NfcReceivePhase.Converting,
    )
    val indicatorColor by animateColorAsState(
        targetValue = if (active) CashuTheme.colors.pendingContainer else MaterialTheme.colorScheme.surfaceContainer,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "nfc-indicator-color",
    )
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = if (reducedMotion) {
                Modifier.testTag("nfcReceiveIndicatorSurface")
            } else {
                Modifier
                    .testTag("nfcReceiveIndicatorSurface")
                    .animateContentSize(
                        animationSpec = tween(
                            durationMillis = NfcIndicatorResizeMillis,
                            easing = FastOutSlowInEasing,
                        ),
                        alignment = Alignment.Center,
                    )
            },
            shape = MaterialTheme.shapes.small,
            color = indicatorColor,
        ) {
            Row(
                modifier = Modifier
                    .testTag("nfcReceiveIndicatorContent")
                    .padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.snug,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Nfc,
                    contentDescription = null,
                    tint = if (active) CashuTheme.colors.onPendingContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                AnimatedContent(
                    targetState = state.phase to (state.message ?: if (active) {
                        "Ask the sender to hold their phone near yours."
                    } else {
                        "Open this request with NFC enabled."
                    }),
                    transitionSpec = {
                        if (reducedMotion) {
                            (EnterTransition.None togetherWith ExitTransition.None).using(null)
                        } else {
                            (
                                fadeIn(
                                    tween(
                                        durationMillis = NfcIndicatorFadeInMillis,
                                        delayMillis = NfcIndicatorFadeInDelayMillis,
                                        easing = LinearOutSlowInEasing,
                                    ),
                                ) togetherWith fadeOut(
                                    tween(
                                        durationMillis = NfcIndicatorFadeOutMillis,
                                        easing = FastOutLinearInEasing,
                                    ),
                                )
                            ).using(null)
                        }
                    },
                    contentAlignment = Alignment.Center,
                    label = "nfc-indicator-content",
                ) { (_, line) ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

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
        doneLabel = if (phase == NfcReceivePhase.Failure) "Try again" else "Done",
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
