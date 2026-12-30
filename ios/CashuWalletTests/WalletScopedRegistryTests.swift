import XCTest
@testable import CashuWallet

/// What deleting and replacing a wallet do to every registered and every
/// device-scoped store. Run in a fresh test simulator: these tests never touch
/// an existing wallet.
@MainActor
final class WalletScopedRegistryTests: XCTestCase {
    private let phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    private let otherPhrase = "legal winner thank year wave sausage worth useful legal winner thank yellow"
    private let keychain = KeychainService()
    private var manager: WalletManager!
    private var stores: Stores!
    private var walletScoped: [PersistentStore] = []
    private let deviceScoped = deviceScopedStores.map(\.store)

    /// These hold the wallet itself while a wallet is installed.
    private let seed = PersistentStore.secret(StorageKeys.Secure.mnemonic)
    private let database = PersistentStore.file("cashu-swift")
    private let onboardingMarker = PersistentStore.defaultsKey(StorageKeys.onboardingCompleted)
    private let restoreMarker = PersistentStore.defaultsKey(ICloudRestoreState.incompleteKey)
    private let mintLogos = PersistentStore.file("MintLogos")
    /// Savings' databases sit outside the replacement journal: `WalletManager`
    /// deletes them only once the next wallet is committed.
    private let onchainDatabases = PersistentStore.file(OnchainWalletStorage.directoryName)

    override func setUp() async throws {
        manager = WalletManager()
        guard try keychain.loadMnemonic() == nil else {
            throw XCTSkip("This integration test requires an empty test wallet container.")
        }
        walletScoped = manager.walletScopedRegistry.components.flatMap(\.stores).filter { $0.kind != .derivedFile }
        stores = Stores(keychain: keychain)
        stores.remember(deviceScoped)
        try await manager.initializeRestoredWallet(mnemonic: phrase)
        // `completeRestore()` would start the payment services too.
        try replacement.finishRestore()
        try replacement.recover { _ in XCTFail("The restored wallet is committed") }
    }

    private var replacement: DurableWalletReplacement {
        DurableWalletReplacement(
            storage: keychain,
            urls: walletScoped.filter { $0.kind == .file && ![mintLogos, onchainDatabases].contains($0) }.map(Stores.url)
        )
    }

    override func tearDown() async throws {
        guard let stores else { return }
        try await manager.deleteWallet()
        for store in walletScoped { stores.write(nil, to: store) }
        stores.putBackRemembered()
        self.stores = nil
    }

    /// Puts a value in every store, next to the installed wallet. Those a service
    /// loads and writes back get one it can read.
    private func fill() throws {
        for store in walletScoped + deviceScoped where ![seed, database, onboardingMarker].contains(store) {
            stores.write("before", to: store)
        }
        SettingsStore.shared.enablePaymentRequests = false
        SettingsStore.shared.nostrSignerType = NostrSignerType.seed.rawValue
        SettingsStore.shared.p2pkKeys = [Stores.key]
        try keychain.saveSecret(Stores.key.privateKey, forKey: Stores.concreteName(.secretPrefix("settings.p2pk.")))
        SettingsStore.shared.npcAutomaticClaim = false
        SettingsStore.shared.npcSelectedMint = Stores.mint.url
        SettingsStore.shared.npcLastCheck = Date(timeIntervalSince1970: 1)
        SettingsStore.shared.nwcSelectedMint = Stores.mint.url
        SettingsStore.shared.nwcConnectionUri = "before"
        manager.walletStore.saveMints([Stores.mint])
        manager.walletStore.activeMintURL = Stores.mint.url
        P2PKKeyStore.shared.reloadWalletScopedData()
        SettingsManager.shared.reloadWalletScopedData()
        NPCService.shared.reloadWalletScopedData()
        NWCManager.shared.reloadWalletScopedData()
        XCTAssertEqual(P2PKKeyStore.shared.p2pkKeys, [Stores.key])
        XCTAssertEqual(Set(stores.values(walletScoped).keys), Set(walletScoped))
        XCTAssertEqual(Set(stores.values(deviceScoped).keys), Set(deviceScoped.filter(Stores.isReadable)))
    }

    func testDeletingClearsEveryWalletScopedStoreAndNoOther() async throws {
        try fill()
        let device = stores.values(deviceScoped)

        try await manager.deleteWallet()

        XCTAssertEqual(Set(stores.values(walletScoped).keys), [restoreMarker])
        XCTAssertEqual(stores.values(deviceScoped), device)
    }

