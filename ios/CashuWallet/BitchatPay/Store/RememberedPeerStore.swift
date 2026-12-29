import Combine
import Foundation

struct RememberedBitchatPeer: Codable, Equatable, Identifiable, Sendable {
    let noisePublicKeyHex: String
    let signingPublicKeyHex: String
    var savedLabel: String
    var lastSeenNickname: String
    let createdAtEpochMs: Int64
    var lastPaidAtEpochMs: Int64?

    var id: String { noisePublicKeyHex }

    var peerId: String {
        if let key = BitchatHex.decode(noisePublicKeyHex), key.count == 32 {
            return BitchatIdentity.derivePeerId(key)
        }
        return String(noisePublicKeyHex.prefix(16))
    }

    var shortFingerprint: String {
        BitchatIdentity.formatShortFingerprint(noisePublicKeyHex)
    }
}

enum PeerTrustState: Equatable, Sendable {
    /// Never remembered before, and advertised nickname does not collide with any saved contact.
    case new
    /// Exact Noise static public key matches a saved receiver.
    case remembered(RememberedBitchatPeer)
    /// Unknown Noise static public key is advertising a name that matches a remembered contact.
    case possibleImpersonation(conflictingLabel: String)
}

protocol RememberedPeerPersistence: Sendable {
    func loadJson() -> String?
    func saveJson(_ json: String)
}

final class FileRememberedPeerPersistence: RememberedPeerPersistence, @unchecked Sendable {
    private let fileURL: URL

    init(fileURL: URL) {
        self.fileURL = fileURL
    }

    func loadJson() -> String? {
        try? String(contentsOf: fileURL, encoding: .utf8)
    }

    func saveJson(_ json: String) {
        do {
            let parent = fileURL.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: parent, withIntermediateDirectories: true)
            try Data(json.utf8).write(to: fileURL, options: [.atomic])
        } catch {
            // Non-fatal persistence failure; in-memory state stays authoritative.
        }
    }
}

final class InMemoryRememberedPeerPersistence: RememberedPeerPersistence, @unchecked Sendable {
    private let lock = NSLock()
    private var data: String?

    func loadJson() -> String? {
        lock.withLock { data }
    }

    func saveJson(_ json: String) {
        lock.withLock { data = json }
    }
}

/// Persistent store of remembered bitchat receivers keyed strictly by their 32-byte Noise static key.
/// Provides anti-spoofing recognition and nickname-collision impersonation warnings.
final class RememberedPeerStore: @unchecked Sendable {
    private let persistence: RememberedPeerPersistence
    private let clockMs: @Sendable () -> Int64
    private let lock = NSLock()
    private let persistenceLock = NSLock()
    private var peersByKey: [String: RememberedBitchatPeer] = [:]

    private let subject = CurrentValueSubject<[RememberedBitchatPeer], Never>([])

    var peersPublisher: AnyPublisher<[RememberedBitchatPeer], Never> {
        subject.eraseToAnyPublisher()
    }

    var currentPeers: [RememberedBitchatPeer] {
        subject.value
    }

    init(
        persistence: RememberedPeerPersistence,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.persistence = persistence
        self.clockMs = clockMs
        loadFromDisk()
    }

    func evaluateTrust(
        noisePublicKeyHex: String,
        advertisedNickname: String,
        signingPublicKeyHex: String? = nil
    ) -> PeerTrustState {
        lock.withLock {
            let normalizedKey = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if let saved = peersByKey[normalizedKey] {
                let candidateSigning = signingPublicKeyHex?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let savedSigning = saved.signingPublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if let candidateSigning, !candidateSigning.isEmpty, !savedSigning.isEmpty, candidateSigning != savedSigning {
                    return .possibleImpersonation(conflictingLabel: saved.savedLabel)
                }
                return .remembered(saved)
            }

            let candidate = advertisedNickname.trimmingCharacters(in: .whitespacesAndNewlines)
            // Any other key using a saved receiver's name is flagged, including a
            // stranger whose own key happens to generate the same two words: there
            // are only 4096 default names, so finding a key that generates a given
            // one is cheap. The emoji check settles an honest collision.
            if !candidate.isEmpty {
                if let collision = peersByKey.values.first(where: { saved in
                    saved.savedLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                        .caseInsensitiveCompare(candidate) == .orderedSame ||
                    saved.lastSeenNickname.trimmingCharacters(in: .whitespacesAndNewlines)
                        .caseInsensitiveCompare(candidate) == .orderedSame
                }) {
                    return .possibleImpersonation(conflictingLabel: collision.savedLabel)
                }
            }
            return .new
        }
    }

    func findByNoiseKey(_ noisePublicKeyHex: String) -> RememberedBitchatPeer? {
        lock.withLock {
            peersByKey[noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()]
        }
    }

