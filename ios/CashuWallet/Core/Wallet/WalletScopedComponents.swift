import Foundation

/// Everything that belongs to the current wallet, in the order it is reset.
/// State that should go away with a wallet is registered here, by a component of
/// its own or in the `stores` of one below; anything else the app keeps is
/// listed in `deviceScopedStores`. `WalletScopedStoresTests` fails for a store
/// in neither.
///
/// The order is part of the contract: nothing past the seed runs if the seed
/// cannot be deleted, and nothing past the database if its files cannot be.
@MainActor
func walletScopedRegistry(
    keychainService: KeychainService,
    databaseFileNames: [String],
    removeDatabaseFiles: @escaping () throws -> Void,
    walletStore: WalletStore,
    setRestoreIncomplete: @escaping (Bool) -> Void,
    resumeCashuRequestListener: @escaping () -> Void
) -> WalletScopedRegistry {
    WalletScopedRegistry(components: [
        CashuRequestListenerComponent(resumeListener: resumeCashuRequestListener),
        SeedComponent(keychainService: keychainService),
        WalletDatabaseComponent(fileNames: databaseFileNames, remove: removeDatabaseFiles),
        WalletStoreComponent(walletStore: walletStore),
        P2PKKeysComponent(),
        SettingsComponent(),
        RestoreMarkerComponent(setIncomplete: setRestoreIncomplete),
        NostrIdentityComponent(),
        NPCComponent(),
        NWCComponent(),
        CashuRequestsComponent(),
        MintLogosComponent(),
        OnchainWalletComponent(),
    ])
}

/// Every store the app writes that deleting or replacing the wallet leaves alone.
let deviceScopedStores: [DeviceScopedStore] = [
    deviceScoped("device-scoped setting", [
        .defaultsKey(StorageKeys.useBitcoinSymbol),
        .defaultsKey(StorageKeys.showFiatBalance),
        .defaultsKey(StorageKeys.bitcoinPriceCurrency),
        .defaultsKey(StorageKeys.amountDisplayPrimary),
        .defaultsKey(StorageKeys.homeBalancePrimary),
        .defaultsKey("homeBalanceUnit"),
        .defaultsKey(StorageKeys.hideBalances),
        .defaultsKey(StorageKeys.appLockEnabled),
        .defaultsKey(StorageKeys.sentryEnabled),
        .defaultsKey(StorageKeys.checkSentTokens),
        .defaultsKey(StorageKeys.checkIncomingInvoices),
        .defaultsKey(StorageKeys.periodicallyCheckIncomingInvoices),
        .defaultsKey(StorageKeys.useWebsockets),
        .defaultsKey(StorageKeys.nostrRelays),
        .defaultsKey(StorageKeys.priceEnabled),
        .defaultsKey(StorageKeys.priceCurrencyCode),
        .defaultsKey("cashu.contactless.spendPolicy.v1"),
        // The Private switch's remembered position, per direction.
        .defaultsKey(StorageKeys.sendPrivacyPreference),
        .defaultsKey(StorageKeys.receivePrivacyPreference),
        // Settings → Savings: the switch, the chain servers and the network.
        .defaultsKey(OnchainRailSettings.Keys.savingsEnabled),
        .defaultsKey(OnchainRailSettings.Keys.servers),
        .defaultsKey(OnchainRailSettings.Keys.networkOverride),
    ]),
    deviceScoped("device-scoped cache", [
        .defaultsPrefix(StorageKeys.cachedBTCPrice),
        .defaultsKey("mintQuoteCreatedAt.v1"),
        .file("cdk.log"),
    ]),
    deviceScoped("device-scoped", [
        .defaultsKey("cashu_bitchat_local_nickname"),
        .file("bitchat_remembered_peers.json"),
    ]),
    // A backup outlives the wallet on this device: Restore Wallet offers it.
    deviceScoped("iCloud backup", [
        .defaultsKey("cashu.local.icloudBackupEnabled"),
        .cloudKey("cashu.icloud.mintURLs"),
        .cloudKey("cashu.icloud.backupTimestamp"),
        .secret("wallet_mnemonic_icloud"),
    ]),
    deviceScoped("the replacement journal itself", [
        .secret(DurableWalletReplacement.key),
        .derivedFile(".replacement-backup-v1"),
    ]),
    deviceScoped("removed by the check that creates it", [
        .filePrefix("cashu-swift.restore."),
    ]),
].flatMap { $0 }

private func deviceScoped(_ reason: String, _ stores: [PersistentStore]) -> [DeviceScopedStore] {
    stores.map { DeviceScopedStore(store: $0, reason: reason) }
}

/// Its list of processed payments is in the wallet store, and goes when it pauses.
private struct CashuRequestListenerComponent: WalletScopedComponent {
    let resumeListener: () -> Void

    func pause() async { await CashuRequestListener.shared.resetForWalletBoundary() }
    func resume() async { resumeListener() }
}

/// Installing the next wallet overwrites the seed, so replacing has nothing to clear.
private struct SeedComponent: WalletScopedComponent {
    let keychainService: KeychainService

    /// The marker says whether launch may activate a stored seed.
    let stores: [PersistentStore] = [
        .secret(StorageKeys.Secure.mnemonic),
        .defaultsKey(StorageKeys.onboardingCompleted),
    ]

    func delete(holding lease: borrowing WalletLease) throws {
        try keychainService.deleteMnemonic()
        try? keychainService.deleteNostrPrivateKey()
        OnboardingCompletionState.clear()
    }
}

