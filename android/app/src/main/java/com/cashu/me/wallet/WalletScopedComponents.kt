package com.cashu.me.wallet

import com.cashu.me.mints.MintLogoBitmapCache
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.requests.CashuRequestListener
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsStore
import com.cashu.me.storage.SecureStorage
import com.cashu.me.storage.StorageKeys
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import com.cashu.me.wallet.WalletManager.WalletReplacementSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Everything that belongs to the current wallet, in the order it is reset.
 * State that should go away with a wallet is registered here, by a component of
 * its own or in the `stores` of one below; anything else the app keeps is listed
 * in [deviceScopedStores]. `WalletScopedStoresTest` fails for a store in neither.
 *
 * The order is part of the contract. NWC and Cashu Requests clear themselves by
 * writing to the stores that are emptied after them, and nothing past the seed
 * runs if the seed cannot be deleted.
 */
internal fun walletScopedRegistry(
    closeRepository: suspend () -> Unit,
    nwcManager: NwcManager,
    stopWalletJobs: suspend () -> Unit,
    secureStorage: SecureStorage,
    databasePathManager: WalletDatabasePathManager,
    cashuRequestStore: CashuRequestStore,
    walletStore: WalletStore,
    settingsManager: SettingsManager,
    p2pkKeyStore: P2PKKeyStore,
    nostrService: NostrService,
    npcService: NPCService,
    nostrMintBackupService: NostrMintBackupService,
    cashuRequestListener: CashuRequestListener?,
    pauseOnchainRail: suspend () -> Unit = {},
    unpauseOnchainRail: suspend () -> Unit = {},
) = WalletScopedRegistry(
    listOf(
        WalletRepositoryComponent(closeRepository),
        OnchainRailComponent(pauseOnchainRail, unpauseOnchainRail),
        NwcComponent(nwcManager),
        WalletJobsComponent(stopWalletJobs),
        SeedComponent(secureStorage),
        WalletDatabaseComponent(databasePathManager),
        CashuRequestsComponent(cashuRequestStore),
        WalletStoreComponent(walletStore),
        P2PKKeysComponent(p2pkKeyStore),
        SettingsComponent(settingsManager),
        NostrIdentityComponent(nostrService, secureStorage),
        NpcComponent(npcService),
        NostrMintBackupComponent(nostrMintBackupService),
        CashuRequestListenerComponent(cashuRequestListener),
        MintLogosComponent,
    ),
)

/** Every store the app writes that deleting or replacing the wallet leaves alone. */
internal val deviceScopedStores: List<DeviceScopedStore> = listOf(
    deviceScoped(
        "device-scoped setting",
        setting(StorageKeys.settingsUseBitcoinSymbol),
        setting(StorageKeys.settingsShowFiatBalance),
        setting(StorageKeys.settingsBitcoinPriceCurrency),
        setting(StorageKeys.settingsAmountDisplayPrimary),
        setting(StorageKeys.settingsHomeBalancePrimary),
        setting(StorageKeys.settingsHomeBalanceUnit),
        setting(StorageKeys.settingsHideBalances),
        setting(StorageKeys.settingsAppLockEnabled),
        setting(StorageKeys.settingsSentryEnabled),
        setting(StorageKeys.settingsShowP2PKButtonInDrawer),
        setting(StorageKeys.settingsCheckSentTokens),
        setting(StorageKeys.settingsCheckIncomingInvoices),
        setting(StorageKeys.settingsPeriodicallyCheckIncomingInvoices),
        setting(StorageKeys.settingsUseWebsockets),
        setting(StorageKeys.settingsCheckPendingOnStartup),
        setting(StorageKeys.settingsNostrRelays),
        setting(StorageKeys.priceEnabled),
        setting(StorageKeys.priceCurrencyCode),
        setting(StorageKeys.settingsSendPrivacyPreference),
        setting(StorageKeys.settingsReceivePrivacyPreference),
        setting(StorageKeys.settingsOnchainSavingsEnabled),
        setting(StorageKeys.settingsOnchainNetworkOverride),
        PersistentStore.keyPrefix(SETTINGS_FILE, StorageKeys.settingsOnchainServerPrefix),
        PersistentStore.preferenceFile("contactless_spend_policy"),
    ),
    deviceScoped(
        "device-scoped cache",
        PersistentStore.keyPrefix(SETTINGS_FILE, StorageKeys.priceCachedBTC),
    ),
    deviceScoped(
        "device-scoped",
        PersistentStore.preferenceFile("cashu_bitchat_prefs"),
        PersistentStore.file("bitchat_remembered_peers.json"),
        PersistentStore.derivedFile(".tmp"),
        PersistentStore.preferenceFile("sensitive_clipboard"),
    ),
    deviceScoped(
        "encrypts every secret the app keeps",
        PersistentStore.keystoreKey("cashu_wallet_secure_storage"),
    ),
    deviceScoped(
        "the replacement journal itself",
        PersistentStore.secret(DurableWalletReplacement.KEY),
        PersistentStore.derivedFile(".replacement-backup-v1"),
    ),
).flatten()

