package com.cashu.me.App

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.material3.SnackbarHostState
import java.security.MessageDigest
import com.cashu.me.security.AppLockManager
import com.cashu.me.requests.CashuRequestListener
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.format.DateDisplay
import com.cashu.me.mints.MintDiscoveryManager
import com.cashu.me.nostr.NPCService
import com.cashu.me.ui.navigation.NavigationManager
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.nfc.NfcReceiveCoordinator
import com.cashu.me.nearby.BitchatPaymentCoordinator
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.format.PriceService
import com.cashu.me.settings.PrimaryP2PKKey
import com.cashu.me.diagnostics.SentryService
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.WalletManager
import com.cashu.me.ui.components.ComposePhoneClock
import com.cashu.me.storage.StorageKeys
import com.cashu.me.BuildConfig
import com.cashu.me.rails.cashu.CashuPaymentRail
import com.cashu.me.rails.cashu.cashuMeltOperations
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.rails.onchain.OnchainMintNetworkDetector
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainRailActivation
import com.cashu.me.rails.PaymentRailRegistry
import com.cashu.me.rails.move.SavingsMoveService
import com.cashu.me.rails.move.WalletSavingsMoveMints
import com.cashu.me.rails.move.WalletSavingsMoveStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(
    context: Context,
    dependencies: AppContainerDependencies = AppContainerDependencies(),
) {
    private val appContext = context.applicationContext
    val runtimePolicy = dependencies.runtimePolicy
    val secureStorage = dependencies.secureStorage(appContext)
    val walletStore = dependencies.walletStore(appContext)
    val cashuRequestStore = CashuRequestStore(walletStore)
    val settingsStore = dependencies.settingsStore(appContext)
    val settingsManager = SettingsManager(settingsStore)
    val p2pkKeyStore = P2PKKeyStore(settingsStore, secureStorage)
    val appLockManager = dependencies.appLockManager(appContext, settingsManager)
    val sentryService = SentryService(appContext, settingsStore)
    val nostrService = NostrService(secureStorage, settingsStore)
    val navigationManager = NavigationManager()
    val snackbarHostState = SnackbarHostState()
    val walletDatabasePathManager = WalletDatabasePathManager(appContext)
    val cdkGateway = dependencies.walletGateway()
    val nwcManager = NwcManager(
        settingsStore = settingsStore,
        secureStorage = secureStorage,
        gateway = cdkGateway,
        seedProvider = {
            secureStorage.loadString(StorageKeys.secureWalletMnemonic)?.let { mnemonic ->
                MessageDigest.getInstance("SHA-512").digest(mnemonic.toByteArray(Charsets.UTF_8))
            }
        },
        relayProvider = { settingsManager.state.value.nostrRelays },
    )
    val npcService = dependencies.npcService(appContext, settingsManager)
    val nostrMintBackupService = NostrMintBackupService(settingsManager, settingsStore, cdkGateway)
    val walletManager = WalletManager(
        secureStorage = secureStorage,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        settingsManager = settingsManager,
        p2pkKeyStore = p2pkKeyStore,
        nostrService = nostrService,
        npcService = npcService,
        nwcManager = nwcManager,
        nostrMintBackupService = nostrMintBackupService,
        databasePathManager = walletDatabasePathManager,
        gateway = cdkGateway,
        runStartupMaintenance = runtimePolicy.runStartupMaintenance,
        startNwc = runtimePolicy.startNwc,
        pollQuotesInForeground = runtimePolicy.pollQuotesInForeground,
        externalServicesEnabled = runtimePolicy.startExternalListeners,
        allowCleartextLocalTestMints = runtimePolicy.allowCleartextLocalTestMints,
    )
    val priceService = dependencies.priceService(settingsStore)
    val mintDiscoveryManager = MintDiscoveryManager(settingsManager)
    val cashuRequestListener = CashuRequestListener(
        nostrService = nostrService,
        settingsManager = settingsManager,
        walletManager = walletManager,
        cashuRequestStore = cashuRequestStore,
        walletStore = walletStore,
    )
    val nfcReceiveCoordinator = NfcReceiveCoordinator(
        context = appContext,
        walletManager = walletManager,
        requestStore = cashuRequestStore,
    )
    val bitchatPaymentCoordinator = BitchatPaymentCoordinator(
        context = appContext,
        walletManager = walletManager,
        requestStore = cashuRequestStore,
        secureStorage = secureStorage,
    )

    // Payment rails (docs/product/onchain-wallet.md §3). Savings, the on-chain
    // rail, is on by default; turned off, it stays idle, with no wallet open
    // and no server contacted.
    private val railScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val onchainRail = OnchainPaymentRail(
        walletState = walletManager.state,
        settings = settingsManager.state,
        retainNetwork = { settingsManager.retainOnchainNetwork(it.raw) },
        factory = dependencies.onchainWalletServiceFactory(),
        // Inside the wallet directory, so reset deletes it and a restore's
        // replacement moves it with the rest of the wallet.
        databaseFile = { network -> walletDatabasePathManager.onchainDatabaseFile(network.raw) },
        mnemonic = { secureStorage.loadString(StorageKeys.secureWalletMnemonic) },
        scope = railScope,
        allowDebugForce = BuildConfig.DEBUG,
        defaultNetwork = if (BuildConfig.DEBUG) {
            com.cashu.me.rails.onchain.OnchainNetwork.fromRaw(BuildConfig.ONCHAIN_DEFAULT_NETWORK)
                ?: com.cashu.me.rails.onchain.OnchainNetwork.Bitcoin
        } else {
            com.cashu.me.rails.onchain.OnchainNetwork.Bitcoin
        },
        syncEnabled = runtimePolicy.syncOnchainRail,
        savingsOnByDefault = runtimePolicy.savingsOnByDefault,
        recordFunds = { network, funded -> settingsManager.setOnchainNetworkFunded(network.raw, funded) },
        // The network comes from the mint's own deposit address, never its hostname.
        networkDetector = if (runtimePolicy.detectOnchainMintNetworks) {
            OnchainMintNetworkDetector(
                depositAddress = walletManager::onchainDepositAddressForNetwork,
                cached = { settingsManager.state.value.onchainMintNetworks },
                store = { mintUrl, network -> settingsManager.setOnchainMintNetwork(mintUrl, network.raw) },
                onError = { AppLogger.wallet.error("Couldn't read an on-chain mint's network", it) },
            )
        } else {
            null
        },
        loadPendingBroadcasts = { network ->
            val prefix = "${network.raw}:"
            settingsManager.state.value.onchainPendingBroadcasts
                .filter { it.startsWith(prefix) }
                .mapTo(LinkedHashSet()) { it.removePrefix(prefix) }
        },
        recordPendingBroadcast = { network, txid, pending ->
            settingsManager.setOnchainPendingBroadcast(network.raw, txid, pending)
        },
    )
    private val mintNetwork: (String) -> OnchainNetwork? = { mintUrl ->
        settingsManager.state.value.onchainMintNetworks[OnchainRailActivation.mintKey(mintUrl)]
            ?.let(OnchainNetwork::fromRaw)
    }
    private val cashuRail = CashuPaymentRail(
        walletState = walletManager.state,
        scope = railScope,
        melt = walletManager.cashuMeltOperations(),
        mintNetwork = mintNetwork,
    ) { walletManager.refreshBalance() }

    /** Moves between Savings and Spending (onchain-wallet.md §10). */
    val savingsMoves = SavingsMoveService(
        store = WalletSavingsMoveStore(walletStore),
        onchain = onchainRail,
        mintSource = WalletSavingsMoveMints(walletManager, cashuRail, mintNetwork),
        scope = railScope,
    )
    val paymentRails = PaymentRailRegistry(
        cashu = cashuRail,
        onchain = onchainRail,
        walletState = walletManager.state,
        scope = railScope,
        moves = savingsMoves,
    )

    /** Idle until the application publishes this container and starts it. */
    val runtime = AppRuntime(
        policy = runtimePolicy,
        walletState = walletManager.state,
        settingsState = settingsManager.state,
        services = ContainerRuntimeServices(
            walletManager = walletManager,
            cashuRequestListener = cashuRequestListener,
            priceService = priceService,
            npcService = npcService,
            appLockManager = appLockManager,
            readPhoneClockFormat = ::readPhoneClockFormat,
            startOnchain = onchainRail::onAppForeground,
            stopOnchain = onchainRail::onAppBackground,
        ),
    )

    init {
        // The mint's own calls name the network read from its deposit address (§1).
        (cdkGateway as? com.cashu.me.cdk.CdkWalletGatewayImpl)?.detectedMintNetwork = { mintUrl ->
            settingsManager.state.value.onchainMintNetworks[OnchainRailActivation.mintKey(mintUrl)]
                ?.let(OnchainNetwork::fromRaw)
        }
        walletManager.cashuRequestListener = cashuRequestListener
        walletManager.walletBoundaryHandler = {
            onchainRail.resetForWalletBoundary()
            savingsMoves.reload()
        }
        // Each wallet has its own moves: read them again whenever a wallet
        // becomes ready (created, restored, or after a delete).
        railScope.launch {
            walletManager.state.map { it.isRuntimeReady && !it.needsOnboarding }
                .distinctUntilChanged()
                .collect { savingsMoves.reload() }
        }
        walletManager.walletBoundaryResumeHandler = onchainRail::resumeAfterFailedBoundary
        npcService.quoteClaimHandler = walletManager
        settingsManager.sentryService = sentryService
        settingsManager.claimEligibleHeldPayments =
            cashuRequestListener::claimEligibleHeldPaymentsAsync
        // Seed-derived primary P2PK key (iOS primaryP2PKPublicKey/PrivateKeyHex):
        // included in the signing set so ecash locked to the wallet's own key
        // (e.g. NPC locked quotes, locked receive requests) is redeemable.
        p2pkKeyStore.primaryP2PKKeyProvider = provider@{
            val privateKeyHex = nostrService.seedDerivedPrivateKeyHex() ?: return@provider null
            val publicKeyHex = nostrService.seedDerivedPublicKeyHex()
                .takeIf { it.length == 64 } ?: return@provider null
            PrimaryP2PKKey(publicKey = "02$publicKeyHex", privateKeyHex = privateKeyHex)
        }
        DateDisplay.phoneClock = ComposePhoneClock
        readPhoneClockFormat()
    }

    /**
     * Whether the phone shows a 24-hour clock, for every time the app writes.
     * Read on launch and on every return to the foreground, since it may have
     * been switched in Settings meanwhile.
     */
    fun readPhoneClockFormat() {
        DateDisplay.systemUses24HourClock = DateFormat.is24HourFormat(appContext)
    }
}
