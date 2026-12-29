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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.lifecycle.ProcessLifecycleOwner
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
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.Core.Navigation.CashuRoute
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.PaymentRequestDecoder
import com.cashu.me.Core.TokenParser
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.Views.Components.ScannerView
import com.cashu.me.Views.Components.ScannerDefaultPrompt
import com.cashu.me.Views.Send.ContactlessPayView
import com.cashu.me.ui.bitchat.BitchatNearbySheet
import com.cashu.me.ui.home.HomeArrivalCoordinator
import com.cashu.me.ui.home.HomePresence
import com.cashu.me.ui.home.HomeReceipt
import com.cashu.me.ui.home.hasLoadedTransactions
import com.cashu.me.ui.home.homeReceiptAnnouncement
import com.cashu.me.ui.home.homeSnapshot
import com.cashu.me.ui.home.liveRecentRows
import com.cashu.me.ui.mints.ConnectMintContext
import com.cashu.me.ui.mints.ConnectMintSheetContent
import com.cashu.me.ui.mints.MintTransferScreen
import com.cashu.me.ui.onboarding.OnboardingHandoffController
import com.cashu.me.ui.onboarding.OnboardingHandoffHost
import com.cashu.me.ui.onboarding.OnboardingScreen
import com.cashu.me.ui.components.ConfirmationToastController
import com.cashu.me.ui.components.ConfirmationToastHost
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.animatedBlur
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.navigation.Routes
import com.cashu.me.ui.navigation.TopTab
import com.cashu.me.ui.navigation.cashuRequestDetailRouteFor
import com.cashu.me.ui.navigation.navigateToTab
import com.cashu.me.ui.navigation.shellBackAction
import com.cashu.me.ui.receive.ReceiveEcashDetailScreen
import com.cashu.me.ui.receive.ReceiveEcashScreen
import com.cashu.me.ui.receive.ReceiveLightningScreen
import com.cashu.me.ui.send.LockEcashCopy
import com.cashu.me.ui.send.SendEcashDraft
import com.cashu.me.ui.send.SendEcashScreen
import com.cashu.me.ui.send.UnifiedSendScreen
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
    val walletState by container.walletManager.state.collectAsState()
    val settings by container.settingsManager.state.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val isAuthenticated = walletState.isInitialized && !walletState.needsOnboarding
    val isRuntimeReady = isAuthenticated && walletState.isRuntimeReady
    // StartupTimingMetric's full-display boundary: cached balance and
    // transaction history have both been decoded into WalletState.
    ReportDrawnWhen { walletState.isInitialized }
    SecureWindowEffect(enabled = settings.appLockEnabled)

    LaunchedEffect(Unit) {
        container.walletManager.initialize()
    }
    LaunchedEffect(isAuthenticated) {
        if (isAuthenticated) {
            container.appLockManager.startAuthenticatedSession()
        } else {
            container.appLockManager.endAuthenticatedSession()
        }
    }

    val isRuntimeReadyRef by rememberUpdatedState(isRuntimeReady)
    val shouldListenForRequests =
        container.runtimePolicy.startExternalListeners &&
            isRuntimeReady &&
            settings.enablePaymentRequests
    val shouldListenForRequestsRef by rememberUpdatedState(shouldListenForRequests)

    LaunchedEffect(isRuntimeReady) {
        if (isRuntimeReady) {
            val currentSettings = container.settingsManager.state.value
            if (container.runtimePolicy.runStartupMaintenance &&
                currentSettings.checkPendingOnStartup &&
                currentSettings.checkSentTokens
            ) {
                container.walletManager.checkAllPendingTokens()
            }
            // Runtime became ready while the process is already foregrounded —
            // ProcessLifecycle ON_START won't re-fire. Arm quote detection now
            // (iOS deferred-startup parity).
            if (container.runtimePolicy.pollQuotesInForeground &&
                ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                container.walletManager.onAppEnteredForeground()
            }
            if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                container.onchainRail.onAppForeground()
            }
        } else {
            container.cashuRequestListener.stop()
            container.walletManager.stopPendingQuoteForegroundPolling()
        }
    }
    LaunchedEffect(shouldListenForRequests) {
        if (shouldListenForRequests) {
            container.cashuRequestListener.start()
        } else {
            container.cashuRequestListener.stop()
        }
    }
    // App-process foreground (not Activity): M3 ModalBottomSheet runs in its own
    // Dialog window and can ON_STOP the Activity while the user is still in the
    // app. Quote, price, and NPC polling must track app-process foreground — iOS
    // scenePhase parity.
    DisposableEffect(container) {
        val processLifecycle = ProcessLifecycleOwner.get().lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    container.readPhoneClockFormat()
                    container.priceService.startAutoRefresh()
                    if (container.runtimePolicy.startExternalListeners) {
                        container.npcService.startBackgroundRefresh()
                    }
                    if (container.runtimePolicy.pollQuotesInForeground && isRuntimeReadyRef) {
                        container.walletManager.onAppEnteredForeground()
                    }
                    // A no-op without an on-chain rail; otherwise syncs, and
                    // keeps syncing each minute while a payment is unconfirmed.
                    if (isRuntimeReadyRef) container.onchainRail.onAppForeground()
                }
                Lifecycle.Event.ON_STOP -> {
                    container.onchainRail.onAppBackground()
                    container.walletManager.stopPendingQuoteForegroundPolling()
                    container.priceService.stopAutoRefresh()
                    container.npcService.stopBackgroundRefresh()
                }
                else -> Unit
            }
        }
        processLifecycle.addObserver(observer)
        onDispose {
            processLifecycle.removeObserver(observer)
            container.walletManager.stopPendingQuoteForegroundPolling()
            container.priceService.stopAutoRefresh()
            container.npcService.stopBackgroundRefresh()
        }
    }

    // Activity lifecycle: app-lock + Cashu-request listener only. Do not stop
    // quote polling here — sheets/overlays pause the Activity without leaving
    // the app.
    DisposableEffect(lifecycleOwner, container) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> {
                    container.appLockManager.appBecameActive()
                    if (shouldListenForRequestsRef) {
                        container.cashuRequestListener.start()
                    }
                }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    container.appLockManager.appResignedActive()
                    if (event == Lifecycle.Event.ON_STOP) {
                        container.cashuRequestListener.stop()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            container.cashuRequestListener.stop()
        }
    }

    // Root gating cross-fades (fade-through) instead of hard-cutting.
    val gate = when {
        !walletState.isInitialized -> AppGate.Loading
        walletState.needsOnboarding -> AppGate.Onboarding
        else -> AppGate.Shell
    }
    // The onboarding→wallet ASCII handoff. Hoisted here — above the gate's
    // AnimatedContent — so the curtain survives the onboarding teardown it
    // conceals. See OnboardingHandoff.kt.
    val onboardingHandoff = remember { OnboardingHandoffController() }
    // Rails reach every screen (and their sheets' windows) from here; previews
    // and component tests have none and stay the Cashu-only wallet.
    CompositionLocalProvider(LocalPaymentRails provides container.paymentRails) {
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = gate,
            transitionSpec = {
                (fadeIn(quietSpec()) +
                    scaleIn(initialScale = 0.98f, animationSpec = quietSpec()))
                    .togetherWith(fadeOut(quietSpec()))
            },
            label = "app-gate",
        ) { target ->
            when (target) {
                AppGate.Loading -> LoadingScreen()
                AppGate.Onboarding -> OnboardingScreen(
                    walletManager = container.walletManager,
                    nostrMintBackupService = container.nostrMintBackupService,
                    handoff = onboardingHandoff,
                    allowCleartextLocalTestMints =
                        container.runtimePolicy.allowCleartextLocalTestMints,
                )
                AppGate.Shell -> AuthenticatedShell(container = container)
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
}

private enum class AppGate { Loading, Onboarding, Shell }

@Composable
private fun AuthenticatedShell(container: AppContainer) {
    val navController = rememberNavController()
    val walletState by container.walletManager.state.collectAsState()
    val settings by container.settingsManager.state.collectAsState()
    val isRuntimeReadyRef by rememberUpdatedState(walletState.isRuntimeReady)
    var scannerTarget by remember { mutableStateOf<ScannerTarget?>(null) }
    // The active money flow, hosted in a modal bottom sheet (iOS WalletFlow sheets).
    var activeFlow by remember { mutableStateOf<WalletFlow?>(null) }
    var flowDismissLocked by remember { mutableStateOf(false) }
    var flowUsesCompactSheet by remember(activeFlow) {
        mutableStateOf(activeFlow?.wrapsContent != false)
    }
    var isFlowBackdropVisible by remember { mutableStateOf(false) }
    val flowHandoff = remember { WalletFlowHandoffCoordinator() }
    var pendingSendScan by remember { mutableStateOf<String?>(null) }
    var pendingMintScan by remember { mutableStateOf<String?>(null) }
    // P2PK key scanned for Send Ecash's lock, plus the entry state parked while
    // the sheet yields to the camera — both restored when the flow reopens.
    var pendingP2pkScan by remember { mutableStateOf<String?>(null) }
    var sendEcashDraft by remember { mutableStateOf<SendEcashDraft?>(null) }
    // Full-screen "Receive Ecash" page (iOS ReceiveTokenDetailView via
    // .fullScreenCover): every token that arrives from *outside* the paste
    // flow — scanner, cashu: deep link, token pasted into Send — lands here.
    // The Receive sheet's Review face survives only for the paste flow and
    // its in-sheet scan.
    var receiveTokenDetail by remember { mutableStateOf<String?>(null) }
    var receiveDetailDismissLocked by remember { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val sheetBackdropBlur = animateDpAsState(
        targetValue = if (isFlowBackdropVisible && !reducedMotion) 2.dp else 0.dp,
        // Keep presentation soft, but clear depth quickly as soon as dismissal
        // begins so the backdrop does not linger after the sheet is gone.
        animationSpec = tween(
            durationMillis = if (isFlowBackdropVisible) 180 else 30,
            easing = LinearOutSlowInEasing,
        ),
        label = "wallet-sheet-backdrop-blur",
    )

    // A fresh flow starts unlocked, whatever the last one left behind.
    LaunchedEffect(activeFlow) {
        flowDismissLocked = false
        isFlowBackdropVisible = activeFlow != null
        // With no flow there is no sheet on its way down.
        if (activeFlow == null) flowHandoff.sheetClosing = false
    }
    LaunchedEffect(receiveTokenDetail) { receiveDetailDismissLocked = false }
    LaunchedEffect(walletState.isRuntimeReady) {
        if (!walletState.isRuntimeReady) {
            activeFlow = null
            receiveTokenDetail = null
        }
    }

    val openPaymentFlow: (WalletFlow) -> Unit = { flow ->
        if (isRuntimeReadyRef) activeFlow = flow
    }
    val openReceiveDetail: (String) -> Unit = { payload ->
        if (isRuntimeReadyRef) receiveTokenDetail = payload
    }
    // A flow the user opened from the screen behind while the last sheet slid
    // away. It opens once that sheet has left composition, as a fresh sheet:
    // set in the same frame the old flow cleared, it would reuse the old,
    // hidden sheet.
    var flowAfterClose by remember { mutableStateOf<WalletFlow?>(null) }
    LaunchedEffect(activeFlow, flowAfterClose) {
        val next = flowAfterClose ?: return@LaunchedEffect
        if (activeFlow == null) {
            flowAfterClose = null
            openPaymentFlow(next)
        }
    }
    // While a flow sheet slides away for a hand-off, the screen behind takes
    // presses (see WalletFlowSheetHost). What a press opens there waits for
    // the sheet to go, in place of the page that was waiting, rather than
    // opening under (or into) the sheet still on its way down.
    fun openFromBehindSheet(destination: FlowHandoffDestination, open: () -> Unit) {
        if (activeFlow != null && flowHandoff.sheetClosing) flowHandoff.park(destination) else open()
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
        // One wallet: on-chain rail rows and balance arrive the same way.
        container.paymentRails.unifiedWalletState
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
    LaunchedEffect(homeArrival) {
        // An incoming on-chain payment seen by a sync has no flow of its own
        // to confirm it, so Home owns its haptic and beat, like a background
        // ecash receipt.
        container.onchainRail.arrivals.collect { arrival ->
            homeArrival.receive(HomeReceipt(arrival.amountSat, "sat", homeOwned = true))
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
            activeFlow != null ||
            receiveTokenDetail != null ||
            scannerTarget != null ||
            appLockState.isLocked ||
            appLockState.isObscured ||
            !lifecycleState.isAtLeast(Lifecycle.State.RESUMED) -> HomePresence.Covered
        else -> HomePresence.OnScreen
    }
    LaunchedEffect(homePresence) { homeArrival.setPresence(homePresence) }

    // Incoming payments that are not eligible for silent receipt are already
    // persisted before being surfaced. Present the normal Receive review when
    // the shell is idle; closing it leaves the payment claimable from History.
    LaunchedEffect(
        cashuRequestListenerState.heldForApproval?.tokenId,
        receiveTokenDetail,
        activeFlow,
        scannerTarget,
        appLockState.isLocked,
        walletState.isRuntimeReady,
    ) {
        val held = cashuRequestListenerState.heldForApproval ?: return@LaunchedEffect
        val canPresent = shellIsIdleForInterrupt(
            isRuntimeReady = walletState.isRuntimeReady,
            receiveDetailVisible = receiveTokenDetail != null,
            flowActive = activeFlow != null,
            scannerVisible = scannerTarget != null,
            locked = appLockState.isLocked,
        )
        if (canPresent) {
            receiveTokenDetail = held.token
            container.cashuRequestListener.dismissHeldPayment()
        }
    }

    LaunchedEffect(
        pendingDeepLink,
        walletState.isRuntimeReady,
        activeFlow,
        scannerTarget,
        receiveTokenDetail,
        appLockState.isLocked,
    ) {
        val deepLink = pendingDeepLink ?: return@LaunchedEffect
        // Payment deep links stay pending until the shell is idle (an
        // unprompted surface must never stack on — or replace — a story in
        // progress) and the encrypted seed and CDK repository are available.
        // The idle keys above re-run this effect when the user finishes or
        // dismisses whatever is open. Non-payment destinations open normally.
        if (deepLink.route in paymentRoutes) {
            val idle = shellIsIdleForInterrupt(
                isRuntimeReady = walletState.isRuntimeReady,
                receiveDetailVisible = receiveTokenDetail != null,
                flowActive = activeFlow != null,
                scannerVisible = scannerTarget != null,
                locked = appLockState.isLocked,
            )
            if (!idle) return@LaunchedEffect
        }
        when (deepLink.route) {
            CashuRoute.Receive -> {
                val payload = deepLink.payload.orEmpty()
                if (payload.isNotBlank()) {
                    // Deep-linked token: full-screen claim page (iOS presents
                    // ReceiveTokenDetailView via .fullScreenCover from ContentView).
                    openReceiveDetail(payload)
                } else {
                    // Bare cashu: link with no token — open the paste sheet.
                    openPaymentFlow(WalletFlow.ReceiveEcash)
                }
            }
            CashuRoute.Send -> {
                pendingSendScan = deepLink.payload.orEmpty()
                openPaymentFlow(WalletFlow.Send)
            }
            CashuRoute.Mints -> {
                pendingMintScan = deepLink.payload.orEmpty()
                navController.navigateToTab(TopTab.Mints)
            }
            CashuRoute.Main -> navController.navigateToTab(TopTab.Home)
            CashuRoute.History -> navController.navigateToTab(TopTab.History)
            CashuRoute.Settings -> navController.navigate(Routes.SETTINGS)
            CashuRoute.Scanner -> scannerTarget = ScannerTarget.Auto
            CashuRoute.Contactless -> openPaymentFlow(WalletFlow.Contactless)
        }
        container.navigationManager.consumeDeepLink()
    }

    val activeScannerTarget = scannerTarget
    // One id per scanner opening. The scanner overlay's exit animation keeps the
    // composable alive briefly, so a fast reopen can reuse that composition —
    // the id keys its one-shot scan state back to fresh (iOS viewWillAppear
    // re-arm parity).
    var scannerSessionId by remember { mutableStateOf(0) }
    LaunchedEffect(activeScannerTarget) {
        if (activeScannerTarget != null) scannerSessionId += 1
    }
    // The shell stays mounted; camera surfaces animate over it (slide-up + fade)
    // instead of replacing it with a one-frame cut.
    var lastScannerTarget by remember { mutableStateOf(ScannerTarget.Auto) }
    if (activeScannerTarget != null) lastScannerTarget = activeScannerTarget

    // Canceling a P2PK key scan returns to the Send Ecash sheet it yielded
    // from (the parked draft restores the entry state); anything else lands
    // back on whatever screen is beneath.
    val closeScanner: () -> Unit = {
        val target = scannerTarget
        scannerTarget = null
        // Canceling a P2PK key scan returns to the Send Ecash sheet it yielded
        // from (the parked draft restores the entry state).
        if (target == ScannerTarget.P2pkLock) openPaymentFlow(WalletFlow.SendEcash)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .animatedBlur(sheetBackdropBlur)
            // A press here while a flow sheet slides away to open a waiting
            // page wins over that page: the page is dropped, and the press
            // does what it does on the screen it lands on.
            .pointerInput(flowHandoff) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (flowHandoff.handingOff &&
                            event.changes.any { it.changedToDownIgnoreConsumed() }
                        ) {
                            flowHandoff.cancel()
                        }
                    }
                }
            },
    ) {
        WalletScaffold(
            container = container,
            onScan = {
                openFromBehindSheet(FlowHandoffDestination.Scanner(ScannerTarget.Auto)) {
                    scannerTarget = ScannerTarget.Auto
                }
            },
            onReceiveEcash = {
                openFromBehindSheet(FlowHandoffDestination.Flow(WalletFlow.ReceiveEcash)) {
                    openPaymentFlow(WalletFlow.ReceiveEcash)
                }
            },
            onSend = {
                openFromBehindSheet(FlowHandoffDestination.Flow(WalletFlow.Send)) {
                    openPaymentFlow(WalletFlow.Send)
                }
            },
            onAddMint = {
                openFromBehindSheet(FlowHandoffDestination.Flow(WalletFlow.ConnectMint)) {
                    openPaymentFlow(WalletFlow.ConnectMint)
                }
            },
            onTransfer = { fromMintUrl ->
                val transfer = WalletFlow.Transfer(fromMintUrl)
                openFromBehindSheet(FlowHandoffDestination.Flow(transfer)) { openPaymentFlow(transfer) }
            },
            pendingMintScan = pendingMintScan,
            onPendingMintScanConsumed = { pendingMintScan = null },
            // Pending "Receive later" tokens claim on the full-screen page.
            onClaimReceiveToken = { token ->
                openFromBehindSheet(FlowHandoffDestination.ReceiveDetail(token)) { openReceiveDetail(token) }
            },
            homeArrival = homeArrival,
            navController = navController,
            // A full-screen overlay (the scanner, the Receive claim page)
            // covers the tabs completely; keep what it hides out of reach of
            // TalkBack and other accessibility services.
            modifier = if (shellOverlayCovers(
                    scannerVisible = activeScannerTarget != null,
                    receiveDetailVisible = walletState.isRuntimeReady && receiveTokenDetail != null,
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
        LaunchedEffect(activeScannerTarget != null, receiveTokenDetail != null) {
            // Whenever an overlay opens, it starts upright. One that just
            // closed keeps its pose while it leaves.
            if (activeScannerTarget != null || receiveTokenDetail != null) {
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
            visible = activeScannerTarget != null,
            // The scanner's chrome leaves most of the screen empty; claim
            // every touch so a tap there never lands on the tabs beneath.
            modifier = Modifier
                .testTag(UiTestTags.ScannerRoot)
                .overlayBackPreview(ShellOverlay.Scanner)
                .pointerInput(Unit) {},
            enter = overlayEnter,
            exit = overlayExit,
        ) {
            val scanningP2pkKey = shouldProvideP2pkQuickActions(lastScannerTarget)
            // Key shortcuts ("Lock to my key" / "Paste key") stay colocated
            // with the Send Ecash flow; a selected key takes the same return
            // path as a scanned one. Gate composition on `scanningP2pkKey` so
            // ordinary Home QR scans never touch clipboard state.
            val p2pkQuickActions = if (scanningP2pkKey) {
                rememberP2pkScannerQuickActions(
                    settingsManager = container.settingsManager,
                    onSelectKey = { key ->
                        scannerTarget = null
                        if (isRuntimeReadyRef) {
                            pendingP2pkScan = key
                            openPaymentFlow(WalletFlow.SendEcash)
                        }
                    },
                )
            } else {
                emptyList()
            }
            // On its way out the scanner answers nothing: a quick action or
            // Close tapped as it fades would open a second flow or close twice.
            Box(modifier = inertWhileLeaving(), propagateMinConstraints = true) {
                ScannerView(
                    onClose = closeScanner,
                    useDeterministicPermission =
                        container.runtimePolicy.useDeterministicCameraPermission,
                    promptText = if (scanningP2pkKey) LockEcashCopy.ScanPrompt else ScannerDefaultPrompt,
                    quickActions = p2pkQuickActions,
                    sessionId = scannerSessionId,
                    armed = activeScannerTarget != null,
                    onScanned = { payload ->
                        scannerTarget = null
                        routeScannedPayload(
                            target = lastScannerTarget,
                            payload = payload,
                            // Main scan button: tokens read as a brand-new full
                            // screen, never the home sheet (iOS scanner parity).
                            onReceiveDetail = openReceiveDetail,
                            onSend = {
                                if (isRuntimeReadyRef) {
                                    pendingSendScan = it
                                    openPaymentFlow(WalletFlow.Send)
                                }
                            },
                            onMint = {
                                pendingMintScan = it
                                navController.navigateToTab(TopTab.Mints)
                            },
                            // A key scanned for the ecash lock reopens Send Ecash;
                            // the sheet judges validity on return (its single
                            // validation path for every key intake).
                            onP2pkKey = {
                                if (isRuntimeReadyRef) {
                                    pendingP2pkScan = it
                                    openPaymentFlow(WalletFlow.SendEcash)
                                }
                            },
                        )
                    },
                )
            }
        }
        // Full-screen Receive Ecash claim page — rendered above the camera
        // overlays (scanner closes before routing, so no live camera shows
        // behind, matching the iOS fullScreenCover rationale).
        // Remember the last payload so exit animates with content intact.
        var lastReceiveTokenDetail by remember { mutableStateOf("") }
        if (receiveTokenDetail != null) lastReceiveTokenDetail = receiveTokenDetail!!
        AnimatedVisibility(
            visible = walletState.isRuntimeReady && receiveTokenDetail != null,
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
                    priceService = container.priceService,
                    payload = lastReceiveTokenDetail,
                    onDone = { receiveTokenDetail = null },
                    onDismissLockChanged = { receiveDetailDismissLocked = it },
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
                (receiveTokenDetail != null || activeScannerTarget != null),
        ) { gesture ->
            val action = shellBackAction(receiveTokenDetail != null, activeScannerTarget != null)
            // Never preview leaving a redeem in flight: back does nothing then.
            val previews = !reducedMotion && when (action) {
                com.cashu.me.ui.navigation.ShellBackAction.CloseReceiveDetail -> !receiveDetailDismissLocked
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
                        if (!receiveDetailDismissLocked) {
                            receiveTokenDetail = null
                        } else {
                            overlayBackPreview.animateTo(0f, OverlayBackSettleSpec)
                        }
                    }
                    com.cashu.me.ui.navigation.ShellBackAction.CloseScanner -> closeScanner()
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
        flow = activeFlow.takeIf { walletState.isRuntimeReady },
        dismissLocked = flowDismissLocked,
        compactContent = flowUsesCompactSheet,
        handingOff = flowHandoff.handingOff,
        onBackdropVisibilityChanged = { visible ->
            isFlowBackdropVisible = visible
            // False from the frame the sheet starts down, true again if it is
            // caught and pulled back up.
            if (visible) flowHandoff.sheetShown() else flowHandoff.sheetClosing = true
        },
        onDismissed = {
            activeFlow = null
            flowHandoff.completeDismissal { destination ->
                when (destination) {
                    is FlowHandoffDestination.Scanner -> scannerTarget = destination.target
                    is FlowHandoffDestination.ReceiveDetail -> openReceiveDetail(destination.token)
                    is FlowHandoffDestination.NavRoute -> navController.navigate(destination.route)
                    is FlowHandoffDestination.NavTab -> navController.navigateToTab(destination.tab)
                    is FlowHandoffDestination.Flow -> flowAfterClose = destination.flow
                }
            }
        },
        snackbarHostState = container.snackbarHostState,
    ) { flow, close ->
        when (flow) {
            WalletFlow.ReceiveEcash -> ReceiveEcashScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nostrService = container.nostrService,
                cashuRequestStore = container.cashuRequestStore,
                onOpenRequest = { id ->
                    flowHandoff.request(
                        FlowHandoffDestination.NavRoute(cashuRequestDetailRouteFor(id)),
                        close,
                    )
                },
                onClose = close,
                // Universal scanner (Send parity): auto-routes whatever it reads.
                onScan = {
                    flowHandoff.request(
                        FlowHandoffDestination.Scanner(ScannerTarget.Auto),
                        close,
                    )
                },
                // A pasted/scanned token opens the full-screen claim page — same
                // destination Send bounces a token to (iOS ReceiveTokenDetailView).
                onOpenReceiveToken = { token ->
                    flowHandoff.request(FlowHandoffDestination.ReceiveDetail(token), close)
                },
                // A payable pasted into Receive is really a Send — swap the sheet
                // content to the Send flow, pre-filled (inverse of onOpenReceiveToken).
                // Routed after a typing pause, so it can land as the sheet
                // closes; the close stands.
                onSendPayable = { raw ->
                    if (!flowHandoff.sheetClosing) {
                        pendingSendScan = raw
                        activeFlow = WalletFlow.Send
                    }
                },
                // Bitcoin opens the mint's Lightning / on-chain receive dialog.
                onReceiveBitcoin = { activeFlow = WalletFlow.ReceiveLightning },
                onCompactSheetChanged = { flowUsesCompactSheet = it },
                sheetClosing = flowHandoff.sheetClosing,
                sheetReturns = flowHandoff.sheetReturns,
            )

            WalletFlow.ReceiveLightning -> ReceiveLightningScreen(
                walletManager = container.walletManager,
                npcService = container.npcService,
                cashuRequestStore = container.cashuRequestStore,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = close,
                onCompactSheetChanged = { flowUsesCompactSheet = it },
            )

            WalletFlow.Send -> UnifiedSendScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = close,
                onScan = {
                    flowHandoff.request(
                        FlowHandoffDestination.Scanner(ScannerTarget.Auto),
                        close,
                    )
                },
                // Android has no system NFC sheet — the Material reader is
                // another flow face, so Tap is a content swap, not a teardown.
                onContactless = { activeFlow = WalletFlow.Contactless },
                // Bitchat's radar is another face of the open sheet, like Tap.
                onBitchat = { activeFlow = WalletFlow.BitchatPay },
                onSendEcash = {
                    sendEcashDraft = null
                    activeFlow = WalletFlow.SendEcash
                },
                onOpenReceiveToken = { token ->
                    // A token pasted into Send is a receive: bounce it to the
                    // full-screen claim page (iOS SendRoute.receiveToken →
                    // fullScreenCover), closing the Send sheet.
                    flowHandoff.request(FlowHandoffDestination.ReceiveDetail(token), close)
                },
                onReceive = { activeFlow = WalletFlow.ReceiveEcash },
                prefilledPayload = pendingSendScan,
                onPrefilledConsumed = { pendingSendScan = null },
                onCompactSheetChanged = { flowUsesCompactSheet = it },
                mintDiscoveryManager = container.mintDiscoveryManager,
                allowCleartextLocalTestMints = container.runtimePolicy.allowCleartextLocalTestMints,
                onDismissLockChanged = { flowDismissLocked = it },
                onViewHistory = {
                    flowHandoff.request(FlowHandoffDestination.NavTab(TopTab.History), close)
                },
                // Funding the one mint that can pay an amountless invoice is a
                // flow swap inside the open sheet, like Send → Send Ecash.
                onTransferToMint = { mintUrl, invoice ->
                    activeFlow = WalletFlow.Transfer(openedFromMintUrl = mintUrl, pendingInvoice = invoice)
                },
                sheetClosing = flowHandoff.sheetClosing,
            )

            WalletFlow.SendEcash -> SendEcashScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = close,
                // The camera renders in the activity window, underneath this
                // sheet's dialog window — park the entry state and yield the
                // sheet before scanning a lock key.
                onScanP2pk = { draft ->
                    sendEcashDraft = draft
                    flowHandoff.request(
                        FlowHandoffDestination.Scanner(ScannerTarget.P2pkLock),
                        close,
                    )
                },
                initialDraft = sendEcashDraft,
                prefilledP2pkKey = pendingP2pkScan,
                onPrefilledP2pkConsumed = { pendingP2pkScan = null },
                onDismissLockChanged = { flowDismissLocked = it },
            )

            WalletFlow.Contactless -> ContactlessPayView(
                walletManager = container.walletManager,
                appLockManager = container.appLockManager,
                onCompactSheetChanged = { flowUsesCompactSheet = it },
                onDone = close,
                onLightningRequest = { invoice ->
                    // A read bolt11 is a Send: swap the sheet content, pre-filled.
                    // A read that lands as the sheet closes leaves the close standing.
                    if (!flowHandoff.sheetClosing) {
                        pendingSendScan = invoice
                        activeFlow = WalletFlow.Send
                    }
                },
                onDismissLockChanged = { flowDismissLocked = it },
                // A tag touched as the sheet closes pays nothing; the close stands.
                acceptsReads = { !flowHandoff.sheetClosing },
            )

            WalletFlow.BitchatPay -> BitchatNearbySheet(
                coordinator = container.bitchatPaymentCoordinator,
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onBack = { activeFlow = WalletFlow.Send },
                onClose = close,
                onDismissLockChanged = { flowDismissLocked = it },
                onCompactSheetChanged = { flowUsesCompactSheet = it },
            )

            is WalletFlow.Transfer -> MintTransferScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = close,
                openedFromMintUrl = flow.openedFromMintUrl,
                onDismissLockChanged = { flowDismissLocked = it },
                // Back to Send on the invoice, now that a mint can pay it.
                onPayInvoice = flow.pendingInvoice?.let { invoice ->
                    {
                        pendingSendScan = invoice
                        activeFlow = WalletFlow.Send
                    }
                },
            )

            WalletFlow.ConnectMint -> ConnectMintSheetContent(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                mintDiscoveryManager = container.mintDiscoveryManager,
                context = ConnectMintContext.AddMint,
                allowCleartextLocalTestMints = container.runtimePolicy.allowCleartextLocalTestMints,
                // The CTA was singular ("Add mint") — one mint satisfies it.
                onMintAdded = close,
            )
        }
    }
}

// Deep-link destinations that present a payment surface — deferred until the
// shell is idle. Scanner belongs here: its overlay renders in the activity
// window and would mount underneath an open sheet's dialog window.
// Long enough for TalkBack to pick up the live region before it clears.
private const val RECEIPT_ANNOUNCEMENT_CLEAR_MS = 2_000L

private val paymentRoutes = setOf(
    CashuRoute.Receive,
    CashuRoute.Send,
    CashuRoute.Contactless,
    CashuRoute.Scanner,
)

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

internal enum class ScannerTarget { Auto, P2pkLock }

/** Whether a full-screen shell overlay hides the tabs entirely. */
internal fun shellOverlayCovers(scannerVisible: Boolean, receiveDetailVisible: Boolean): Boolean =
    scannerVisible || receiveDetailVisible

internal fun shouldProvideP2pkQuickActions(target: ScannerTarget): Boolean =
    target == ScannerTarget.P2pkLock

private fun routeScannedPayload(
    target: ScannerTarget,
    payload: String,
    onReceiveDetail: (String) -> Unit,
    onSend: (String) -> Unit,
    onMint: (String) -> Unit,
    onP2pkKey: (String) -> Unit,
) {
    val trimmed = payload.trim()
    when (target) {
        ScannerTarget.P2pkLock -> {
            onP2pkKey(trimmed)
            return
        }
        ScannerTarget.Auto -> Unit
    }
    TokenParser.extractToken(trimmed)?.let {
        onReceiveDetail(it)
        return
    }
    when (PaymentRequestDecoder.decode(trimmed, includeCashuPaymentRequests = true, preferCashuPaymentRequests = true)) {
        is PaymentRequestDecodeResult.Bolt11,
        is PaymentRequestDecodeResult.Bolt12,
        is PaymentRequestDecodeResult.CashuPaymentRequest,
        is PaymentRequestDecodeResult.LightningAddress,
        is PaymentRequestDecodeResult.Onchain -> onSend(trimmed)
        PaymentRequestDecodeResult.Unrecognized -> {
            if (trimmed.startsWith("https://", ignoreCase = true)) onMint(trimmed) else onSend(trimmed)
        }
    }
}
