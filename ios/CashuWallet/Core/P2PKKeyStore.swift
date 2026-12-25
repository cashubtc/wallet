import Cdk
import Combine
import Foundation

/// The P2PK keys that live only on this device: their secrets in the Keychain,
/// and what may be shown about them in the settings store.
///
/// A key is published here only once both are saved, so a public key that a
/// screen shows can always claim what is locked to it.
@MainActor
final class P2PKKeyStore: ObservableObject {
    static let shared = P2PKKeyStore()
    private let settingsStore: SettingsStore
    private let secureStorage: SecureStorageProtocol
    /// Legacy UserDefaults secrets that must remain encoded until their secure
    /// storage migration succeeds. This is intentionally separate from the
    /// published model so metadata updates cannot accidentally erase them.
    private var pendingLegacyP2PKSecrets: [UUID: String]

    @Published private(set) var p2pkKeys: [P2PKKey]

    init(
        settingsStore: SettingsStore = .shared,
        secureStorage: SecureStorageProtocol = KeychainService()
    ) {
        self.settingsStore = settingsStore
        self.secureStorage = secureStorage
        Self.recoverInterruptedP2PKRemovals(
            settingsStore: settingsStore,
            secureStorage: secureStorage
        )
        let loadedP2PKKeys = Self.loadP2PKKeys(
            settingsStore: settingsStore,
            secureStorage: secureStorage
        )
        self.pendingLegacyP2PKSecrets = loadedP2PKKeys.pendingLegacySecrets
        self.p2pkKeys = loadedP2PKKeys.keys

        if loadedP2PKKeys.encounteredLegacySecrets {
            do {
                try settingsStore.saveP2PKKeys(
                    p2pkKeys,
                    preservingLegacySecrets: pendingLegacyP2PKSecrets
                )
            } catch {
                // The existing record still contains every legacy secret, so a
                // failed cleanup is safe to retry on the next metadata change.
                AppLogger.security.error(
                    "Failed to finalize P2PK secure-storage migration error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }
    }

    @discardableResult
    func generateP2PKKey() throws -> P2PKKey {
        let key = try createP2PKKey(privateKeyHex: nostrGenerateSecretKey())
        try storeP2PKKey(key)
        return key
    }

    func importP2PKNsec(_ nsec: String) throws {
        let trimmed = nsec.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard trimmed.hasPrefix("nsec1") else {
            throw SettingsFeatureError.invalidNsec
        }

        let privateKeyBytes = try Bech32.decode(hrp: "nsec", bech32: trimmed)
        let key = try createP2PKKey(privateKeyBytes: privateKeyBytes)
        let normalizedImportedKey = normalizeP2PKPublicKeyForComparison(key.publicKey)

        if let existingIndex = p2pkKeys.firstIndex(where: {
            normalizeP2PKPublicKeyForComparison($0.publicKey) == normalizedImportedKey
        }) {
            let existing = p2pkKeys[existingIndex]
            guard !Self.hasUsablePrivateKey(existing) else {
                throw SettingsFeatureError.duplicateP2PKKey
            }

            // A metadata-only row must not prevent its owner from repairing it
            // by importing the corresponding private key.
            let repaired = P2PKKey(
                id: existing.id,
                publicKey: key.publicKey,
                privateKey: key.privateKey,
                used: existing.used,
                usedCount: existing.usedCount,
                nickname: existing.nickname
            )
            try storeP2PKKey(repaired, replacing: existingIndex)
            return
        }

        try storeP2PKKey(key)
    }

    func markP2PKKeyUsed(publicKey: String) {
        let normalizedTargetKey = normalizeP2PKPublicKeyForComparison(publicKey)
        guard let index = p2pkKeys.firstIndex(where: {
            Self.hasUsablePrivateKey($0)
                && normalizeP2PKPublicKeyForComparison($0.publicKey) == normalizedTargetKey
        }) else { return }
        p2pkKeys[index].used = true
        p2pkKeys[index].usedCount += 1
        persistP2PKMetadata()
    }

    func removeP2PKKey(_ key: P2PKKey) throws {
        guard let storedKey = p2pkKeys.first(where: { $0.id == key.id }) else { return }

        let storageKey = Self.secureP2PKPrivateKey(storedKey.id)
        let fallbackStorageKey = Self.secureP2PKRemovalFallback(storedKey.id)
        let fallbackSecret: String?
        if !storedKey.privateKey.isEmpty {
            fallbackSecret = storedKey.privateKey
        } else if let pendingSecret = pendingLegacyP2PKSecrets[storedKey.id] {
            fallbackSecret = pendingSecret
        } else {
            do {
                fallbackSecret = try secureStorage.loadSecret(forKey: storageKey)
            } catch {
                AppLogger.security.error(
                    "Failed to load P2PK private key before removal error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
                throw SettingsFeatureError.keyRemovalFailed
            }
        }

        // Journal only the identifier in regular settings. Rollback material
        // remains under Keychain's ThisDeviceOnly protection at every point.
        var pendingDeletionIDs = settingsStore.p2pkPendingDeletionIDs
        pendingDeletionIDs.insert(storedKey.id)
        do {
            try settingsStore.saveP2PKPendingDeletionIDs(pendingDeletionIDs)
        } catch {
            AppLogger.security.error(
                "Failed to journal P2PK key removal error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            throw SettingsFeatureError.keyRemovalFailed
        }

        if let fallbackSecret, !fallbackSecret.isEmpty {
            do {
                try secureStorage.saveSecret(fallbackSecret, forKey: fallbackStorageKey)
            } catch {
                if (try? secureStorage.deleteSecret(forKey: fallbackStorageKey)) != nil {
                    try? clearP2PKRemovalJournal(for: storedKey.id)
                }
                AppLogger.security.error(
                    "Failed to stage secure P2PK key removal fallback error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
                throw SettingsFeatureError.keyRemovalFailed
            }
        }

        do {
            try secureStorage.deleteSecret(forKey: storageKey)
        } catch {
            if (try? secureStorage.deleteSecret(forKey: fallbackStorageKey)) != nil {
                try? clearP2PKRemovalJournal(for: storedKey.id)
            }
            AppLogger.security.error(
                "Failed to delete P2PK private key error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            throw SettingsFeatureError.keyRemovalFailed
        }

        let updatedKeys = p2pkKeys.filter { $0.id != storedKey.id }
        var updatedLegacySecrets = pendingLegacyP2PKSecrets
        updatedLegacySecrets.removeValue(forKey: storedKey.id)
        do {
            try settingsStore.saveP2PKKeys(
                updatedKeys,
                preservingLegacySecrets: updatedLegacySecrets
            )
        } catch {
            var restored = fallbackSecret == nil || fallbackSecret?.isEmpty == true
            if let fallbackSecret, !fallbackSecret.isEmpty {
                do {
                    try secureStorage.saveSecret(fallbackSecret, forKey: storageKey)
                    restored = true
                } catch {
                    // Keep both the secure fallback and journal for launch-time
                    // recovery if Keychain is temporarily unavailable.
                }
            }
            if restored {
                if (try? secureStorage.deleteSecret(forKey: fallbackStorageKey)) != nil {
                    try? clearP2PKRemovalJournal(for: storedKey.id)
                }
            }
            AppLogger.security.error(
                "Failed to finalize P2PK key removal error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            throw SettingsFeatureError.keyRemovalFailed
        }

        pendingLegacyP2PKSecrets = updatedLegacySecrets
        p2pkKeys = updatedKeys

        // Metadata removal is the commit point. Cleanup is idempotent and the
        // journal lets the next launch finish it if either operation fails.
        do {
            try secureStorage.deleteSecret(forKey: fallbackStorageKey)
            try clearP2PKRemovalJournal(for: storedKey.id)
        } catch {
            AppLogger.security.error(
                "Failed to finalize P2PK removal cleanup error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
        }
    }

    // MARK: - Wallet boundary

    /// Included in the encrypted replacement journal before any keys are removed.
    var walletReplacementSecretKeys: [String] {
        Set(p2pkKeys.map(\.id)).union(settingsStore.p2pkPendingDeletionIDs)
            .flatMap { [Self.secureP2PKPrivateKey($0), Self.secureP2PKRemovalFallback($0)] }
    }

    func resetForWalletBoundary() {
        for key in walletReplacementSecretKeys { try? secureStorage.deleteSecret(forKey: key) }
        pendingLegacyP2PKSecrets = [:]
        p2pkKeys = []
        settingsStore.clearP2PKData()
    }

    func reloadWalletScopedData() {
        let loaded = Self.loadP2PKKeys(settingsStore: settingsStore, secureStorage: secureStorage)
        pendingLegacyP2PKSecrets = loaded.pendingLegacySecrets
        p2pkKeys = loaded.keys
    }

    private struct LoadedP2PKKeys {
        let keys: [P2PKKey]
        let pendingLegacySecrets: [UUID: String]
        let encounteredLegacySecrets: Bool
    }

    private static func loadP2PKKeys(
        settingsStore: SettingsStore,
        secureStorage: SecureStorageProtocol
    ) -> LoadedP2PKKeys {
        let decoded = settingsStore.p2pkKeys
        var pendingLegacySecrets: [UUID: String] = [:]
        var encounteredLegacySecrets = false

        let keys = decoded.map { key in
            let storageKey = secureP2PKPrivateKey(key.id)
            var privateKey = ""

            do {
                if let storedSecret = try secureStorage.loadSecret(forKey: storageKey),
                   hasUsablePrivateKey(publicKey: key.publicKey, privateKey: storedSecret) {
                    privateKey = storedSecret
                }
            } catch {
                AppLogger.security.error(
                    "Failed to load P2PK private key error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }

            let legacySecret = key.privateKey
            if !legacySecret.isEmpty {
                encounteredLegacySecrets = true
            }

            if privateKey.isEmpty, !legacySecret.isEmpty {
                if hasUsablePrivateKey(publicKey: key.publicKey, privateKey: legacySecret) {
                    do {
                        try secureStorage.saveSecret(legacySecret, forKey: storageKey)
                        privateKey = legacySecret
                    } catch {
                        // Keep the legacy field in UserDefaults and the usable
                        // value in memory. A later metadata write retries migration.
                        privateKey = legacySecret
                        pendingLegacySecrets[key.id] = legacySecret
                        AppLogger.security.error(
                            "Failed to migrate legacy P2PK private key error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                        )
                    }
                }
            }

            return P2PKKey(
                id: key.id,
                publicKey: key.publicKey,
                privateKey: privateKey,
                used: key.used,
                usedCount: key.usedCount,
                nickname: key.nickname
            )
        }

        return LoadedP2PKKeys(
            keys: keys,
            pendingLegacySecrets: pendingLegacySecrets,
            encounteredLegacySecrets: encounteredLegacySecrets
        )
    }

    private static func recoverInterruptedP2PKRemovals(
        settingsStore: SettingsStore,
        secureStorage: SecureStorageProtocol
    ) {
        let pendingIDs = settingsStore.p2pkPendingDeletionIDs
        guard !pendingIDs.isEmpty else { return }

        let persistedKeys = Dictionary(
            uniqueKeysWithValues: settingsStore.p2pkKeys.map { ($0.id, $0) }
        )
        var unresolvedIDs = pendingIDs

        for id in pendingIDs {
            let storageKey = secureP2PKPrivateKey(id)
            let fallbackStorageKey = secureP2PKRemovalFallback(id)
            do {
                if let persistedKey = persistedKeys[id] {
                    let currentSecret = try secureStorage.loadSecret(forKey: storageKey)
                    let currentIsUsable = currentSecret.map {
                        hasUsablePrivateKey(publicKey: persistedKey.publicKey, privateKey: $0)
                    } ?? false
                    let fallbackSecret = try secureStorage.loadSecret(forKey: fallbackStorageKey)
                    let fallbackIsUsable = fallbackSecret.map {
                        hasUsablePrivateKey(publicKey: persistedKey.publicKey, privateKey: $0)
                    } ?? false
                    if !currentIsUsable, fallbackIsUsable, let fallbackSecret {
                        try secureStorage.saveSecret(fallbackSecret, forKey: storageKey)
                    }
                    guard currentIsUsable || fallbackIsUsable else { continue }
                    try secureStorage.deleteSecret(forKey: fallbackStorageKey)
                } else {
                    try secureStorage.deleteSecret(forKey: storageKey)
                    try secureStorage.deleteSecret(forKey: fallbackStorageKey)
                }
                unresolvedIDs.remove(id)
            } catch {
                AppLogger.security.error(
                    "Failed to recover interrupted P2PK removal error_type=\(String(reflecting: type(of: error)), privacy: .public)"
                )
            }
        }

        guard unresolvedIDs != pendingIDs else { return }
        do {
            try settingsStore.saveP2PKPendingDeletionIDs(unresolvedIDs)
        } catch {
            AppLogger.security.error(
                "Failed to persist P2PK removal recovery state error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
        }
    }

    /// Store the secret before either durable metadata or observable state. If
    /// metadata persistence fails, remove the newly-written secret so the caller
    /// receives a failure instead of an unreachable half-created key.
    private func storeP2PKKey(_ key: P2PKKey, replacing index: Int? = nil) throws {
        guard Self.hasUsablePrivateKey(key) else {
            throw SettingsFeatureError.invalidNsec
        }

        let storageKey = Self.secureP2PKPrivateKey(key.id)
        do {
            try secureStorage.saveSecret(key.privateKey, forKey: storageKey)
        } catch {
            AppLogger.security.error(
                "Failed to store P2PK private key error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            throw SettingsFeatureError.secureStorageUnavailable
        }

        var updatedKeys = p2pkKeys
        let replacedPendingLegacySecret = pendingLegacyP2PKSecrets[key.id]
        if let index {
            updatedKeys[index] = key
            pendingLegacyP2PKSecrets.removeValue(forKey: key.id)
        } else {
            updatedKeys.append(key)
        }

        migratePendingLegacyP2PKSecrets(using: updatedKeys)
        do {
            try settingsStore.saveP2PKKeys(
                updatedKeys,
                preservingLegacySecrets: pendingLegacyP2PKSecrets
            )
        } catch {
            // Only a brand-new key needs rollback deletion. A repair reuses an
            // existing metadata row and storage identifier, so deleting here
            // could destroy a secret that predated this attempt (for example,
            // after a transient Keychain read failure).
            if index == nil {
                try? secureStorage.deleteSecret(forKey: storageKey)
            }
            if let replacedPendingLegacySecret {
                pendingLegacyP2PKSecrets[key.id] = replacedPendingLegacySecret
            }
            AppLogger.security.error(
                "Failed to store P2PK metadata error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
            throw SettingsFeatureError.settingsPersistenceUnavailable
        }

        p2pkKeys = updatedKeys
    }

    private func persistP2PKMetadata() {
        migratePendingLegacyP2PKSecrets(using: p2pkKeys)
        do {
            try settingsStore.saveP2PKKeys(
                p2pkKeys,
                preservingLegacySecrets: pendingLegacyP2PKSecrets
            )
        } catch {
            AppLogger.security.error(
                "Failed to persist P2PK metadata error_type=\(String(reflecting: type(of: error)), privacy: .public)"
            )
        }
    }

    private func migratePendingLegacyP2PKSecrets(using keys: [P2PKKey]) {
        var migratedIDs: [UUID] = []
        for (id, legacySecret) in pendingLegacyP2PKSecrets {
            guard let key = keys.first(where: { $0.id == id }),
                  Self.hasUsablePrivateKey(publicKey: key.publicKey, privateKey: legacySecret) else {
                continue
            }
            do {
                try secureStorage.saveSecret(
                    legacySecret,
                    forKey: Self.secureP2PKPrivateKey(id)
                )
                migratedIDs.append(id)
            } catch {
                // Retain the legacy value in the next metadata write.
            }
        }
        for id in migratedIDs {
            pendingLegacyP2PKSecrets.removeValue(forKey: id)
        }
    }

    private static func secureP2PKPrivateKey(_ id: UUID) -> String {
        "settings.p2pk.\(id.uuidString).privateKey"
    }

    private static func secureP2PKRemovalFallback(_ id: UUID) -> String {
        "\(secureP2PKPrivateKey(id)).removalFallback"
    }

    private func clearP2PKRemovalJournal(for id: UUID) throws {
        var pendingIDs = settingsStore.p2pkPendingDeletionIDs
        pendingIDs.remove(id)
        try settingsStore.saveP2PKPendingDeletionIDs(pendingIDs)
    }

    private func createP2PKKey(privateKeyBytes: [UInt8]) throws -> P2PKKey {
        guard privateKeyBytes.count == 32 else {
            throw SettingsFeatureError.invalidNsec
        }
        return try createP2PKKey(privateKeyHex: Data(privateKeyBytes).hexEncodedString)
    }

    private func createP2PKKey(privateKeyHex: String) throws -> P2PKKey {
        let normalizedHex = privateKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard normalizedHex.count == 64,
              let data = Data(hexString: normalizedHex),
              data.count == 32 else {
            throw SettingsFeatureError.invalidNsec
        }

        let publicKeyHex: String
        do {
            publicKeyHex = try nostrGetPubkey(nostrSecretKey: normalizedHex)
        } catch {
            throw SettingsFeatureError.invalidNsec
        }
        let p2pkPublicKey = "02\(publicKeyHex)"

        return P2PKKey(publicKey: p2pkPublicKey, privateKey: normalizedHex, used: false, usedCount: 0)
    }

    private static func hasUsablePrivateKey(_ key: P2PKKey) -> Bool {
        hasUsablePrivateKey(publicKey: key.publicKey, privateKey: key.privateKey)
    }

    private static func hasUsablePrivateKey(publicKey: String, privateKey: String) -> Bool {
        guard privateKey.count == 64,
              let data = Data(hexString: privateKey),
              data.count == 32,
              let derivedXOnly = try? nostrGetPubkey(nostrSecretKey: data.hexEncodedString) else {
            return false
        }
        let derivedPublicKey = "02" + derivedXOnly
        return normalizeP2PKPublicKeyForComparison(derivedPublicKey)
            == normalizeP2PKPublicKeyForComparison(publicKey)
    }

    private static func normalizeP2PKPublicKeyForComparison(_ publicKey: String) -> String {
        P2PKPublicKey.normalizedForComparison(publicKey)
    }

    private func normalizeP2PKPublicKeyForComparison(_ publicKey: String) -> String {
        Self.normalizeP2PKPublicKeyForComparison(publicKey)
    }
}

struct P2PKKey: Identifiable, Codable, Hashable {
    let id: UUID
    let publicKey: String
    let privateKey: String
    var used: Bool
    var usedCount: Int
    /// Optional human label the user gives a key so it's recognizable in the list.
    var nickname: String?

    init(
        id: UUID = UUID(),
        publicKey: String,
        privateKey: String,
        used: Bool,
        usedCount: Int,
        nickname: String? = nil
    ) {
        self.id = id
        self.publicKey = publicKey
        self.privateKey = privateKey
        self.used = used
        self.usedCount = usedCount
        self.nickname = nickname
    }

    private enum CodingKeys: String, CodingKey {
        case id
        case publicKey
        case privateKey
        case used
        case usedCount
        case nickname
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try container.decodeIfPresent(UUID.self, forKey: .id) ?? UUID()
        self.publicKey = try container.decode(String.self, forKey: .publicKey)
        self.privateKey = try container.decodeIfPresent(String.self, forKey: .privateKey) ?? ""
        self.used = try container.decode(Bool.self, forKey: .used)
        self.usedCount = try container.decode(Int.self, forKey: .usedCount)
        self.nickname = try container.decodeIfPresent(String.self, forKey: .nickname)
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(publicKey, forKey: .publicKey)
        try container.encode(used, forKey: .used)
        try container.encode(usedCount, forKey: .usedCount)
        try container.encodeIfPresent(nickname, forKey: .nickname)
    }
}

/// Keeps the private key out of whatever prints a key.
extension P2PKKey: CustomStringConvertible, CustomReflectable {
    var description: String { "P2PKKey(\(id))" }
    var customMirror: Mirror { Mirror(self, children: ["id": id]) }
}

// MARK: - Primary (seed-derived) P2PK key & signing helpers

extension P2PKKeyStore {
    /// The wallet's primary P2PK key — the seed-derived Nostr identity. Unlike the
    /// random/imported keys in `p2pkKeys` (which live only in the Keychain), this
    /// key is recoverable from the seed phrase, so ecash locked to it survives a
    /// lost device. Returned as a 33-byte compressed pubkey ("02" + x-only hex),
    /// the same form NPubCash locked receives already use.
    var primaryP2PKPublicKey: String? {
        let nostr = NostrService.shared
        guard nostr.isInitialized, nostr.publicKeyHex.count == 64 else { return nil }
        return "02\(nostr.publicKeyHex)"
    }

    /// Private-key hex for the primary key, used to sign when spending or receiving
    /// ecash locked to it. Nil until the Nostr identity is initialized.
    var primaryP2PKPrivateKeyHex: String? {
        let nostr = NostrService.shared
        guard nostr.isInitialized else { return nil }
        return nostr.getPrivateKeyHex()
    }

    /// Whether the primary key is derived from — and therefore restorable with —
    /// the seed phrase. False when a custom Nostr key has been imported.
    var primaryP2PKIsSeedBacked: Bool {
        NostrService.shared.signerType == .seed
    }

    /// Every private-key hex available for P2PK signing: the seed-derived primary
    /// key (when available) followed by each stored device/imported key, de-duped.
    /// This is the single source of truth for the wallet's signing set, so tokens
    /// locked to *any* of the user's keys — including the recoverable primary —
    /// are always spendable and receivable.
    func allP2PKSigningKeyHexes() -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        let storedKeys = p2pkKeys.compactMap { key in
            Self.hasUsablePrivateKey(key) ? key.privateKey : nil
        }
        for hex in [primaryP2PKPrivateKeyHex].compactMap({ $0 }) + storedKeys {
            guard !hex.isEmpty, seen.insert(hex.lowercased()).inserted else { continue }
            result.append(hex)
        }
        return result
    }

    /// True when `pubkey` matches the primary key or any stored key (prefix-agnostic).
    func isKnownP2PKPublicKey(_ pubkey: String) -> Bool {
        let target = normalizeP2PKPublicKeyForComparison(pubkey)
        if let primary = primaryP2PKPublicKey,
           normalizeP2PKPublicKeyForComparison(primary) == target {
            return true
        }
        return p2pkKeys.contains {
            Self.hasUsablePrivateKey($0)
                && normalizeP2PKPublicKeyForComparison($0.publicKey) == target
        }
    }

    /// Assign or clear a human label for a stored key.
    func setP2PKKeyNickname(_ nickname: String?, for id: UUID) {
        guard let index = p2pkKeys.firstIndex(where: { $0.id == id }) else { return }
        let trimmed = nickname?.trimmingCharacters(in: .whitespacesAndNewlines)
        p2pkKeys[index].nickname = (trimmed?.isEmpty == false) ? trimmed : nil
        persistP2PKMetadata()
    }

    func isP2PKKeyUsable(_ id: UUID) -> Bool {
        guard let key = p2pkKeys.first(where: { $0.id == id }) else { return false }
        return Self.hasUsablePrivateKey(key)
    }
}

enum SettingsFeatureError: LocalizedError, Equatable {
    case invalidNsec
    case duplicateP2PKKey
    case randomGenerationFailed
    case secureStorageUnavailable
    case settingsPersistenceUnavailable
    case keyRemovalFailed

    var errorDescription: String? {
        switch self {
        case .invalidNsec:
            return "Invalid nsec format"
        case .duplicateP2PKKey:
            return "Key already exists"
        case .randomGenerationFailed:
            return "Failed to generate secure key"
        case .secureStorageUnavailable:
            return "Couldn't store the private key securely. Unlock your device and try again."
        case .settingsPersistenceUnavailable:
            return "Couldn't save the key. Please try again."
        case .keyRemovalFailed:
            return "Couldn't remove the key safely. It is still available; please try again."
        }
    }
}
