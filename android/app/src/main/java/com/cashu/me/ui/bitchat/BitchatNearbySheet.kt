package com.cashu.me.ui.bitchat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountEntry
import com.cashu.me.format.AmountFormatter
import com.cashu.me.nearby.BitchatBleAvailability
import com.cashu.me.nearby.BitchatCopy
import com.cashu.me.nearby.BitchatPaymentCoordinator
import com.cashu.me.nearby.BitchatPermissions
import com.cashu.me.format.PriceService
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.WalletManager
import com.cashu.me.model.MintInfo
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.rememberLastNonNull
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.theme.fadeThrough
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.theme.statusSwap
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** The wallet facts the Nearby faces need, gathered once by the host. */
internal data class BitchatPayContext(
    val mints: List<MintInfo>,
    val activeMintUrl: String?,
    val display: AmountDisplayContext,
    val formatter: AmountFormatter = AmountFormatter(),
)

/** Everything a face can ask the host to do. */
internal class BitchatNearbyActions(
    val onBack: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onAllowBluetooth: () -> Unit = {},
    val onOpenBluetoothSettings: () -> Unit = {},
    val onOpenLocationSettings: () -> Unit = {},
    val onOpenAppSettings: () -> Unit = {},
    val onCheckAgain: () -> Unit = {},
    val onSelect: (String) -> Unit = {},
    val onReturnToList: () -> Unit = {},
    val onConfirmMatch: () -> Unit = {},
    val onStopCheck: () -> Unit = {},
    val onEditName: () -> Unit = {},
    val onConfirm: (amountSats: Long, mintUrl: String) -> Unit = { _, _ -> },
    val onFlipEntryPrimary: (AmountDisplayPrimary) -> Unit = {},
    val onRetry: () -> Unit = {},
)

/**
 * Pay a phone close by (Send's "Nearby" method), over the Bitchat BLE mesh.
 * Hosted in the shell's flow sheet as [com.cashu.me.ui.shell.WalletFlow.BitchatPay].
 *
 * The host owns the coordinator, permissions and lifecycle; every face is
 * drawn by the stateless [BitchatNearbyContent]. BLE is screen-scoped:
 * scanning starts when the sheet is up and the app is in front, stops when
 * the app goes to the background (unless ecash is already on its way), and
 * always stops when the sheet leaves.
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
    val liveState by coordinator.sendState.collectAsState()
    val submitting by coordinator.isSending.collectAsState()
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    var nameOpen by remember { mutableStateOf(false) }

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

    var permissionDenied by remember { mutableStateOf(false) }
    var availabilityRefreshCount by remember { mutableIntStateOf(0) }
    var draftResetCount by rememberSaveable { mutableIntStateOf(0) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionDenied = !BitchatPermissions.hasAllPermissions(context)
        availabilityRefreshCount++
        coordinator.startScanning()
    }

    val currentTerminal by rememberUpdatedState(terminal)
    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // Also re-checks after the permission dialog or Bluetooth settings.
                Lifecycle.Event.ON_RESUME -> {
                    availabilityRefreshCount++
                    if (currentTerminal == null && !coordinator.isSending.value) {
                        coordinator.startScanning()
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    // A send being prepared still needs its Noise session.
                    val phase = coordinator.sendState.value.phase
                    if (!coordinator.isSending.value && BitchatPresentation.releasesInBackground(phase)) {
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
            val phase = coordinator.sendState.value.phase
            if (!coordinator.isSending.value && BitchatPresentation.releasesInBackground(phase)) {
                coordinator.stopScanning()
            }
        }
    }

    NearbyRadioBackEffect {
        if (coordinator.sendState.value.phase == BitchatSendPhase.BluetoothOff) {
            availabilityRefreshCount++
            if (currentTerminal == null) coordinator.startScanning()
        }
    }

    val locked = BitchatPresentation.locksDismissal(state.phase) || submitting
    val currentLockChanged by rememberUpdatedState(onDismissLockChanged)
    LaunchedEffect(locked) { currentLockChanged(locked) }
    DisposableEffect(Unit) { onDispose { currentLockChanged(false) } }

    val compact = BitchatPresentation.usesCompactSheet(state.phase)
    LaunchedEffect(compact) { onCompactSheetChanged(compact) }

    BackHandler(enabled = locked) {}

    // Bluetooth reports "off" for a scan that Location blocks on older Android.
    val availability = remember(state.phase, availabilityRefreshCount) { coordinator.bleAvailability() }
    val locationOff = state.phase == BitchatSendPhase.BluetoothOff && availability == BitchatBleAvailability.LocationOff

    val payContext = BitchatPayContext(
        mints = walletState.mints,
        activeMintUrl = walletState.activeMint?.url,
        display = AmountDisplayContext.of(settings, priceState),
        formatter = formatter,
    )

    BitchatNearbyContent(
        state = state,
        context = payContext,
        submitting = submitting,
        permissionDenied = permissionDenied,
        locationOff = locationOff,
        draftResetKey = draftResetCount,
        actions = BitchatNearbyActions(
            onBack = onBack,
            onClose = onClose,
            onAllowBluetooth = { permissionLauncher.launch(BitchatPermissions.requiredPermissions()) },
            onOpenBluetoothSettings = { context.openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) },
            onOpenLocationSettings = { context.openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) },
            onOpenAppSettings = { context.openAppDetailsSettings() },
            onCheckAgain = {
                availabilityRefreshCount++
                coordinator.startScanning()
            },
            onSelect = coordinator::selectReceiver,
            onReturnToList = {
                draftResetCount++
                coordinator.returnToNearbyList()
            },
            onConfirmMatch = coordinator::confirmEmojiMatch,
            onStopCheck = coordinator::stopEmojiCheck,
            onEditName = {
                coordinator.refreshIdentityMetadata()
                nameOpen = true
            },
            onConfirm = { amount, mintUrl -> coordinator.submitSend(amount, mintUrl) },
            onFlipEntryPrimary = { settingsManager.setAmountDisplayPrimary(it.rawValue) },
            onRetry = {
                terminal = null
                draftResetCount++
                if (coordinator.sendState.value.phase == BitchatSendPhase.Failure) {
                    coordinator.returnToNearbyList()
                } else {
                    coordinator.startScanning()
                }
            },
        ),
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

/**
 * The sheet body for a given send state: setup, the Nearby list, the pay
 * faces and the status. Stateless toward the coordinator, so previews and
 * screenshot tests can drive every face; it keeps only the payer's draft
 * (step, amount, mint) for the receiver being paid.
 */
