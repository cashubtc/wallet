package com.cashu.me.ui.bitchat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.Core.Bitchat.BitchatPermissions
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintDisplayName
import com.cashu.me.Models.MintInfo
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.EmptyStateSize
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.SpinnerRing
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.launch

/** The wallet facts the Bitchat faces need, gathered once by the host. */
internal data class BitchatPayContext(
    val mints: List<MintInfo>,
    val activeMintUrl: String?,
    val useBitcoinSymbol: Boolean,
    val fiatFor: (Long) -> String? = { null },
    val formatter: AmountFormatter = AmountFormatter(),
)

/** Everything a face can ask the host to do. */
internal class BitchatNearbyActions(
    val onBack: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onOpenIdentity: () -> Unit = {},
    val onAllowBluetooth: () -> Unit = {},
    val onOpenBluetoothSettings: () -> Unit = {},
    val onOpenAppSettings: () -> Unit = {},
    val onCheckAgain: () -> Unit = {},
    val onSelect: (String) -> Unit = {},
    val onReturnToList: () -> Unit = {},
    val onConfirm: (amountSats: Long, mintUrl: String, rememberLabel: String?) -> Unit = { _, _, _ -> },
    val onRetry: () -> Unit = {},
)

private enum class BitchatFace { Setup, Nearby, Handshake, Review, Status }

private fun BitchatSendPhase.face(): BitchatFace = when (this) {
    BitchatSendPhase.PermissionRequired,
    BitchatSendPhase.BluetoothOff,
    BitchatSendPhase.Unavailable -> BitchatFace.Setup
    BitchatSendPhase.Idle,
    BitchatSendPhase.Scanning -> BitchatFace.Nearby
    BitchatSendPhase.Handshaking -> BitchatFace.Handshake
    BitchatSendPhase.ReadyToConfirm -> BitchatFace.Review
    BitchatSendPhase.Sending,
    BitchatSendPhase.WaitingReceipt,
    BitchatSendPhase.Success,
    BitchatSendPhase.Failure -> BitchatFace.Status
}

/**
 * Pay a nearby Cashu Request over Bitchat BLE (the Send sheet's "Bitchat"
 * method). Hosted in the shell's flow sheet as [com.cashu.me.ui.shell.WalletFlow.BitchatPay].
 *
 * BLE is screen-scoped: scanning starts when the sheet is up and the app is
 * in front, stops when the app goes to the background (unless ecash is
 * already on its way), and always stops when the sheet leaves.
 */
