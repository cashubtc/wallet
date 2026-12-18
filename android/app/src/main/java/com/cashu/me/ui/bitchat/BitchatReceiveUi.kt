package com.cashu.me.ui.bitchat

import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.Core.Bitchat.BitchatPermissions
import com.cashu.me.Models.CashuRequest
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSpec
import com.cashu.me.ui.theme.rememberReducedMotion

/** A payment is arriving: the request must hold still and the screen must not be left. */
fun BitchatReceivePhase.isBitchatTransferActive(): Boolean = this in setOf(
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting,
)

/**
 * The phases that take the full-screen overlay. Connected is deliberately
 * absent: the sender is still on their review screen, and the receiver needs
 * the request (and the safety code on its pill) in view to read it aloud.
 */
internal fun BitchatReceivePhase.raisesBitchatOverlay(): Boolean =
    isBitchatTransferActive() || this == BitchatReceivePhase.Success || this == BitchatReceivePhase.Failure

/**
 * Keeps the session up while a payment that started under it is still
 * landing, even if the request itself stops offering Bitchat (a one-shot
 * request just got paid), mirroring the NFC rule.
 */
fun shouldKeepBitchatSessionMounted(offerBitchatReceive: Boolean, phase: BitchatReceivePhase): Boolean =
    offerBitchatReceive || phase.raisesBitchatOverlay()

/**
 * Advertises [request] over Bitchat while the request screen is in front:
 * ON_RESUME activates, ON_PAUSE and leaving deactivate. Keyed only on the
 * signed request's terms, never on its received payments, so recording a
 * payment cannot tear down the session showing that payment's success.
 */
@Composable
fun BitchatReceiveLifecycle(
    coordinator: BitchatPaymentCoordinator,
    request: CashuRequest,
    settlementMintUrl: String?,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(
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
        val observer = LifecycleEventObserver { _, event ->
            val phase = coordinator.receiveState.value.phase
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (!phase.raisesBitchatOverlay()) {
                        coordinator.activateReceive(request, settlementMintUrl)
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    // Never tear down the radio or cancel settlement while ecash is landing
                    // or the payment receipt is still on screen.
                    if (!phase.raisesBitchatOverlay()) {
                        coordinator.deactivateReceive()
                    }
                }
                else -> Unit
            }
        }
        // A new observer is caught up to the current state, so a screen opened
        // in the foreground receives ON_RESUME here.
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            coordinator.deactivateReceive()
        }
    }
}

/**
 * The calm Bitchat line under a request's NFC line: the name this phone
 * advertises and the safety code a payer will compare against. Tapping it
 * edits the name. Asks for Bluetooth when it is missing, and draws nothing
 * on a phone that can't do BLE.
 */
@Composable
fun BitchatReceiveIndicator(
    coordinator: BitchatPaymentCoordinator,
    onPermissionGranted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by coordinator.receiveState.collectAsState()
    val context = LocalContext.current
    var nicknameOpen by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onPermissionGranted() }
    BitchatReceiveIndicatorContent(
        state = state,
        modifier = modifier,
        onEditNickname = {
            coordinator.refreshIdentityMetadata()
            nicknameOpen = true
        },
        onEnableBluetooth = { launcher.launch(BitchatPermissions.requiredPermissions()) },
        onOpenBluetoothSettings = {
            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        },
    )
    if (nicknameOpen) {
        BitchatIdentitySheet(
            coordinator = coordinator,
            onDismiss = { nicknameOpen = false },
            includeRememberedReceivers = false,
        )
    }
}

private enum class IndicatorKind { Advertising, SenderConnected, NeedsPermission, BluetoothOff, Hidden }

private fun BitchatReceiveState.indicatorKind(): IndicatorKind = when (phase) {
    BitchatReceivePhase.Broadcasting -> IndicatorKind.Advertising
    BitchatReceivePhase.Connected -> IndicatorKind.SenderConnected
    // Under the overlay; keep the last calm face rather than collapsing.
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting,
    BitchatReceivePhase.Success,
    BitchatReceivePhase.Failure -> IndicatorKind.Advertising
    BitchatReceivePhase.PermissionRequired -> IndicatorKind.NeedsPermission
    BitchatReceivePhase.BluetoothOff -> IndicatorKind.BluetoothOff
    BitchatReceivePhase.Inactive,
    BitchatReceivePhase.Unavailable -> IndicatorKind.Hidden
}