@Composable
internal fun BitchatNearbyContent(
    state: BitchatSendState,
    context: BitchatPayContext,
    actions: BitchatNearbyActions,
    modifier: Modifier = Modifier,
    submitting: Boolean = false,
    permissionDenied: Boolean = false,
    locationOff: Boolean = false,
    initialPayStep: NearbyPayStep? = null,
    initialAmount: String = "",
    initiallyMatched: Boolean = false,
    draftResetKey: Int = 0,
) {
    val face = BitchatPresentation.face(state.phase, submitting)
    val compact = BitchatPresentation.usesCompactSheet(state.phase)
    val offer = rememberLastNonNull(state.confirmedOffer, key = draftResetKey)

    // The draft belongs to one receiver's key and attempt: returning to the list or retrying starts afresh.
    var draft by rememberSaveable(offer?.requestId, offer?.noisePublicKeyHex, draftResetKey, stateSaver = NearbyPayDraftSaver) {
        val amount = AmountEntry(initialAmount, display = context.display)
        mutableStateOf(offer?.let { newDraft(it, initialPayStep, amount) } ?: NearbyPayDraft(NearbyPayStep.Confirm, amount))
    }
    LaunchedEffect(context.display) { draft = draft.copy(amount = draft.amount.reexpressed(display = context.display)) }

    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    var backProgress by remember { mutableFloatStateOf(0f) }
    var leaningStep by remember { mutableStateOf<NearbyPayStep?>(null) }
    var backSettle by remember { mutableStateOf<Job?>(null) }
    val backSettleSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    // Back from the review returns to the keypad when the payer typed the
    // amount; otherwise, and from the keypad, it returns to the list.
    fun payBack() {
        val current = offer
        if (draft.step == NearbyPayStep.Confirm && current != null && current.isAmountless &&
            BitchatPresentation.isSat(current.unit)
        ) {
            draft = draft.copy(step = NearbyPayStep.Amount)
        } else {
            actions.onReturnToList()
        }
    }

    val connecting = state.phase == BitchatSendPhase.Handshaking
    BackHandler(enabled = face == BitchatFace.Nearby && connecting, onBack = actions.onReturnToList)
    // Leaving the emojis is not a match: back to the list, and the receiver is told.
    BackHandler(enabled = face == BitchatFace.Verify, onBack = actions.onReturnToList)
    PredictiveBackHandler(enabled = face == BitchatFace.Pay && !submitting) { gesture ->
        backSettle?.cancel()
        // A gesture caught while this face settles leans on from where it is;
        // one on a face that just arrived starts upright.
        val leanFrom = if (leaningStep == draft.step) backProgress else 0f
        leaningStep = draft.step
        backProgress = leanFrom
        try {
            gesture.collect { event ->
                if (!reducedMotion) backProgress = leanFrom + (1f - leanFrom) * event.progress
            }
            // The face keeps its lean as it leaves; the next one arrives upright.
            payBack()
        } catch (cancelled: CancellationException) {
            backSettle = scope.launch {
                animate(backProgress, 0f, animationSpec = backSettleSpec) { value, _ -> backProgress = value }
            }
            throw cancelled
        }
    }
    // A face the payer steps forward onto never arrives leaning; one left by
    // a back gesture keeps its lean as it goes.
    fun stepForward(next: NearbyPayDraft) {
        if (next.step != draft.step) {
            backSettle?.cancel()
            backProgress = 0f
            leaningStep = null
        }
        draft = next
    }
    LaunchedEffect(face) {
        if (face == BitchatFace.Pay) {
            backProgress = 0f
            leaningStep = null
        }
    }

    Column(
        modifier = modifier
            // Grows with the sheet from a short setup face to the radar.
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
            .then(if (compact) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
            .testTag("bitchatSheet"),
    ) {
        // The sheet's first faces close it: it took the Send sheet's place, so
        // there is nothing to go back to, and X closes like Send Ecash's. The
        // steps inside it (connecting, the check, paying) go back a step.
        val closesSheet = face == BitchatFace.Setup || (face == BitchatFace.Nearby && !connecting)
        val navigationAction: (() -> Unit)? = when (face) {
            BitchatFace.Setup -> actions.onClose
            BitchatFace.Nearby -> if (connecting) actions.onReturnToList else actions.onClose
            BitchatFace.Verify -> actions.onReturnToList
            BitchatFace.Pay -> ::payBack
            BitchatFace.Status -> null
        }
        SheetHeader(
            title = BitchatCopy.SheetTitle,
            navigationIcon = when {
                navigationAction == null -> null
                closesSheet -> Icons.Outlined.Close
                else -> Icons.AutoMirrored.Outlined.ArrowBack
            },
            navigationContentDescription = if (closesSheet) BitchatCopy.Close else BitchatCopy.Back,
            onNavigationClick = navigationAction,
        )
        AnimatedContent(
            targetState = face,
            modifier = if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                if (targetState == BitchatFace.Status || initialState == BitchatFace.Status) statusSwap() else fadeThrough()
            },
            label = "nearby-face",
        ) { shown ->
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                when (shown) {
                    BitchatFace.Setup -> BitchatSetupFace(
                        phase = state.phase,
                        actions = actions,
                        permissionDenied = permissionDenied,
                        locationOff = locationOff,
                        walletStarting = state.error == BitchatCopy.WalletStarting,
                    )
                    BitchatFace.Nearby -> BitchatNearbyListFace(state, context, actions)
                    BitchatFace.Verify -> {
                        val checking = rememberLastNonNull(state.selectedRequest)
                        val code = rememberLastNonNull(state.emojiCode)
                        if (checking != null && code != null) {
                            BitchatVerifyFace(
                                request = checking,
                                code = code,
                                onMatch = actions.onConfirmMatch,
                                onStop = actions.onStopCheck,
                                initiallyMatched = initiallyMatched,
                            )
                        }
                    }
                    BitchatFace.Pay -> if (offer != null) {
                        BitchatPayFace(
                            offer = offer,
                            context = context,
                            draft = draft,
                            onDraftChange = ::stepForward,
                            onPay = actions.onConfirm,
                            onFlipEntryPrimary = actions.onFlipEntryPrimary,
                            submitting = submitting,
                            backProgress = { backProgress },
                            leaningStep = leaningStep,
                        )
                    }
                    BitchatFace.Status -> BitchatStatusFace(state, context, actions)
                }
            }
        }
    }
}

