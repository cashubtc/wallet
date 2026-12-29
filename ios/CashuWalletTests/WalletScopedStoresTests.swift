import XCTest
@testable import CashuWallet

/// Every store the app writes belongs to the wallet or to the device, and says
/// which. The stores are read from the sources, so a new one fails here until a
/// component in `WalletScopedComponents.swift` claims it, or it is listed there
/// in `deviceScopedStores`.
@MainActor
final class WalletScopedStoresTests: XCTestCase {
    private static var scanned: PersistentStoreScanner?

    private var walletScoped: [PersistentStore] { WalletManager().walletScopedRegistry.components.flatMap(\.stores) }
    private var deviceScoped: [PersistentStore] { deviceScopedStores.map(\.store) }

    private func scanner() throws -> PersistentStoreScanner {
        if let scanned = Self.scanned { return scanned }
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()   // CashuWalletTests
            .deletingLastPathComponent()   // ios
            .appendingPathComponent("CashuWallet")
            .resolvingSymlinksInPath()
        try XCTSkipUnless(
            FileManager.default.fileExists(atPath: root.path),
            "Source tree not readable from the test host — source-scanning guards skipped"
        )
        let paths = try XCTUnwrap(FileManager.default.enumerator(atPath: root.path)).compactMap { $0 as? String }
        var sources: [String: String] = [:]
        for path in paths where path.hasSuffix(".swift") {
            sources[path] = try String(contentsOf: root.appendingPathComponent(path), encoding: .utf8)
        }
        let scanner = PersistentStoreScanner(sources: sources)
        Self.scanned = scanner
        return scanner
    }

    private func unclaimed(_ found: Set<PersistentStore>) -> Set<PersistentStore> {
        let claims = walletScoped + deviceScoped
        return found.filter { store in !claims.contains { $0.covers(store) } }
    }

    func testEveryStoreTheAppWritesIsWalletScopedOrDeviceScoped() throws {
        let scanner = try scanner()
        XCTAssertEqual(scanner.problems, [], "Teach PersistentStoreScanner about these")
        XCTAssertEqual(unclaimed(scanner.stores), [], "Neither registered nor device-scoped")
    }

    func testNoStoreIsBothWalletScopedAndDeviceScoped() {
        let walletScoped = walletScoped
        XCTAssertEqual(deviceScoped.filter { device in
            walletScoped.contains { $0.covers(device) || device.covers($0) }
        }, [])
    }

    func testEveryDeviceScopedStoreIsStillWritten() throws {
        let written = try scanner().stores
        XCTAssertEqual(deviceScoped.filter { device in !written.contains { device.covers($0) } }, [])
    }

    /// The replacement journal records defaults by these names and prefixes. One
    /// that it missed would not come back when a replacement is rolled back.
    func testTheReplacementJournalCoversEveryWalletScopedDefault() throws {
        let walletScoped = walletScoped
        let journal = StorageKeys.walletBoundaryKeys.map(PersistentStore.defaultsKey)
            + [.defaultsPrefix(StorageKeys.walletDataPrefix), .defaultsPrefix(StorageKeys.npcDataPrefix)]
        let written = try scanner().stores.filter { store in
            store.kind == .defaultsKey && walletScoped.contains { $0.covers(store) }
        }
        XCTAssertEqual(written.filter { store in !journal.contains { $0.covers(store) } }, [])
        XCTAssertEqual(journal.filter { store in !walletScoped.contains { $0.covers(store) } }, [])
    }

    func testTheScanSeesTheStoresOfEveryKind() throws {
        let expected: Set<PersistentStore> = [
            .defaultsKey("wallet.mints"),
            .defaultsKey("nwc.connectionUri"),
            .defaultsKey("homeBalanceUnit"),
            .defaultsPrefix("price.cachedBTC."),
            .secret("wallet_mnemonic"),
            .secretPrefix("settings.p2pk."),
            .cloudKey("cashu.icloud.mintURLs"),
            .file("cashu-swift"),
            .derivedFile(".replacement-backup-v1"),
            .derivedFile("-wal"),
            .file("cashu_wallet.db"),
            .file("MintLogos"),
        ]
        XCTAssertEqual(expected.subtracting(try scanner().stores), [])
    }