@Composable
fun BitchatNearbySheet(
    coordinator: BitchatPaymentCoordinator,
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onDismissLockChanged: (Boolean) -> Unit = {},
    onCompactSheetChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val liveState by coordinator.sendState.collectAsState()
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }

    // A receipt or failure outlives the BLE session it came from: leaving the
    // app releases the radio, and the outcome must still be on screen after.
    var terminal by remember { mutableStateOf<BitchatSendState?>(null) }
    LaunchedEffect(liveState) {
        if (liveState.phase == BitchatSendPhase.Success || liveState.phase == BitchatSendPhase.Failure) {
            terminal = liveState
        }
    }
    val liveIsTerminal = liveState.phase == BitchatSendPhase.Success || liveState.phase == BitchatSendPhase.Failure
    val state = if (!liveIsTerminal && terminal != null) checkNotNull(terminal) else liveState

    var submitting by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var identityOpen by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        permissionDenied = results.values.any { granted -> !granted }
        coordinator.startScanning()
    }

    val currentTerminal by rememberUpdatedState(terminal)
    val currentSubmitting by rememberUpdatedState(submitting)
    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // Also re-checks after the permission dialog or Bluetooth settings.
                Lifecycle.Event.ON_RESUME -> if (currentTerminal == null) coordinator.startScanning()
                Lifecycle.Event.ON_STOP -> {
                    // A send being prepared still needs its Noise session.
                    val phase = coordinator.sendState.value.phase
                    if (!currentSubmitting && BitchatPresentation.releasesInBackground(phase)) {
                        coordinator.stopScanning()
                    }
                }
                else -> Unit
            }
        }
        // A new observer is caught up to the current state, so a sheet opened
        // in the foreground receives ON_RESUME here and starts at once.
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            coordinator.stopScanning()
        }
    }

    val locked = BitchatPresentation.locksDismissal(state.phase) || submitting
    val currentLockChanged by rememberUpdatedState(onDismissLockChanged)
    LaunchedEffect(locked) { currentLockChanged(locked) }
    DisposableEffect(Unit) { onDispose { currentLockChanged(false) } }

    val compact = BitchatPresentation.usesCompactSheet(state.phase)
    LaunchedEffect(compact) { onCompactSheetChanged(compact) }

    BackHandler(enabled = locked) {}
    BackHandler(
        enabled = !locked && (state.phase == BitchatSendPhase.Handshaking || state.phase == BitchatSendPhase.ReadyToConfirm),
    ) { coordinator.returnToNearbyList() }

    val payContext = BitchatPayContext(
        mints = walletState.mints,
        activeMintUrl = walletState.activeMint?.url,
        useBitcoinSymbol = settings.useBitcoinSymbol,
        fiatFor = { sats ->
            priceState.btcPrice
                .takeIf { settings.showFiatBalance && it > 0 }
                ?.let { price -> formatter.formatFiat(sats, price, priceState.currencyCode) }
        },
        formatter = formatter,
    )

    BitchatNearbyContent(
        state = state,
        context = payContext,
        submitting = submitting,
        permissionDenied = permissionDenied,
        actions = BitchatNearbyActions(
            onBack = onBack,
            onClose = onClose,
            onOpenIdentity = {
                coordinator.refreshIdentityMetadata()
                identityOpen = true
            },
            onAllowBluetooth = { permissionLauncher.launch(BitchatPermissions.requiredPermissions()) },
            onOpenBluetoothSettings = { context.openBluetoothSettings() },
            onOpenAppSettings = { context.openAppDetailsSettings() },
            onCheckAgain = { coordinator.startScanning() },
            onSelect = coordinator::selectReceiver,
            onReturnToList = coordinator::returnToNearbyList,
            onConfirm = { amount, mintUrl, label ->
                if (!submitting) {
                    submitting = true
                    scope.launch {
                        try {
                            coordinator.confirmAndSend(amount, mintUrl, label)
                        } finally {
                            submitting = false
                        }
                    }
                }
            },
            onRetry = {
                terminal = null
                if (coordinator.sendState.value.phase == BitchatSendPhase.Failure) {
                    coordinator.returnToNearbyList()
                } else {
                    coordinator.startScanning()
                }
            },
        ),
    )

    if (identityOpen) {
        BitchatIdentitySheet(
            coordinator = coordinator,
            onDismiss = { identityOpen = false },
        )
    }
}

/** The sheet body for a given send state; stateless so previews can drive every face. */
@Composable
internal fun BitchatNearbyContent(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
    modifier: Modifier = Modifier,
    submitting: Boolean = false,
    permissionDenied: Boolean = false,
) {
    val face = state.phase.face()
    val compact = BitchatPresentation.usesCompactSheet(state.phase)
    Column(
        modifier = modifier
            // Grows with the sheet from a short permission face to the radar,
            // on the same timing as Send's input-to-amount growth.
            .animateContentSize(tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing))
            .then(if (compact) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
            .testTag("bitchatSheet"),
    ) {
        val backAction: (() -> Unit)? = when (face) {
            BitchatFace.Setup, BitchatFace.Nearby -> actions.onBack
            BitchatFace.Handshake, BitchatFace.Review -> if (submitting) null else actions.onReturnToList
            BitchatFace.Status -> null
        }
        SheetHeader(
            title = "Bitchat",
            navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack.takeIf { backAction != null },
            navigationContentDescription = "Back",
            onNavigationClick = backAction,
            actions = {
                if (face == BitchatFace.Nearby || face == BitchatFace.Setup) {
                    IconButton(onClick = actions.onOpenIdentity) {
                        ToolbarIcon(Icons.Outlined.PersonOutline, contentDescription = "Bitchat identity")
                    }
                }
            },
        )
        AnimatedContent(
            targetState = face,
            modifier = if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                if (targetState == BitchatFace.Status || initialState == BitchatFace.Status) {
                    statusSwap()
                } else {
                    fadeThrough()
                }
            },
            label = "bitchat-face",
        ) { shown ->
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                when (shown) {
                    BitchatFace.Setup -> SetupFace(state, actions, permissionDenied)
                    BitchatFace.Nearby -> NearbyFace(state, context, actions)
                    BitchatFace.Handshake -> HandshakeFace(state, actions)
                    BitchatFace.Review -> {
                        val offer = rememberLastNonNull(state.confirmedOffer)
                        if (offer != null) {
                            BitchatReviewFace(
                                offer = offer,
                                context = context,
                                submitting = submitting,
                                onConfirm = actions.onConfirm,
                            )
                        }
                    }
                    BitchatFace.Status -> StatusFace(state, context, actions)
                }
            }
        }
    }
}

