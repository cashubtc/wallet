package com.cashu.me.ui.bitchat

import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextOverflow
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
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SegmentItem
import com.cashu.me.ui.components.morphBlur
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.receive.CashuRequestReceiptRows
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.quietFade
import com.cashu.me.ui.theme.quietSizeSpec
import com.cashu.me.ui.theme.quietSpec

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

/** What Nearby's segment on a Cashu Request does when pressed, in each of its looks. */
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
    var nameOpen by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onPermissionGranted() }
    if (nameOpen) {
        val name by coordinator.localNickname.collectAsState()
        BitchatNameSheet(
            name = name,
            onSave = coordinator::updateLocalNickname,
            onDismiss = { nameOpen = false },
        )
    }
    return remember(coordinator, launcher, context) {
        NearbyReceiveActions(
            onEditName = {
                coordinator.refreshIdentityMetadata()
                nameOpen = true
            },
            onEnableBluetooth = { launcher.launch(BitchatPermissions.requiredPermissions()) },
            onOpenBluetoothSettings = {
                runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            },
        )
    }
}

/** What Nearby's segment on a Cashu Request shows. [Hidden] draws nothing (no BLE, or not offered). */
internal enum class NearbyReceiveLook { Visible, NeedsPermission, BluetoothOff, Hidden }

/**
 * The segment's look for this receive state. Null for
 * [BitchatReceivePhase.Inactive], the gap between two sessions (the request
 * was just edited, or the app went to the background): the segment keeps
 * what it showed.
 */
internal fun BitchatReceiveState.nearbyReceiveLook(): NearbyReceiveLook? = when (phase) {
    BitchatReceivePhase.Broadcasting,
    BitchatReceivePhase.Verifying,
    BitchatReceivePhase.Connected,
    // Under the overlay; keep the calm segment rather than collapsing.
    BitchatReceivePhase.Receiving,
    BitchatReceivePhase.Validating,
    BitchatReceivePhase.Redeeming,
    BitchatReceivePhase.Converting,
    BitchatReceivePhase.Success,
    BitchatReceivePhase.Failure -> NearbyReceiveLook.Visible
    BitchatReceivePhase.PermissionRequired -> NearbyReceiveLook.NeedsPermission
    BitchatReceivePhase.BluetoothOff -> NearbyReceiveLook.BluetoothOff
    BitchatReceivePhase.Unavailable -> NearbyReceiveLook.Hidden
    BitchatReceivePhase.Inactive -> null
}

/**
 * The segment's look for [state], keeping its last look between two sessions
 * and starting hidden until the first one has said what this phone can do.
 * [NearbyReceiveLook.Hidden] when Nearby isn't [offered].
 */
@Composable
internal fun rememberNearbyReceiveLook(state: BitchatReceiveState, offered: Boolean): NearbyReceiveLook {
    val held = remember { arrayOfNulls<NearbyReceiveLook>(1) }
    val look = state.nearbyReceiveLook() ?: held[0] ?: NearbyReceiveLook.Hidden
    held[0] = look
    return if (offered) look else NearbyReceiveLook.Hidden
}

/**
 * The line over the receiver's name while a payer is connected or its
 * payment is in progress, in place of "Visible nearby as"; null otherwise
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

/** What TalkBack hears for the segment in each look. */
internal fun BitchatReceiveState.nearbyReceiveDescription(look: NearbyReceiveLook): String = when (look) {
    NearbyReceiveLook.Visible ->
        listOfNotNull("${BitchatCopy.VisibleNearbyAs} $localNickname", connectedLine()).joinToString(". ")
    NearbyReceiveLook.NeedsPermission -> BitchatCopy.AllowBluetooth
    NearbyReceiveLook.BluetoothOff -> BitchatCopy.TurnOnBluetooth
    NearbyReceiveLook.Hidden -> ""
}

/**
 * Nearby on a Cashu Request, a segment of the "how to pay you" group. Visible,
 * it is the receiver's lockup: a breathing dot and "Visible nearby as" (or
 * "{sender} connected" while a payer is on the line, cross-fading in place)
 * over this phone's name, with Edit at the end; the whole segment opens the
 * name sheet. Without Bluetooth it says what is missing in the same words as
 * the old setup pills, and the whole segment fixes it. While closing it keeps
 * the last look it showed. Monochrome: being visible is not a payment state.
 */
