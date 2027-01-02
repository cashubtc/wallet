package com.cashu.me.ui.shell

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.cashu.me.ui.theme.quietSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.cashu.me.R
import com.cashu.me.App.AppContainer
import com.cashu.me.App.AppStage
import com.cashu.me.security.AppLockManager
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.components.rememberWalletHaptics
import com.cashu.me.ui.components.ScannerView
import com.cashu.me.ui.components.ScannerDefaultPrompt
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.ui.home.HomeArrivalCoordinator
import com.cashu.me.ui.home.HomePresence
import com.cashu.me.ui.home.HomeReceipt
import com.cashu.me.ui.home.hasLoadedTransactions
import com.cashu.me.ui.home.homeReceiptAnnouncement
import com.cashu.me.ui.home.homeSnapshot
import com.cashu.me.ui.home.liveRecentRows
import com.cashu.me.ui.onboarding.OnboardingHandoffController
import com.cashu.me.ui.onboarding.OnboardingHandoffHost
import com.cashu.me.ui.onboarding.OnboardingScreen
import com.cashu.me.ui.components.ConfirmationToastController
import com.cashu.me.ui.components.ConfirmationToastHost
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.animatedBlur
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.navigation.Routes
import com.cashu.me.ui.navigation.navigateToTab
import com.cashu.me.ui.navigation.receiveRequestRouteFor
import com.cashu.me.ui.navigation.shellBackAction
import com.cashu.me.ui.receive.ReceiveEcashDetailScreen
import com.cashu.me.ui.send.LockEcashCopy
import com.cashu.me.ui.send.rememberP2pkScannerQuickActions
import com.cashu.me.ui.security.AppLockGate
import com.cashu.me.ui.security.PrivacyCover
import com.cashu.me.ui.security.SecureWindowEffect
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.rememberReducedMotion
import com.cashu.me.ui.testing.UiTestTags
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.BackEventCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Top-level entry. Replaces `App.ContentView.CashuWalletApp`.
 *
 * Gating order matches iOS:
 *   - `!isInitialized`  → centered spinner
 *   - `needsOnboarding` → full-screen onboarding (no bottom nav)
 *   - otherwise         → 3-tab `WalletScaffold` over a `NavHost`
 *
 * Scanner and Contactless render as full-screen overlays driven by shell state;
 * the money flows (Send / Send Ecash / Receive Ecash / Receive Lightning) are
 * native modal bottom sheets hosted by [WalletFlowSheetHost] (iOS sheet parity).
 * The requests the receive flows make open as pages in the `NavHost`.
 */
@Composable
fun CashuApp(containerFlow: StateFlow<AppContainer?>) {
    CashuTheme {
        val confirmationToastController = remember { ConfirmationToastController() }
        CompositionLocalProvider(
            LocalConfirmationToastController provides confirmationToastController,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(UiTestTags.AppRoot)
                    .semantics { testTagsAsResourceId = true },
            ) {
                val container by containerFlow.collectAsState()
                if (container == null) {
                    LoadingScreen()
                } else {
                    CashuAppContent(container = checkNotNull(container))
                }
                val lockState = container?.appLockManager?.state?.collectAsState()?.value
                if (lockState?.isLocked != true && lockState?.isObscured != true) {
                    ConfirmationToastHost(controller = confirmationToastController)
                }
                if (lockState?.isLocked == true || lockState?.isObscured == true) {
                    com.cashu.me.ui.security.AppLockDialog(isAuthenticating = lockState.isAuthenticating) {
                        if (lockState.isLocked) AppLockGate(appLockManager = checkNotNull(container).appLockManager)
                        else PrivacyCover()
                    }
                }
            }
        }
    }
}