    func testANewStoreOfAnyKindIsUnclaimed() {
        let snippets: [(code: String, store: PersistentStore)] = [
            (#"func save() { UserDefaults.standard.set(1, forKey: "new.key") }"#, .defaultsKey("new.key")),
            (#"func save(id: String) { UserDefaults.standard.set(1, forKey: "new.\(id)") }"#, .defaultsPrefix("new.")),
            (#"@AppStorage("new.key") var new = 1"#, .defaultsKey("new.key")),
            (#"func save() { NSUbiquitousKeyValueStore.default.set(1, forKey: "new.key") }"#, .cloudKey("new.key")),
            (#"func save() throws { try storage.saveSecret("", forKey: "new_secret") }"#, .secret("new_secret")),
            (
                """
                func save() {
                    let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
                    let file = caches.appendingPathComponent("new.json")
                }
                """,
                .file("new.json")
            ),
            (#"func save(url: URL) { let new = url.deletingLastPathComponent().appendingPathComponent("new.json") }"#, .file("new.json")),
            (
                #"func save(url: URL) { let new = url.deletingLastPathComponent().appendingPathComponent("\(url.lastPathComponent).new.\(UUID())") }"#,
                .derivedFilePrefix(".new.")
            ),
            (#"func save(url: URL) { let new = URL(fileURLWithPath: url.path + ".new") }"#, .derivedFile(".new")),
            (#"func save(url: URL) { let new = [".new"].map { URL(fileURLWithPath: url.path + $0) } }"#, .derivedFile(".new")),
            (
                """
                func save(url: URL) {
                    for suffix in [".new"] {
                        let new = URL(fileURLWithPath: url.path + suffix)
                    }
                }
                """,
                .derivedFile(".new")
            ),
        ]
        for snippet in snippets {
            let found = PersistentStoreScanner(sources: ["New.swift": "struct New { \(snippet.code) }"])
            XCTAssertEqual(found.problems, [])
            XCTAssertEqual(unclaimed(found.stores), [snippet.store])
        }
    }

    func testANewKeyInAKnownStoreIsUnclaimed() {
        let found = PersistentStoreScanner(sources: [
            "SettingsStore.swift": #"""
            final class SettingsStore {
                // set(1, forKey: "commented.out")
                var direct: Int { get { value(StorageKeys.direct) } set { set(newValue, forKey: StorageKeys.direct) } }
                var optional: Int? { get { nil } set { setOptional(newValue, forKey: StorageKeys.Nested.optional) } }
                func local(id: String) { let key = StorageKeys.perID(id); set(1, forKey: key) }
                @Setting(StorageKeys.declared, legacy: "never.written") var declared = 1
                @Setting(StorageKeys.Nested.declared) var nestedDeclared: Int?
                private func set<T: Codable>(_ value: T, forKey key: String) { storage.saveValue(value, forKey: key) }
                private func setOptional<T: Codable>(_ value: T?, forKey key: String) { storage.saveOptionalValue(value, forKey: key) }
            }
            """#,
            "Storage.swift": #"""
            @propertyWrapper
            struct Setting<Value> {
                init(wrappedValue: Value, _ key: String, legacy: String? = nil) where Value: Codable {
                    write = { $0.saveValue($1, forKey: key) }
                }
                init<Wrapped: Codable>(_ key: String, legacy: String? = nil) where Value == Wrapped? {
                    write = { $0.saveOptionalValue($1, forKey: key) }
                }
            }
            enum StorageKeys {
                static let direct = "settings.direct"
                static let declared = "settings.declared"
                enum Nested {
                    static let optional = "settings.optional"
                    static let declared = "settings.nestedDeclared"
                }
                static func perID(_ id: String) -> String {
                    "\(direct).\(id.lowercased())"
                }
            }
            extension StorageProtocol {
                func saveValue<T: Codable>(_ value: T, forKey key: String) { try? set(value, forKey: key) }
                func saveOptionalValue<T: Codable>(_ value: T?, forKey key: String) { try? set(value, forKey: key) }
            }
            """#,
        ])
        XCTAssertEqual(found.problems, [])
        XCTAssertEqual(unclaimed(found.stores), [
            .defaultsKey("settings.direct"),
            .defaultsKey("settings.optional"),
            .defaultsKey("settings.declared"),
            .defaultsKey("settings.nestedDeclared"),
            .defaultsPrefix("settings.direct."),
        ])
    }

    func testTheScanReportsWhatItCannotName() {
        for code in [
            "func save(names: [String]) { UserDefaults.standard.set(1, forKey: names[0]) }",
            #"let new = UserDefaults(suiteName: "new")"#,
            #"let new = URL.documentsDirectory.appendingPathComponent("new.json")"#,
            "func save(query: CFDictionary) { SecItemAdd(query, nil) }",
            #"func save() { UserDefaults.standard.setValue(1, forKey: "new") }"#,
            #"func save() { Files.shared.directory.appendingPathComponent("new.json") }"#,
            "func save(path: String) { let new = URL(fileURLWithPath: path) }",
            "let new = FileManager.default.temporaryDirectory",
        ] {
            XCTAssertFalse(PersistentStoreScanner(sources: ["New.swift": "struct New { \(code) }"]).problems.isEmpty, code)
        }
        let keychain = ["KeychainService.swift": "class KeychainService { func saveOther(query: CFDictionary) { SecItemAdd(query, nil) } }"]
        XCTAssertFalse(PersistentStoreScanner(sources: keychain).problems.isEmpty)
    }
}
