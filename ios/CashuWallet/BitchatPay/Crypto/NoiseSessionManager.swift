import Foundation

/// Result of processing an inbound `NOISE_HANDSHAKE (0x10)` packet.
struct NoiseHandshakeStepResult: Sendable {
    let outboundMessage: Data?
    let establishedNow: Bool
    let remoteStaticPublicKey: Data?
}

/// Thread-safe manager of per-peer `NoiseXXSession` instances.
///
/// Keeps inbound responder replacements isolated from any already-established session
/// until the replacement completes and passes peer-ID binding.
final class NoiseSessionManager: @unchecked Sendable {
    static let defaultMaxActiveSessions = 8
    static let defaultMaxResponderCandidates = 8
    private static let responderCandidateTtlMs: Int64 = 15_000

    private final class ActiveSessionEntry {
        let session: NoiseXXSession
        let createdAtMs: Int64
        var establishedAtMs: Int64?
        var lastActivityAtMs: Int64

        init(
            session: NoiseXXSession,
            createdAtMs: Int64,
            establishedAtMs: Int64? = nil,
            lastActivityAtMs: Int64? = nil
        ) {
            self.session = session
            self.createdAtMs = createdAtMs
            self.establishedAtMs = establishedAtMs
            self.lastActivityAtMs = lastActivityAtMs ?? createdAtMs
        }
    }

    private struct CandidateEntry {
        let session: NoiseXXSession
        let createdAtMs: Int64
    }

    private let localIdentity: BitchatIdentity
    private let maxActiveSessions: Int
    private let maxResponderCandidates: Int
    private let clockMs: @Sendable () -> Int64
    private let lock = NSLock()

    private var activeSessions: [String: ActiveSessionEntry] = [:]
    private var activeOrder: [String] = []
    private var responderCandidates: [String: CandidateEntry] = [:]
    private var responderOrder: [String] = []

    init(
        localIdentity: BitchatIdentity,
        maxActiveSessions: Int = defaultMaxActiveSessions,
        maxResponderCandidates: Int = defaultMaxResponderCandidates,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.localIdentity = localIdentity
        self.maxActiveSessions = maxActiveSessions
        self.maxResponderCandidates = maxResponderCandidates
        self.clockMs = clockMs
    }

    func initiateHandshake(peerId: String) throws -> Data {
        try lock.withLock {
            let normalized = normalize(peerId)
            let now = clockMs()
            removeResponderLocked(normalized)
            removeActiveLocked(normalized)
            while activeSessions.count >= maxActiveSessions, let oldest = activeOrder.first {
                removeActiveLocked(oldest)
            }
            let session = NoiseXXSession(
                peerId: normalized,
                isInitiator: true,
                localStaticPrivateKey: localIdentity.noisePrivateKey,
                localStaticPublicKey: localIdentity.noisePublicKey
            )
            insertActiveLocked(normalized, ActiveSessionEntry(session: session, createdAtMs: now))
            return try session.startHandshake()
        }
    }

    func processHandshakeMessage(
        peerId: String,
        payload: Data,
        acceptInboundResponder: Bool = true,
        isProtectedPeer: (String) -> Bool = { _ in false }
    ) throws -> NoiseHandshakeStepResult {
        try lock.withLock {
            let normalized = normalize(peerId)
            let now = clockMs()
            pruneStaleCandidatesLocked(now: now)

            // 32-byte XX msg1 is always a fresh initiator request from the remote peer.
            if payload.count == 32 {
                guard acceptInboundResponder else {
                    return NoiseHandshakeStepResult(outboundMessage: nil, establishedNow: false, remoteStaticPublicKey: nil)
                }
                let candidate = NoiseXXSession(
                    peerId: normalized,
                    isInitiator: false,
                    localStaticPrivateKey: localIdentity.noisePrivateKey,
                    localStaticPublicKey: localIdentity.noisePublicKey
                )
                removeResponderLocked(normalized)
                while responderCandidates.count >= maxResponderCandidates, let oldest = responderOrder.first {
                    removeResponderLocked(oldest)
                }
                let response = try candidate.processHandshakeMessage(payload)
                insertResponderLocked(normalized, CandidateEntry(session: candidate, createdAtMs: now))
                return NoiseHandshakeStepResult(
                    outboundMessage: response,
                    establishedNow: false,
                    remoteStaticPublicKey: nil
                )
            }

            // 64-byte XX msg3 completes a pending responder candidate.
            if payload.count == 64 {
                guard acceptInboundResponder, let candidateEntry = responderCandidates[normalized] else {
                    return NoiseHandshakeStepResult(outboundMessage: nil, establishedNow: false, remoteStaticPublicKey: nil)
                }
                let candidate = candidateEntry.session
                do {
                    let response = try candidate.processHandshakeMessage(payload)
                    if candidate.isEstablished {
                        detachResponderLocked(normalized)
                        if activeSessions[normalized] == nil && activeSessions.count >= maxActiveSessions {
                            guard let victim = activeOrder.first(where: { !isProtectedPeer($0) }) else {
                                candidate.destroy()
                                return NoiseHandshakeStepResult(
                                    outboundMessage: nil,
                                    establishedNow: false,
                                    remoteStaticPublicKey: nil
                                )
                            }
                            removeActiveLocked(victim)
                        }
                        removeActiveLocked(normalized)
                        insertActiveLocked(
                            normalized,
                            ActiveSessionEntry(
                                session: candidate,
                                createdAtMs: candidateEntry.createdAtMs,
                                establishedAtMs: now,
                                lastActivityAtMs: now
                            )
                        )
                        return NoiseHandshakeStepResult(
                            outboundMessage: response,
                            establishedNow: true,
                            remoteStaticPublicKey: candidate.authenticatedRemoteStaticKey
                        )
                    }
                    return NoiseHandshakeStepResult(outboundMessage: response, establishedNow: false, remoteStaticPublicKey: nil)
                } catch {
                    removeResponderLocked(normalized)
                    throw error
                }
            }

            // 96-byte XX msg2 advances our active initiator session and completes it.
            // Ignore duplicate/stale msg2 on an already-established session and ignore unknown lengths.
            guard payload.count == 96,
                  let entry = activeSessions[normalized],
                  !entry.session.isEstablished
            else {
                return NoiseHandshakeStepResult(outboundMessage: nil, establishedNow: false, remoteStaticPublicKey: nil)
            }
            let response = try entry.session.processHandshakeMessage(payload)
            if entry.session.isEstablished {
                entry.establishedAtMs = now
                entry.lastActivityAtMs = now
            }
            return NoiseHandshakeStepResult(
                outboundMessage: response,
                establishedNow: entry.session.isEstablished,
                remoteStaticPublicKey: entry.session.authenticatedRemoteStaticKey
            )
        }
    }

