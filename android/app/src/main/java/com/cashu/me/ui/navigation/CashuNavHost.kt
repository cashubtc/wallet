package com.cashu.me.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.CircularProgressIndicator
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.ui.shell.WalletFlow
import com.cashu.me.ui.shell.WalletFlowSheetHost
import com.cashu.me.ui.receive.ReceiveLightningScreen
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.cashu.me.App.AppContainer
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.history.HistoryScreen
import com.cashu.me.ui.history.TransactionReceiptSheet
import com.cashu.me.ui.home.HomeArrivalCoordinator
import com.cashu.me.ui.home.HomeScreen
import com.cashu.me.ui.mints.MintDetailScreen
import com.cashu.me.ui.mints.MintsScreen
import com.cashu.me.ui.receive.CashuRequestDetailScreen
import com.cashu.me.ui.settings.AdvancedKeysScreen
import com.cashu.me.ui.settings.AppLockScreen
import com.cashu.me.ui.settings.BackupRestoreScreen
import com.cashu.me.ui.settings.RestoreWalletScreen
import com.cashu.me.ui.settings.RecoverDepositScreen
import com.cashu.me.ui.settings.DeviceKeyDetailScreen
import com.cashu.me.ui.settings.LightningScreen
import com.cashu.me.ui.settings.NostrScreen
import com.cashu.me.ui.settings.NwcSettingsScreen
import com.cashu.me.ui.settings.P2PKScreen
import com.cashu.me.ui.settings.LicensesScreen
import com.cashu.me.ui.settings.PrivacyScreen
import com.cashu.me.ui.components.animatedBlur
import com.cashu.me.ui.settings.SettingsScreen
import com.cashu.me.ui.theme.CashuMotion
import com.cashu.me.ui.theme.rememberReducedMotion
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The NavHost. Tabs + pushed active-detail destinations, with completed
 * transaction receipts overlaid as native bottom sheets. The money flows
 * (Send, Send Ecash, Receive Ecash, Receive Lightning) are native modal
 * bottom sheets hosted by the shell (see `ui.shell.WalletFlowSheetHost`),
 * and Scanner/Contactless are shell overlays.
 */
