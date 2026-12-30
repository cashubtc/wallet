package com.cashu.me.App

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.format.PriceService
import com.cashu.me.nostr.NPCService
import com.cashu.me.requests.CashuRequestListener
import com.cashu.me.security.AppLockManager
import com.cashu.me.settings.SettingsState
import com.cashu.me.wallet.WalletManager
import com.cashu.me.wallet.WalletState

/** What the root of the app shows. */
enum class AppStage { Loading, Onboarding, Wallet }

/** Everything [AppRuntime] starts and stops. Each start and stop is safe to repeat. */
internal interface AppRuntimeServices {
    suspend fun initializeWallet()
    suspend fun checkSentTokens()
    fun startQuotePolling()
    fun stopQuotePolling()
    fun startRequestListener()
    fun stopRequestListener()
    fun startPriceRefresh()
    fun stopPriceRefresh()
    fun startNpubCashRefresh()
    fun stopNpubCashRefresh()
    fun startAppLockSession()
    fun endAppLockSession()
    fun readClockFormat()

    /** Savings (the on-chain rail) syncs now, and each minute while a payment is unconfirmed. */
    fun startOnchainSync() = Unit
    fun stopOnchainSync() = Unit
}

/**
 * Starts and stops the work that runs behind the screens, from the process
 * lifecycle and the wallet and settings state. No screen has to be composed
 * for it to run, and recreating the activity does not disturb it.
 *
 * - Wallet start-up: on coming to the foreground, until it has succeeded.
 * - App-lock session: while a wallet is open past onboarding.
 * - Startup check of sent tokens: once each time that wallet becomes ready.
 * - Quote polling: foreground, wallet ready.
 * - Cashu-request listener: foreground, wallet ready, payment requests on.
 * - Price and npub.cash refresh: foreground. Each service checks its own settings.
 * - On-chain sync: foreground, wallet ready. A no-op without an on-chain rail.
 *
 * "Ready" is false during onboarding and while a wallet is being replaced, so
 * both stop the wallet's work. [UiRuntimePolicy] switches parts off for tests.
 * Screens still run what only they need (a receive screen watching its quote).
 *
 * Foreground means the process, not the activity: a sheet's dialog window can
 * stop the activity while the user is still in the app. `ProcessLifecycleOwner`
 * reports a pause or stop about 700 ms late, which is too late for the app
 * lock's privacy cover, so the root composable keeps that on the activity.
 *
 * Everything here happens on [scope]'s dispatcher, the main thread.
 */