private fun newDraft(offer: NearbyPaymentRequest, initialStep: NearbyPayStep?, amount: AmountEntry) = NearbyPayDraft(
    step = initialStep ?: if (offer.isAmountless) NearbyPayStep.Amount else NearbyPayStep.Confirm,
    amount = amount,
)

// The typed text is saved with what it was typed in, so a restored draft reads
// the same even if the wallet's unit or price has moved on.
private val NearbyPayDraftSaver = Saver<NearbyPayDraft, List<Any?>>(
    save = {
        val display = it.amount.display
        listOf(
            it.step.name, it.amount.raw, it.mintUrl,
            display.preferredPrimary.rawValue, display.useBitcoinSymbol, display.btcPrice, display.currencyCode,
        )
    },
    restore = restore@{
        if (it.size != 7) return@restore null
        NearbyPayDraft(
            step = NearbyPayStep.valueOf(it[0] as String),
            amount = AmountEntry(
                raw = it[1] as String,
                display = AmountDisplayContext(
                    preferredPrimary = AmountDisplayPrimary.fromRaw(it[3] as String),
                    useBitcoinSymbol = it[4] as Boolean,
                    btcPrice = it[5] as Double?,
                    currencyCode = it[6] as String,
                ),
            ),
            mintUrl = it[2] as String?,
        )
    },
)

private fun Context.openSettings(action: String) {
    runCatching { startActivity(Intent(action)) }
        .recoverCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
}

private fun Context.openAppDetailsSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }
}
