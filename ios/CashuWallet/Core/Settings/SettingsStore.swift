import Foundation

/// One stored setting: its key, the key that an older version saved it under,
/// and what it is while nothing is stored. Everything that reads or writes the
/// setting goes through this declaration.
@propertyWrapper
struct Preference<Value> {
    private let read: (StorageProtocol) -> Value
    private let write: (StorageProtocol, Value) -> Void

    init(wrappedValue: Value, _ key: String, legacy: String? = nil) where Value: Codable {
        read = { $0.migratedValue(forKey: key, legacyKeys: legacy.map { [$0] } ?? []) ?? wrappedValue }
        write = { $0.saveValue($1, forKey: key) }
    }

    /// Nothing is stored for a setting that is nil.
    init<Wrapped: Codable>(_ key: String, legacy: String? = nil) where Value == Wrapped? {
        read = { $0.migratedValue(forKey: key, legacyKeys: legacy.map { [$0] } ?? []) }
        write = { $0.saveOptionalValue($1, forKey: key) }
    }

    @available(*, unavailable, message: "Only SettingsStore can declare a preference")
    var wrappedValue: Value {
        get { fatalError() }
        set { fatalError() }
    }

    static subscript(
        _enclosingInstance store: SettingsStore,
        wrapped _: ReferenceWritableKeyPath<SettingsStore, Value>,
        storage preference: ReferenceWritableKeyPath<SettingsStore, Self>
    ) -> Value {
        get { store[keyPath: preference].read(store.storage) }
        set { store[keyPath: preference].write(store.storage, newValue) }
    }
}

final class SettingsStore {
    static let shared = SettingsStore()
    static let defaultNostrRelays: [String] = [
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.primal.net"
    ]

    fileprivate let storage: StorageProtocol

    init(storage: StorageProtocol = UserDefaultsStorage()) {
        self.storage = storage
    }

    @Preference(StorageKeys.useBitcoinSymbol, legacy: StorageKeys.Legacy.useBitcoinSymbol)
    var useBitcoinSymbol = true

    @Preference(StorageKeys.showFiatBalance, legacy: StorageKeys.Legacy.showFiatBalance)
    var showFiatBalance = false

    @Preference(StorageKeys.bitcoinPriceCurrency, legacy: StorageKeys.Legacy.bitcoinPriceCurrency)
    var bitcoinPriceCurrency = "USD"

    @Preference(StorageKeys.checkSentTokens, legacy: StorageKeys.Legacy.checkSentTokens)
    var checkSentTokens = true

    @Preference(StorageKeys.useWebsockets, legacy: StorageKeys.Legacy.useWebsockets)
    var useWebsockets = true

    @Preference(StorageKeys.showP2PKButtonInDrawer, legacy: StorageKeys.Legacy.showP2PKButtonInDrawer)
    var showP2PKButtonInDrawer = false

    @Preference(StorageKeys.checkIncomingInvoices, legacy: StorageKeys.Legacy.checkIncomingInvoices)
    var checkIncomingInvoices = true

    @Preference(
        StorageKeys.periodicallyCheckIncomingInvoices,
        legacy: StorageKeys.Legacy.periodicallyCheckIncomingInvoices
    )
    var periodicallyCheckIncomingInvoices = true

    @Preference(StorageKeys.enablePaymentRequests, legacy: StorageKeys.Legacy.enablePaymentRequests)
    var enablePaymentRequests = true

    @Preference(
        StorageKeys.receivePaymentRequestsAutomatically,
        legacy: StorageKeys.Legacy.receivePaymentRequestsAutomatically
    )
    var receivePaymentRequestsAutomatically = true

    @Preference(StorageKeys.nostrRelays, legacy: StorageKeys.Legacy.nostrRelays)
    var nostrRelays = SettingsStore.defaultNostrRelays

    @Preference(StorageKeys.nostrSignerType, legacy: StorageKeys.Legacy.nostrSignerType)
    var nostrSignerType: String?

