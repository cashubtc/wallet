import XCTest
@testable import CashuWallet

/// What the settings look like on disk. Installed wallets already hold these
/// keys, values and defaults, so a change here loses somebody's settings.
@MainActor
final class StoredSettingsTests: XCTestCase {
    private struct Pin {
        let key: String
        var legacyKey: String?
        /// What the app reads when nothing is stored.
        let absent: String
        let read: (SettingsStore) -> Any?
        let write: (SettingsStore) -> Void
        /// The bytes that `write` leaves under `key`.
        let stored: String
    }

    private static let relays = #"["wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net"]"#

    private let pins: [Pin] = [
        Pin(key: "settings.useBitcoinSymbol", legacyKey: "useBitcoinSymbol", absent: "true",
            read: { $0.useBitcoinSymbol }, write: { $0.useBitcoinSymbol = false }, stored: "false"),
        Pin(key: "settings.showFiatBalance", legacyKey: "showFiatBalance", absent: "false",
            read: { $0.showFiatBalance }, write: { $0.showFiatBalance = true }, stored: "true"),
        Pin(key: "settings.bitcoinPriceCurrency", legacyKey: "bitcoinPriceCurrency", absent: "USD",
            read: { $0.bitcoinPriceCurrency }, write: { $0.bitcoinPriceCurrency = "EUR" }, stored: #""EUR""#),
        Pin(key: "settings.checkSentTokens", legacyKey: "checkSentTokens", absent: "true",
            read: { $0.checkSentTokens }, write: { $0.checkSentTokens = false }, stored: "false"),
        Pin(key: "settings.useWebsockets", legacyKey: "useWebsockets", absent: "true",
            read: { $0.useWebsockets }, write: { $0.useWebsockets = false }, stored: "false"),
        Pin(key: "settings.showP2PKButtonInDrawer", legacyKey: "showP2PKButtonInDrawer", absent: "false",
            read: { $0.showP2PKButtonInDrawer }, write: { $0.showP2PKButtonInDrawer = true }, stored: "true"),
        Pin(key: "settings.checkIncomingInvoices", legacyKey: "checkIncomingInvoices", absent: "true",
            read: { $0.checkIncomingInvoices }, write: { $0.checkIncomingInvoices = false }, stored: "false"),
        Pin(key: "settings.periodicallyCheckIncomingInvoices", legacyKey: "periodicallyCheckIncomingInvoices", absent: "true",
            read: { $0.periodicallyCheckIncomingInvoices }, write: { $0.periodicallyCheckIncomingInvoices = false }, stored: "false"),
        Pin(key: "settings.enablePaymentRequests", legacyKey: "enablePaymentRequests", absent: "true",
            read: { $0.enablePaymentRequests }, write: { $0.enablePaymentRequests = false }, stored: "false"),
        Pin(key: "settings.receivePaymentRequestsAutomatically", legacyKey: "receivePaymentRequestsAutomatically", absent: "true",
            read: { $0.receivePaymentRequestsAutomatically }, write: { $0.receivePaymentRequestsAutomatically = false }, stored: "false"),
        Pin(key: "settings.nostrRelays", legacyKey: "nostrRelays", absent: relays,
            read: { $0.nostrRelays }, write: { $0.nostrRelays = [] }, stored: "[]"),
        Pin(key: "settings.nostrSignerType", legacyKey: "nostr_signer_type", absent: "nil",
            read: { $0.nostrSignerType }, write: { $0.nostrSignerType = "seed" }, stored: #""seed""#),
        Pin(key: "settings.nostrMintBackupEnabled", absent: "true",
            read: { $0.nostrMintBackupEnabled }, write: { $0.nostrMintBackupEnabled = false }, stored: "false"),
        Pin(key: "settings.amountDisplayPrimary", absent: "fiat",
            read: { $0.amountDisplayPrimary }, write: { $0.amountDisplayPrimary = .sats }, stored: #""sats""#),
        Pin(key: "settings.homeBalancePrimary", absent: "sats",
            read: { $0.homeBalancePrimary }, write: { $0.homeBalancePrimary = .fiat }, stored: #""fiat""#),
        Pin(key: "settings.hideBalances", absent: "false",
            read: { $0.hideBalances }, write: { $0.hideBalances = true }, stored: "true"),
        Pin(key: "settings.appLockEnabled", absent: "false",
            read: { $0.appLockEnabled }, write: { $0.appLockEnabled = true }, stored: "true"),
        Pin(key: "settings.sentryEnabled", absent: "false",
            read: { $0.sentryEnabled }, write: { $0.sentryEnabled = true }, stored: "true"),
        Pin(key: "settings.sendPrivacyPreference", legacyKey: "settings.privatePaymentsDefault", absent: "true",
            read: { $0.sendIsPrivate }, write: { $0.sendIsPrivate = false }, stored: "false"),
        Pin(key: "settings.receivePrivacyPreference", legacyKey: "settings.privatePaymentsDefault", absent: "true",
            read: { $0.receiveIsPrivate }, write: { $0.receiveIsPrivate = false }, stored: "false"),
        Pin(key: "price.enabled", legacyKey: "priceServiceEnabled", absent: "false",
            read: { $0.priceEnabled }, write: { $0.priceEnabled = true }, stored: "true"),
        Pin(key: "price.currencyCode", legacyKey: "priceServiceCurrencyCode", absent: "USD",
            read: { $0.priceCurrencyCode }, write: { $0.priceCurrencyCode = "EUR" }, stored: #""EUR""#),
        Pin(key: "npc.enabled", absent: "false",
            read: { $0.npcEnabled }, write: { $0.npcEnabled = true }, stored: "true"),
        Pin(key: "npc.automaticClaim", absent: "true",
            read: { $0.npcAutomaticClaim }, write: { $0.npcAutomaticClaim = false }, stored: "false"),
        Pin(key: "npc.selectedMint", absent: "nil",
            read: { $0.npcSelectedMint }, write: { $0.npcSelectedMint = "mint" }, stored: #""mint""#),
        Pin(key: "npc.lastCheck", absent: "nil",
            read: { $0.npcLastCheck }, write: { $0.npcLastCheck = Date(timeIntervalSinceReferenceDate: 5) }, stored: "5"),
        Pin(key: "nwc.enabled", absent: "false",
            read: { $0.nwcEnabled }, write: { $0.nwcEnabled = true }, stored: "true"),
        Pin(key: "nwc.connectionUri", absent: "nil",
            read: { $0.nwcConnectionUri }, write: { $0.nwcConnectionUri = "uri" }, stored: #""uri""#),
        Pin(key: "nwc.selectedMint", absent: "nil",
            read: { $0.nwcSelectedMint }, write: { $0.nwcSelectedMint = "mint" }, stored: #""mint""#),
        Pin(key: "nwc.budgetSats", absent: "nil",
            read: { $0.nwcBudgetSats }, write: { $0.nwcBudgetSats = 21 }, stored: "21"),
    ]

    private var defaults: UserDefaults!
    private var store: SettingsStore!
    private let suite = "StoredSettingsTests"

    override func setUp() {
        defaults = UserDefaults(suiteName: suite)
        defaults.removePersistentDomain(forName: suite)
        store = SettingsStore(storage: UserDefaultsStorage(defaults: defaults))
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suite)
    }

    private var onDisk: [String: String] {
        (defaults.persistentDomain(forName: suite) ?? [:]).mapValues { value in
            (value as? Data).map { String(decoding: $0, as: UTF8.self) } ?? "not JSON: \(value)"
        }
    }

    private func text(_ value: Any?) -> String {
        guard let value else { return "nil" }
        let mirror = Mirror(reflecting: value)
        guard mirror.displayStyle == .optional else { return "\(value)" }
        return mirror.children.first.map { "\($0.value)" } ?? "nil"
    }

    func testEverySettingHasItsDefaultUntilItIsWritten() {
        for pin in pins {
            XCTAssertEqual(text(pin.read(store)), pin.absent, pin.key)
        }
        XCTAssertEqual(onDisk, [:], "Reading a default must not write it")
    }

    func testEverySettingIsStoredUnderItsKeyAsItsValue() {
        var expected: [String: String] = [:]
        for pin in pins {
            pin.write(store)
            expected[pin.key] = pin.stored
            XCTAssertEqual(onDisk, expected, pin.key)
        }
    }

    func testEverySettingIsReadBackByTheNextLaunch() {
        for pin in pins {
            defaults.set(Data(pin.stored.utf8), forKey: pin.key)
            let next = SettingsStore(storage: UserDefaultsStorage(defaults: defaults))
            let read = text(pin.read(next))
            XCTAssertNotEqual(read, pin.absent, pin.key)
            pin.write(store)
            XCTAssertEqual(text(pin.read(store)), read, pin.key)
        }
    }

    func testAValueUnderTheKeyOfAnOlderVersionMovesToItsKey() {
        for pin in pins {
            guard let legacyKey = pin.legacyKey else { continue }
            defaults.removePersistentDomain(forName: suite)
            defaults.set(Data(pin.stored.utf8), forKey: legacyKey)
            XCTAssertNotEqual(text(pin.read(store)), pin.absent, legacyKey)
            XCTAssertEqual(onDisk, [legacyKey: pin.stored, pin.key: pin.stored])
        }
    }

    func testAValueThatCannotBeReadCountsAsAbsent() {
        for pin in pins {
            defaults.set(Data(#"{"other": 1}"#.utf8), forKey: pin.key)
            XCTAssertEqual(text(pin.read(store)), pin.absent, pin.key)
        }
        defaults.set(Data(#""other""#.utf8), forKey: "settings.amountDisplayPrimary")
        defaults.set(Data(#""other""#.utf8), forKey: "settings.homeBalancePrimary")
        XCTAssertEqual(SettingsManager(settingsStore: store).amountDisplayPrimary, .fiat)
        XCTAssertEqual(SettingsManager(settingsStore: store).homeBalancePrimary, .sats)
    }

    func testClearingAnOptionalSettingRemovesIt() {
        store.nostrSignerType = "seed"
        store.npcSelectedMint = "mint"
        store.npcLastCheck = Date()
        store.nwcConnectionUri = "uri"
        store.nwcSelectedMint = "mint"
        store.nwcBudgetSats = 21
        store.nostrSignerType = nil
        store.npcSelectedMint = nil
        store.npcLastCheck = nil
        store.nwcConnectionUri = nil
        store.nwcSelectedMint = nil
        store.nwcBudgetSats = nil
        XCTAssertEqual(onDisk, [:])
    }

    /// `showFiatBalance` is left out: the price service follows it.
    func testTheObservedSettingsStartFromWhatIsStored() {
        for pin in pins where pin.key != "settings.showFiatBalance" {
            defaults.set(Data(pin.stored.utf8), forKey: pin.key)
        }
        defaults.set(Data(#"["wss://relay.example"]"#.utf8), forKey: "settings.nostrRelays")
        let currency = PriceService.shared.currencyCode
        defer { PriceService.shared.currencyCode = currency }

        let settings = SettingsManager(settingsStore: store)

        XCTAssertFalse(settings.useBitcoinSymbol)
        XCTAssertFalse(settings.showFiatBalance)
        XCTAssertEqual(settings.bitcoinPriceCurrency, "EUR")
        XCTAssertFalse(settings.checkSentTokens)
        XCTAssertFalse(settings.useWebsockets)
        XCTAssertTrue(settings.showP2PKButtonInDrawer)
        XCTAssertFalse(settings.checkIncomingInvoices)
        XCTAssertFalse(settings.periodicallyCheckIncomingInvoices)
        XCTAssertFalse(settings.enablePaymentRequests)
        XCTAssertFalse(settings.receivePaymentRequestsAutomatically)
        XCTAssertEqual(settings.nostrRelays, ["wss://relay.example"])
        XCTAssertFalse(settings.nostrMintBackupEnabled)
        XCTAssertEqual(settings.amountDisplayPrimary, .sats)
        XCTAssertEqual(settings.homeBalancePrimary, .fiat)
        XCTAssertTrue(settings.hideBalances)
        XCTAssertTrue(settings.appLockEnabled)
        XCTAssertTrue(settings.sentryEnabled)
        XCTAssertEqual(settings.sendPrivacyPreference, .standard)
        XCTAssertEqual(settings.receivePrivacyPreference, .standard)
    }

    func testANewValueIsAnnouncedThenSavedAndKept() {
        let settings = SettingsManager(settingsStore: store)
        var announced: [Bool] = []
        let observation = settings.objectWillChange.sink { announced.append(settings.hideBalances) }

        settings.hideBalances = true
        settings.homeBalancePrimary = .fiat

        XCTAssertEqual(announced, [false, true])
        XCTAssertTrue(settings.hideBalances)
        XCTAssertEqual(settings.homeBalancePrimary, .fiat)
        XCTAssertEqual(onDisk, ["settings.hideBalances": "true", "settings.homeBalancePrimary": #""fiat""#])
        observation.cancel()
    }

    func testTheKeysOfP2PKAndTheirPendingRemovals() throws {
        let id = try XCTUnwrap(UUID(uuidString: "00000000-0000-0000-0000-00000000000A"))
        let other = try XCTUnwrap(UUID(uuidString: "00000000-0000-0000-0000-00000000000B"))
        XCTAssertEqual(store.p2pkKeys, [])
        XCTAssertEqual(store.p2pkPendingDeletionIDs, [])

        try store.saveP2PKKeys(
            [
                P2PKKey(id: id, publicKey: "02aa", privateKey: "secret", used: true, usedCount: 2, nickname: "Name"),
                P2PKKey(id: other, publicKey: "02bb", privateKey: "secret", used: false, usedCount: 0),
            ],
            preservingLegacySecrets: [other: "legacy"]
        )
        try store.saveP2PKPendingDeletionIDs([other, id])

        XCTAssertEqual(Set(onDisk.keys), ["settings.p2pkKeys", "settings.p2pkPendingDeletionIDs"])
        let records = try JSONSerialization.jsonObject(with: Data(onDisk["settings.p2pkKeys"]!.utf8)) as? [NSDictionary]
        XCTAssertEqual(records, [
            ["id": id.uuidString, "publicKey": "02aa", "used": true, "usedCount": 2, "nickname": "Name"],
            ["id": other.uuidString, "publicKey": "02bb", "privateKey": "legacy", "used": false, "usedCount": 0],
        ])
        XCTAssertEqual(onDisk["settings.p2pkPendingDeletionIDs"], "[\"\(id.uuidString)\",\"\(other.uuidString)\"]")

        try store.saveP2PKPendingDeletionIDs([])
        XCTAssertEqual(Set(onDisk.keys), ["settings.p2pkKeys"])
    }

    /// `WalletScopedStoresTests` proves that these two lists name every key.
    func testEveryStoredSettingIsPinned() {
        let stores = WalletManager().walletScopedRegistry.components.flatMap(\.stores) + deviceScopedStores.map(\.store)
        let settings = stores.filter { store in
            store.kind == .defaultsKey && !store.isPrefix
                && ["settings.", "price.", "npc.", "nwc."].contains { store.name.hasPrefix($0) }
                // Savings keeps its own settings (`OnchainRailSettings`), pinned
                // by `OnchainRailTests`.
                && !store.name.hasPrefix("settings.onchain.")
        }
        XCTAssertEqual(
            Set(settings.map(\.name)),
            Set(pins.map(\.key)).union(["settings.p2pkKeys", "settings.p2pkPendingDeletionIDs"])
        )
    }
}
