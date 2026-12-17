import Foundation

final class SettingsStore {
    static let shared = SettingsStore()
    private static let defaultNostrRelays: [String] = [
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.primal.net"
    ]

    private let storage: StorageProtocol

    init(storage: StorageProtocol = UserDefaultsStorage()) {
        self.storage = storage
    }

    var useBitcoinSymbol: Bool {
        get { bool(StorageKeys.useBitcoinSymbol, legacy: StorageKeys.Legacy.useBitcoinSymbol, default: true) }
        set { set(newValue, forKey: StorageKeys.useBitcoinSymbol) }
    }

    var showFiatBalance: Bool {
        get { bool(StorageKeys.showFiatBalance, legacy: StorageKeys.Legacy.showFiatBalance, default: false) }
        set { set(newValue, forKey: StorageKeys.showFiatBalance) }
    }

    var bitcoinPriceCurrency: String {
        get { value(StorageKeys.bitcoinPriceCurrency, legacy: StorageKeys.Legacy.bitcoinPriceCurrency) ?? "USD" }
        set { set(newValue, forKey: StorageKeys.bitcoinPriceCurrency) }
    }

    var checkSentTokens: Bool {
        get { bool(StorageKeys.checkSentTokens, legacy: StorageKeys.Legacy.checkSentTokens, default: true) }
        set { set(newValue, forKey: StorageKeys.checkSentTokens) }
    }

    var useWebsockets: Bool {
        get { bool(StorageKeys.useWebsockets, legacy: StorageKeys.Legacy.useWebsockets, default: true) }
        set { set(newValue, forKey: StorageKeys.useWebsockets) }
    }

    var showP2PKButtonInDrawer: Bool {
        get { bool(StorageKeys.showP2PKButtonInDrawer, legacy: StorageKeys.Legacy.showP2PKButtonInDrawer, default: false) }
        set { set(newValue, forKey: StorageKeys.showP2PKButtonInDrawer) }
    }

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

    var checkIncomingInvoices: Bool {
        get { bool(StorageKeys.checkIncomingInvoices, legacy: StorageKeys.Legacy.checkIncomingInvoices, default: true) }
        set { set(newValue, forKey: StorageKeys.checkIncomingInvoices) }
    }

    var periodicallyCheckIncomingInvoices: Bool {
        get {
            bool(
                StorageKeys.periodicallyCheckIncomingInvoices,
                legacy: StorageKeys.Legacy.periodicallyCheckIncomingInvoices,
                default: true
            )
        }
        set { set(newValue, forKey: StorageKeys.periodicallyCheckIncomingInvoices) }
    }

    var enablePaymentRequests: Bool {
        get {
            bool(
                StorageKeys.enablePaymentRequests,
                legacy: StorageKeys.Legacy.enablePaymentRequests,
                default: true
            )
        }
        set { set(newValue, forKey: StorageKeys.enablePaymentRequests) }
    }

    var receivePaymentRequestsAutomatically: Bool {
        get {
            bool(
                StorageKeys.receivePaymentRequestsAutomatically,
                legacy: StorageKeys.Legacy.receivePaymentRequestsAutomatically,
                default: true
            )
        }
        set { set(newValue, forKey: StorageKeys.receivePaymentRequestsAutomatically) }
    }

    /// The privacy a payment that can go either way starts with, on Send.
    /// Private (through a mint) by default; migrated from the retired shared
    /// `privatePaymentsDefault`.
    var sendPrivacyPreference: PaymentPrivacy {
        get { privacyPreference(StorageKeys.sendPrivacyPreference) }
        set { set(newValue.isPrivate, forKey: StorageKeys.sendPrivacyPreference) }
    }

    /// The same for Receive (an on-chain address: the mint's or the wallet's own).
    var receivePrivacyPreference: PaymentPrivacy {
        get { privacyPreference(StorageKeys.receivePrivacyPreference) }
        set { set(newValue.isPrivate, forKey: StorageKeys.receivePrivacyPreference) }
    }

    private func privacyPreference(_ key: String) -> PaymentPrivacy {
        PaymentPrivacy(isPrivate: bool(key, legacy: StorageKeys.privatePaymentsDefault, default: true))
    }

    var nostrRelays: [String] {
        get { value(StorageKeys.nostrRelays, legacy: StorageKeys.Legacy.nostrRelays) ?? Self.defaultNostrRelays }
        set { set(newValue, forKey: StorageKeys.nostrRelays) }
    }

