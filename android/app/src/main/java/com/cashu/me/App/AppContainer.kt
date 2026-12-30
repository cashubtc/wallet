package com.cashu.me.App

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.material3.SnackbarHostState
import java.security.MessageDigest
import com.cashu.me.Core.AppLockManager
import com.cashu.me.Core.CashuRequestListener
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.MintDiscoveryManager
import com.cashu.me.Core.NPCService
import com.cashu.me.Core.Navigation.NavigationManager
import com.cashu.me.Core.NostrMintBackupService
import com.cashu.me.Core.NostrService
import com.cashu.me.Core.NwcManager
import com.cashu.me.Core.NfcReceive.NfcReceiveCoordinator
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.Core.Platform.AndroidConnectivityObserver
import com.cashu.me.Core.Platform.WalletDatabasePathManager
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.PrimaryP2PKKey
import com.cashu.me.Core.SentryService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.BuildConfig
import com.cashu.me.Core.Rails.Cashu.CashuPaymentRail
import com.cashu.me.Core.Rails.Cashu.cashuMeltOperations
import com.cashu.me.Core.AppLogger
import com.cashu.me.Core.Rails.Onchain.OnchainMintNetworkDetector
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.Rails.PaymentRailRegistry
import java.io.File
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
    val settingsManager = SettingsManager(settingsStore, secureStorage)
    val appLockManager = dependencies.appLockManager(appContext, settingsManager)
    val sentryService = SentryService(appContext, settingsStore)
    val nostrService = NostrService(secureStorage, settingsStore)
    val navigationManager = NavigationManager()
    val snackbarHostState = SnackbarHostState()
    val connectivityObserver = AndroidConnectivityObserver(appContext)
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
        databaseFile = { network ->
            File(walletDatabasePathManager.walletDirectory, "onchain/bdk-${network.raw}.sqlite")
        },
        mnemonic = { secureStorage.loadString(StorageKeys.secureWalletMnemonic) },
        scope = railScope,
        allowDebugForce = BuildConfig.DEBUG,
        defaultNetwork = if (BuildConfig.DEBUG) {
            com.cashu.me.Core.Rails.Onchain.OnchainNetwork.fromRaw(BuildConfig.ONCHAIN_DEFAULT_NETWORK)
                ?: com.cashu.me.Core.Rails.Onchain.OnchainNetwork.Bitcoin
        } else {
            com.cashu.me.Core.Rails.Onchain.OnchainNetwork.Bitcoin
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
    val paymentRails = PaymentRailRegistry(
        cashu = CashuPaymentRail(
            walletState = walletManager.state,
            scope = railScope,
            melt = walletManager.cashuMeltOperations(),
            mintNetwork = { mintUrl ->
                settingsManager.state.value.onchainMintNetworks[OnchainRailActivation.mintKey(mintUrl)]
                    ?.let(OnchainNetwork::fromRaw)
            },
        ) { walletManager.refreshBalance() },
        onchain = onchainRail,
        walletState = walletManager.state,
        scope = railScope,
    )

    init {
        // The mint's own calls name the network read from its deposit address (§1).
        (cdkGateway as? com.cashu.me.Core.CDK.CdkWalletGatewayImpl)?.detectedMintNetwork = { mintUrl ->
            settingsManager.state.value.onchainMintNetworks[OnchainRailActivation.mintKey(mintUrl)]
                ?.let(OnchainNetwork::fromRaw)
        }
        walletManager.cashuRequestListener = cashuRequestListener
        walletManager.walletBoundaryHandler = onchainRail::resetForWalletBoundary
        walletManager.walletBoundaryResumeHandler = onchainRail::resumeAfterFailedBoundary
        npcService.quoteClaimHandler = walletManager
        settingsManager.sentryService = sentryService
        settingsManager.claimEligibleHeldPayments =
            cashuRequestListener::claimEligibleHeldPaymentsAsync
        // Seed-derived primary P2PK key (iOS primaryP2PKPublicKey/PrivateKeyHex):
        // included in the signing set so ecash locked to the wallet's own key
        // (e.g. NPC locked quotes, locked receive requests) is redeemable.
        settingsManager.primaryP2PKKeyProvider = provider@{
            val privateKeyHex = nostrService.seedDerivedPrivateKeyHex() ?: return@provider null
            val publicKeyHex = nostrService.seedDerivedPublicKeyHex()
                .takeIf { it.length == 64 } ?: return@provider null
            PrimaryP2PKKey(publicKey = "02$publicKeyHex", privateKeyHex = privateKeyHex)
        }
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