@Composable
private fun CashuAppContent(container: AppContainer) {
    val stage by container.runtime.stage.collectAsState()
    val settings by container.settingsManager.state.collectAsState()
    // StartupTimingMetric's full-display boundary: cached balance and
    // transaction history have both been decoded into WalletState.
    ReportDrawnWhen { stage != AppStage.Loading }
    SecureWindowEffect(enabled = settings.appLockEnabled)
    AppLockActivityEffect(container.appLockManager)

    // The onboarding→wallet ASCII handoff. Hoisted here — above the gate's
    // AnimatedContent — so the curtain survives the onboarding teardown it
    // conceals. See OnboardingHandoff.kt.
    val onboardingHandoff = remember { OnboardingHandoffController() }
    Box(modifier = Modifier.fillMaxSize()) {
        // Root gating cross-fades (fade-through) instead of hard-cutting.
        AnimatedContent(
            targetState = stage,
            transitionSpec = {
                (fadeIn(quietSpec()) +
                    scaleIn(initialScale = 0.98f, animationSpec = quietSpec()))
                    .togetherWith(fadeOut(quietSpec()))
            },
            label = "app-gate",
        ) { target ->
            when (target) {
                AppStage.Loading -> LoadingScreen()
                AppStage.Onboarding -> OnboardingScreen(
                    walletManager = container.walletManager,
                    nostrMintBackupService = container.nostrMintBackupService,
                    handoff = onboardingHandoff,
                    allowCleartextLocalTestMints =
                        container.runtimePolicy.allowCleartextLocalTestMints,
                )
                AppStage.Wallet -> AuthenticatedShell(container = container)
            }
        }
        // Covers pushed nav destinations and the base shell; money-flow sheets
        // mount their own host below since ModalBottomSheet renders in a
        // separate Android Window this one can't reach.
        SnackbarHost(
            hostState = container.snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        // The handoff curtain — topmost, full cover; the gate flip plays
        // beneath it unseen.
        OnboardingHandoffHost(onboardingHandoff)
    }
}

/**
 * Covers and relocks the wallet on the activity's own pause and resume. The
 * process lifecycle that AppRuntime follows reports them about 700 ms late,
 * after the system has taken its picture for the recent-apps screen.
 */
@Composable
private fun AppLockActivityEffect(appLockManager: AppLockManager) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appLockManager) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> appLockManager.appBecameActive()
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> appLockManager.appResignedActive()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun AuthenticatedShell(container: AppContainer) {
    val navController = rememberNavController()
    val walletState by container.walletManager.state.collectAsState()
    val settings by container.settingsManager.state.collectAsState()
    val presenter = remember(navController) {
        ShellPresenter(
            isRuntimeReady = { container.walletManager.state.value.isRuntimeReady },
            openTab = navController::navigateToTab,
            openRoute = { route -> navController.navigate(route) },
        )
    }
    // The live requests' quotes their pages open with (see CashuNavHost).
    val resolvedQuotes = remember { mutableStateMapOf<String, MintQuoteInfo?>() }
    val reducedMotion = rememberReducedMotion()
    val sheetBackdropBlur = animateDpAsState(
        targetValue = if (presenter.isFlowBackdropVisible && !reducedMotion) 2.dp else 0.dp,
        // Keep presentation soft, but clear depth quickly as soon as dismissal
        // begins so the backdrop does not linger after the sheet is gone.
        animationSpec = tween(
            durationMillis = if (presenter.isFlowBackdropVisible) 180 else 30,
            easing = LinearOutSlowInEasing,
        ),
        label = "wallet-sheet-backdrop-blur",
    )

    LaunchedEffect(walletState.isRuntimeReady) {
        if (!walletState.isRuntimeReady) presenter.onRuntimeLost()
    }
    // After composition has dropped the sheet, not in the frame its flow cleared.
    LaunchedEffect(presenter.flow) {
        if (presenter.flow == null) presenter.onFlowSheetGone()
    }

    val pendingDeepLink by container.navigationManager.pendingDeepLink.collectAsState()
    val appLockState by container.appLockManager.state.collectAsState()
    val cashuRequestListenerState by container.cashuRequestListener.state.collectAsState()

    // Home's arrival beat lives here, not in HomeScreen: Home leaves
    // composition for History, Mints and pushed pages, and its arrivals must
    // keep being held (and passive receipts must still buzz) while it's away.
    val arrivalScope = rememberCoroutineScope()
    val homeArrival = remember { HomeArrivalCoordinator(arrivalScope) }
    val arrivalHaptics = rememberWalletHaptics()
    var receiptAnnouncement by remember { mutableStateOf<List<HomeReceipt>?>(null) }
    SideEffect {
        homeArrival.onConfirm = { receipts ->
            arrivalHaptics.perform(WalletHaptic.Success)
            receiptAnnouncement = receipts
        }
    }
    LaunchedEffect(receiptAnnouncement) {
        // Clear it once spoken so the same words can be announced again.
        if (receiptAnnouncement != null) {
            delay(RECEIPT_ANNOUNCEMENT_CLEAR_MS)
            receiptAnnouncement = null
        }
    }
    LaunchedEffect(homeArrival) {
        container.walletManager.state
            .map { state ->
                val rows = state.liveRecentRows()
                Triple(state.homeSnapshot(rows), state.hasLoadedTransactions, rows)
            }
            .distinctUntilChanged { old, new -> old.first == new.first && old.second == new.second }
            .collect { (snapshot, loaded, rows) -> homeArrival.update(snapshot, rows, loaded) }
    }
    LaunchedEffect(homeArrival) {
        container.walletManager.receivedPayments.collect { event ->
            homeArrival.receive(
                HomeReceipt(event.amount, event.unit, homeOwned = event.homeOwnsSuccessHaptic),
            )
        }
    }
    val homeBackStack by navController.currentBackStackEntryAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val homePresence = when {
        // A receipt opened from History stands for History: the payment was
        // seen there, so Home doesn't replay it on return.
        homeBackStack?.destination?.route == Routes.HISTORY ||
            navController.previousBackStackEntry?.destination?.route == Routes.HISTORY -> HomePresence.SeenElsewhere
        // Any other page covers Home and holds its arrivals.
        homeBackStack?.destination?.route != Routes.HOME ||
            presenter.coversTabs ||
            appLockState.isLocked ||
            appLockState.isObscured ||
            !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) -> HomePresence.Covered
        else -> HomePresence.OnScreen
    }
    LaunchedEffect(homePresence) { homeArrival.setPresence(homePresence) }

    // Incoming payments that are not eligible for silent receipt are already
    // persisted before being surfaced, so closing the review leaves them
    // claimable from History. The keys re-run this when the user finishes or
    // dismisses whatever is open, and when the wallet or the lock opens.
    val interrupts = pendingInterrupts(cashuRequestListenerState.heldForApproval, pendingDeepLink)
    LaunchedEffect(interrupts, presenter.presentation, appLockState.isLocked, walletState.isRuntimeReady) {
        when (presenter.presentNext(interrupts, locked = appLockState.isLocked)) {
            is ShellInterrupt.HeldPayment -> container.cashuRequestListener.dismissHeldPayment()
            is ShellInterrupt.DeepLink -> container.navigationManager.consumeDeepLink()
            null -> Unit
        }
    }

    val scannerVisible = presenter.scannerTarget != null
    val receiveDetailToken = presenter.receiveDetailToken

    Box(
        modifier = Modifier
            .fillMaxSize()
            .animatedBlur(sheetBackdropBlur)
            // A press here while a flow sheet slides away to open a waiting
            // page wins over that page: the page is dropped, and the press
            // does what it does on the screen it lands on.
            .pointerInput(presenter) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (presenter.handoff.handingOff &&
                            event.changes.any { it.changedToDownIgnoreConsumed() }
                        ) {
                            presenter.handoff.cancel()
                        }
                    }
                }
            },
    ) {
        WalletScaffold(
            container = container,
            onScan = { presenter.openFromTabs(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) },
            onReceiveEcash = { presenter.openFromTabs(FlowHandoffDestination.Flow(WalletFlow.ReceiveEcash)) },
            onSend = { presenter.openFromTabs(FlowHandoffDestination.Flow(WalletFlow.Send)) },
            onAddMint = { presenter.openFromTabs(FlowHandoffDestination.Flow(WalletFlow.ConnectMint)) },
            onTransfer = { fromMintUrl ->
                presenter.openFromTabs(FlowHandoffDestination.Flow(WalletFlow.Transfer(fromMintUrl)))
            },
            pendingMintScan = presenter.mintPrefill,
            onPendingMintScanConsumed = presenter::onMintPrefillTaken,
            // Pending "Receive later" tokens claim on the full-screen page.
            onClaimReceiveToken = { token ->
                presenter.openFromTabs(FlowHandoffDestination.ReceiveDetail(token))
            },
            homeArrival = homeArrival,
            resolvedQuotes = resolvedQuotes,
            navController = navController,
            // A full-screen overlay (the scanner, the Receive claim page)
            // covers the tabs completely; keep what it hides out of reach of
            // TalkBack and other accessibility services.
            modifier = if (shellOverlayCovers(
                    scannerVisible = scannerVisible,
                    receiveDetailVisible = walletState.isRuntimeReady && receiveDetailToken != null,
                )
            ) Modifier.clearAndSetSemantics {} else Modifier,
        )
        // Polite spoken confirmation for receipts no visible surface confirms
        // (iOS posts a low-priority VoiceOver announcement).
        Box(
            Modifier
                .size(1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    receiptAnnouncement?.let {
                        contentDescription = homeReceiptAnnouncement(it, hideBalances = settings.hideBalances)
                    }
                },
        )
        // Predictive back on the full-screen overlays: while the gesture is
        // held, the topmost overlay shrinks a little and leans away from the
        // edge it came from (Material's full-screen back preview), so letting
        // go shows where back leads. Released without committing, it settles
        // back; committed, it leaves from that pose and the next opening
        // starts at rest.
        val overlayBackPreview = remember { Animatable(0f) }
        var overlayBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
        var overlayBackTarget by remember { mutableStateOf<ShellOverlay?>(null) }
        LaunchedEffect(scannerVisible, receiveDetailToken != null) {
            // Whenever an overlay opens, it starts upright. One that just
            // closed keeps its pose while it leaves.
            if (scannerVisible || receiveDetailToken != null) {
                overlayBackTarget = null
                overlayBackPreview.snapTo(0f)
            }
        }
        val reducedMotion = rememberReducedMotion()
        val density = LocalDensity.current
        fun Modifier.overlayBackPreview(overlay: ShellOverlay): Modifier = graphicsLayer {
            val progress = if (overlayBackTarget == overlay) overlayBackPreview.value else 0f
            if (progress > 0f) {
                val scale = 1f - OverlayBackPreviewShrink * progress
                scaleX = scale
                scaleY = scale
                val lean = with(density) { OverlayBackPreviewLean.toPx() } * progress
                translationX = if (overlayBackEdge == BackEventCompat.EDGE_LEFT) lean else -lean
                shape = RoundedCornerShape(OverlayBackPreviewCorner * progress)
                clip = true
            }
        }
        AnimatedVisibility(
            visible = scannerVisible,
            // The scanner's chrome leaves most of the screen empty; claim
            // every touch so a tap there never lands on the tabs beneath.
            modifier = Modifier
                .testTag(UiTestTags.ScannerRoot)
                .overlayBackPreview(ShellOverlay.Scanner)
                .pointerInput(Unit) {},
            enter = overlayEnter,
            exit = overlayExit,
        ) {
            val scanningP2pkKey = shouldProvideP2pkQuickActions(presenter.lastScannerTarget)
            // Key shortcuts ("Lock to my key" / "Paste key") stay colocated
            // with the Send Ecash flow; a selected key takes the same return
            // path as a scanned one. Gate composition on `scanningP2pkKey` so
            // ordinary Home QR scans never touch clipboard state.
            val p2pkQuickActions = if (scanningP2pkKey) {
                rememberP2pkScannerQuickActions(
                    settingsManager = container.settingsManager,
                    p2pkKeyStore = container.p2pkKeyStore,
                    onSelectKey = presenter::onP2pkKey,
                )
            } else {
                emptyList()
            }
            // On its way out the scanner answers nothing: a quick action or
            // Close tapped as it fades would open a second flow or close twice.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                ScannerView(
                    onClose = presenter::closeScanner,
                    useDeterministicPermission =
                        container.runtimePolicy.useDeterministicCameraPermission,
                    promptText = if (scanningP2pkKey) LockEcashCopy.ScanPrompt else ScannerDefaultPrompt,
                    quickActions = p2pkQuickActions,
                    sessionId = presenter.scannerSession,
                    armed = scannerVisible,
                    onScanned = presenter::onScanned,
                )
            }
        }
        // Full-screen Receive Ecash claim page — rendered above the camera
        // overlays (scanner closes before routing, so no live camera shows
        // behind, matching the iOS fullScreenCover rationale).
        // Remember the last payload so exit animates with content intact.
        var shownReceiveToken by remember { mutableStateOf("") }
        if (receiveDetailToken != null) shownReceiveToken = receiveDetailToken
        AnimatedVisibility(
            visible = walletState.isRuntimeReady && receiveDetailToken != null,
            modifier = Modifier.overlayBackPreview(ShellOverlay.ReceiveDetail),
            enter = overlayEnter,
            exit = overlayExit,
        ) {
            // On its way out the page answers nothing: Receive tapped just after
            // Receive later or Decline would still start the claim.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                ReceiveEcashDetailScreen(
                    walletManager = container.walletManager,
                    settingsManager = container.settingsManager,
                    p2pkKeyStore = container.p2pkKeyStore,
                    priceService = container.priceService,
                    payload = shownReceiveToken,
                    onDone = presenter::closeReceiveDetail,
                    onDismissLockChanged = { locked ->
                        presenter.setDismissLocked(ShellPresentation.ReceiveDetail(shownReceiveToken), locked)
                    },
                    claimPendingReceiveToken = { pending ->
                        if (pending.isCashuRequestPayment) {
                            container.cashuRequestListener.claimHeldPayment(pending)
                        } else {
                            container.walletManager.claimPendingReceiveToken(pending)
                        }
                    },
                    onDeclinePendingReceiveToken = container.cashuRequestListener::declineHeldPayment,
                )
            }
        }
        // System back (including predictive back) must dismiss the topmost overlay
        // instead of popping the NavHost — or exiting the app — underneath it.
        // Declared after WalletScaffold so this callback registers last on the
        // OnBackPressedDispatcher and takes precedence over NavHost back handling
        // while an overlay is visible. Receive detail renders above the scanner.
        // Modal sheets live in their own windows and handle back themselves.
        PredictiveBackHandler(
            enabled = !appLockState.isLocked && !appLockState.isObscured &&
                (receiveDetailToken != null || scannerVisible),
        ) { gesture ->
            val action = shellBackAction(receiveDetailToken != null, scannerVisible)
            // Never preview leaving a redeem in flight: back does nothing then.
            val previews = !reducedMotion && when (action) {
                com.cashu.me.ui.navigation.ShellBackAction.CloseReceiveDetail -> !presenter.isDismissLocked
                com.cashu.me.ui.navigation.ShellBackAction.CloseScanner -> true
                null -> false
            }
            overlayBackTarget = when (action) {
                com.cashu.me.ui.navigation.ShellBackAction.CloseReceiveDetail -> ShellOverlay.ReceiveDetail
                com.cashu.me.ui.navigation.ShellBackAction.CloseScanner -> ShellOverlay.Scanner
                null -> null
            }
            try {
                gesture.collect { event ->
                    overlayBackEdge = event.swipeEdge
                    if (previews) overlayBackPreview.snapTo(event.progress)
                }
                when (action) {
                    com.cashu.me.ui.navigation.ShellBackAction.CloseReceiveDetail -> {
                        // Never abandon a redeem in flight.
                        if (!presenter.isDismissLocked) {
                            presenter.closeReceiveDetail()
                        } else {
                            overlayBackPreview.animateTo(0f, OverlayBackSettleSpec)
                        }
                    }
                    com.cashu.me.ui.navigation.ShellBackAction.CloseScanner -> presenter.closeScanner()
                    null -> Unit
                }
            } catch (cancelled: CancellationException) {
                // Let go without committing: the overlay settles back upright.
                withContext(NonCancellable) { overlayBackPreview.animateTo(0f, OverlayBackSettleSpec) }
                throw cancelled
            }
        }
    }

    WalletFlowSheetHost(
        // The effect above clears stale state; this synchronous gate also
        // prevents a sheet from mounting for a frame if readiness drops.
        flow = presenter.flow.takeIf { walletState.isRuntimeReady },
        dismissLocked = presenter.isDismissLocked,
        compactContent = presenter.flowUsesCompactSheet,
        handingOff = presenter.handoff.handingOff,
        onBackdropVisibilityChanged = presenter::onFlowBackdropChanged,
        onDismissed = presenter::onFlowDismissed,
        snackbarHostState = container.snackbarHostState,
    ) { flow, close ->
        WalletFlowContent(
            flow = flow,
            close = close,
            container = container,
            presenter = presenter,
            // The invoice or address is a page, as a Cashu Request is. The
            // sheet slides off it, so making one never stops at Home.
            onOpenRequest = { quote ->
                presenter.handoff.reveal(
                    open = {
                        resolvedQuotes[quote.id] = quote
                        navController.navigate(receiveRequestRouteFor(quote.id)) { launchSingleTop = true }
                    },
                    close = close,
                )
            },
        )
    }
}