@Composable
internal fun BitchatReceiveIndicatorContent(
    state: BitchatReceiveState,
    modifier: Modifier = Modifier,
    onEditNickname: () -> Unit = {},
    onEnableBluetooth: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
) {
    val kind = state.indicatorKind()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(kind) {
        if (kind == IndicatorKind.SenderConnected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val reducedMotion = rememberReducedMotion()
    AnimatedVisibility(
        visible = kind != IndicatorKind.Hidden,
        modifier = modifier.fillMaxWidth(),
        enter = fadeIn(quietSpec()) + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut(quietSpec()) + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        val connected = kind == IndicatorKind.SenderConnected
        // A sender on the line is payment state, tinted like NFC's active pill.
        val container by animateColorAsState(
            targetValue = if (connected) CashuTheme.colors.pendingContainer else MaterialTheme.colorScheme.surfaceContainer,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "bitchat-indicator-color",
        )
        val action: (() -> Unit)? = when (kind) {
            IndicatorKind.Advertising, IndicatorKind.SenderConnected -> onEditNickname
            IndicatorKind.NeedsPermission -> onEnableBluetooth
            IndicatorKind.BluetoothOff -> onOpenBluetoothSettings
            IndicatorKind.Hidden -> null
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val surfaceModifier = Modifier
                .heightIn(min = 40.dp)
                .testTag("bitchatReceiveIndicator")
                .then(
                    if (reducedMotion) {
                        Modifier
                    } else {
                        Modifier.animateContentSize(
                            animationSpec = tween(durationMillis = IndicatorResizeMillis, easing = FastOutSlowInEasing),
                            alignment = Alignment.Center,
                        )
                    },
                )
            val content: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.snug,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                ) {
                    Icon(
                        imageVector = when (kind) {
                            IndicatorKind.SenderConnected -> Icons.Outlined.BluetoothConnected
                            IndicatorKind.NeedsPermission, IndicatorKind.BluetoothOff -> Icons.Outlined.BluetoothDisabled
                            else -> Icons.Outlined.Bluetooth
                        },
                        contentDescription = null,
                        tint = if (connected) CashuTheme.colors.onPendingContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    AnimatedContent(
                        targetState = kind,
                        transitionSpec = { quietFade().using(null) },
                        contentAlignment = Alignment.Center,
                        label = "bitchat-indicator-line",
                    ) { shown ->
                        IndicatorLine(kind = shown, state = state)
                    }
                }
            }
            if (action != null) {
                Surface(
                    onClick = action,
                    modifier = surfaceModifier.clearAndSetSemantics {
                        role = Role.Button
                        contentDescription = indicatorDescription(kind, state)
                    },
                    shape = MaterialTheme.shapes.small,
                    color = container,
                    content = content,
                )
            } else {
                Surface(modifier = surfaceModifier, shape = MaterialTheme.shapes.small, color = container, content = content)
            }
        }
    }
}

/** The NFC pill's resize timing, so the two lines change size together. */
private const val IndicatorResizeMillis = 220

@Composable
private fun IndicatorLine(kind: IndicatorKind, state: BitchatReceiveState) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val mono = CashuTheme.type.monoCaption
    val codeStyle = SpanStyle(fontFamily = mono.fontFamily, fontFeatureSettings = mono.fontFeatureSettings)
    val code = state.safetyCode.takeIf { it.isNotBlank() }
    val text = when (kind) {
        IndicatorKind.Advertising -> buildAnnotatedString {
            append("Bitchat · ${state.localNickname}")
            if (code != null) {
                append("  ")
                withStyle(codeStyle) {
                    append(code)
                }
            }
        }
        IndicatorKind.SenderConnected -> buildAnnotatedString {
            append("Sender connected")
            if (code != null) {
                append(" · Code ")
                withStyle(codeStyle) {
                    append(code)
                }
            }
        }
        IndicatorKind.NeedsPermission -> buildAnnotatedString { append("Enable Bluetooth for Bitchat") }
        IndicatorKind.BluetoothOff -> buildAnnotatedString { append("Turn on Bluetooth for Bitchat") }
        IndicatorKind.Hidden -> buildAnnotatedString { }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = secondary,
        textAlign = TextAlign.Center,
    )
}

private fun indicatorDescription(kind: IndicatorKind, state: BitchatReceiveState): String {
    val spokenCode = state.safetyCode.filter(Char::isDigit).toList().joinToString(" ")
    return when (kind) {
        IndicatorKind.Advertising ->
            "Bitchat, visible as ${state.localNickname}. Safety code $spokenCode. Edit name"
        IndicatorKind.SenderConnected -> "Sender connected over Bitchat. Safety code $spokenCode"
        IndicatorKind.NeedsPermission -> "Enable Bluetooth for Bitchat"
        IndicatorKind.BluetoothOff -> "Turn on Bluetooth for Bitchat. Opens Bluetooth settings"
        IndicatorKind.Hidden -> ""
    }
}

