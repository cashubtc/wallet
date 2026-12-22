package com.cashu.me.ui.bitchat

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.Core.Bitchat.BitchatBleAvailability
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.Core.Bitchat.BitchatPermissions
import com.cashu.me.Models.CashuRequest
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietSpec
import kotlinx.coroutines.flow.first

/** A payment is arriving: the request must hold still and the screen must not be left. */
fun BitchatReceivePhase.isBitchatTransferActive(): Boolean = this in setOf(
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting,
)

/**
 * The phases that take the full-screen receive overlay. Connected is
 * deliberately absent: the sender is still on their review screen. Verifying
 * has an overlay of its own ([BitchatReceiveVerifyOverlay]).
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

/** What Nearby's row on a Cashu Request does when pressed, in each of its looks. */
@Immutable
internal class NearbyReceiveActions(
    val onEditName: () -> Unit = {},
    val onEnableBluetooth: () -> Unit = {},
    val onOpenBluetoothSettings: () -> Unit = {},
)

/**
 * Nearby's actions on a Cashu Request: Edit opens the name sheet (hosted
 * here while it is open), Allow asks for the Bluetooth permissions and calls
 * [onPermissionGranted] with the answer, and Bluetooth off opens its settings.
 */
@Composable
internal fun rememberNearbyReceiveActions(
    coordinator: BitchatPaymentCoordinator,
    onPermissionGranted: () -> Unit,
): NearbyReceiveActions {
    val context = LocalContext.current
    val receiveState by coordinator.receiveState.collectAsState()
    var nameOpen by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    val blockNameEdit = receiveState.connectedLine() != null ||
        receiveState.phase.isBitchatTransferActive() ||
        receiveState.phase == BitchatReceivePhase.Verifying
    LaunchedEffect(blockNameEdit) {
        if (blockNameEdit) nameOpen = false
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionDenied = !BitchatPermissions.hasAllPermissions(context)
        onPermissionGranted()
    }
    if (nameOpen) {
        val name by coordinator.localNickname.collectAsState()
        BitchatNameSheet(
            name = name,
            onSave = coordinator::updateLocalNickname,
            onDismiss = { nameOpen = false },
        )
    }
    return remember(coordinator, launcher, context, permissionDenied) {
        NearbyReceiveActions(
            onEditName = {
                coordinator.refreshIdentityMetadata()
                nameOpen = true
            },
            onEnableBluetooth = {
                if (permissionDenied && !BitchatPermissions.hasAllPermissions(context)) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    }
                } else {
                    launcher.launch(BitchatPermissions.requiredPermissions())
                }
            },
            onOpenBluetoothSettings = {
                val action = if (coordinator.bleAvailability() == BitchatBleAvailability.LocationOff) {
                    Settings.ACTION_LOCATION_SOURCE_SETTINGS
                } else {
                    Settings.ACTION_BLUETOOTH_SETTINGS
                }
                runCatching { context.startActivity(Intent(action)) }
                    .recoverCatching { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
            },
        )
    }
}

/** What Nearby shows on a Cashu Request. [Hidden] draws nothing (no BLE, or not offered). */
internal enum class NearbyReceiveLook { Visible, NeedsPermission, BluetoothOff, LocationOff, Hidden }

/**
 * Nearby's look for this receive state. Null for
 * [BitchatReceivePhase.Inactive], the gap between two sessions (the request
 * was just edited, or the app went to the background): the page keeps what
 * it showed.
 */
internal fun BitchatReceiveState.nearbyReceiveLook(locationOff: Boolean = false): NearbyReceiveLook? = when (phase) {
    BitchatReceivePhase.Broadcasting,
    BitchatReceivePhase.Verifying,
    BitchatReceivePhase.Connected,
    // Under the overlay; keep the calm look rather than collapsing.
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting,
    BitchatReceivePhase.Success,
    BitchatReceivePhase.Failure -> NearbyReceiveLook.Visible
    BitchatReceivePhase.PermissionRequired -> NearbyReceiveLook.NeedsPermission
    BitchatReceivePhase.BluetoothOff -> if (locationOff) NearbyReceiveLook.LocationOff else NearbyReceiveLook.BluetoothOff
    BitchatReceivePhase.Unavailable -> NearbyReceiveLook.Hidden
    BitchatReceivePhase.Inactive -> null
}

/**
 * Nearby's look for [state], keeping its last look between two sessions
 * and starting hidden until the first one has said what this phone can do.
 * [NearbyReceiveLook.Hidden] when Nearby isn't [offered].
 */
@Composable
internal fun rememberNearbyReceiveLook(
    state: BitchatReceiveState,
    offered: Boolean,
    locationOff: Boolean = false,
): NearbyReceiveLook {
    val held = remember { arrayOfNulls<NearbyReceiveLook>(1) }
    val look = state.nearbyReceiveLook(locationOff = locationOff) ?: held[0] ?: NearbyReceiveLook.Hidden
    held[0] = look
    return if (offered) look else NearbyReceiveLook.Hidden
}

/**
 * The status line under the QR while a payer is connected or its payment is
 * in progress, in place of "Visible nearby"; null otherwise
 * (the emoji check has its own screen, and the outcome its own overlay).
 */
internal fun BitchatReceiveState.connectedLine(): String? = when (phase) {
    BitchatReceivePhase.Connected,
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting -> BitchatCopy.connected(senderNickname)
    else -> null
}

/**
 * The compact sheet Edit opens: just your name, the same field as in
 * Settings › Nearby payments, with the keyboard up. Saving or Close shuts it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BitchatNameSheet(
    name: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    // The keyboard rises with the sheet, so until it arrives the sheet aims for
    // where the keyboard is going. Following the keyboard's own frames restarts
    // the entrance on each one, which held the sheet still behind the keyboard.
    // Once it has arrived it follows the frames, so the two leave together.
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.currentValue == SheetValue.Expanded && !sheetState.isAnimationRunning }
            .first { it }
        arrived = true
    }
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
        contentWindowInsets = {
            val insets = BottomSheetDefaults.modalWindowInsets
            if (arrived) insets else insets.union(WindowInsets.imeAnimationTarget)
        },
    ) {
        CompactSheetContent {
            BitchatNameSheetContent(
                name = name,
                onSave = { saved ->
                    onSave(saved)
                    dismiss(onDismiss)
                },
                onClose = { dismiss(onDismiss) },
            )
        }
    }
}

@Composable
internal fun BitchatNameSheetContent(
    name: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
    focusOnAppear: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .testTag("bitchatNameSheet"),
    ) {
        SheetHeader(
            title = BitchatCopy.SheetTitle,
            navigationIcon = Icons.Outlined.Close,
            navigationContentDescription = BitchatCopy.Close,
            onNavigationClick = onClose,
        )
        NearbyNameField(
            name = name,
            onSave = onSave,
            focusOnAppear = focusOnAppear,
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