    @discardableResult
    func remember(
        noisePublicKeyHex: String,
        signingPublicKeyHex: String,
        label: String,
        lastSeenNickname: String,
        markPaidNow: Bool = false
    ) -> RememberedBitchatPeer {
        let (updated, snapshot) = lock.withLock { () -> (RememberedBitchatPeer, [RememberedBitchatPeer]) in
            let normalizedKey = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let normalizedSigning = signingPublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let trimmedLabel = label.trimmingCharacters(in: .whitespacesAndNewlines)
            let trimmedNick = lastSeenNickname.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanLabel = !trimmedLabel.isEmpty
                ? trimmedLabel
                : (!trimmedNick.isEmpty ? trimmedNick : BitchatIdentity.formatShortFingerprint(normalizedKey))
            let now = clockMs()
            let existing = peersByKey[normalizedKey]
            let updated = RememberedBitchatPeer(
                noisePublicKeyHex: normalizedKey,
                signingPublicKeyHex: normalizedSigning,
                savedLabel: cleanLabel,
                lastSeenNickname: !trimmedNick.isEmpty ? trimmedNick : cleanLabel,
                createdAtEpochMs: existing?.createdAtEpochMs ?? now,
                lastPaidAtEpochMs: markPaidNow ? now : existing?.lastPaidAtEpochMs
            )
            peersByKey[normalizedKey] = updated
            return (updated, sortedSnapshotLocked())
        }
        publishAndPersist(snapshot)
        return updated
    }

    @discardableResult
    func rename(noisePublicKeyHex: String, newLabel: String) -> RememberedBitchatPeer? {
        let result = lock.withLock { () -> (RememberedBitchatPeer?, [RememberedBitchatPeer]?) in
            let normalizedKey = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard var existing = peersByKey[normalizedKey] else { return (nil, nil) }
            let clean = newLabel.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty else { return (existing, nil) }
            existing.savedLabel = clean
            peersByKey[normalizedKey] = existing
            return (existing, sortedSnapshotLocked())
        }
        if let snapshot = result.1 {
            publishAndPersist(snapshot)
        }
        return result.0
    }

    func markPaid(noisePublicKeyHex: String, lastSeenNickname: String? = nil) {
        let snapshot = lock.withLock { () -> [RememberedBitchatPeer]? in
            let normalizedKey = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard var existing = peersByKey[normalizedKey] else { return nil }
            if let nick = lastSeenNickname?.trimmingCharacters(in: .whitespacesAndNewlines), !nick.isEmpty {
                existing.lastSeenNickname = nick
            }
            existing.lastPaidAtEpochMs = clockMs()
            peersByKey[normalizedKey] = existing
            return sortedSnapshotLocked()
        }
        if let snapshot {
            publishAndPersist(snapshot)
        }
    }

    /// Forgets every saved receiver other than `exceptNoisePublicKeyHex` whose
    /// saved label or last-seen name is `name` (case and surrounding space
    /// ignored). Used when the payer confirms the emojis for a new key that
    /// borrowed a saved receiver's name, so the warning does not repeat.
    /// Returns how many entries were forgotten.
    @discardableResult
    func forgetOthers(sharingName name: String, exceptNoisePublicKeyHex: String) -> Int {
        let candidate = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !candidate.isEmpty else { return 0 }
        let keep = exceptNoisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let (removed, snapshot) = lock.withLock { () -> (Int, [RememberedBitchatPeer]?) in
            let doomed = peersByKey.filter { key, saved in
                key != keep && (
                    saved.savedLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                        .caseInsensitiveCompare(candidate) == .orderedSame ||
                    saved.lastSeenNickname.trimmingCharacters(in: .whitespacesAndNewlines)
                        .caseInsensitiveCompare(candidate) == .orderedSame
                )
            }.keys
            guard !doomed.isEmpty else { return (0, nil) }
            doomed.forEach { peersByKey.removeValue(forKey: $0) }
            return (doomed.count, sortedSnapshotLocked())
        }
        if let snapshot {
            publishAndPersist(snapshot)
        }
        return removed
    }

    func forget(noisePublicKeyHex: String) {
        let snapshot = lock.withLock { () -> [RememberedBitchatPeer]? in
            let normalizedKey = noisePublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard peersByKey.removeValue(forKey: normalizedKey) != nil else { return nil }
            return sortedSnapshotLocked()
        }
        if let snapshot {
            publishAndPersist(snapshot)
        }
    }

    func clearAll() {
        let snapshot = lock.withLock { () -> [RememberedBitchatPeer]? in
            guard !peersByKey.isEmpty else { return nil }
            peersByKey.removeAll()
            return []
        }
        if let snapshot {
            publishAndPersist(snapshot)
        }
    }

    private func loadFromDisk() {
        guard let raw = persistence.loadJson(),
              let data = raw.data(using: .utf8),
              let list = try? JSONDecoder().decode([RememberedBitchatPeer].self, from: data)
        else { return }
        let snapshot = lock.withLock { () -> [RememberedBitchatPeer] in
            for loaded in list {
                let key = loaded.noisePublicKeyHex.lowercased()
                if peersByKey[key] == nil {
                    peersByKey[key] = loaded
                }
            }
            return sortedSnapshotLocked()
        }
        subject.send(snapshot)
    }

    private func sortedSnapshotLocked() -> [RememberedBitchatPeer] {
        peersByKey.values.sorted { lhs, rhs in
            let lTime = lhs.lastPaidAtEpochMs ?? lhs.createdAtEpochMs
            let rTime = rhs.lastPaidAtEpochMs ?? rhs.createdAtEpochMs
            return lTime > rTime
        }
    }

    private func publishAndPersist(_ snapshot: [RememberedBitchatPeer]) {
        persistenceLock.withLock {
            let latest = lock.withLock { sortedSnapshotLocked() }
            subject.send(latest)
            if let data = try? JSONEncoder().encode(latest),
               let json = String(data: data, encoding: .utf8) {
                persistence.saveJson(json)
            }
        }
    }
}
