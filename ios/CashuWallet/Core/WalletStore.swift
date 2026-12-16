import Foundation

final class WalletStore {
    private let storage: StorageProtocol
    private let cacheLock = NSLock()
    /// Write-through cache for keys owned exclusively by `WalletStore`.
    /// Keys written externally (such as `cashuRequests`, owned by `CashuRequestStore`)
    /// bypass this cache so callers never see stale cross-store state.
    private var cache: [String: Any] = [:]
    private var cachedMissingKeys: Set<String> = []

    init(storage: StorageProtocol = UserDefaultsStorage()) {
        self.storage = storage
    }

    var activeMintURL: String? {
        get { cachedValue(forKey: StorageKeys.activeMintUrl) }
        set { setCachedOptional(newValue, forKey: StorageKeys.activeMintUrl) }
    }

    func loadMints() -> [MintInfo] {
        let mints: [MintInfo] = cachedValue(forKey: StorageKeys.mints, legacyKeys: [StorageKeys.Legacy.mints]) ?? []
        let removed: [String] = cachedValue(forKey: StorageKeys.removedMintUrls) ?? []
        guard !removed.isEmpty else { return mints }
        let removedIdentities = Set(removed.map(MintURLIdentity.normalized))
        return mints.filter { !removedIdentities.contains(MintURLIdentity.normalized($0.url)) }
    }

    func saveMints(_ mints: [MintInfo]) {
        setCached(mints, forKey: StorageKeys.mints)
    }

    /// CDK retains proofs after removal; they must not implicitly reconnect a mint.
    func isMintRemoved(url: String) -> Bool {
        let removed: [String] = cachedValue(forKey: StorageKeys.removedMintUrls) ?? []
        guard !removed.isEmpty else { return false }
        let target = MintURLIdentity.normalized(url)
        return removed.contains { MintURLIdentity.normalized($0) == target }
    }

    func setMintRemoved(url: String, removed: Bool) {
        let current: [String] = cachedValue(forKey: StorageKeys.removedMintUrls) ?? []
        let normalized = MintURLIdentity.normalized(url)
        var updated = current.filter { MintURLIdentity.normalized($0) != normalized }
        if removed { updated.append(normalized) }
        if updated != current { setCached(updated, forKey: StorageKeys.removedMintUrls) }
    }

    func loadBalancesByUnit() -> [String: UInt64] {
        cachedValue(forKey: StorageKeys.balancesByUnit) ?? [:]
    }

    func saveBalancesByUnit(_ balances: [String: UInt64]) {
        setCachedIfChanged(balances, forKey: StorageKeys.balancesByUnit)
    }

    func loadPendingReceiveTokens() -> [PendingReceiveToken] {
        cachedValue(
            forKey: StorageKeys.pendingReceiveTokens,
            legacyKeys: [StorageKeys.Legacy.pendingReceiveTokens]
        ) ?? []
    }

    func savePendingReceiveTokens(_ tokens: [PendingReceiveToken]) {
        setCached(tokens, forKey: StorageKeys.pendingReceiveTokens)
    }

    func loadCashuRequests() -> [CashuRequest] {
        value(forKey: StorageKeys.cashuRequests) ?? []
    }

    func loadSavedTokens() -> [String: String] {
        cachedValue(forKey: StorageKeys.savedTokens, legacyKeys: [StorageKeys.Legacy.savedTokens]) ?? [:]
    }

    func saveSavedTokens(_ tokens: [String: String]) {
        setCachedIfChanged(tokens, forKey: StorageKeys.savedTokens)
    }

    func loadPaymentPreimages() -> [String: String] {
        cachedValue(
            forKey: StorageKeys.paymentPreimages,
            legacyKeys: [StorageKeys.Legacy.paymentPreimages]
        ) ?? [:]
    }

    func savePaymentPreimages(_ preimages: [String: String]) {
        setCachedIfChanged(preimages, forKey: StorageKeys.paymentPreimages)
    }

    /// Explorer evidence for pending deposits, kept separately from CDK's ledger.
    func loadOnchainPaymentObservations() -> [String: OnchainPaymentObservation] {
        cachedValue(forKey: StorageKeys.onchainPaymentObservations) ?? [:]
    }

    func saveOnchainPaymentObservations(_ observations: [String: OnchainPaymentObservation]) {
        setCachedIfChanged(observations, forKey: StorageKeys.onchainPaymentObservations)
    }

    func loadMintQuoteTimestamps() -> [String: TimeInterval] {
        cachedValue(
            forKey: StorageKeys.mintQuoteTimestamps,
            legacyKeys: [StorageKeys.Legacy.mintQuoteTimestamps]
        ) ?? [:]
    }

    func saveMintQuoteTimestamps(_ timestamps: [String: TimeInterval]) {
        setCachedIfChanged(timestamps, forKey: StorageKeys.mintQuoteTimestamps)
    }

