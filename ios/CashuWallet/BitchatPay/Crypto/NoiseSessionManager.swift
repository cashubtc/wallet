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
    private static let maxActiveSessions = 64
    private static let maxResponderCandidates = 32

    private let localIdentity: BitchatIdentity
    private let lock = NSLock()

    private var activeSessions: [String: NoiseXXSession] = [:]
    private var activeOrder: [String] = []
    private var responderCandidates: [String: NoiseXXSession] = [:]
    private var responderOrder: [String] = []

    init(localIdentity: BitchatIdentity) {
        self.localIdentity = localIdentity
    }

    func initiateHandshake(peerId: String) throws -> Data {
        try lock.withLock {
            let normalized = normalize(peerId)
            removeResponderLocked(normalized)
            removeActiveLocked(normalized)
            let session = NoiseXXSession(
                peerId: normalized,
                isInitiator: true,
                localStaticPrivateKey: localIdentity.noisePrivateKey,
                localStaticPublicKey: localIdentity.noisePublicKey
            )
            insertActiveLocked(normalized, session)
            return try session.startHandshake()
        }
    }

    func processHandshakeMessage(
        peerId: String,
        payload: Data,
        acceptInboundResponder: Bool = true
    ) throws -> NoiseHandshakeStepResult {
        try lock.withLock {
            let normalized = normalize(peerId)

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
                while responderCandidates.count >= Self.maxResponderCandidates, let oldest = responderOrder.first {
                    removeResponderLocked(oldest)
                }
                let response = try candidate.processHandshakeMessage(payload)
                insertResponderLocked(normalized, candidate)
                return NoiseHandshakeStepResult(
                    outboundMessage: response,
                    establishedNow: false,
                    remoteStaticPublicKey: nil
                )
            }

            // 64-byte XX msg3 completes a pending responder candidate.
            if payload.count == 64 {
                guard acceptInboundResponder, let candidate = responderCandidates[normalized] else {
                    return NoiseHandshakeStepResult(outboundMessage: nil, establishedNow: false, remoteStaticPublicKey: nil)
                }
                do {
                    let response = try candidate.processHandshakeMessage(payload)
                    if candidate.isEstablished {
                        detachResponderLocked(normalized)
                        while activeSessions.count >= Self.maxActiveSessions && activeSessions[normalized] == nil,
                              let oldest = activeOrder.first {
                            removeActiveLocked(oldest)
                        }
                        removeActiveLocked(normalized)
                        insertActiveLocked(normalized, candidate)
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
                  let session = activeSessions[normalized],
                  !session.isEstablished
            else {
                return NoiseHandshakeStepResult(outboundMessage: nil, establishedNow: false, remoteStaticPublicKey: nil)
            }
            let response = try session.processHandshakeMessage(payload)
            return NoiseHandshakeStepResult(
                outboundMessage: response,
                establishedNow: session.isEstablished,
                remoteStaticPublicKey: session.authenticatedRemoteStaticKey
            )
        }
    }

    func hasEstablishedSession(peerId: String) -> Bool {
        lock.withLock {
            activeSessions[normalize(peerId)]?.isEstablished == true
        }
    }

    func authenticatedRemoteStaticKey(peerId: String) -> Data? {
        lock.withLock {
            activeSessions[normalize(peerId)]?.authenticatedRemoteStaticKey
        }
    }

    /// The final Noise `h` of the established session with `peerId`: the same
    /// 32 bytes on both ends, and different for any phone in the middle.
    func handshakeHash(peerId: String) -> Data? {
        lock.withLock {
            activeSessions[normalize(peerId)]?.establishedHandshakeHash
        }
    }

    func encrypt(peerId: String, plaintext: Data) throws -> Data {
        try lock.withLock {
            guard let session = activeSessions[normalize(peerId)] else {
                throw NoiseXXError.invalidState("No Noise session for \(peerId)")
            }
            return try session.encrypt(plaintext)
        }
    }

    func decrypt(peerId: String, ciphertext: Data) throws -> Data {
        try lock.withLock {
            guard let session = activeSessions[normalize(peerId)] else {
                throw NoiseXXError.invalidState("No Noise session for \(peerId)")
            }
            return try session.decrypt(ciphertext)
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
            activeSessions.values.forEach { $0.destroy() }
            responderCandidates.values.forEach { $0.destroy() }
            activeSessions.removeAll()
            activeOrder.removeAll()
            responderCandidates.removeAll()
            responderOrder.removeAll()
        }
    }

    private func normalize(_ peerId: String) -> String {
        peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private func insertActiveLocked(_ key: String, _ session: NoiseXXSession) {
        activeSessions[key] = session
        if let idx = activeOrder.firstIndex(of: key) { activeOrder.remove(at: idx) }
        activeOrder.append(key)
    }

    private func removeActiveLocked(_ key: String) {
        activeSessions.removeValue(forKey: key)?.destroy()
        if let idx = activeOrder.firstIndex(of: key) { activeOrder.remove(at: idx) }
    }

    private func insertResponderLocked(_ key: String, _ session: NoiseXXSession) {
        responderCandidates[key] = session
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
        responderOrder.append(key)
    }

    private func removeResponderLocked(_ key: String) {
        responderCandidates.removeValue(forKey: key)?.destroy()
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
    }

    private func detachResponderLocked(_ key: String) {
        responderCandidates.removeValue(forKey: key)
        if let idx = responderOrder.firstIndex(of: key) { responderOrder.remove(at: idx) }
    }
}
