package com.cashu.me.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.ui.receive.ReceiveLightningScreen
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.navigation.NamedNavArgument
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
import com.cashu.me.Models.liveDetail
import com.cashu.me.ui.components.DescriptionReaderPage
import com.cashu.me.ui.components.LocalActivityDetailPage
import com.cashu.me.ui.components.LocalDescriptionReader
import com.cashu.me.ui.history.PendingEcashPage
import com.cashu.me.ui.history.RequestTechnicalDetailsPage
import com.cashu.me.ui.history.TransactionReceiptPage
import com.cashu.me.ui.history.TransactionTechnicalDetailsPage
import com.cashu.me.ui.history.pendingSendRecovery
import com.cashu.me.ui.home.hasLoadedTransactions
import com.cashu.me.ui.home.HomeArrivalCoordinator
import com.cashu.me.ui.home.HomeScreen
import com.cashu.me.ui.mints.MintDetailScreen
import com.cashu.me.ui.mints.MintTechnicalDetailsPage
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
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.settings.SettingsScreen
import com.cashu.me.ui.theme.CashuMotion
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The NavHost. Tabs + pushed destinations, including every activity detail
 * opened from Home or History: a transaction's receipt (or its live request),
 * a stored request, and the Details, description and pending ecash pages they
 * push on the same back stack. The money flows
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
    modifier: Modifier = Modifier,
) {
    // The row a receipt was opened from. A page finds its transaction in the
    // wallet by id; this covers the rows History builds itself (an unpaid
    // quote, a held token) until the wallet lists them, and keeps the last
    // copy if the wallet drops the row while its page is open.
    val openedTransactions = remember { mutableStateMapOf<String, WalletTransaction>() }
    // What a mint said about itself while its page was open. Its Technical
    // details show the same report instead of asking the mint again.
    val openedMintReports = remember { mutableStateMapOf<String, MintInfo>() }
    // A live request's stored quote, read before its page is pushed, so the
    // page arrives showing the request rather than a blank frame that then
    // gives way to it. Keyed by quote id; null means the mint no longer has
    // it and the receipt shows instead.
    val resolvedQuotes = remember { mutableStateMapOf<String, MintQuoteInfo?>() }
    val scope = rememberCoroutineScope()
    // Each tap takes the next number. A live row's push waits for its quote,
    // so a later tap (or leaving the list) must win over a read still running.
    val pushGeneration = remember { intArrayOf(0) }
    fun pushResolvingQuote(quoteId: String?, route: String) {
        val generation = ++pushGeneration[0]
        if (quoteId == null) {
            navController.navigate(route) { launchSingleTop = true }
            return
        }
        val origin = navController.currentBackStackEntry?.id
        scope.launch {
            val quote = container.walletManager.storedReceiveQuote(quoteId)
            if (generation != pushGeneration[0] || navController.currentBackStackEntry?.id != origin) return@launch
            resolvedQuotes[quoteId] = quote
            navController.navigate(route) { launchSingleTop = true }
        }
    }
    val openTransaction: (WalletTransaction) -> Unit = { transaction ->
        openedTransactions[transaction.id] = transaction
        pushResolvingQuote(TransactionDisplay.liveReceiveQuoteId(transaction), transactionDetailRouteFor(transaction.id))
    }
    val openTransactionDetails: (WalletTransaction) -> Unit = { transaction ->
        openedTransactions[transaction.id] = transaction
        navController.navigate(transactionTechnicalDetailsRouteFor(transaction.id)) { launchSingleTop = true }
    }
    val openRequestDetails: (CashuRequest) -> Unit = { request ->
        navController.navigate(requestTechnicalDetailsRouteFor(request.id)) { launchSingleTop = true }
    }
    val openDescription: (String, String) -> Unit = { label, text ->
        navController.navigate(descriptionRouteFor(label, text)) { launchSingleTop = true }
    }
    fun finishNfcReceive() {
        navController.navigate(Routes.HOME) {
            popUpTo(Routes.HOME)
            launchSingleTop = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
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
            // Every activity detail, settled or live, pushes as a page over
            // the list it was opened from.
            onOpenTransaction = openTransaction,
            onOpenRequest = { request ->
                pushResolvingQuote(request.reusableOfferQuoteId, cashuRequestDetailRouteFor(request.id, fromHistory = true))
            },
            homeArrival = homeArrival,
        )
        page(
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
                // Also called when a removal finishes, which can be after Back
                // has already left the page.
                onClose = { navController.popIfCurrent(entry) },
                onOpenTechnicalDetails = { report ->
                    openedMintReports[mintUrl] = report
                    navController.navigate(mintTechnicalDetailsRouteFor(mintUrl)) { launchSingleTop = true }
                },
            )
        }
        page(
            route = Routes.MINT_TECHNICAL_DETAILS,
            arguments = listOf(navArgument("mintUrl") { type = NavType.StringType }),
        ) { entry ->
            val encoded = entry.arguments?.getString("mintUrl").orEmpty()
            val mintUrl = URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
            val walletState by container.walletManager.state.collectAsState()
            // Kept once found, so a mint removed underneath leaves its page
            // readable until Back.
            var mint by remember(mintUrl) { mutableStateOf<MintInfo?>(null) }
            walletState.mints.firstOrNull { it.url == mintUrl }?.let { mint = it }
            mint?.let {
                MintTechnicalDetailsPage(
                    mint = it,
                    report = openedMintReports[mintUrl],
                    onBack = { navController.popIfCurrent(entry) },
                )
            }
        }
        page(
            route = Routes.CASHU_REQUEST_DETAIL,
            arguments = listOf(
                navArgument("requestId") { type = NavType.StringType },
                navArgument("fresh") { type = NavType.BoolType; defaultValue = false },
                navArgument("history") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val encoded = entry.arguments?.getString("requestId").orEmpty()
            val requestId = URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
            val fromHistory = entry.arguments?.getBoolean("history") == true
            val close: () -> Unit = { navController.popIfCurrent(entry) }
            val requestPage: @Composable () -> Unit = {
                // From History its Read more pushes, as on every other page there.
                CompositionLocalProvider(LocalDescriptionReader provides openDescription.takeIf { fromHistory }) {
                CashuRequestDetailScreen(
                    walletManager = container.walletManager,
                    settingsManager = container.settingsManager,
                    nostrService = container.nostrService,
                    cashuRequestStore = container.cashuRequestStore,
                    nfcReceiveCoordinator = container.nfcReceiveCoordinator,
                    bitchatPaymentCoordinator = container.bitchatPaymentCoordinator,
                    requestId = requestId,
                    onClose = close,
                    onNfcSuccessDone = ::finishNfcReceive,
                    fromHistory = fromHistory,
                    onOpenDetails = openRequestDetails.takeIf { fromHistory },
                )
                }
            }
            if (fromHistory) {
                // A reusable BOLT12 offer reopens as its live request while
                // the mint still holds the quote.
                val request = remember(requestId) { container.cashuRequestStore.request(requestId) }
                StoredReceivePage(
                    quoteId = request?.reusableOfferQuoteId,
                    resolvedQuotes = resolvedQuotes,
                    container = container,
                    onClose = close,
                    onOpenRequestDetails = openRequestDetails,
                    onOpenTransactionDetails = openTransactionDetails,
                    onReadMore = openDescription,
                    fallback = requestPage,
                )
            } else {
                requestPage()
            }
        }
        page(
            route = Routes.REQUEST_TECHNICAL_DETAILS,
            arguments = listOf(navArgument("requestId") { type = NavType.StringType }),
        ) { entry ->
            val requestId = entry.arguments?.getString("requestId").orEmpty()
            val storeState by container.cashuRequestStore.state.collectAsState()
            // Kept once found, so a request removed underneath leaves its
            // Details readable until Back.
            var request by remember(requestId) { mutableStateOf<CashuRequest?>(null) }
            storeState.requests.firstOrNull { it.id == requestId }?.let { request = it }
            val settings by container.settingsManager.state.collectAsState()
            request?.let {
                RequestTechnicalDetailsPage(
                    request = it,
                    walletManager = container.walletManager,
                    useBitcoinSymbol = settings.useBitcoinSymbol,
                    onBack = { navController.popIfCurrent(entry) },
                    onOpenPayment = openTransactionDetails,
                )
            }
        }
        page(
            route = Routes.TRANSACTION_DETAIL,
            arguments = listOf(navArgument("txId") { type = NavType.StringType }),
        ) { entry ->
            val transaction = rememberPageTransaction(entry, navController, container, openedTransactions) ?: return@page
            val close: () -> Unit = { navController.popIfCurrent(entry) }
            // Decided once, from the row as it was opened: when the invoice
            // is paid or the deposit is seen, the row stops being a live
            // request, and the open request screen shows that itself.
            val liveQuoteId = rememberSaveable(entry.id) { mutableStateOf(TransactionDisplay.liveReceiveQuoteId(transaction)) }.value
            StoredReceivePage(
                quoteId = liveQuoteId,
                resolvedQuotes = resolvedQuotes,
                container = container,
                onClose = close,
                onOpenRequestDetails = openRequestDetails,
                onOpenTransactionDetails = openTransactionDetails,
                onReadMore = openDescription,
            ) {
                TransactionReceiptPage(
                    transaction = transaction,
                    walletManager = container.walletManager,
                    settingsManager = container.settingsManager,
                    priceService = container.priceService,
                    onBack = close,
                    onOpenDetails = openTransactionDetails,
                    onManagePendingEcash = { tx ->
                        openedTransactions[tx.id] = tx
                        navController.navigate(transactionPendingEcashRouteFor(tx.id)) { launchSingleTop = true }
                    },
                    onReadMore = openDescription,
                    // The claim page opens over the shell; the receipt leaves
                    // first, as the sheet used to step aside.
                    onClaimReceiveToken = { token ->
                        close()
                        onClaimReceiveToken(token)
                    },
                )
            }
        }
        page(
            route = Routes.TRANSACTION_TECHNICAL_DETAILS,
            arguments = listOf(navArgument("txId") { type = NavType.StringType }),
        ) { entry ->
            val transaction = rememberPageTransaction(entry, navController, container, openedTransactions) ?: return@page
            val settings by container.settingsManager.state.collectAsState()
            TransactionTechnicalDetailsPage(
                transaction = transaction,
                walletManager = container.walletManager,
                useBitcoinSymbol = settings.useBitcoinSymbol,
                onBack = { navController.popIfCurrent(entry) },
            )
        }
        page(
            route = Routes.TRANSACTION_PENDING_ECASH,
            arguments = listOf(navArgument("txId") { type = NavType.StringType }),
        ) { entry ->
            val transaction = rememberPageTransaction(entry, navController, container, openedTransactions) ?: return@page
            // Fixed when the page opens: the recovery runs on the send as it
            // was, even once a check settles the row underneath. A restored
            // page whose send has settled since has nothing to manage.
            val recovery = remember(entry.id) { transaction.pendingSendRecovery() }
            LaunchedEffect(recovery == null) { if (recovery == null) navController.popIfCurrent(entry) }
            if (recovery == null) return@page
            PendingEcashPage(
                recovery = recovery,
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onBack = { navController.popIfCurrent(entry) },
            )
        }
        page(
            route = Routes.DESCRIPTION,
            arguments = listOf(
                navArgument("label") { type = NavType.StringType; defaultValue = "Description" },
                navArgument("text") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            DescriptionReaderPage(
                label = entry.arguments?.getString("label") ?: "Description",
                description = entry.arguments?.getString("text").orEmpty(),
                onBack = { navController.popIfCurrent(entry) },
            )
        }

        // Settings is a wallet-origin destination, not a bottom navigation tab.
        // It applies the shell's padding itself, the bar's included.
        page(Routes.SETTINGS, abovePaddedTabBar = false) {
            SettingsScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = { navController.popBackStack() },
                onOpenBackupRestore = { navController.navigate(Routes.SETTINGS_BACKUP_RESTORE) },
                onOpenAppLock = { navController.navigate(Routes.SETTINGS_APP_LOCK) },
                onOpenContactless = { navController.navigate(Routes.SETTINGS_CONTACTLESS) },
                onOpenNearby = { navController.navigate(Routes.SETTINGS_NEARBY) },
                showsNearby = container.bitchatPaymentCoordinator.hasBleHardware(),
                onOpenLightning = { navController.navigate(Routes.SETTINGS_LIGHTNING) },
                onOpenLockedEcash = { navController.navigate(Routes.SETTINGS_P2PK) },
                onOpenNostr = { navController.navigate(Routes.SETTINGS_NOSTR) },
                onOpenPrivacy = { navController.navigate(Routes.SETTINGS_PRIVACY) },
                onOpenLicenses = { navController.navigate(Routes.SETTINGS_LICENSES) },
                contentPadding = contentPadding,
            )
        }

        // Settings sub-screens
        page(Routes.SETTINGS_BACKUP_RESTORE) {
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
        page(Routes.SETTINGS_RECOVER_DEPOSIT) {
            RecoverDepositScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                priceService = container.priceService,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_RESTORE) { entry ->
            RestoreWalletScreen(
                walletManager = container.walletManager,
                nostrMintBackupService = container.nostrMintBackupService,
                // Also called when the restore completes, which can be after
                // Back has already left the page.
                onClose = { navController.popIfCurrent(entry) },
            )
        }
        page(Routes.SETTINGS_APP_LOCK) {
            AppLockScreen(
                settingsManager = container.settingsManager,
                appLockManager = container.appLockManager,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_CONTACTLESS) {
            com.cashu.me.ui.settings.ContactlessSettingsScreen(
                appLockManager = container.appLockManager,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_NEARBY) {
            com.cashu.me.ui.settings.NearbyPaymentsScreen(
                coordinator = container.bitchatPaymentCoordinator,
                onClose = { navController.popBackStack() },
                onOpenReceiver = { key ->
                    navController.navigate(
                        Routes.SETTINGS_NEARBY_RECEIVER.replace(
                            "{key}",
                            URLEncoder.encode(key, StandardCharsets.UTF_8.name()),
                        ),
                    )
                },
            )
        }
        page(
            route = Routes.SETTINGS_NEARBY_RECEIVER,
            arguments = listOf(navArgument("key") { type = NavType.StringType }),
        ) { entry ->
            val key = URLDecoder.decode(entry.arguments?.getString("key").orEmpty(), StandardCharsets.UTF_8.name())
            com.cashu.me.ui.settings.NearbyReceiverScreen(
                coordinator = container.bitchatPaymentCoordinator,
                noisePublicKeyHex = key,
                onClose = { navController.popIfCurrent(entry) },
            )
        }
        page(Routes.SETTINGS_LIGHTNING) {
            LightningScreen(
                walletManager = container.walletManager,
                npcService = container.npcService,
                settingsManager = container.settingsManager,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_P2PK) {
            P2PKScreen(
                settingsManager = container.settingsManager,
                nostrService = container.nostrService,
                appLockManager = container.appLockManager,
                onOpenAdvancedKeys = { navController.navigate(Routes.SETTINGS_P2PK_ADVANCED) },
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_P2PK_ADVANCED) {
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
        page(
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
        page(Routes.SETTINGS_NOSTR) {
            NostrScreen(
                nostrService = container.nostrService,
                settingsManager = container.settingsManager,
                nwcManager = container.nwcManager,
                appLockManager = container.appLockManager,
                onOpenWalletConnect = { navController.navigate(Routes.SETTINGS_NWC) },
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_NWC) {
            NwcSettingsScreen(
                walletManager = container.walletManager,
                settingsManager = container.settingsManager,
                nwcManager = container.nwcManager,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_PRIVACY) {
            PrivacyScreen(
                settingsManager = container.settingsManager,
                onClose = { navController.popBackStack() },
            )
        }
        page(Routes.SETTINGS_LICENSES) {
            LicensesScreen(onClose = { navController.popBackStack() })
        }
    }
}

internal fun mintDetailRouteFor(mintUrl: String): String {
    val encoded = URLEncoder.encode(mintUrl, StandardCharsets.UTF_8.name())
    return Routes.MINT_DETAIL.replace("{mintUrl}", encoded)
}

internal fun mintTechnicalDetailsRouteFor(mintUrl: String): String = "${mintDetailRouteFor(mintUrl)}/details"

internal fun cashuRequestDetailRouteFor(requestId: String, fromHistory: Boolean = false): String {
    val encoded = URLEncoder.encode(requestId, StandardCharsets.UTF_8.name())
    return "request/$encoded?fresh=false&history=$fromHistory"
}

/** A reusable BOLT12 offer's quote: History reopens it as its live request. */
private val CashuRequest.reusableOfferQuoteId: String?
    get() = quoteId?.takeIf { quoteKind.equals("bolt12", ignoreCase = true) }

internal fun requestTechnicalDetailsRouteFor(requestId: String): String = "request/${Uri.encode(requestId)}/details"

internal fun transactionDetailRouteFor(txId: String): String = "transaction/${Uri.encode(txId)}"

internal fun transactionTechnicalDetailsRouteFor(txId: String): String = "transaction/${Uri.encode(txId)}/details"

internal fun transactionPendingEcashRouteFor(txId: String): String = "transaction/${Uri.encode(txId)}/pending-ecash"

internal fun descriptionRouteFor(label: String, description: String): String =
    "description?label=${Uri.encode(label)}&text=${Uri.encode(description)}"

/**
 * The transaction a page shows: the wallet's live row (following a pending
 * mint quote to the row that replaces it), else the row it was opened from.
 * A page restored after the wallet lost the row pops rather than stand blank.
 */
@Composable
private fun rememberPageTransaction(
    entry: NavBackStackEntry,
    navController: NavHostController,
    container: AppContainer,
    opened: Map<String, WalletTransaction>,
): WalletTransaction? {
    val txId = entry.arguments?.getString("txId").orEmpty()
    val walletState by container.walletManager.state.collectAsState()
    var last by remember(txId) { mutableStateOf(opened[txId]) }
    val live = walletState.transactions.liveDetail(openId = txId, openQuoteId = last?.quoteId ?: txId)
    if (live != null) last = live
    val missing = last == null && walletState.hasLoadedTransactions
    LaunchedEffect(missing) { if (missing) navController.popIfCurrent(entry) }
    return last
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
    page(
        route = Routes.HOME,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
        fadeOutMillis = CashuMotion.TabFadeOutMs,
        abovePaddedTabBar = false,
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
    page(
        route = Routes.HISTORY,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
        fadeOutMillis = CashuMotion.TabFadeOutMs,
        abovePaddedTabBar = false,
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
    page(
        route = Routes.MINTS,
        enterTransition = tabEnter,
        exitTransition = tabExit,
        popEnterTransition = tabEnter,
        popExitTransition = tabExit,
        fadeOutMillis = CashuMotion.TabFadeOutMs,
        abovePaddedTabBar = false,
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

/**
 * [composable] whose page answers no presses once it starts to leave. NavHost
 * keeps a popped page on top of the one it uncovers until its slide ends, and
 * that page has faded out long before: a tap on the page coming back landed on
 * the invisible one's buttons and opened them again.
 *
 * [fadeOutMillis] is the length of the page's exit fade (pushExit and popExit,
 * or tabExit for the tabs). Once that fade has finished the page is no longer
 * placed, and Compose skips an unplaced page when it looks for who takes a
 * press, so the page underneath takes it. While the page is still visibly
 * fading it takes nothing; the page coming in has at most just begun to fade
 * in by then.
 */
private fun NavGraphBuilder.page(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    enterTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition)? = null,
    exitTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition)? = null,
    popEnterTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition)? = enterTransition,
    popExitTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition)? = exitTransition,
    fadeOutMillis: Int = CashuMotion.SharedAxisOutMs,
    // Tabs and Settings take the shell's padding as a parameter instead.
    abovePaddedTabBar: Boolean = true,
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) = composable(
    route = route,
    arguments = arguments,
    enterTransition = enterTransition,
    exitTransition = exitTransition,
    popEnterTransition = popEnterTransition,
    popExitTransition = popExitTransition,
) { entry ->
    val pageScope = this
    // The page stops at the top of the tab bar, and the navigation bar's inset
    // under it counts as handled, so the page's own bottom buttons sit above
    // the tab bar rather than padding for the system bar a second time.
    val barPadding = if (abovePaddedTabBar) {
        PaddingValues(bottom = LocalTabBarPadding.current.calculateBottomPadding())
    } else {
        PaddingValues()
    }
    LeavingPage(fadeOutMillis) {
        Box(
            modifier = Modifier.padding(barPadding).consumeWindowInsets(barPadding).then(inertWhileLeaving()),
            propagateMinConstraints = true,
        ) { pageScope.content(entry) }
    }
}

/**
 * Places [content] while it is the page being shown, or still fading out.
 *
 * `shown` runs on the page's own transition with the same length as its exit
 * fade, so it reaches zero in the frame the page turns invisible, including
 * when predictive back drags that transition by hand. A page the user comes
 * back to is placed again in the same frame its target turns Visible.
 */
@Composable
private fun AnimatedContentScope.LeavingPage(fadeOutMillis: Int, content: @Composable () -> Unit) {
    val pageTransition = transition
    val shown = pageTransition.animateFloat(
        transitionSpec = {
            if (EnterExitState.Visible isTransitioningTo EnterExitState.PostExit) {
                tween(fadeOutMillis)
            } else {
                snap()
            }
        },
        label = "page-shown",
    ) { state -> if (state == EnterExitState.PostExit) 0f else 1f }
    Layout(content = content) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints) }
        val width = placeables.maxOfOrNull { it.width } ?: constraints.minWidth
        val height = placeables.maxOfOrNull { it.height } ?: constraints.minHeight
        layout(width, height) {
            if (pageTransition.targetState == EnterExitState.Visible || shown.value > 0f) {
                placeables.forEach { it.place(0, 0) }
            }
        }
    }
}

/**
 * The shell scaffold's padding, whose bottom is the tab bar's room. Pushed
 * pages end above the bar, which stays on screen over them.
 */
internal val LocalTabBarPadding = compositionLocalOf { PaddingValues() }

/**
 * Pops [entry] only while it is the page on top. A close that lands after the
 * wait it followed (a removal, a restore) would otherwise pop the page the user
 * had already gone back to.
 */
private fun NavHostController.popIfCurrent(entry: NavBackStackEntry) {
    if (currentBackStackEntry?.id == entry.id) popBackStack()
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

/**
 * A receipt or request reopened from Home or History: the live request screen
 * while the mint still holds the quote (the same screen Receive shows as a
 * sheet, here as a page), else [fallback], the receipt.
 */
@Composable
private fun StoredReceivePage(
    quoteId: String?,
    resolvedQuotes: Map<String, MintQuoteInfo?>,
    container: AppContainer,
    onClose: () -> Unit,
    onOpenRequestDetails: (CashuRequest) -> Unit,
    onOpenTransactionDetails: (WalletTransaction) -> Unit,
    onReadMore: (label: String, description: String) -> Unit,
    fallback: @Composable () -> Unit,
) {
    // Read before the push; a page restored after the process was killed
    // reads it here instead.
    val resolved = quoteId == null || resolvedQuotes.containsKey(quoteId)
    var quote by remember(quoteId) { mutableStateOf(quoteId?.let { resolvedQuotes[it] }) }
    var loaded by remember(quoteId) { mutableStateOf(resolved) }
    LaunchedEffect(quoteId) {
        if (resolved) return@LaunchedEffect
        quote = container.walletManager.storedReceiveQuote(quoteId)
        loaded = true
    }
    val stored = quote
    when {
        loaded && stored == null -> fallback()
        // Only after a restore: the canvas holds for the local read rather
        // than flashing a receipt that gives way to the request.
        stored == null -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        else -> CompositionLocalProvider(
            LocalActivityDetailPage provides true,
            LocalDescriptionReader provides onReadMore,
        ) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                ReceiveLightningScreen(
                    walletManager = container.walletManager,
                    npcService = container.npcService,
                    cashuRequestStore = container.cashuRequestStore,
                    settingsManager = container.settingsManager,
                    priceService = container.priceService,
                    onClose = onClose,
                    initialQuote = stored,
                    asPage = true,
                    onOpenRequestDetails = onOpenRequestDetails,
                    onOpenTransactionDetails = onOpenTransactionDetails,
                )
            }
        }
    }
}