private const val WALLET_FILE = "wallet_store"
private const val SETTINGS_FILE = "settings_store"
private const val NPC_FILE = "npc_store"

private fun deviceScoped(reason: String, vararg stores: PersistentStore) = stores.map { DeviceScopedStore(it, reason) }

private fun setting(key: String) = PersistentStore.key(SETTINGS_FILE, key)

private class WalletRepositoryComponent(private val close: suspend () -> Unit) : WalletScopedComponent {
    override suspend fun pause(boundary: WalletBoundary) = close()
}

/**
 * The on-chain rail's wallet (docs/product/onchain-wallet.md §3). Its database
 * is in the wallet's directory, so [WalletDatabaseComponent] deletes or moves
 * it with the rest; its wallet-scoped settings are in [SettingsComponent].
 * Closed before the repository, so its files are not in use when they go.
 */
private class OnchainRailComponent(
    private val close: suspend () -> Unit,
    private val reopen: suspend () -> Unit,
) : WalletScopedComponent {
    override suspend fun pause(boundary: WalletBoundary) = close()
    override suspend fun unpause() = reopen()
}

private class NwcComponent(private val nwcManager: NwcManager) : WalletScopedComponent {
    // Its other settings are in the settings store.
    override val stores = listOf(PersistentStore.secret(StorageKeys.secureNwcConnectionUri))

    override suspend fun pause(boundary: WalletBoundary) = nwcManager.stop()
    override suspend fun delete() = nwcManager.resetForWalletBoundary()
    override fun snapshot(draft: WalletReplacementDraft) {
        draft.nwc = nwcManager.snapshotWalletScopedData()
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) = nwcManager.resetForWalletBoundary()
    override suspend fun restoreService(snapshot: WalletReplacementSnapshot) =
        nwcManager.restoreWalletScopedData(snapshot.nwc)
    override suspend fun resume(startNwc: Boolean, startListener: Boolean) {
        if (startNwc) nwcManager.startIfEnabled()
    }
}

private class WalletJobsComponent(private val stop: suspend () -> Unit) : WalletScopedComponent {
    override suspend fun pause(boundary: WalletBoundary) {
        if (boundary == WalletBoundary.Replace) stop()
    }
}

/** Installing the next wallet overwrites the seed, so replacing has nothing to clear. */
private class SeedComponent(private val secureStorage: SecureStorage) : WalletScopedComponent {
    override val stores = listOf(PersistentStore.secret(StorageKeys.secureWalletMnemonic))

    override suspend fun delete() {
        secureStorage.delete(StorageKeys.secureWalletMnemonic)
        secureStorage.delete(StorageKeys.secureNostrPrivateKey)
    }
    override suspend fun restoreStorage(snapshot: WalletReplacementSnapshot) {
        if (snapshot.mnemonic == null) secureStorage.delete(StorageKeys.secureWalletMnemonic)
        else secureStorage.saveString(StorageKeys.secureWalletMnemonic, snapshot.mnemonic)
    }
}

/** While replacing, [DurableWalletReplacement] moves these files. */
private class WalletDatabaseComponent(
    private val databasePathManager: WalletDatabasePathManager,
) : WalletScopedComponent {
    // The last two stay next to the database, in the directory that is deleted.
    override val stores = databasePathManager.replacementBoundaryFiles().map { PersistentStore.file(it.name) } +
        listOf("-wal", "-shm", "-journal").map(PersistentStore::derivedFile) +
        listOf(".corrupt.", ".move-displaced.").map(PersistentStore::derivedFilePrefix)

    override suspend fun delete() = databasePathManager.removeWalletDatabaseFiles()
}

/** Kept in the wallet store. */
private class CashuRequestsComponent(private val cashuRequestStore: CashuRequestStore) : WalletScopedComponent {
    override suspend fun delete() = cashuRequestStore.resetForWalletBoundary()
    override suspend fun clearBeforeInstall(restoring: Boolean) = cashuRequestStore.resetForWalletBoundary()
    override suspend fun reload() = cashuRequestStore.reload()
}

private class WalletStoreComponent(private val walletStore: WalletStore) : WalletScopedComponent {
    override val stores = StorageKeys.walletBoundaryKeys.map { PersistentStore.key(WALLET_FILE, it) } +
        PersistentStore.keyPrefix(WALLET_FILE, StorageKeys.walletDataPrefix)

    override suspend fun delete() {
        walletStore.removeAllWalletData()
        walletStore.awaitSaved()
    }
    override fun snapshot(draft: WalletReplacementDraft) {
        draft.wallet = walletStore.snapshotWalletScopedData()
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) = delete()
    override suspend fun restoreStorage(snapshot: WalletReplacementSnapshot) {
        walletStore.restoreWalletScopedData(snapshot.wallet)
        walletStore.awaitSaved()
    }
}