    func testReplacingLeavesOnlyTheNextWallet() async throws {
        try fill()
        let device = stores.values(deviceScoped)

        try await manager.initializeRestoredWallet(mnemonic: otherPhrase)

        let left = stores.values(walletScoped)
        XCTAssertEqual(Set(left.keys), [seed, database, onboardingMarker, restoreMarker, mintLogos])
        XCTAssertEqual(left[seed], otherPhrase)
        XCTAssertEqual(left[onboardingMarker], "0")
        XCTAssertEqual(left[restoreMarker], "1")
        XCTAssertEqual(stores.values(deviceScoped), device)
    }

    /// A relaunch after the app stopped halfway through replacing the wallet.
    func testRollingBackPutsEveryWalletScopedStoreBack() async throws {
        try fill()
        // The journal records the NWC settings by name.
        let recorded = walletScoped.filter { $0 != .defaultsPrefix(StorageKeys.nwcDataPrefix) } + deviceScoped
        let before = stores.values(recorded)

        // Closes the database that the journal moves.
        manager = WalletManager()
        let registry = manager.walletScopedRegistry
        try replacement.begin(state: try journalState(secrets: registry.secretsToJournal))
        try await WalletOperationCoordinator().perform(kind: .recovery, priority: .recovery) { lease in
            registry.clearBeforeInstall(restoring: true, holding: lease)
            registry.clearAfterInstall(holding: lease)
        }
        try keychain.saveMnemonic(otherPhrase)
        XCTAssertNotEqual(stores.values(recorded), before)

        manager = WalletManager()
        try await manager.initializeRestoredWallet(mnemonic: phrase)

        let after = stores.values(recorded)
        XCTAssertEqual(recorded.filter { $0 != database && after[$0] != before[$0] }, [])
        XCTAssertNotNil(after[database])
        XCTAssertEqual(P2PKKeyStore.shared.p2pkKeys, [Stores.key])
        XCTAssertEqual(NPCService.shared.selectedMintUrl, Stores.mint.url)
        XCTAssertEqual(NWCManager.shared.selectedMintUrl, Stores.mint.url)
        XCTAssertEqual(NWCManager.shared.connectionUri, "before")
    }

    func testADatabaseThatCannotBeRemovedStopsTheDeletionAfterTheSeed() async throws {
        struct Failure: Error {}
        try fill()
        var before = stores.values(walletScoped + deviceScoped)
        let keychain = keychain
        var seedWhenRemoving: String?
        let registry = walletScopedRegistry(
            keychainService: keychain,
            databaseFileNames: [],
            removeDatabaseFiles: {
                seedWhenRemoving = try keychain.loadMnemonic()
                throw Failure()
            },
            walletStore: manager.walletStore,
            setRestoreIncomplete: { _ in XCTFail("Only replacing sets this") },
            resumeCashuRequestListener: {}
        )

        do {
            try await WalletOperationCoordinator().perform(kind: .recovery, priority: .recovery) { lease in
                seedWhenRemoving = "not removed yet"
                try registry.delete(holding: lease)
            }
            XCTFail("The failure must reach the caller")
        } catch is Failure {}

        XCTAssertNil(seedWhenRemoving)
        for store in [seed, .secret(StorageKeys.Secure.nostrPrivateKey), onboardingMarker] { before[store] = nil }
        XCTAssertEqual(stores.values(walletScoped + deviceScoped), before)
    }

    func testEveryStepRunsInOrderAndStopsAtTheFirstFailure() async throws {
        struct Failure: Error {}
        final class Log { var calls: [String] = [] }
        struct Component: WalletScopedComponent {
            let name: String
            let log: Log
            var fails = false
            func pause() async { log.calls.append("pause \(name)") }
            func delete(holding lease: borrowing WalletLease) throws {
                log.calls.append("delete \(name)")
                if fails { throw Failure() }
            }
            func clearBeforeInstall(restoring: Bool, holding lease: borrowing WalletLease) { log.calls.append("clear \(name)") }
            func reload() { log.calls.append("reload \(name)") }
            func resume() async { log.calls.append("resume \(name)") }
        }
        let log = Log()
        let registry = WalletScopedRegistry(components: [
            Component(name: "a", log: log), Component(name: "b", log: log, fails: true), Component(name: "c", log: log),
        ])

        await registry.pause()
        do {
            try await WalletOperationCoordinator().perform(kind: .recovery, priority: .recovery) { lease in
                registry.clearBeforeInstall(restoring: false, holding: lease)
                registry.reload()
                try registry.delete(holding: lease)
            }
            XCTFail("The failure must reach the caller")
        } catch is Failure {}
        await registry.resume()

        XCTAssertEqual(log.calls, [
            "pause a", "pause b", "pause c",
            "clear a", "clear b", "clear c",
            "reload a", "reload b", "reload c",
            "delete a", "delete b",
            "resume a", "resume b", "resume c",
        ])
    }

