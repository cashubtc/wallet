package com.cashu.me.App

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.cashu.me.Core.SettingsState
import com.cashu.me.Core.WalletState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppRuntimeTest {
    private val wallet = MutableStateFlow(WalletState())
    private val settings = MutableStateFlow(SettingsState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val process = object : LifecycleOwner {
        override val lifecycle: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
    }
    private val services = FakeServices()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun nothingRunsUntilTheProcessIsInTheForeground() {
        wallet.value = Ready
        start()

        assertEquals(listOf("app lock"), services.running)
        assertEquals(0, services.initializations)
        assertEquals(0, services.sentTokenChecks)
    }

    @Test
    fun foregroundStartsTheWalletAndTheWalletIndependentRefreshes() {
        start()
        enterForeground()

        assertEquals(1, services.initializations)
        assertEquals(1, services.clockReads)
        assertEquals(listOf("npub.cash", "price"), services.running)
    }

    @Test
    fun aWalletThatBecomesReadyAfterTheForegroundStartsItsWork() {
        start()
        enterForeground()
        wallet.value = Ready

        assertEquals(Everything, services.running)
        assertEquals(1, services.sentTokenChecks)
    }

    @Test
    fun aWalletThatIsReadyBeforeTheForegroundStartsItsWorkWithIt() {
        wallet.value = Ready
        enterForeground()
        start()

        assertEquals(Everything, services.running)
        assertEquals(0, services.initializations)
        assertEquals(1, services.sentTokenChecks)
    }

    @Test
    fun aWalletThatBecomesReadyInTheBackgroundWaitsForTheReturn() {
        start()
        enterForeground()
        enterBackground()
        wallet.value = Ready
        assertEquals(listOf("app lock"), services.running)
        assertEquals(0, services.sentTokenChecks)

        enterForeground()

        assertEquals(Everything, services.running)
        assertEquals(1, services.sentTokenChecks)
    }

    @Test
    fun backgroundStopsEverythingButTheAppLockSessionAndTheReturnResumesIt() {
        startReady()

        enterBackground()
        assertEquals(listOf("app lock"), services.running)

        enterForeground()
        assertEquals(Everything, services.running)
        assertEquals("The check belongs to start-up, not to each return", 1, services.sentTokenChecks)
        assertEquals(2, services.clockReads)
    }

    @Test
    fun onboardingKeepsTheWalletsWorkStoppedUntilItIsDone() {
        start()
        enterForeground()
        wallet.value = Ready.copy(needsOnboarding = true)

        assertEquals(listOf("npub.cash", "price"), services.running)
        assertEquals(0, services.sentTokenChecks)

        wallet.value = Ready

        assertEquals(Everything, services.running)
        assertEquals(1, services.sentTokenChecks)
    }

    @Test
    fun replacingTheWalletStopsItsWorkAndTheNewWalletStartsItAgain() {
        services.sentTokenCheckGate = CompletableDeferred()
        startReady()

        wallet.value = Ready.copy(isRuntimeReady = false)

        assertEquals(listOf("app lock", "npub.cash", "price"), services.running)
        assertEquals("The old wallet's check must not outlive it", 1, services.cancelledSentTokenChecks)
        assertEquals(1, services.appLockSessions)

        wallet.value = Ready

        assertEquals(Everything, services.running)
        assertEquals(2, services.sentTokenChecks)
        assertEquals(1, services.appLockSessions)
    }

    @Test
    fun deletingTheWalletEndsItsWorkAndTheAppLockSession() {
        startReady()

        wallet.value = Ready.copy(needsOnboarding = true)

        assertEquals(listOf("npub.cash", "price"), services.running)
        assertEquals(AppStage.Onboarding, runtime.stage.value)
    }

    @Test
    fun paymentRequestsSettingTurnsOnlyTheListenerOffAndOn() {
        startReady()

        settings.value = SettingsState(enablePaymentRequests = false)
        assertEquals(Everything - "listener", services.running)

        settings.value = SettingsState(enablePaymentRequests = true)
        assertEquals(Everything, services.running)
    }

    @Test
    fun unrelatedWalletAndSettingsChangesRestartNothing() {
        startReady()
        val before = services.calls.toList()

        wallet.value = Ready.copy(balance = 21, isLoading = true)
        settings.value = SettingsState(useBitcoinSymbol = false)

        assertEquals(before, services.calls)
    }

    @Test
    fun resumingGivesAListenerThatGaveUpAnotherChance() {
        startReady()
        val starts = services.calls.count { it == "start listener" }

        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertEquals(starts + 1, services.calls.count { it == "start listener" })

        settings.value = SettingsState(enablePaymentRequests = false)
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertEquals(starts + 1, services.calls.count { it == "start listener" })
    }

    @Test
    fun aFailedWalletStartIsTriedAgainOnReturnAndASuccessfulOneIsNot() {
        start()
        enterForeground()
        wallet.value = WalletState(isInitialized = true, isRuntimeReady = false, needsOnboarding = false)

        enterBackground()
        enterForeground()
        assertEquals(2, services.initializations)

        wallet.value = Ready
        enterBackground()
        enterForeground()
        assertEquals(2, services.initializations)
    }

    @Test
    fun aWalletStartStillUnderWayIsNotRepeated() {
        services.initializationGate = CompletableDeferred()
        start()
        enterForeground()
        enterBackground()
        enterForeground()

        assertEquals(1, services.initializations)
    }

    @Test
    fun theSentTokenCheckFollowsItsSettings() {
        settings.value = SettingsState(checkSentTokens = false)
        startReady()
        assertEquals(0, services.sentTokenChecks)

        settings.value = SettingsState(checkSentTokens = true)
        assertEquals("Turning it on is not a start-up", 0, services.sentTokenChecks)
    }

    @Test
    fun theSentTokenCheckFinishesInTheBackground() {
        val gate = CompletableDeferred<Unit>()
        services.sentTokenCheckGate = gate
        startReady()

        enterBackground()

        assertEquals(0, services.cancelledSentTokenChecks)
        assertFalse(gate.isCompleted)
    }

    @Test
    fun theDeterministicTestPolicyRunsNoPollingListenerOrMaintenance() {
        startReady(UiRuntimePolicy.DeterministicTest)

        assertEquals(listOf("app lock", "price"), services.running)
        assertEquals(0, services.sentTokenChecks)
    }

    @Test
    fun thePollingPolicyCoversOnlyQuotePolling() {
        startReady(UiRuntimePolicy.DeterministicTest.copy(pollQuotesInForeground = true))

        assertEquals(listOf("app lock", "price", "quotes"), services.running)
        assertEquals(0, services.sentTokenChecks)
    }

    @Test
    fun theListenerPolicyCoversTheRequestListenerAndNpubCash() {
        startReady(UiRuntimePolicy.DeterministicTest.copy(startExternalListeners = true))

        assertEquals(Everything - "quotes", services.running)
        assertEquals(0, services.sentTokenChecks)
    }

    @Test
    fun theMaintenancePolicyCoversOnlyTheSentTokenCheck() {
        startReady(UiRuntimePolicy.DeterministicTest.copy(runStartupMaintenance = true))

        assertEquals(listOf("app lock", "price"), services.running)
        assertEquals(1, services.sentTokenChecks)
    }

    @Test
    fun theAppLockSessionStartsBeforeTheWalletIsShown() {
        start()
        enterForeground()
        assertEquals(AppStage.Loading, runtime.stage.value)

        wallet.value = Ready

        assertEquals(AppStage.Loading, services.stageAtAppLockStart)
        assertEquals(AppStage.Wallet, runtime.stage.value)
    }

    private lateinit var runtime: AppRuntime

    private fun start(policy: UiRuntimePolicy = UiRuntimePolicy.Production) {
        runtime = AppRuntime(policy, wallet, settings, services, scope)
        services.stage = { runtime.stage.value }
        runtime.start(process.lifecycle)
    }

    private fun startReady(policy: UiRuntimePolicy = UiRuntimePolicy.Production) {
        wallet.value = Ready
        start(policy)
        enterForeground()
        assertTrue("price" in services.running)
    }

    private fun enterForeground() {
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    private fun enterBackground() {
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        process.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    private class FakeServices : AppRuntimeServices {
        val calls = mutableListOf<String>()
        private val on = sortedSetOf<String>()
        val running: List<String> get() = on.toList()
        var initializations = 0
        var sentTokenChecks = 0
        var cancelledSentTokenChecks = 0
        var appLockSessions = 0
        var clockReads = 0
        var initializationGate: CompletableDeferred<Unit>? = null
        var sentTokenCheckGate: CompletableDeferred<Unit>? = null
        var stage: () -> AppStage = { AppStage.Loading }
        var stageAtAppLockStart: AppStage? = null

        private fun start(name: String) {
            calls += "start $name"
            on += name
        }

        private fun stop(name: String) {
            calls += "stop $name"
            on -= name
        }

        override suspend fun initializeWallet() {
            initializations++
            initializationGate?.await()
        }

        override suspend fun checkSentTokens() {
            sentTokenChecks++
            try {
                sentTokenCheckGate?.await()
            } catch (error: CancellationException) {
                cancelledSentTokenChecks++
                throw error
            }
        }

        override fun startQuotePolling() = start("quotes")
        override fun stopQuotePolling() = stop("quotes")
        override fun startRequestListener() = start("listener")
        override fun stopRequestListener() = stop("listener")
        override fun startPriceRefresh() = start("price")
        override fun stopPriceRefresh() = stop("price")
        override fun startNpubCashRefresh() = start("npub.cash")
        override fun stopNpubCashRefresh() = stop("npub.cash")
        override fun startAppLockSession() {
            appLockSessions++
            stageAtAppLockStart = stage()
            start("app lock")
        }
        override fun endAppLockSession() = stop("app lock")
        override fun readClockFormat() {
            clockReads++
        }
    }

    private companion object {
        val Ready = WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = false)
        val Everything = listOf("app lock", "listener", "npub.cash", "price", "quotes")
    }
}
