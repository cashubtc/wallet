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
import com.cashu.me.Core.NfcReceive.NfcReceiveCoordinator
import com.cashu.me.Core.Bitchat.BitchatPaymentCoordinator
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.format.PriceService
import com.cashu.me.settings.PrimaryP2PKKey
import com.cashu.me.diagnostics.SentryService
import com.cashu.me.settings.SettingsManager
import com.cashu.me.wallet.WalletManager
import com.cashu.me.ui.components.ComposePhoneClock
import com.cashu.me.storage.StorageKeys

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
        ),
    )

    init {
        walletManager.cashuRequestListener = cashuRequestListener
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