    func hasEstablishedSession(peerId: String) -> Bool {
        lock.withLock {
            activeSessions[normalize(peerId)]?.session.isEstablished == true
        }
    }

    func authenticatedRemoteStaticKey(peerId: String) -> Data? {
        lock.withLock {
            activeSessions[normalize(peerId)]?.session.authenticatedRemoteStaticKey
        }
    }

    /// The final Noise `h` of the established session with `peerId`: the same
    /// 32 bytes on both ends.
    func handshakeHash(peerId: String) -> Data? {
        lock.withLock {
            activeSessions[normalize(peerId)]?.session.establishedHandshakeHash
        }
    }

    func sessionEstablishedAtMs(peerId: String) -> Int64? {
        lock.withLock {
            guard let entry = activeSessions[normalize(peerId)], entry.session.isEstablished else {
                return nil
            }
            return entry.establishedAtMs
        }
    }

    @discardableResult
    func pruneIdleSessions(
        maxIdleMs: Int64,
        isProtectedPeer: (String) -> Bool = { _ in false }
    ) -> Int {
        lock.withLock {
            let now = clockMs()
            pruneStaleCandidatesLocked(now: now)
            var toRemove: [String] = []
            for key in activeOrder {
                guard let entry = activeSessions[key] else { continue }
                if !entry.session.isInitiator &&
                    entry.session.isEstablished &&
                    !isProtectedPeer(key) &&
                    now - entry.lastActivityAtMs > maxIdleMs {
                    toRemove.append(key)
                }
            }
            for key in toRemove {
                removeActiveLocked(key)
            }
            return toRemove.count
        }
    }

    func encrypt(peerId: String, plaintext: Data) throws -> Data {
        try lock.withLock {
            guard let entry = activeSessions[normalize(peerId)] else {
                throw NoiseXXError.invalidState("No Noise session for \(peerId)")
            }
            entry.lastActivityAtMs = clockMs()
            return try entry.session.encrypt(plaintext)
        }
    }

    func decrypt(peerId: String, ciphertext: Data) throws -> Data {
        try lock.withLock {
            guard let entry = activeSessions[normalize(peerId)] else {
                throw NoiseXXError.invalidState("No Noise session for \(peerId)")
            }
            let plain = try entry.session.decrypt(ciphertext)
            entry.lastActivityAtMs = clockMs()
            return plain
        }
    }

    func removeSession(peerId: String) {
        lock.withLock {
            let normalized = normalize(peerId)
            removeActiveLocked(normalized)
            removeResponderLocked(normalized)
        }
    }

    func clearAll() {
        lock.withLock {
            activeSessions.values.forEach { $0.session.destroy() }
            responderCandidates.values.forEach { $0.session.destroy() }
            activeSessions.removeAll()
            activeOrder.removeAll()
            responderCandidates.removeAll()
            responderOrder.removeAll()
        }
    }

    private func pruneStaleCandidatesLocked(now: Int64) {
        let stale = responderOrder.filter { key in
            guard let entry = responderCandidates[key] else { return true }
            return now - entry.createdAtMs > Self.responderCandidateTtlMs
        }
        for key in stale {
            removeResponderLocked(key)
        }
    }

    private func normalize(_ peerId: String) -> String {
        peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private func insertActiveLocked(_ key: String, _ entry: ActiveSessionEntry) {
        activeSessions[key] = entry
        if let idx = activeOrder.firstIndex(of: key) { activeOrder.remove(at: idx) }
        activeOrder.append(key)
    }

    private func removeActiveLocked(_ key: String) {
        activeSessions.removeValue(forKey: key)?.session.destroy()
        if let idx = activeOrder.firstIndex(of: key) { activeOrder.remove(at: idx) }
    }

    private func insertResponderLocked(_ key: String, _ entry: CandidateEntry) {
        responderCandidates[key] = entry
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
        responderOrder.append(key)
    }

    private func removeResponderLocked(_ key: String) {
        responderCandidates.removeValue(forKey: key)?.session.destroy()
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
    }

    private func detachResponderLocked(_ key: String) {
        responderCandidates.removeValue(forKey: key)
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
    }
}