/// While replacing, `DurableWalletReplacement` moves these files.
private struct WalletDatabaseComponent: WalletScopedComponent {
    let fileNames: [String]
    let remove: () throws -> Void

    /// The last two stay next to the database, in the directory that is deleted.
    var stores: [PersistentStore] {
        fileNames.map(PersistentStore.file)
            + ["-wal", "-shm", "-journal"].map(PersistentStore.derivedFile)
            + [".corrupt.", ".move-displaced."].map(PersistentStore.derivedFilePrefix)
    }

    func delete(holding lease: borrowing WalletLease) throws { try remove() }
}

private struct WalletStoreComponent: WalletScopedComponent {
    let walletStore: WalletStore

    let stores = (StorageKeys.walletDataKeys + StorageKeys.walletDataLegacyKeys).map(PersistentStore.defaultsKey)
        + [.defaultsPrefix(StorageKeys.walletDataPrefix)]

    func delete(holding lease: borrowing WalletLease) throws { walletStore.removeAllWalletData() }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        walletStore.removeAllWalletData()
    }
}

/// Before the next wallet is installed only what is said about the keys goes;
/// their secrets stay until its own keys are in place.
private struct P2PKKeysComponent: WalletScopedComponent {
    let stores = StorageKeys.p2pkDataKeys.map(PersistentStore.defaultsKey) + [.secretPrefix("settings.p2pk.")]

    func delete(holding lease: borrowing WalletLease) throws { P2PKKeyStore.shared.resetForWalletBoundary() }
    var secretsToJournal: [String] { P2PKKeyStore.shared.walletReplacementSecretKeys }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        SettingsStore.shared.clearP2PKData()
    }
    func clearAfterInstall(holding lease: borrowing WalletLease) { P2PKKeyStore.shared.resetForWalletBoundary() }
    func reload() { P2PKKeyStore.shared.reloadWalletScopedData() }
}

/// `SettingsManager.resetWalletScopedData` resets the Nostr identity, npub.cash
/// and the Nostr mint backup too, before it clears its preferences.
/// While replacing, the first two belong to the next wallet by then.
private struct SettingsComponent: WalletScopedComponent {
    let stores = (StorageKeys.walletScopedSettingsKeys + StorageKeys.walletScopedSettingsLegacyKeys)
        .map(PersistentStore.defaultsKey)
        + [
            .defaultsPrefix(StorageKeys.npcDataPrefix),
            .defaultsPrefix(StorageKeys.nwcDataPrefix),
        ]

    func delete(holding lease: borrowing WalletLease) throws { SettingsManager.shared.resetWalletScopedData() }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        SettingsStore.shared.clearWalletScopedData()
    }
    func clearAfterInstall(holding lease: borrowing WalletLease) {
        SettingsManager.shared.resetWalletScopedData(resetRuntimeServices: false)
    }
    func reload() { SettingsManager.shared.reloadWalletScopedData() }
}

/// Written by replacing only.
private struct RestoreMarkerComponent: WalletScopedComponent {
    let setIncomplete: (Bool) -> Void

    let stores: [PersistentStore] = [.defaultsKey(ICloudRestoreState.incompleteKey)]

    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        // Applies to manual seed restores as well as iCloud restores, before
        // any operation can publish an empty/partial replacement backup.
        setIncomplete(restoring)
    }
}

/// On delete, the imported signer key goes together with the seed.
private struct NostrIdentityComponent: WalletScopedComponent {
    let stores: [PersistentStore] = [.secret(StorageKeys.Secure.nostrPrivateKey)]
    let secretsToJournal = [StorageKeys.Secure.nostrPrivateKey]

    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        NostrService.shared.resetForWalletBoundary(deleteStoredKey: false)
    }
}

/// Kept in the settings store.
private struct NPCComponent: WalletScopedComponent {
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        NPCService.shared.resetForWalletBoundary()
    }
    func reload() { NPCService.shared.reloadWalletScopedData() }
}

/// Kept in the settings store.
private struct NWCComponent: WalletScopedComponent {
    func pause() async { await NWCManager.shared.stop() }
    func delete(holding lease: borrowing WalletLease) throws { NWCManager.shared.resetForWalletBoundary() }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        NWCManager.shared.resetForWalletBoundary()
    }
    func reload() { NWCManager.shared.reloadWalletScopedData() }
    func resume() async { await NWCManager.shared.startIfEnabled() }
}

/// Kept in the wallet store.
private struct CashuRequestsComponent: WalletScopedComponent {
    func delete(holding lease: borrowing WalletLease) throws { CashuRequestStore.shared.resetForWalletBoundary() }
    func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) {
        CashuRequestStore.shared.resetForWalletBoundary()
    }
    func reload() { CashuRequestStore.shared.reloadFromDefaults() }
}

/// The same for every wallet that uses a mint, so replacing keeps them.
private struct MintLogosComponent: WalletScopedComponent {
    let stores: [PersistentStore] = [.file("MintLogos")]

    func delete(holding lease: borrowing WalletLease) throws { MintLogoCache.shared.clear() }
}

/// The on-chain (Savings) wallet's databases. They hold only public
/// descriptors and chain data, rebuilt from the seed by a full scan; its
/// markers are wallet data (`wallet.onchain.`). `WalletManager` closes and
/// deletes them through its `walletBoundaryParticipant`: on delete, and on
/// replace only once the next wallet is committed, so a rollback keeps any
/// signed transaction that may already be out.
private struct OnchainWalletComponent: WalletScopedComponent {
    let stores: [PersistentStore] = [.file(OnchainWalletStorage.directoryName)]
}
