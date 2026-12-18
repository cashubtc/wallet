package com.cashu.me.ui.bitchat

import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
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
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.ReceiveTransportLine
import com.cashu.me.ui.components.ReceiveTransportPill
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec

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
 * The Nearby pill under a request's NFC pill: the name this phone shows to
 * payers close by, and, once a payer connects, who it is and the safety code
 * to read out. Tapping it edits the name. Asks for Bluetooth when it is
 * missing, and draws nothing on a phone that can't do BLE.
 */
@Composable
fun BitchatReceiveIndicator(
    coordinator: BitchatPaymentCoordinator,
    onPermissionGranted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by coordinator.receiveState.collectAsState()
    val context = LocalContext.current
    var nameOpen by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onPermissionGranted() }
    BitchatReceiveIndicatorContent(
        state = state,
        modifier = modifier,
        onEditName = {
            coordinator.refreshIdentityMetadata()
            nameOpen = true
        },
        onEnableBluetooth = { launcher.launch(BitchatPermissions.requiredPermissions()) },
        onOpenBluetoothSettings = {
            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        },
    )
    if (nameOpen) {
        val name by coordinator.localNickname.collectAsState()
        BitchatNameSheet(
            name = name,
            onSave = coordinator::updateLocalNickname,
            onDismiss = { nameOpen = false },
        )
    }
}

internal enum class IndicatorKind { Advertising, SenderConnected, NeedsPermission, BluetoothOff, Hidden }

internal fun BitchatReceiveState.indicatorKind(): IndicatorKind = when (phase) {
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

/** What TalkBack hears for the pill; the line itself is only read through this. */
internal fun BitchatReceiveState.indicatorDescription(kind: IndicatorKind = indicatorKind()): String = when (kind) {
    IndicatorKind.Advertising -> BitchatCopy.visibleAs(localNickname)
    IndicatorKind.SenderConnected -> buildString {
        append(BitchatCopy.connected(senderNickname))
        safetyCode.takeIf { it.isNotBlank() }?.let { append(". ${BitchatCopy.SafetyCode} ${BitchatCopy.spokenCode(it)}") }
    }
    IndicatorKind.NeedsPermission -> BitchatCopy.AllowBluetooth
    IndicatorKind.BluetoothOff -> BitchatCopy.TurnOnBluetooth
    IndicatorKind.Hidden -> ""
}

@Composable
internal fun BitchatReceiveIndicatorContent(
    state: BitchatReceiveState,
    modifier: Modifier = Modifier,
    onEditName: () -> Unit = {},
    onEnableBluetooth: () -> Unit = {},
    onOpenBluetoothSettings: () -> Unit = {},
) {
    val kind = state.indicatorKind()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(kind) {
        if (kind == IndicatorKind.SenderConnected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    AnimatedVisibility(
        visible = kind != IndicatorKind.Hidden,
        modifier = modifier.fillMaxWidth(),
        enter = fadeIn(quietSpec()) + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut(quietSpec()) + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        val codeStyle = CashuTheme.type.monoCaption.let {
            SpanStyle(fontFamily = it.fontFamily, fontFeatureSettings = it.fontFeatureSettings)
        }
        val line = indicatorLine(kind, state, codeStyle)
        ReceiveTransportPill(
            line = line,
            icon = when (kind) {
                IndicatorKind.SenderConnected -> Icons.Outlined.BluetoothConnected
                IndicatorKind.NeedsPermission, IndicatorKind.BluetoothOff -> Icons.Outlined.BluetoothDisabled
                else -> Icons.Outlined.Bluetooth
            },
            // A payer on the line is payment state, tinted like NFC's active pill.
            active = kind == IndicatorKind.SenderConnected,
            surfaceTestTag = "bitchatReceiveIndicator",
            // While a payer is connected the pill is for reading the code
            // aloud, not for editing the name under them.
            onClick = when (kind) {
                IndicatorKind.Advertising -> onEditName
                IndicatorKind.NeedsPermission -> onEnableBluetooth
                IndicatorKind.BluetoothOff -> onOpenBluetoothSettings
                IndicatorKind.SenderConnected, IndicatorKind.Hidden -> null
            },
            accessibilityLabel = state.indicatorDescription(kind),
            label = "bitchat-indicator",
        ) { shown -> ReceiveTransportLine(shown) }
    }
}

private fun indicatorLine(kind: IndicatorKind, state: BitchatReceiveState, codeStyle: SpanStyle): AnnotatedString =
    buildAnnotatedString {
        when (kind) {
            IndicatorKind.Advertising -> append(state.localNickname)
            IndicatorKind.SenderConnected -> {
                append(BitchatCopy.connected(state.senderNickname))
                state.safetyCode.takeIf { it.isNotBlank() }?.let { code ->
                    append(" · ")
                    withStyle(codeStyle) { append(code) }
                }
            }
            IndicatorKind.NeedsPermission -> append(BitchatCopy.AllowBluetooth)
            IndicatorKind.BluetoothOff -> append(BitchatCopy.TurnOnBluetooth)
            IndicatorKind.Hidden -> Unit
        }
    }

/**
 * The compact sheet the pill opens: just your name, the same field as in
 * Settings › Nearby payments. Saving closes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BitchatNameSheet(
    name: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            BitchatNameSheetContent(
                name = name,
                onSave = { saved ->
                    onSave(saved)
                    dismiss(onDismiss)
                },
            )
        }
    }
}

@Composable
internal fun BitchatNameSheetContent(name: String, onSave: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .testTag("bitchatNameSheet"),
    ) {
        SheetHeader(title = BitchatCopy.SheetTitle)
        NearbyNameField(
            name = name,
            onSave = onSave,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CashuTheme.spacing.comfortable)
                .padding(bottom = CashuTheme.spacing.section),
        )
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
        // One status screen stays mounted through every stage, so the spinner
        // resolves into the check or the X in place.
        PaymentStatusScreen(
            phase = when (phase) {
                BitchatReceivePhase.Success -> PaymentStatusPhase.Success
                BitchatReceivePhase.Failure -> PaymentStatusPhase.Failure
                else -> PaymentStatusPhase.Processing
            },
            // The NFC overlay's titles, stage for stage.
            title = when (phase) {
                BitchatReceivePhase.Receiving -> BitchatCopy.Receiving
                BitchatReceivePhase.Validating -> BitchatCopy.Checking
                BitchatReceivePhase.Redeeming -> BitchatCopy.Securing
                BitchatReceivePhase.Converting -> BitchatCopy.Moving
                BitchatReceivePhase.Success -> BitchatCopy.Received
                BitchatReceivePhase.Failure -> BitchatCopy.PaymentFailed
                else -> BitchatCopy.Processing
            },
            detail = (state.message ?: BitchatCopy.ReceiveFailedFallback).takeIf { phase == BitchatReceivePhase.Failure },
            successAmount = successAmountLabel,
            doneLabel = if (phase == BitchatReceivePhase.Failure) BitchatCopy.TryAgain else BitchatCopy.Done,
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