@Composable
private fun SetupFace(
    state: BitchatSendState,
    actions: BitchatNearbyActions,
    permissionDenied: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(bottom = CashuTheme.spacing.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        when (state.phase) {
            BitchatSendPhase.PermissionRequired -> {
                EmptyState(
                    icon = Icons.Outlined.Bluetooth,
                    title = "Allow Bluetooth",
                    supporting = "Bitchat finds Cashu Requests on phones near you. " +
                        "Nothing is sent until you choose a receiver and confirm.",
                    actionLabel = "Allow Bluetooth",
                    onAction = actions.onAllowBluetooth,
                    prominentAction = true,
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                )
                if (permissionDenied) {
                    GhostButton(
                        text = "Open App Settings",
                        onClick = actions.onOpenAppSettings,
                        context = TextButtonContext.Screen,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            BitchatSendPhase.BluetoothOff -> {
                EmptyState(
                    icon = Icons.Outlined.BluetoothDisabled,
                    title = "Bluetooth is off",
                    supporting = "Turn on Bluetooth to find nearby Cashu Requests.",
                    actionLabel = "Open Bluetooth Settings",
                    onAction = actions.onOpenBluetoothSettings,
                    prominentAction = true,
                    fillHeight = false,
                    size = EmptyStateSize.Section,
                )
                GhostButton(
                    text = "Check Again",
                    onClick = actions.onCheckAgain,
                    context = TextButtonContext.Screen,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> EmptyState(
                icon = Icons.Outlined.BluetoothDisabled,
                title = "Bitchat unavailable",
                supporting = state.error ?: "Bluetooth LE isn't available on this device.",
                fillHeight = false,
                size = EmptyStateSize.Section,
            )
        }
    }
}

@Composable
private fun NearbyFace(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
) {
    val requests = state.nearbyRequests
    val amountLabel: (NearbyPaymentRequest) -> String? = { request ->
        BitchatPresentation.amountLabel(request, context.formatter, context.useBitcoinSymbol)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("bitchatNearbyList"),
        contentPadding = PaddingValues(bottom = CashuTheme.spacing.section),
    ) {
        item(key = "radar") {
            BitchatNearbyRadar(
                requests = requests,
                amountLabel = amountLabel,
                onSelect = { actions.onSelect(it.requestId) },
                modifier = Modifier.padding(
                    horizontal = CashuTheme.spacing.page,
                    vertical = CashuTheme.spacing.snug,
                ),
            )
        }
        if (requests.isEmpty()) {
            item(key = "looking") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                        .padding(horizontal = CashuTheme.spacing.page, vertical = CashuTheme.spacing.default),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
                ) {
                    Text(
                        text = "Looking for nearby requests…",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Ask the receiver to open a Cashu Request on their phone. " +
                            "It shows up here once their phone is close by.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            item(key = "header") {
                Text(
                    text = if (requests.size == 1) "1 request nearby" else "${requests.size} requests nearby",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .animateItem()
                        .padding(
                            start = CashuTheme.spacing.comfortable,
                            end = CashuTheme.spacing.comfortable,
                            top = CashuTheme.spacing.default,
                            bottom = CashuTheme.spacing.micro,
                        ),
                )
            }
            items(requests, key = { it.requestId }) { request ->
                BitchatReceiverRow(
                    request = request,
                    amountLabel = amountLabel(request),
                    onClick = { actions.onSelect(request.requestId) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/** One nearby receiver: who, how much, what for, how trusted and how far. */
@Composable
internal fun BitchatReceiverRow(
    request: NearbyPaymentRequest,
    amountLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ListItem(
        modifier = modifier
            .clickable(onClickLabel = "Review payment", onClick = onClick)
            .testTag("bitchatReceiver"),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            BitchatMonogram(name = request.displayName, trust = request.trustState, size = 40.dp)
        },
        headlineContent = {
            Text(
                text = request.displayName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BitchatTrustLabel(trust = request.trustState)
                request.description?.takeIf { it.isNotBlank() }?.let { memo ->
                    Text(
                        text = memo,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = BitchatPresentation.proximityCaption(request.hops),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent = {
            Text(
                text = amountLabel ?: "Any amount",
                style = if (amountLabel != null) CashuTheme.type.amountRow else MaterialTheme.typography.bodyMedium,
                color = if (amountLabel != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        },
    )
}

@Composable
private fun HandshakeFace(state: BitchatSendState, actions: BitchatNearbyActions) {
    val receiver = rememberLastNonNull(state.selectedRequest)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = CashuTheme.spacing.page),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.8f))
        SpinnerRing(color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(CashuTheme.spacing.section))
        Text(
            text = "Securing Noise session",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (receiver != null) {
            Spacer(Modifier.height(CashuTheme.spacing.snug))
            Text(
                text = "Connecting to ${receiver.displayName}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(CashuTheme.spacing.snug))
            BitchatTrustLabel(trust = receiver.trustState)
        }
        Spacer(Modifier.weight(1f))
        GhostButton(
            text = "Cancel",
            onClick = actions.onReturnToList,
            context = TextButtonContext.Screen,
            modifier = Modifier.padding(bottom = CashuTheme.spacing.section),
        )
    }
}

@Composable
private fun StatusFace(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
) {
    val receiver = state.confirmedOffer ?: state.selectedRequest
    // A failure before any offer was confirmed spent nothing: the connection
    // just didn't come up, so it is a caution to try again, not a red X.
    val beforeOffer = state.phase == BitchatSendPhase.Failure && state.confirmedOffer == null
    val amountLabel = state.paidAmount?.takeIf { it > 0L }?.let {
        BitchatPresentation.formatAmount(it, state.paidUnit, context.formatter, context.useBitcoinSymbol)
    }
    val mintName = state.paidMintUrl?.let { mintDisplayName(it, context.mints) }
    PaymentStatusScreen(
        modifier = Modifier.fillMaxSize().testTag("bitchatStatus"),
        phase = when (state.phase) {
            BitchatSendPhase.Success -> PaymentStatusPhase.Success
            BitchatSendPhase.Failure -> PaymentStatusPhase.Failure
            else -> PaymentStatusPhase.Processing
        },
        title = when (state.phase) {
            BitchatSendPhase.Sending -> "Sending ecash"
            BitchatSendPhase.WaitingReceipt -> "Confirming receipt"
            BitchatSendPhase.Success -> if (state.receiptAcknowledged) "Payment sent" else "Ecash sent"
            BitchatSendPhase.Failure -> if (beforeOffer) "Couldn't connect" else "Payment failed"
            else -> "Processing…"
        },
        detail = when (state.phase) {
            BitchatSendPhase.Sending -> "Encrypted over Bitchat"
            BitchatSendPhase.WaitingReceipt -> "Waiting for receiver to claim"
            BitchatSendPhase.Success -> if (state.receiptAcknowledged) {
                null
            } else {
                "The receiver didn't confirm over Bluetooth. History shows when the ecash is claimed."
            }
            BitchatSendPhase.Failure -> state.error ?: "The payment could not be sent."
            else -> null
        },
        fadesProcessingDetail = true,
        // Delivered without a receipt: the ecash left, but nobody confirmed
        // the claim yet, so the glyph is the pending clock, not the check.
        settlementPending = state.phase == BitchatSendPhase.Success && !state.receiptAcknowledged,
        caution = beforeOffer,
        successAmount = amountLabel,
        doneLabel = if (state.phase == BitchatSendPhase.Failure) "Try Again" else "Done",
        onDone = when (state.phase) {
            BitchatSendPhase.Success -> actions.onClose
            BitchatSendPhase.Failure -> actions.onRetry
            else -> null
        },
        failureAlternativeLabel = "Done",
        onFailureAlternative = actions.onClose.takeIf { state.phase == BitchatSendPhase.Failure },
        rows = if (state.phase == BitchatSendPhase.Success) {
            { BitchatSentRows(receiverName = receiver?.displayName, mintName = mintName) }
        } else {
            null
        },
    )
}

@Composable
private fun ColumnScope.BitchatSentRows(receiverName: String?, mintName: String?) {
    if (receiverName != null) InspectorRow(label = "To", value = receiverName)
    if (mintName != null) InspectorRow(label = "Mint", value = mintName)
}

/** The last non-null value seen, so a face keeps its subject while it fades out. */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { arrayOfNulls<Any>(1) }
    if (value != null) holder[0] = value
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T?
}

private fun Context.openBluetoothSettings() {
    runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}

private fun Context.openAppDetailsSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }
}