class AppRuntime internal constructor(
    private val policy: UiRuntimePolicy,
    private val walletState: StateFlow<WalletState>,
    private val settingsState: StateFlow<SettingsState>,
    private val services: AppRuntimeServices,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val mutableStage = MutableStateFlow(AppStage.Loading)

    /**
     * Turns to [AppStage.Wallet] only after the app-lock session has started,
     * so the wallet is never on screen before the lock that covers it.
     */
    val stage: StateFlow<AppStage> = mutableStage.asStateFlow()

    private var isForeground = false
    private var initialization: Job? = null
    private var sentTokenCheckJob: Job? = null

    private val appLockSession = Switch(services::startAppLockSession, services::endAppLockSession)
    private val sentTokenCheck = Switch(::startSentTokenCheck) { sentTokenCheckJob?.cancel() }
    private val quotePolling = Switch(services::startQuotePolling, services::stopQuotePolling)
    private val requestListener = Switch(services::startRequestListener, services::stopRequestListener)
    private val onchainSync = Switch(services::startOnchainSync, services::stopOnchainSync)

    /** Called once, from any thread, when the container is published. */
    fun start(processLifecycle: Lifecycle) {
        scope.launch {
            launch { walletState.collect { applyState() } }
            launch { settingsState.collect { applyState() } }
            // A process already in the foreground replays ON_START here.
            processLifecycle.addObserver(LifecycleEventObserver { _, event -> onProcessEvent(event) })
        }
    }

    private fun onProcessEvent(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_START -> {
                isForeground = true
                services.readClockFormat()
                services.startPriceRefresh()
                if (policy.startExternalListeners) services.startNpubCashRefresh()
                applyState()
                initializeWallet()
            }
            // The listener gives up when its relays fail to start. Coming back
            // from anything that paused the app is another chance.
            Lifecycle.Event.ON_RESUME -> if (requestListener.isOn) services.startRequestListener()
            Lifecycle.Event.ON_STOP -> {
                isForeground = false
                applyState()
                services.stopPriceRefresh()
                services.stopNpubCashRefresh()
            }
            else -> Unit
        }
    }

    private fun applyState() {
        val wallet = walletState.value
        val isAuthenticated = wallet.isInitialized && !wallet.needsOnboarding
        val isWalletReady = isAuthenticated && wallet.isRuntimeReady

        appLockSession.turn(on = isAuthenticated)
        mutableStage.value = when {
            !wallet.isInitialized -> AppStage.Loading
            wallet.needsOnboarding -> AppStage.Onboarding
            else -> AppStage.Wallet
        }
        // Begins in the foreground, then runs to its end wherever the app is.
        sentTokenCheck.turn(on = isWalletReady && (isForeground || sentTokenCheck.isOn))
        quotePolling.turn(on = isForeground && isWalletReady && policy.pollQuotesInForeground)
        requestListener.turn(
            on = isForeground && isWalletReady && policy.startExternalListeners &&
                settingsState.value.enablePaymentRequests,
        )
        onchainSync.turn(on = isForeground && isWalletReady)
    }

    private fun initializeWallet() {
        if (walletState.value.isRuntimeReady || initialization?.isActive == true) return
        initialization = scope.launch { services.initializeWallet() }
    }

    private fun startSentTokenCheck() {
        val settings = settingsState.value
        if (!policy.runStartupMaintenance || !settings.checkPendingOnStartup || !settings.checkSentTokens) return
        // Keep the handle before it runs, since it can start in place.
        sentTokenCheckJob = scope.launch(start = CoroutineStart.LAZY) { services.checkSentTokens() }
            .also { it.start() }
    }

    /** Calls [start] and [stop] only when the answer changes. Off to begin with. */
    private class Switch(private val start: () -> Unit, private val stop: () -> Unit) {
        var isOn = false
            private set

        fun turn(on: Boolean) {
            if (on == isOn) return
            isOn = on
            if (on) start() else stop()
        }
    }
}

/** The app's own services behind [AppRuntime]. */
internal class ContainerRuntimeServices(
    private val walletManager: WalletManager,
    private val cashuRequestListener: CashuRequestListener,
    private val priceService: PriceService,
    private val npcService: NPCService,
    private val appLockManager: AppLockManager,
    private val readPhoneClockFormat: () -> Unit,
    private val startOnchain: () -> Unit = {},
    private val stopOnchain: () -> Unit = {},
) : AppRuntimeServices {
    override suspend fun initializeWallet() = walletManager.initialize()
    override suspend fun checkSentTokens() {
        try {
            walletManager.checkAllPendingTokens()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AppLogger.wallet.error("Startup check of sent tokens failed", error)
        }
    }
    override fun startQuotePolling() = walletManager.onAppEnteredForeground()
    override fun stopQuotePolling() = walletManager.stopPendingQuoteForegroundPolling()
    override fun startRequestListener() = cashuRequestListener.start()
    override fun stopRequestListener() = cashuRequestListener.stop()
    override fun startPriceRefresh() = priceService.startAutoRefresh()
    override fun stopPriceRefresh() = priceService.stopAutoRefresh()
    override fun startNpubCashRefresh() = npcService.startBackgroundRefresh()
    override fun stopNpubCashRefresh() = npcService.stopBackgroundRefresh()
    override fun startAppLockSession() = appLockManager.startAuthenticatedSession()
    override fun endAppLockSession() = appLockManager.endAuthenticatedSession()
    override fun readClockFormat() = readPhoneClockFormat()
    override fun startOnchainSync() = startOnchain()
    override fun stopOnchainSync() = stopOnchain()
}