// Long enough for TalkBack to pick up the live region before it clears.
private const val RECEIPT_ANNOUNCEMENT_CLEAR_MS = 2_000L

// Camera-surface overlay motion: slide up over the shell, slide back down on close.
private enum class ShellOverlay { Scanner, ReceiveDetail }

/** Material's full-screen back preview: 90% scale, an 8dp lean, rounding corners. */
private const val OverlayBackPreviewShrink = 0.1f
private val OverlayBackPreviewLean = 8.dp
private val OverlayBackPreviewCorner = 28.dp
private val OverlayBackSettleSpec = spring<Float>(stiffness = Spring.StiffnessMedium)

private val overlayEnter = slideInVertically(
    spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold),
) { it / 5 } + fadeIn(quietSpec())
private val overlayExit = slideOutVertically(
    spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold),
) { it / 5 } + fadeOut(quietSpec())

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        val loadingLabel = stringResource(R.string.loading_wallet)
        Column(
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = loadingLabel
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        ) {
            LoadingIndicator()
            Text(
                text = loadingLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Whether a full-screen shell overlay hides the tabs entirely. */
internal fun shellOverlayCovers(scannerVisible: Boolean, receiveDetailVisible: Boolean): Boolean =
    scannerVisible || receiveDetailVisible
