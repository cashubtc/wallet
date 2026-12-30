package com.cashu.me.test.fixtures

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.App.AppContainer
import com.cashu.me.App.AppContainerDependencies
import com.cashu.me.App.MainActivity
import com.cashu.me.App.UiRuntimePolicy
import com.cashu.me.App.UiTestApplication
import com.cashu.me.cdk.CdkWalletGatewayImpl
import com.cashu.me.format.PriceService
import com.cashu.me.rails.onchain.OnchainWalletServiceFactory
import com.cashu.me.security.AppLockManager
import com.cashu.me.nostr.NPCClient
import com.cashu.me.nostr.NPCQuote
import com.cashu.me.nostr.NPCService
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import kotlinx.coroutines.runBlocking

enum class FixtureMode {
    EmptyWallet,
    SeededWithoutMint,
    SeededWithMint,
    FundedWithHistory,
    LiveSeededWithoutMint,
    LiveLocalMint,
    LivePayments,
}

data class LaunchedFixture(
    val scenario: ActivityScenario<MainActivity>,
    val container: AppContainer,
    val fakeGateway: FakeWalletGateway?,
) : AutoCloseable {
    override fun close() {
        scenario.close()
    }
}

/**
 * Installs a fixture before MainActivity exists, then launches the production
 * activity and Compose tree. No fake screen is rendered at any point.
 */
object AppTestFixture {
    fun launch(
        mode: FixtureMode,
        deepLink: String? = null,
        supportedMintMethods: List<PaymentMethodKind> = listOf(PaymentMethodKind.Bolt11),
        paymentMintUrl: String? = null,
        authenticate: (suspend (String) -> Boolean)? = null,
        supportedUnits: List<String> = listOf("sat"),
        supportsAmountlessBolt11Melt: Boolean? = null,
        npcQuotes: () -> List<NPCQuote> = { emptyList() },
        mnemonic: String? = null,
        /** Savings' wallet; null keeps BDK (which never syncs in deterministic tests). */
        onchainWalletServiceFactory: OnchainWalletServiceFactory? = null,
    ): LaunchedFixture {
        val application = ApplicationProvider.getApplicationContext<UiTestApplication>()
        val usesLiveGateway = mode == FixtureMode.LiveLocalMint ||
            mode == FixtureMode.LiveSeededWithoutMint || mode == FixtureMode.LivePayments
        val mintUrl = if (mode == FixtureMode.LivePayments) {
            requireNotNull(paymentMintUrl) { "Live payments require an isolated local mint" }
        } else if (usesLiveGateway) {
            InstrumentationRegistry.getArguments()
                .getString("cashu.nutshellMintUrl")
                ?.trim()
                ?.trimEnd('/')
                .orEmpty()
                .ifBlank { FakeWalletGateway.TestMintUrl }
        } else {
            FakeWalletGateway.TestMintUrl
        }

        val history = listOf(
            WalletTransaction(
                id = "fixture-incoming",
                amount = 120,
                type = TransactionType.Incoming,
                kind = TransactionKind.Lightning,
                dateEpochMillis = 1_750_000_000_000,
                memo = "Test deposit",
                status = TransactionStatus.Completed,
                mintUrl = mintUrl,
                invoice = "lnbc120n1fixture",
            ),
            WalletTransaction(
                id = "fixture-outgoing",
                amount = 30,
                type = TransactionType.Outgoing,
                kind = TransactionKind.Ecash,
                dateEpochMillis = 1_749_999_000_000,
                memo = "Test payment",
                status = TransactionStatus.Completed,
                mintUrl = mintUrl,
                fee = 1,
            ),
        )
        val fake = if (usesLiveGateway) {
            null
        } else {
            FakeWalletGateway(
                supportedMintMethods = supportedMintMethods,
                supportedUnits = supportedUnits,
                supportsAmountlessBolt11Melt = supportsAmountlessBolt11Melt,
                initialBalances = if (mode == FixtureMode.FundedWithHistory) {
                    mapOf(mintUrl to 500L)
                } else {
                    emptyMap()
                },
                initialTransactions = if (mode == FixtureMode.FundedWithHistory) history else emptyList(),
            )
        }
        val dependencies = AppContainerDependencies(
            runtimePolicy = if (mode == FixtureMode.LivePayments) {
                // The CDK test mint's fake backend pays 1,000 sat into every
                // on-chain quote, so a network probe would fund the wallet
                // mid-test. Live-payment journeys don't use on-chain.
                UiRuntimePolicy.DeterministicTest.copy(
                    runStartupMaintenance = true,
                    pollQuotesInForeground = true,
                    detectOnchainMintNetworks = false,
                )
            } else UiRuntimePolicy.DeterministicTest,
            walletGateway = { fake ?: CdkWalletGatewayImpl() },
            npcService = { context, settings ->
                NPCService(
                    prefs = context.getSharedPreferences("npc_store", Context.MODE_PRIVATE),
                    settingsState = settings.state,
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                    makeClient = { _, _ -> object : NPCClient {
                        override suspend fun getQuotes() = npcQuotes()
                        override suspend fun setMintUrl(mintUrl: String) = mintUrl
                        override fun close() = Unit
                    } },
                )
            },
            appLockManager = { context, settings ->
                AppLockManager(context, settings,
                    authenticationAvailable = if (authenticate != null) ({ true }) else null,
                    authenticationPrompt = authenticate,
                )
            },
            onchainWalletServiceFactory = onchainWalletServiceFactory?.let { factory -> { factory } }
                ?: AppContainerDependencies().onchainWalletServiceFactory,
            priceService = { store ->
                PriceService(
                    settingsStore = store,
                    priceFetcher = { currency -> if (currency == "EUR") 80_000.0 else 100_000.0 },
                    enableAutoRefresh = false,
                )
            },
        )
        val container = AppContainer(application, dependencies)

        runBlocking {
            container.walletManager.initialize()
            if (mode != FixtureMode.EmptyWallet) {
                val walletMnemonic = mnemonic ?: if (mode == FixtureMode.LivePayments) {
                    CdkWalletGatewayImpl().generateMnemonic()
                } else FakeWalletGateway.FixedMnemonic
                container.walletManager.createNewWalletFromMnemonic(walletMnemonic)
            }
            if (mode == FixtureMode.SeededWithMint ||
                mode == FixtureMode.FundedWithHistory ||
                mode == FixtureMode.LiveLocalMint || mode == FixtureMode.LivePayments
            ) {
                container.walletManager.addMint(mintUrl)
                container.walletManager.refreshBalance()
                container.walletManager.loadTransactions()
            }
        }
        application.installContainer(container)

        val intent = Intent(application, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!deepLink.isNullOrBlank()) {
                action = Intent.ACTION_VIEW
                data = Uri.parse(deepLink)
            }
        }
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        return LaunchedFixture(
            scenario = scenario,
            container = container,
            fakeGateway = fake,
        )
    }
}