@Composable
fun CashuNavHost(
    navController: NavHostController,
    container: AppContainer,
    contentPadding: PaddingValues,
    onScan: () -> Unit,
    onReceiveEcash: () -> Unit,
    onAddMint: () -> Unit,
    onTransfer: (fromMintUrl: String?) -> Unit,
    onSend: () -> Unit,
    pendingMintScan: String?,
    onPendingMintScanConsumed: () -> Unit,
    onClaimReceiveToken: (String) -> Unit,
    homeArrival: HomeArrivalCoordinator,
    onReceiptSheetChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var receiptTransaction by remember { mutableStateOf<WalletTransaction?>(null) }
    var receiptRequest by remember { mutableStateOf<CashuRequest?>(null) }
    // A receipt sheet over Home holds its arrivals until the sheet is gone.
    val receiptSheetOpen = receiptTransaction != null || receiptRequest != null
    LaunchedEffect(receiptSheetOpen) { onReceiptSheetChanged(receiptSheetOpen) }
    var receiptBackdropVisible by remember { mutableStateOf(false) }
    fun finishNfcReceive() {
        receiptRequest = null
        navController.navigate(Routes.HOME) {
            popUpTo(Routes.HOME)
            launchSingleTop = true
        }
    }
    LaunchedEffect(receiptTransaction, receiptRequest) {
        receiptBackdropVisible = receiptTransaction != null || receiptRequest != null
    }
    val reducedMotion = rememberReducedMotion()
    val receiptBackdropBlur = animateDpAsState(
        targetValue = if (receiptBackdropVisible && !reducedMotion) 2.dp else 0.dp,
        animationSpec = tween(
            durationMillis = if (receiptBackdropVisible) 180 else 30,
            easing = LinearOutSlowInEasing,
        ),
        label = "transaction-receipt-backdrop-blur",
    )

    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier.animatedBlur(receiptBackdropBlur),
        // Shared-axis X for pushed destinations, spring-driven (M3 Expressive).
        enterTransition = pushEnter,
        exitTransition = pushExit,
        popEnterTransition = popEnter,
        popExitTransition = popExit,
    ) {
        tabDestinations(
            navController = navController,
            container = container,
            contentPadding = contentPadding,
            onScan = onScan,
            onReceiveEcash = onReceiveEcash,
            onAddMint = onAddMint,
            onTransfer = onTransfer,
            onSend = onSend,
            pendingMintScan = pendingMintScan,
            onPendingMintScanConsumed = onPendingMintScanConsumed,
            // Every transaction detail — settled or live — opens as the same
            // receipt-family sheet over the originating list (iOS parity).
            onOpenTransaction = { transaction -> receiptTransaction = transaction },
            onOpenRequest = { request -> receiptRequest = request },
            homeArrival = homeArrival,
        )
        composable(
            route = Routes.MINT_DETAIL,
            arguments = listOf(navArgument("mintUrl") { type = NavType.StringType }),
        ) { entry ->
            val encoded = entry.arguments?.getString("mintUrl").orEmpty()
            val mintUrl = URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
            MintDetailScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                mintUrl = mintUrl,
                onClose = { navController.popBackStack() },
            )
        }
        composable(
            route = Routes.CASHU_REQUEST_DETAIL,
            arguments = listOf(
                navArgument("requestId") { type = NavType.StringType },
                navArgument("fresh") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val encoded = entry.arguments?.getString("requestId").orEmpty()
            val requestId = URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
            CashuRequestDetailScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nostrService = container.nostrService,
                cashuRequestStore = container.cashuRequestStore,
                nfcReceiveCoordinator = container.nfcReceiveCoordinator,
                requestId = requestId,
                onClose = { navController.popBackStack() },
                onNfcSuccessDone = ::finishNfcReceive,
            )
        }

        // Settings is a wallet-origin destination, not a bottom navigation tab.
        composable(Routes.SETTINGS) {
            SettingsScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = { navController.popBackStack() },
                onOpenBackupRestore = { navController.navigate(Routes.SETTINGS_BACKUP_RESTORE) },
                onOpenAppLock = { navController.navigate(Routes.SETTINGS_APP_LOCK) },
                onOpenContactless = { navController.navigate(Routes.SETTINGS_CONTACTLESS) },
                onOpenLightning = { navController.navigate(Routes.SETTINGS_LIGHTNING) },
                onOpenLockedEcash = { navController.navigate(Routes.SETTINGS_P2PK) },
                onOpenNostr = { navController.navigate(Routes.SETTINGS_NOSTR) },
                onOpenPrivacy = { navController.navigate(Routes.SETTINGS_PRIVACY) },
                onOpenBitcoin = { navController.navigate(Routes.SETTINGS_BITCOIN) },
                onOpenLicenses = { navController.navigate(Routes.SETTINGS_LICENSES) },
                contentPadding = contentPadding,
            )
        }

        // Settings sub-screens
        composable(Routes.SETTINGS_BACKUP_RESTORE) {
            BackupRestoreScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nostrMintBackupService = container.nostrMintBackupService,
                appLockManager = container.appLockManager,
                onClose = { navController.popBackStack() },
                onOpenRestore = { navController.navigate(Routes.SETTINGS_RESTORE) },
                onOpenRecoverDeposit = { navController.navigate(Routes.SETTINGS_RECOVER_DEPOSIT) },
            )
        }
        composable(Routes.SETTINGS_RECOVER_DEPOSIT) {
            RecoverDepositScreen(walletManager = container.walletManager, onClose = { navController.popBackStack() })
        }
        composable(Routes.SETTINGS_RESTORE) {
            RestoreWalletScreen(
                walletManager = container.walletManager,
                nostrMintBackupService = container.nostrMintBackupService,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_APP_LOCK) {
            AppLockScreen(
                settingsManager = container.settingsManager,
                appLockManager = container.appLockManager,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_CONTACTLESS) {
            com.cashu.me.ui.settings.ContactlessSettingsScreen(
                appLockManager = container.appLockManager,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_LIGHTNING) {
            LightningScreen(
                walletManager = container.walletManager,
                npcService = container.npcService,
                settingsManager = container.settingsManager,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_P2PK) {
            P2PKScreen(
                settingsManager = container.settingsManager,
                nostrService = container.nostrService,
                appLockManager = container.appLockManager,
                onOpenAdvancedKeys = { navController.navigate(Routes.SETTINGS_P2PK_ADVANCED) },
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_P2PK_ADVANCED) {
            AdvancedKeysScreen(
                settingsManager = container.settingsManager,
                onOpenKey = { keyId ->
                    navController.navigate(
                        Routes.SETTINGS_P2PK_KEY.replace(
                            "{keyId}",
                            URLEncoder.encode(keyId, StandardCharsets.UTF_8.name()),
                        ),
                    )
                },
                onClose = { navController.popBackStack() },
            )
        }
        composable(
            route = Routes.SETTINGS_P2PK_KEY,
            arguments = listOf(navArgument("keyId") { type = NavType.StringType }),
        ) { entry ->
            val encoded = entry.arguments?.getString("keyId").orEmpty()
            val keyId = URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
            DeviceKeyDetailScreen(
                settingsManager = container.settingsManager,
                appLockManager = container.appLockManager,
                keyId = keyId,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_NOSTR) {
            NostrScreen(
                nostrService = container.nostrService,
                settingsManager = container.settingsManager,
                nwcManager = container.nwcManager,
                appLockManager = container.appLockManager,
                onOpenWalletConnect = { navController.navigate(Routes.SETTINGS_NWC) },
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_NWC) {
            NwcSettingsScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nwcManager = container.nwcManager,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_PRIVACY) {
            PrivacyScreen(
                settingsManager = container.settingsManager,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_BITCOIN) {
            com.cashu.me.ui.bitcoin.BitcoinSettingsScreen(
                settingsManager = container.settingsManager,
                rail = container.onchainRail,
                isDebugBuild = com.cashu.me.BuildConfig.DEBUG,
                onOpenCoins = { navController.navigate(Routes.SETTINGS_BITCOIN_COINS) },
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_BITCOIN_COINS) {
            com.cashu.me.ui.bitcoin.BitcoinCoinsScreen(
                settingsManager = container.settingsManager,
                rail = container.onchainRail,
                onClose = { navController.popBackStack() },
            )
        }
        composable(Routes.SETTINGS_LICENSES) {
            LicensesScreen(onClose = { navController.popBackStack() })
        }
    }

    receiptRequest?.let { request ->
        StoredReceiveSheet(
            quoteId = request.quoteId.takeIf { request.quoteKind.equals("bolt12", ignoreCase = true) },
            container = container,
            onClose = { receiptRequest = null },
            onBackdropVisibilityChanged = { receiptBackdropVisible = it },
        ) {
            CashuRequestDetailScreen(
                requestId = request.id,
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nostrService = container.nostrService,
                nfcReceiveCoordinator = container.nfcReceiveCoordinator,
                cashuRequestStore = container.cashuRequestStore,
                onClose = { receiptRequest = null },
                asActivitySheet = true,
                onNfcSuccessDone = ::finishNfcReceive,
                onBackdropVisibilityChanged = { receiptBackdropVisible = it },
            )
        }
    }

    receiptTransaction?.let { transaction ->
        StoredReceiveSheet(
            quoteId = TransactionDisplay.liveReceiveQuoteId(transaction),
            container = container,
            onClose = { receiptTransaction = null },
            onBackdropVisibilityChanged = { receiptBackdropVisible = it },
        ) {
            TransactionReceiptSheet(
                transaction = transaction,
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onDismissRequest = { receiptTransaction = null },
                onBackdropVisibilityChanged = { receiptBackdropVisible = it },
                // The claim flow presents at app level; the sheet steps aside first.
                onClaimReceiveToken = { token ->
                    receiptTransaction = null
                    onClaimReceiveToken(token)
                },
            )
        }
    }
}

internal fun mintDetailRouteFor(mintUrl: String): String {
    val encoded = URLEncoder.encode(mintUrl, StandardCharsets.UTF_8.name())
    return Routes.MINT_DETAIL.replace("{mintUrl}", encoded)
}

internal fun cashuRequestDetailRouteFor(requestId: String): String {
    val encoded = URLEncoder.encode(requestId, StandardCharsets.UTF_8.name())
    return "request/$encoded?fresh=false"
}

private fun NavGraphBuilder.tabDestinations(
    navController: NavHostController,
    container: AppContainer,
    contentPadding: PaddingValues,
    onScan: () -> Unit,
    onReceiveEcash: () -> Unit,
    onAddMint: () -> Unit,
    onTransfer: (fromMintUrl: String?) -> Unit,
    onSend: () -> Unit,
    pendingMintScan: String?,
    onPendingMintScanConsumed: () -> Unit,
    onOpenTransaction: (WalletTransaction) -> Unit,
    onOpenRequest: (CashuRequest) -> Unit,
    homeArrival: HomeArrivalCoordinator,
) {
    composable(
        route = Routes.HOME,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
    ) {
        HomeScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            onOpenHistory = { navController.navigateToTab(TopTab.History) },
            onOpenTransaction = onOpenTransaction,
            // Receive goes straight to the unified surface — no chooser (iOS
            // parity). Bitcoin is now a button inside that sheet, not a chooser row.
            onAddMint = onAddMint,
            onReceive = onReceiveEcash,
            // Send goes straight to the unified surface — no chooser (iOS parity).
            onSend = onSend,
            onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            onScan = onScan,
            contentPadding = contentPadding,
            arrival = homeArrival,
        )
    }
    composable(
        route = Routes.HISTORY,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
    ) {
        HistoryScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            priceService = container.priceService,
            cashuRequestStore = container.cashuRequestStore,
            onOpenTransaction = onOpenTransaction,
            onOpenCashuRequest = onOpenRequest,
            contentPadding = contentPadding,
        )
    }
    composable(
        route = Routes.MINTS,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
    ) {
        MintsScreen(
            walletManager = container.walletManager,
            settingsManager = container.settingsManager,
            mintDiscoveryManager = container.mintDiscoveryManager,
            onOpenMint = { mint -> navController.navigate(mintDetailRouteFor(mint.url)) },
            onTransfer = onTransfer,
            onScan = onScan,
            contentPadding = contentPadding,
            allowCleartextLocalTestMints =
                container.runtimePolicy.allowCleartextLocalTestMints,
            scannedMintUrl = pendingMintScan,
            onScannedMintUrlConsumed = onPendingMintScanConsumed,
        )
    }
}

/** Navigate to a top-level tab, popping back to the start destination and saving state. */
fun NavHostController.navigateToTab(tab: TopTab) {
    navigate(tab.route) {
        popUpTo(graph.startDestinationId) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

// ---------------------------------------------------------------------------
// Motion: Material Shared Axis X (push/pop) + subtle fade-through (tabs).
// ---------------------------------------------------------------------------

/** Incoming content travels ~25% of width while fading in after the outgoing fade. */
private val pushEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    slideInHorizontally(
        animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
    ) { it / 4 } + fadeIn(
        tween(
            durationMillis = CashuMotion.SharedAxisInMs,
            delayMillis = CashuMotion.SharedAxisOutMs,
            easing = LinearOutSlowInEasing,
        ),
    )
}
private val pushExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    slideOutHorizontally(
        animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
    ) { -it / 4 } + fadeOut(
        tween(durationMillis = CashuMotion.SharedAxisOutMs, easing = FastOutLinearInEasing),
    )
}
private val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    slideInHorizontally(
        animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
    ) { -it / 4 } + fadeIn(
        tween(
            durationMillis = CashuMotion.SharedAxisInMs,
            delayMillis = CashuMotion.SharedAxisOutMs,
            easing = LinearOutSlowInEasing,
        ),
    )
}
private val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    slideOutHorizontally(
        animationSpec = tween(CashuMotion.SharedAxisDurationMs, easing = FastOutSlowInEasing),
    ) { it / 4 } + fadeOut(
        tween(durationMillis = CashuMotion.SharedAxisOutMs, easing = FastOutLinearInEasing),
    )
}

/** Subtle fade-through between sibling tabs — soft scale, short stagger. */
internal val tabEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    fadeIn(
        tween(
            durationMillis = CashuMotion.TabFadeInMs,
            delayMillis = CashuMotion.TabFadeOutMs,
            easing = LinearOutSlowInEasing,
        ),
    ) + scaleIn(
        initialScale = CashuMotion.TabFadeInitialScale,
        animationSpec = tween(
            durationMillis = CashuMotion.TabFadeInMs,
            delayMillis = CashuMotion.TabFadeOutMs,
            easing = FastOutSlowInEasing,
        ),
    )
}
internal val tabExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(
        tween(
            durationMillis = CashuMotion.TabFadeOutMs,
            easing = FastOutLinearInEasing,
        ),
    )
}

/** History and Receive mount the same live request screen; receipts remain the fallback. */
@Composable
private fun StoredReceiveSheet(
    quoteId: String?,
    container: AppContainer,
    onClose: () -> Unit,
    onBackdropVisibilityChanged: (Boolean) -> Unit,
    receipt: @Composable () -> Unit,
) {
    var quote by remember(quoteId) { mutableStateOf<MintQuoteInfo?>(null) }
    var loaded by remember(quoteId) { mutableStateOf(quoteId == null) }
    LaunchedEffect(quoteId) {
        quote = container.walletManager.storedReceiveQuote(quoteId)
        loaded = true
    }
    val stored = quote
    if (loaded && stored == null) {
        receipt()
    } else {
        var compactRequest by remember(quoteId) { mutableStateOf(true) }
        WalletFlowSheetHost(
            flow = WalletFlow.ReceiveLightning,
            dismissLocked = false,
            compactContent = compactRequest,
            onDismissed = onClose,
            onBackdropVisibilityChanged = onBackdropVisibilityChanged,
            snackbarHostState = container.snackbarHostState,
        ) { _, close ->
            if (stored != null) {
                ReceiveLightningScreen(
                    walletManager = container.walletManager,
                    npcService = container.npcService,
                    cashuRequestStore = container.cashuRequestStore,
                    settingsManager = container.settingsManager,
                    priceService = container.priceService,
                    onClose = close,
                    initialQuote = stored,
                    onCompactSheetChanged = { compactRequest = it },
                )
            } else {
                CircularProgressIndicator()
            }
        }
    }
}