/** What a screen shows of the keys is in the settings store, whose snapshot puts it back. */
private class P2PKKeysComponent(private val keyStore: P2PKKeyStore) : WalletScopedComponent {
    override val stores = SettingsStore.p2pkDataKeys.map(::setting) + PersistentStore.secretPrefix("settings.p2pk.")

    override suspend fun delete() = withContext(Dispatchers.IO) { keyStore.resetForWalletBoundary() }
    override fun snapshot(draft: WalletReplacementDraft) {
        draft.p2pkKeys = keyStore.storedKeys
        draft.pendingP2PKDeletionIds = keyStore.pendingDeletionIds
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) =
        withContext(Dispatchers.IO) { keyStore.clearMetadata() }
    override suspend fun reload() = withContext(Dispatchers.IO) { keyStore.reload() }
    override suspend fun discard(snapshot: WalletReplacementSnapshot) = withContext(Dispatchers.IO) {
        keyStore.deleteSecrets(snapshot.settings.p2pkKeys, snapshot.settings.pendingP2PKDeletionIds)
    }
}

private class SettingsComponent(private val settingsManager: SettingsManager) : WalletScopedComponent {
    override val stores = (SettingsStore.walletScopedKeys - SettingsStore.p2pkDataKeys).map(::setting) +
        PersistentStore.keyPrefix(SETTINGS_FILE, StorageKeys.nwcDataPrefix)

    override suspend fun delete() {
        settingsManager.resetWalletScopedData()
        settingsManager.awaitSaved()
    }
    override fun snapshot(draft: WalletReplacementDraft) {
        draft.settings = settingsManager.snapshotWalletScopedData()
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) {
        settingsManager.prepareForWalletReplacement()
        settingsManager.walletRestoreIncomplete = restoring
        settingsManager.awaitSaved()
    }
    override suspend fun restoreStorage(snapshot: WalletReplacementSnapshot) {
        settingsManager.restoreWalletScopedData(snapshot.settings.preferences)
        settingsManager.awaitSaved()
    }
}

/** On delete, the imported signer key goes together with the seed. */
private class NostrIdentityComponent(
    private val nostrService: NostrService,
    private val secureStorage: SecureStorage,
) : WalletScopedComponent {
    override val stores = listOf(PersistentStore.secret(StorageKeys.secureNostrPrivateKey))

    override fun snapshot(draft: WalletReplacementDraft) {
        draft.nostrPrivateKey = secureStorage.loadString(StorageKeys.secureNostrPrivateKey)
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) =
        nostrService.resetForWalletBoundary(deleteStoredKey = false)
    override suspend fun discard(snapshot: WalletReplacementSnapshot) {
        // Cleanup may be retried on a later launch. Do not delete a new
        // imported key the user saved after this replacement committed.
        if (snapshot.nostrPrivateKey != null &&
            secureStorage.loadString(StorageKeys.secureNostrPrivateKey) == snapshot.nostrPrivateKey
        ) secureStorage.delete(StorageKeys.secureNostrPrivateKey)
    }
}

private class NpcComponent(private val npcService: NPCService) : WalletScopedComponent {
    override val stores = NPCService.walletScopedKeys.map { PersistentStore.key(NPC_FILE, it) }

    override suspend fun pause(boundary: WalletBoundary) {
        if (boundary == WalletBoundary.Replace) npcService.pauseForWalletBoundary()
    }
    override suspend fun delete() = npcService.resetForWalletBoundary()
    override fun snapshot(draft: WalletReplacementDraft) {
        draft.npc = npcService.snapshotWalletScopedData()
    }
    override suspend fun clearBeforeInstall(restoring: Boolean) = npcService.resetForWalletBoundary()
    override suspend fun restoreService(snapshot: WalletReplacementSnapshot) =
        npcService.restoreWalletScopedData(snapshot.npc)
    override suspend fun unpause() = npcService.reloadStoredSettings()
}

/** Kept in the settings store. */
private class NostrMintBackupComponent(private val service: NostrMintBackupService) : WalletScopedComponent {
    override suspend fun delete() = service.resetForWalletBoundary()
    override suspend fun clearAfterInstall() = service.resetForWalletBoundary()
    override suspend fun reload() = service.reloadStoredState()
}

/** Kept in the wallet store. Its reset also ends [pause], so replacing leaves it to [resume]. */
private class CashuRequestListenerComponent(private val listener: CashuRequestListener?) : WalletScopedComponent {
    override suspend fun pause(boundary: WalletBoundary) {
        listener?.pauseForWalletBoundary()
    }
    override suspend fun delete() {
        listener?.resetForWalletBoundary(restart = false)
    }
    override suspend fun resume(startNwc: Boolean, startListener: Boolean) {
        listener?.resetForWalletBoundary(restart = startListener)
    }
}

/** In memory only, and the same for every wallet that uses a mint. */
private object MintLogosComponent : WalletScopedComponent {
    override suspend fun delete() = MintLogoBitmapCache.clear()
}