    var nostrSignerType: String? {
        get { value(StorageKeys.nostrSignerType, legacy: StorageKeys.Legacy.nostrSignerType) }
        set { setOptional(newValue, forKey: StorageKeys.nostrSignerType) }
    }

    var nostrMintBackupEnabled: Bool {
        get { bool(StorageKeys.nostrMintBackupEnabled, default: true) }
        set { set(newValue, forKey: StorageKeys.nostrMintBackupEnabled) }
    }

    var amountDisplayPrimary: String {
        get { value(StorageKeys.amountDisplayPrimary) ?? "fiat" }
        set { set(newValue, forKey: StorageKeys.amountDisplayPrimary) }
    }

    var homeBalancePrimary: String {
        get { value(StorageKeys.homeBalancePrimary) ?? "sats" }
        set { set(newValue, forKey: StorageKeys.homeBalancePrimary) }
    }

    /// Private mode for the home balance, History rows and Recent rows. A device
    /// preference like `homeBalancePrimary`, so wallet resets keep it.
    var hideBalances: Bool {
        get { bool(StorageKeys.hideBalances, default: false) }
        set { set(newValue, forKey: StorageKeys.hideBalances) }
    }

    var appLockEnabled: Bool {
        get { bool(StorageKeys.appLockEnabled, default: false) }
        set { set(newValue, forKey: StorageKeys.appLockEnabled) }
    }

    var sentryEnabled: Bool {
        get { bool(StorageKeys.sentryEnabled, default: false) }
        set { set(newValue, forKey: StorageKeys.sentryEnabled) }
    }

    var priceEnabled: Bool {
        get { bool(StorageKeys.priceEnabled, legacy: StorageKeys.Legacy.priceEnabled, default: false) }
        set { set(newValue, forKey: StorageKeys.priceEnabled) }
    }

    var priceCurrencyCode: String {
        get { value(StorageKeys.priceCurrencyCode, legacy: StorageKeys.Legacy.priceCurrencyCode) ?? "USD" }
        set { set(newValue, forKey: StorageKeys.priceCurrencyCode) }
    }

    var npcEnabled: Bool {
        get { bool(StorageKeys.npcEnabled, default: false) }
        set { set(newValue, forKey: StorageKeys.npcEnabled) }
    }

    var npcAutomaticClaim: Bool {
        get { bool(StorageKeys.npcAutomaticClaim, default: true) }
        set { set(newValue, forKey: StorageKeys.npcAutomaticClaim) }
    }

    var npcSelectedMint: String? {
        get { value(StorageKeys.npcSelectedMint) }
        set { setOptional(newValue, forKey: StorageKeys.npcSelectedMint) }
    }

    var npcLastCheck: Date? {
        get { value(StorageKeys.npcLastCheck) }
        set { setOptional(newValue, forKey: StorageKeys.npcLastCheck) }
    }

    // MARK: - NWC (Nostr Wallet Connect)

    var nwcEnabled: Bool {
        get { bool(StorageKeys.nwcEnabled, default: false) }
        set { set(newValue, forKey: StorageKeys.nwcEnabled) }
    }

    var nwcConnectionUri: String? {
        get { value(StorageKeys.nwcConnectionUri) }
        set { setOptional(newValue, forKey: StorageKeys.nwcConnectionUri) }
    }

    var nwcSelectedMint: String? {
        get { value(StorageKeys.nwcSelectedMint) }
        set { setOptional(newValue, forKey: StorageKeys.nwcSelectedMint) }
    }

    var nwcBudgetSats: UInt64? {
        get { value(StorageKeys.nwcBudgetSats) }
        set { setOptional(newValue, forKey: StorageKeys.nwcBudgetSats) }
    }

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

    func clearWalletScopedData() {
        remove(keys: StorageKeys.walletScopedSettingsKeys + StorageKeys.walletScopedSettingsLegacyKeys)
        remove(keys: storage.keys(withPrefix: StorageKeys.npcDataPrefix))
        remove(keys: storage.keys(withPrefix: StorageKeys.nwcDataPrefix))
    }

    private func bool(_ key: String, legacy: String? = nil, default defaultValue: Bool) -> Bool {
        value(key, legacyKeys: legacy.map { [$0] } ?? []) ?? defaultValue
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

    private func setOptional<T: Codable>(_ value: T?, forKey key: String) {
        storage.saveOptionalValue(value, forKey: key)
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