    @Preference(StorageKeys.nostrMintBackupEnabled) var nostrMintBackupEnabled = true

    @Preference(StorageKeys.amountDisplayPrimary) var amountDisplayPrimary = AmountDisplayPrimary.fiat

    @Preference(StorageKeys.homeBalancePrimary) var homeBalancePrimary = AmountDisplayPrimary.sats

    /// Private mode for the home balance, History rows and Recent rows. A device
    /// preference like `homeBalancePrimary`, so wallet resets keep it.
    @Preference(StorageKeys.hideBalances) var hideBalances = false

    @Preference(StorageKeys.appLockEnabled) var appLockEnabled = false

    @Preference(StorageKeys.sentryEnabled) var sentryEnabled = false

    /// Whether a Send that can go either way starts private (through a mint).
    /// Private by default; migrated from the retired shared
    /// `privatePaymentsDefault`.
    @Preference(StorageKeys.sendPrivacyPreference, legacy: StorageKeys.privatePaymentsDefault)
    var sendIsPrivate = true

    /// The same for Receive (an on-chain address: the mint's or the wallet's own).
    @Preference(StorageKeys.receivePrivacyPreference, legacy: StorageKeys.privatePaymentsDefault)
    var receiveIsPrivate = true

    /// The privacy a payment that can go either way starts with, on Send.
    var sendPrivacyPreference: PaymentPrivacy {
        get { PaymentPrivacy(isPrivate: sendIsPrivate) }
        set { sendIsPrivate = newValue.isPrivate }
    }

    /// The privacy a Receive that can go either way starts with.
    var receivePrivacyPreference: PaymentPrivacy {
        get { PaymentPrivacy(isPrivate: receiveIsPrivate) }
        set { receiveIsPrivate = newValue.isPrivate }
    }

    @Preference(StorageKeys.priceEnabled, legacy: StorageKeys.Legacy.priceEnabled)
    var priceEnabled = false

    @Preference(StorageKeys.priceCurrencyCode, legacy: StorageKeys.Legacy.priceCurrencyCode)
    var priceCurrencyCode = "USD"

    @Preference(StorageKeys.npcEnabled) var npcEnabled = false

    @Preference(StorageKeys.npcAutomaticClaim) var npcAutomaticClaim = true

    @Preference(StorageKeys.npcSelectedMint) var npcSelectedMint: String?

    @Preference(StorageKeys.npcLastCheck) var npcLastCheck: Date?

    // MARK: - NWC (Nostr Wallet Connect)

    @Preference(StorageKeys.nwcEnabled) var nwcEnabled = false

    @Preference(StorageKeys.nwcConnectionUri) var nwcConnectionUri: String?

    @Preference(StorageKeys.nwcSelectedMint) var nwcSelectedMint: String?

    @Preference(StorageKeys.nwcBudgetSats) var nwcBudgetSats: UInt64?

    // MARK: - P2PK key metadata

    var p2pkKeys: [P2PKKey] {
        get { value(StorageKeys.p2pkKeys, legacy: StorageKeys.Legacy.p2pkKeys) ?? [] }
        set {
            do {
                try saveP2PKKeys(newValue)
            } catch {
                AppLogger.wallet.error("Failed to save P2PK key metadata: \(error)")
            }
        }
    }

    /// Persist public P2PK metadata while retaining only legacy private keys that
    /// could not yet be migrated to secure storage. Callers that need an atomic
    /// secure-write → metadata-write flow use the throwing form directly.
    func saveP2PKKeys(
        _ keys: [P2PKKey],
        preservingLegacySecrets legacySecrets: [UUID: String] = [:]
    ) throws {
        let records = keys.map { key in
            P2PKSettingsRecord(
                id: key.id,
                publicKey: key.publicKey,
                privateKey: legacySecrets[key.id],
                used: key.used,
                usedCount: key.usedCount,
                nickname: key.nickname
            )
        }
        try storage.set(records, forKey: StorageKeys.p2pkKeys)
    }