/**
 * The full-screen receive status for a Bitchat payment, raised over the
 * request (opened from Receive or from History) only once ecash is actually
 * arriving. Mirrors [com.cashu.me.ui.receive.nfc.NfcReceiveOverlay]: a
 * Dialog window, so it stands above an activity sheet as well as a page.
 */
@Composable
fun BitchatReceiveOverlay(
    coordinator: BitchatPaymentCoordinator,
    successAmountLabel: String?,
    successMintName: String?,
    onSuccessDone: () -> Unit,
) {
    val state by coordinator.receiveState.collectAsState()
    val visible = state.phase.raisesBitchatOverlay()
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = visible
    if (transitionState.currentState || transitionState.targetState) {
        Dialog(
            onDismissRequest = {
                when (state.phase) {
                    BitchatReceivePhase.Success -> onSuccessDone()
                    BitchatReceivePhase.Failure -> coordinator.clearReceiveResult()
                    else -> Unit
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = !state.phase.isBitchatTransferActive(),
                dismissOnClickOutside = false,
            ),
        ) {
            // Once the overlay starts to leave, taps and Back belong to the
            // screen it uncovers, as with the NFC overlay.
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
                    BitchatReceiveOverlayContent(
                        state = state,
                        successAmountLabel = successAmountLabel,
                        successMintName = successMintName,
                        onSuccessDone = onSuccessDone,
                        onRetry = coordinator::clearReceiveResult,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BitchatReceiveOverlayContent(
    state: BitchatReceiveState,
    successAmountLabel: String?,
    successMintName: String?,
    onSuccessDone: () -> Unit,
    onRetry: () -> Unit,
) {
    val phase = state.phase
    Box(modifier = Modifier.fillMaxSize().testTag("bitchatReceiveOverlay")) {
        if (phase == BitchatReceivePhase.Success) SuccessRingPulse()
        // One status screen stays mounted through every stage, so the spinner
        // resolves into the check or the X in place.
        PaymentStatusScreen(
            phase = when (phase) {
                BitchatReceivePhase.Success -> PaymentStatusPhase.Success
                BitchatReceivePhase.Failure -> PaymentStatusPhase.Failure
                else -> PaymentStatusPhase.Processing
            },
            title = when (phase) {
                BitchatReceivePhase.Receiving -> "Receiving ecash"
                BitchatReceivePhase.Validating -> "Checking payment"
                BitchatReceivePhase.Redeeming -> "Securing ecash"
                BitchatReceivePhase.Converting -> "Moving to your default mint"
                BitchatReceivePhase.Success -> "Payment Received!"
                BitchatReceivePhase.Failure -> "Payment failed"
                else -> "Processing…"
            },
            detail = when (phase) {
                BitchatReceivePhase.Failure -> state.message ?: "The payment could not be received."
                BitchatReceivePhase.Success -> null
                else -> "Received over Bitchat"
            },
            fadesProcessingDetail = true,
            successAmount = successAmountLabel,
            doneLabel = if (phase == BitchatReceivePhase.Failure) "Try Again" else "Done",
            onDone = when (phase) {
                BitchatReceivePhase.Success -> onSuccessDone
                BitchatReceivePhase.Failure -> onRetry
                else -> null
            },
            rows = if (phase == BitchatReceivePhase.Success) {
                { CashuRequestReceiptRows(amountLabel = null, mintName = successMintName) }
            } else {
                null
            },
        )
    }
}

/** Where the status glyph's centre sits: PaymentStatusScreen's top fraction plus half its 72dp slot. */
private const val StatusGlyphTopFraction = 0.16f
private val StatusGlyphHalfSlot = 36.dp

/**
 * Two hairline rings that leave the success check once and fade, in the
 * plain ink: the arrival beat, never a glow. Reduced motion draws nothing.
 */
@Composable
private fun SuccessRingPulse() {
    val reducedMotion = rememberReducedMotion()
    if (reducedMotion) return
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        // Starts with the check's materialize beat.
        kotlinx.coroutines.delay(100)
        progress.animateTo(1f, tween(durationMillis = 1400, easing = FastOutSlowInEasing))
    }
    val ink = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val centerY = maxHeight * StatusGlyphTopFraction + StatusGlyphHalfSlot
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, centerY.toPx())
            val start = StatusGlyphHalfSlot.toPx()
            val reach = 72.dp.toPx()
            listOf(0f, 0.25f).forEach { lag ->
                val t = ((progress.value - lag) / (1f - lag)).coerceIn(0f, 1f)
                if (t <= 0f || t >= 1f) return@forEach
                drawCircle(
                    color = ink,
                    radius = start + reach * t,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                    alpha = 0.22f * (1f - t),
                )
            }
        }
    }
}
