package com.cashu.me.App

import android.content.Context
import com.cashu.me.Core.CDK.CdkWalletGatewayImpl
import com.cashu.me.Core.CDK.WalletGateway
import com.cashu.me.Core.Platform.AndroidSecureStorage
import com.cashu.me.Core.Protocols.SecureStorage
import com.cashu.me.Core.SettingsStore
import com.cashu.me.Core.WalletStore
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.AppLockManager
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.NPCService
import com.cashu.me.Core.Rails.Onchain.BdkOnchainWalletServiceFactory
import com.cashu.me.Core.Rails.Onchain.OnchainWalletServiceFactory

/**
 * Runtime switches for work that is unrelated to an explicitly requested UI
 * action. Production retains every behavior; deterministic instrumentation
 * disables network listeners, telemetry and timer-driven maintenance.
 */
data class UiRuntimePolicy(
    val initializeTelemetry: Boolean = true,
    val startExternalListeners: Boolean = true,
    val runStartupMaintenance: Boolean = true,
    val startNwc: Boolean = true,
    val pollQuotesInForeground: Boolean = true,
    val allowCleartextLocalTestMints: Boolean = false,
    val useDeterministicCameraPermission: Boolean = false,
    /** Lets the on-chain rail reach its chain server; off in deterministic UI tests. */
    val syncOnchainRail: Boolean = true,
    /**
     * Lets the on-chain rail ask an on-chain mint for a deposit address to
     * learn its network. Off for live-payment UI tests: the test mint's fake
     * backend pays every on-chain quote, so a probe would fund the wallet.
     */
    val detectOnchainMintNetworks: Boolean = true,
    /**
     * What an untouched Savings switch means. On in the app; off in
     * deterministic UI tests, so they never reach a real chain server. A test
     * opts in by setting the switch or with its own policy.
     */
    val savingsOnByDefault: Boolean = true,
) {
    companion object {
        val Production = production(debugBuild = com.cashu.me.BuildConfig.DEBUG)

        /**
         * The shipped policy. Debug builds also accept `http://` mints on a
         * loopback host (localhost, 127.0.0.1, the emulator's 10.0.2.2), so a
         * local test mint reached through `adb reverse` can be added, as iOS
         * debug builds allow. Release builds stay HTTPS-only.
         */
        fun production(debugBuild: Boolean) = UiRuntimePolicy(allowCleartextLocalTestMints = debugBuild)
        val DeterministicTest = UiRuntimePolicy(
            initializeTelemetry = false,
            startExternalListeners = false,
            runStartupMaintenance = false,
            startNwc = false,
            pollQuotesInForeground = false,
            allowCleartextLocalTestMints = true,
            useDeterministicCameraPermission = true,
            syncOnchainRail = false,
            savingsOnByDefault = false,
        )
    }
}

/**
 * Manual dependency-injection seam shared by production and instrumentation.
 *
 * Stores remain Android-backed by default. Test Orchestrator clears their
 * package data between tests, while fixtures can still supply named stores or
 * an in-memory gateway when a journey needs tighter control.
 */
data class AppContainerDependencies(
    val runtimePolicy: UiRuntimePolicy = UiRuntimePolicy.Production,
    val walletGateway: () -> WalletGateway = { CdkWalletGatewayImpl() },
    val secureStorage: (Context) -> SecureStorage = { AndroidSecureStorage(it) },
    val walletStore: (Context) -> WalletStore = { WalletStore(it) },
    val settingsStore: (Context) -> SettingsStore = { SettingsStore(it) },
    val priceService: (SettingsStore) -> PriceService = { PriceService(it) },
    val appLockManager: (Context, SettingsManager) -> AppLockManager = { context, settings ->
        AppLockManager(context, settings)
    },
    val npcService: (Context, SettingsManager) -> NPCService = { context, settings -> NPCService(context, settings) },
    /** The on-chain rail's wallet; created like the CDK gateway. */
    val onchainWalletServiceFactory: () -> OnchainWalletServiceFactory = { BdkOnchainWalletServiceFactory() },
)