    func loadMintQuoteSchedules() -> [String: MintQuoteScheduleRecord] {
        cachedValue(forKey: StorageKeys.mintQuoteSchedules) ?? [:]
    }

    func saveMintQuoteSchedules(_ schedules: [String: MintQuoteScheduleRecord]) {
        setCachedIfChanged(schedules, forKey: StorageKeys.mintQuoteSchedules)
    }

    /// Links between the two quotes of each transfer between held mints.
    func loadMintTransfers() -> [MintTransferRecord] {
        cachedValue(forKey: StorageKeys.mintTransfers) ?? []
    }

    func saveMintTransfers(_ records: [MintTransferRecord]) {
        setCached(records, forKey: StorageKeys.mintTransfers)
    }

    /// Last successful online keyset refresh per mint. Startup uses this to
    /// avoid contacting every configured mint on every app launch.
    func loadMintKeysetRefreshTimestamps() -> [String: TimeInterval] {
        cachedValue(forKey: StorageKeys.mintKeysetRefreshTimestamps) ?? [:]
    }

    func saveMintKeysetRefreshTimestamps(_ timestamps: [String: TimeInterval]) {
        setCachedIfChanged(timestamps, forKey: StorageKeys.mintKeysetRefreshTimestamps)
    }

    func loadProcessedNPCQuotes() -> [String] {
        cachedValue(forKey: StorageKeys.processedNPCQuotes) ?? []
    }

    func saveProcessedNPCQuotes(_ quoteIds: [String]) {
        setCachedIfChanged(quoteIds, forKey: StorageKeys.processedNPCQuotes)
    }

    func removeAllWalletData() {
        clearCache()
        remove(keys: StorageKeys.walletDataKeys + StorageKeys.walletDataLegacyKeys)
        remove(keys: storage.keys(withPrefix: StorageKeys.walletDataPrefix))
    }

    /// One-way cleanup for stores obsoleted by the CDK 0.18 transaction
    /// lifecycle upgrade (local pending/claimed send records, async-melt
    /// tracking, melt fee notes, the old transaction cache). Idempotent.
    func purgeRetiredKeys() {
        remove(keys: StorageKeys.Retired.all)
    }

    private func value<T: Codable>(forKey key: String, legacyKeys: [String] = []) -> T? {
        storage.migratedValue(forKey: key, legacyKeys: legacyKeys)
    }

    private func cachedValue<T: Codable>(forKey key: String, legacyKeys: [String] = []) -> T? {
        let hit: (found: Bool, value: T?) = cacheLock.withLock {
            if let existing = cache[key] as? T {
                return (true, existing)
            }
            if cachedMissingKeys.contains(key) {
                return (true, nil)
            }
            return (false, nil)
        }
        if hit.found { return hit.value }

        let decoded: T? = storage.migratedValue(forKey: key, legacyKeys: legacyKeys)
        cacheLock.withLock {
            if let decoded {
                cache[key] = decoded
                cachedMissingKeys.remove(key)
            } else {
                cache.removeValue(forKey: key)
                cachedMissingKeys.insert(key)
            }
        }
        return decoded
    }

    private func setCached<T: Codable>(_ value: T, forKey key: String) {
        storage.saveValue(value, forKey: key)
        cacheLock.withLock {
            cache[key] = value
            cachedMissingKeys.remove(key)
        }
    }

    private func setCachedIfChanged<T: Codable & Equatable>(_ value: T, forKey key: String) {
        let unchanged: Bool = cacheLock.withLock {
            if let existing = cache[key] as? T {
                return existing == value
            }
            return false
        }
        guard !unchanged else { return }
        storage.saveValue(value, forKey: key)
        cacheLock.withLock {
            cache[key] = value
            cachedMissingKeys.remove(key)
        }
    }

    private func setCachedOptional<T: Codable & Equatable>(_ value: T?, forKey key: String) {
        let unchanged: Bool = cacheLock.withLock {
            if let value {
                return (cache[key] as? T) == value
            }
            return cachedMissingKeys.contains(key)
        }
        guard !unchanged else { return }
        storage.saveOptionalValue(value, forKey: key)
        cacheLock.withLock {
            if let value {
                cache[key] = value
                cachedMissingKeys.remove(key)
            } else {
                cache.removeValue(forKey: key)
                cachedMissingKeys.insert(key)
            }
        }
    }

    private func clearCache() {
        cacheLock.withLock {
            cache.removeAll()
            cachedMissingKeys.removeAll()
        }
    }

    private func remove(keys: [String]) {
        cacheLock.withLock {
            for key in keys {
                cache.removeValue(forKey: key)
                cachedMissingKeys.remove(key)
            }
        }
        storage.removeValues(keys: keys)
    }
}