@Composable
internal fun NearbyReceiveSegment(
    state: BitchatReceiveState,
    look: NearbyReceiveLook,
    shape: Shape,
    actions: NearbyReceiveActions,
    modifier: Modifier = Modifier,
) {
    val shown = remember { arrayOf(look) }
    if (look != NearbyReceiveLook.Hidden) shown[0] = look
    val current = shown[0]
    SegmentItem(
        shape = shape,
        modifier = modifier.testTag("bitchatReceiveIndicator"),
        onClick = when (current) {
            // Renaming mid-payment would pull the name out from under the
            // payer, so Edit rests while one is connected (as on iOS).
            NearbyReceiveLook.Visible -> actions.onEditName.takeIf { state.connectedLine() == null }
            NearbyReceiveLook.NeedsPermission -> actions.onEnableBluetooth
            NearbyReceiveLook.BluetoothOff -> actions.onOpenBluetoothSettings
            NearbyReceiveLook.Hidden -> null
        },
        onClickLabel = BitchatCopy.Edit.takeIf { current == NearbyReceiveLook.Visible && state.connectedLine() == null },
    ) {
        AnimatedContent(
            targetState = current,
            transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
            label = "nearby-segment",
        ) { kind ->
            Box(modifier = morphBlur()) {
                if (kind == NearbyReceiveLook.Visible) {
                    NearbyVisibleContent(state)
                } else {
                    NearbySetupContent(
                        text = state.nearbyReceiveDescription(kind).ifEmpty { BitchatCopy.AllowBluetooth },
                    )
                }
            }
        }
    }
}

@Composable
private fun NearbyVisibleContent(state: BitchatReceiveState) {
    val connected = state.connectedLine()
    val spoken = state.nearbyReceiveDescription(NearbyReceiveLook.Visible)
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier
                .weight(1f)
                // One reading with the name first, announced when a payer
                // connects (a polite live region), without stealing focus.
                .clearAndSetSemantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                },
        ) {
            // The dot sits on the caption's first line, also when a long
            // "{sender} connected" wraps at a large text size.
            val captionLine = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
            Row(verticalAlignment = Alignment.Top) {
                Box(modifier = Modifier.height(captionLine), contentAlignment = Alignment.Center) { BreathingDot() }
                Spacer(Modifier.width(CashuTheme.spacing.tight))
                AnimatedContent(
                    targetState = connected ?: BitchatCopy.VisibleNearbyAs,
                    transitionSpec = { quietFade() using SizeTransform(clip = false) { _, _ -> quietSizeSpec() } },
                    label = "nearby-overline",
                ) { caption ->
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = morphBlur().then(
                            if (connected != null) Modifier.testTag("bitchatReceiveConnected") else Modifier,
                        ),
                    )
                }
            }
            NearbyName(state.localNickname)
        }
        // The segment is the button; this is its visible label, in a text
        // button's type and ink, so Voice Access can still say "Edit". While a
        // payer is connected it fades out but keeps its place, so nothing moves.
        val editAlpha by animateFloatAsState(
            targetValue = if (connected == null) 1f else 0f,
            animationSpec = quietSpec(),
            label = "nearby-edit",
        )
        Text(
            text = BitchatCopy.Edit,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = CashuTheme.spacing.default)
                .graphicsLayer { alpha = editAlpha }
                .testTag("bitchatEditName"),
        )
    }
}

/** Bluetooth missing: the glyph in a 40 dp badge, as the Tap segment beside it, and one line. */
@Composable
private fun NearbySetupContent(text: String) {
    // The badge-to-text gap and the top alignment at large text are the Tap
    // segment's (Material's list item), so the two lines start together.
    val largeText = LocalDensity.current.fontScale > 1.3f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = if (largeText) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Box(
            modifier = Modifier
                .size(NearbyBadgeSize)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.BluetoothDisabled,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(NearbyGlyphSize),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

private val NearbyBadgeSize = 40.dp
private val NearbyGlyphSize = 24.dp

/**
 * The compact sheet Edit opens: just your name, the same field as in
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