    var p2pkPendingDeletionIDs: Set<UUID> {
        Set(value(StorageKeys.p2pkPendingDeletionIDs) ?? [UUID]())
    }

    func saveP2PKPendingDeletionIDs(_ ids: Set<UUID>) throws {
        if ids.isEmpty {
            try storage.remove(forKey: StorageKeys.p2pkPendingDeletionIDs)
        } else {
            try storage.set(
                ids.sorted { $0.uuidString < $1.uuidString },
                forKey: StorageKeys.p2pkPendingDeletionIDs
            )
        }
    }

    // MARK: - Cached price

    func cachedPrice(currency: String) -> Double? {
        let key = StorageKeys.cachedBTCPrice(currency: currency)
        if let cached: Double = value(
            key,
            legacy: StorageKeys.Legacy.cachedBTCPrice(currency: currency)
        ) {
            remove(keys: [StorageKeys.cachedBTCPrice, StorageKeys.Legacy.cachedBTCPrice])
            return cached
        }

        guard let legacy: Double = try? storage.get(forKey: StorageKeys.Legacy.cachedBTCPrice) else {
            return nil
        }
        set(legacy, forKey: key)
        remove(keys: [StorageKeys.cachedBTCPrice, StorageKeys.Legacy.cachedBTCPrice])
        return legacy
    }

    func setCachedPrice(_ price: Double, currency: String) {
        set(price, forKey: StorageKeys.cachedBTCPrice(currency: currency))
        remove(keys: [StorageKeys.cachedBTCPrice, StorageKeys.Legacy.cachedBTCPrice])
    }

    func cachedPriceDate(currency: String) -> Date? {
        let key = StorageKeys.cachedBTCPriceDate(currency: currency)
        if let cached: Date = value(
            key,
            legacy: StorageKeys.Legacy.cachedBTCPriceDate(currency: currency)
        ) {
            remove(keys: [StorageKeys.cachedBTCPriceDate, StorageKeys.Legacy.cachedBTCPriceDate])
            return cached
        }

        guard let legacy: Date = try? storage.get(forKey: StorageKeys.Legacy.cachedBTCPriceDate) else {
            return nil
        }
        set(legacy, forKey: key)
        remove(keys: [StorageKeys.cachedBTCPriceDate, StorageKeys.Legacy.cachedBTCPriceDate])
        return legacy
    }

    func setCachedPriceDate(_ date: Date, currency: String) {
        set(date, forKey: StorageKeys.cachedBTCPriceDate(currency: currency))
        remove(keys: [StorageKeys.cachedBTCPriceDate, StorageKeys.Legacy.cachedBTCPriceDate])
    }

    func clearP2PKData() {
        remove(keys: StorageKeys.p2pkDataKeys)
    }

    func clearWalletScopedData() {
        remove(keys: StorageKeys.walletScopedSettingsKeys + StorageKeys.walletScopedSettingsLegacyKeys)
        remove(keys: storage.keys(withPrefix: StorageKeys.npcDataPrefix))
        remove(keys: storage.keys(withPrefix: StorageKeys.nwcDataPrefix))
    }

    private func value<T: Codable>(_ key: String, legacy: String? = nil) -> T? {
        value(key, legacyKeys: legacy.map { [$0] } ?? [])
    }

    private func value<T: Codable>(_ key: String, legacyKeys: [String]) -> T? {
        storage.migratedValue(forKey: key, legacyKeys: legacyKeys)
    }

    private func set<T: Codable>(_ value: T, forKey key: String) {
        storage.saveValue(value, forKey: key)
    }

    private func remove(keys: [String]) {
        storage.removeValues(keys: keys)
    }
}

/// Storage-only representation. New secrets are omitted; a private key is
/// encoded solely while a legacy migration is pending, preventing a failed
/// Keychain write from destroying the user's only copy.
private struct P2PKSettingsRecord: Codable {
    let id: UUID
    let publicKey: String
    let privateKey: String?
    let used: Bool
    let usedCount: Int
    let nickname: String?
}