    /// The journal's own format, as an interrupted replacement leaves it.
    private func journalState(secrets: [String]) throws -> Data {
        struct State: Encodable {
            let mnemonic: String?
            let defaults: Data
            let secrets: [String: String]
        }
        let defaults = UserDefaults.standard
        let keys = StorageKeys.walletBoundaryKeys + defaults.dictionaryRepresentation().keys.filter {
            $0.hasPrefix(StorageKeys.walletDataPrefix) || $0.hasPrefix(StorageKeys.npcDataPrefix)
        }
        var values: [String: Any] = [:]
        for key in keys { values[key] = defaults.object(forKey: key) }
        var saved: [String: String] = [:]
        for key in secrets { saved[key] = try keychain.loadSecret(forKey: key) }
        return try PropertyListEncoder().encode(State(
            mnemonic: try keychain.loadMnemonic(),
            defaults: try PropertyListSerialization.data(
                fromPropertyList: ["keys": keys, "values": values], format: .binary, options: 0
            ),
            secrets: saved
        ))
    }
}

/// Reads and writes the stores themselves, past the services that own them.
@MainActor
private final class Stores {
    static let key = P2PKKey(
        publicKey: "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
        privateKey: String(repeating: "0", count: 63) + "1",
        used: false,
        usedCount: 0
    )
    static let mint = MintInfo(url: "https://mint.invalid", name: "before", isActive: true, balance: 0)

    private let keychain: KeychainService
    private var remembered: [(store: PersistentStore, value: Any?)] = []

    init(keychain: KeychainService) { self.keychain = keychain }

    /// A name that a registered prefix covers.
    static func concreteName(_ store: PersistentStore) -> String {
        store.isPrefix ? "\(store.name)\(key.id.uuidString).privateKey" : store.name
    }

    static func url(_ store: PersistentStore) -> URL {
        let directory: FileManager.SearchPathDirectory = switch store.name {
        case "MintLogos", "cdk.log": .cachesDirectory
        case let name where name.hasPrefix("cashu_wallet.db"): .documentDirectory
        default: .applicationSupportDirectory
        }
        return FileManager.default.urls(for: directory, in: .userDomainMask)[0].appendingPathComponent(concreteName(store))
    }

    /// A simulator has no iCloud. The journal exists only during a replacement,
    /// and some files are named only at run time.
    static func isReadable(_ store: PersistentStore) -> Bool {
        store.kind != .cloudKey && store.kind != .derivedFile
            && store != .secret(DurableWalletReplacement.key) && store != .file("cdk.log")
    }

    /// Kept as a synchronizable item, which the other reads do not see.
    private static let iCloudSeed = PersistentStore.secret("wallet_mnemonic_icloud")

    func values(_ stores: [PersistentStore]) -> [PersistentStore: String] {
        var values: [PersistentStore: String] = [:]
        for store in stores where Self.isReadable(store) { values[store] = read(store).map { "\($0)" } }
        return values
    }

    func remember(_ stores: [PersistentStore]) {
        remembered = stores.filter(Self.isReadable).map { ($0, read($0)) }
    }

    func putBackRemembered() {
        for (store, value) in remembered { write(value, to: store) }
    }

    private func read(_ store: PersistentStore) -> Any? {
        let name = Self.concreteName(store)
        switch store.kind {
        case .defaultsKey: return UserDefaults.standard.object(forKey: name)
        case .secret where store == Self.iCloudSeed: return try? keychain.loadSynchronizableMnemonic()
        case .secret: return try? keychain.loadSecret(forKey: name)
        case .cloudKey, .derivedFile: return nil
        case .file:
            let path = Self.url(store).path
            // An emptied directory holds nothing.
            if let contents = try? FileManager.default.contentsOfDirectory(atPath: path) {
                return contents.isEmpty ? nil : contents.sorted().joined(separator: " ")
            }
            return try? String(contentsOfFile: path, encoding: .utf8)
        }
    }

    func write(_ value: Any?, to store: PersistentStore) {
        guard Self.isReadable(store) else { return }
        let name = Self.concreteName(store)
        switch store.kind {
        case .defaultsKey: UserDefaults.standard.set(value, forKey: name)
        case .secret where store == Self.iCloudSeed:
            if let value { try? keychain.saveSynchronizableMnemonic("\(value)") } else { try? keychain.deleteSynchronizableMnemonic() }
        case .secret:
            if let value { try? keychain.saveSecret("\(value)", forKey: name) } else { try? keychain.deleteSecret(forKey: name) }
        case .cloudKey, .derivedFile: break
        case .file:
            var url = Self.url(store)
            guard let value else {
                try? FileManager.default.removeItem(at: url)
                return
            }
            if store == .file("MintLogos") {
                try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
                url.appendPathComponent("before")
            }
            // SQLite accepts an empty file as a database.
            let contents = url.pathExtension == "db" ? "" : "\(value)"
            try? Data(contents.utf8).write(to: url)
        }
    }
}
