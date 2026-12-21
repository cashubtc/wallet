import Foundation

struct VerifiedPeerInfo: Equatable, Sendable {
    let peerId: String
    let nickname: String
    let noisePublicKey: Data
    let signingPublicKey: Data
    let lastLinkId: String?
    let rssi: Int?
    let hops: Int
    let lastSeenMs: Int64

    var noisePublicKeyHex: String { BitchatHex.encode(noisePublicKey) }
    var signingPublicKeyHex: String { BitchatHex.encode(signingPublicKey) }
}

protocol MeshRouterCallbacks: AnyObject {
    func onPeerAnnounced(_ peer: VerifiedPeerInfo)
    func onPeerLeft(peerId: String)
    func onCashuPaymentRequestBroadcast(peer: VerifiedPeerInfo, payload: Data, hops: Int, rssi: Int?)
    func onCashuPaymentCancelBroadcast(peer: VerifiedPeerInfo, payload: Data)
    func onNoiseEstablished(peerId: String, remoteStaticPublicKey: Data)
    func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload)
    func onNoiseFailed(peerId: String, reason: String)
    func onLinkReady(linkId: String)
    func onBluetoothDisabled()
}

extension MeshRouterCallbacks {
    func onPeerAnnounced(_ peer: VerifiedPeerInfo) {}
    func onPeerLeft(peerId: String) {}
    func onCashuPaymentRequestBroadcast(peer: VerifiedPeerInfo, payload: Data, hops: Int, rssi: Int?) {}
    func onCashuPaymentCancelBroadcast(peer: VerifiedPeerInfo, payload: Data) {}
    func onNoiseEstablished(peerId: String, remoteStaticPublicKey: Data) {}
    func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {}
    func onNoiseFailed(peerId: String, reason: String) {}
    func onLinkReady(linkId: String) {}
    func onBluetoothDisabled() {}
}

/// Core bitchat mesh packet router:
/// - Ed25519 signature verification on all signed broadcast & leave packets
/// - Strict peer-ID binding (`peerId == SHA-256(noiseStaticPublicKey)[0..<8]`)
/// - Fragmentation & reassembly (`FRAGMENT 0x20`)
/// - TTL-decremented multi-hop relay across links
/// - Noise XX handshake & authenticated encrypted payload dispatch
final class MeshPacketRouter: MeshTransportListener, @unchecked Sendable {
    private static let maxTrackedPeers = 128
    private static let maxUnauthenticatedCandidatesPerPeer = 4
    private static let timestampCheckedTypes: Set<BitchatMessageType> = [
        .announce,
        .leave,
        .cashuPaymentRequest,
        .cashuPaymentCancel,
    ]

    private struct AuthenticatedKeyBinding {
        let noisePublicKey: Data
        let signingPublicKey: Data

        var signingPublicKeyHex: String { BitchatHex.encode(signingPublicKey) }
    }

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private weak var callbacks: MeshRouterCallbacks?
    private let enableRelay: Bool
    private let acceptInboundHandshakes: Bool
    private let trustedSigningKeyProvider: (@Sendable (String) -> String?)?
    private let isProtectedNoisePeer: @Sendable (String) -> Bool
    private let clockMs: @Sendable () -> Int64

    private let noiseSessions: NoiseSessionManager
    private let fragmenter: BitchatFragmentReassembler

    private let stateLock = NSLock()
    private var peers: [String: VerifiedPeerInfo] = [:]
    private var unauthenticatedCandidates: [String: [String: VerifiedPeerInfo]] = [:]
    private var authenticatedSigningKeys: [String: AuthenticatedKeyBinding] = [:]
    private var authenticatedSigningOrder: [String] = []
    private var peerStateEchoedHash: [String: Data] = [:]
    private var peerLinkMap: [String: String] = [:]
    private var seenPackets: [String: Int64] = [:]
    private var seenOrder: [String] = []
    private var localNickname: String
    private var started = false

    init(
        identity: BitchatIdentity,
        transport: MeshTransport,
        callbacks: MeshRouterCallbacks,
        enableRelay: Bool = true,
        acceptInboundHandshakes: Bool = true,
        maxActiveNoiseSessions: Int = NoiseSessionManager.defaultMaxActiveSessions,
        trustedSigningKeyProvider: (@Sendable (String) -> String?)? = nil,
        isProtectedNoisePeer: @escaping @Sendable (String) -> Bool = { _ in false },
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.callbacks = callbacks
        self.enableRelay = enableRelay
        self.acceptInboundHandshakes = acceptInboundHandshakes
        self.trustedSigningKeyProvider = trustedSigningKeyProvider
        self.isProtectedNoisePeer = isProtectedNoisePeer
        self.clockMs = clockMs
        self.noiseSessions = NoiseSessionManager(
            localIdentity: identity,
            maxActiveSessions: maxActiveNoiseSessions,
            clockMs: clockMs
        )
        self.fragmenter = BitchatFragmentReassembler(clockMs: clockMs)
        self.localNickname = identity.defaultNickname
    }

    func setNickname(_ nickname: String) {
        let clean = String(nickname.trimmingCharacters(in: .whitespacesAndNewlines).prefix(32))
        stateLock.withLock {
            localNickname = clean.isEmpty ? identity.defaultNickname : clean
        }
    }

    func currentNickname() -> String {
        stateLock.withLock { localNickname }
    }

    func start() -> Bool {
        let alreadyStarted = stateLock.withLock { started }
        if alreadyStarted { return true }

        transport.setListener(self)
        let ok = transport.start(localPeerId: identity.peerId)
        if ok {
            stateLock.withLock { started = true }
        } else {
            transport.setListener(nil)
        }
        return ok
    }

    func stop(sendLeave: Bool = true) {
        let wasStarted = stateLock.withLock { started }
        guard wasStarted else { return }
        if sendLeave {
            broadcastLeave()
        }
        stateLock.withLock {
            started = false
            peers.removeAll()
            unauthenticatedCandidates.removeAll()
            authenticatedSigningKeys.removeAll()
            authenticatedSigningOrder.removeAll()
            peerStateEchoedHash.removeAll()
            peerLinkMap.removeAll()
            seenPackets.removeAll()
            seenOrder.removeAll()
        }
        transport.stop()
        transport.setListener(nil)
        noiseSessions.clearAll()
        fragmenter.clear()
    }

    func peerInfo(_ peerId: String) -> VerifiedPeerInfo? {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return stateLock.withLock {
            peers[normalized] ?? unauthenticatedCandidates[normalized]?.values.max(by: { $0.lastSeenMs < $1.lastSeenMs })
        }
    }

    func peerInfoForSigningKey(peerId: String, signingPublicKeyHex: String) -> VerifiedPeerInfo? {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let targetSigning = signingPublicKeyHex.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return stateLock.withLock {
            if let existing = peers[normalized],
               existing.signingPublicKeyHex.caseInsensitiveCompare(targetSigning) == .orderedSame {
                return existing
            }
            return unauthenticatedCandidates[normalized]?[targetSigning]
        }
    }

    func authenticatedSigningKey(_ peerId: String) -> Data? {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return stateLock.withLock { authenticatedSigningKeys[normalized]?.signingPublicKey }
    }

    /// Records a Noise-authenticated `(noisePublicKey, signingPublicKey)` binding (from Noise
    /// `PEER_STATE` or an authenticated `CASHU_PAYMENT_OFFER`). Purges any conflicting
    /// unauthenticated announcement candidates for `peerId`. Returns `false` if `peerId` is
    /// already authenticated to a different signing key.
    @discardableResult
    func recordAuthenticatedSigningKey(
        peerId: String,
        remoteStaticPublicKey: Data,
        signingPublicKey: Data
    ) -> Bool {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard remoteStaticPublicKey.count == 32,
              signingPublicKey.count == 32,
              BitchatIdentity.matchesPeerId(normalized, noiseStaticPublicKey: remoteStaticPublicKey)
        else { return false }

        let signingHex = BitchatHex.encode(signingPublicKey)
        var promotedPeer: VerifiedPeerInfo?
        let accepted: Bool = stateLock.withLock {
            if let existingBinding = authenticatedSigningKeys[normalized] {
                return existingBinding.noisePublicKey == remoteStaticPublicKey &&
                    existingBinding.signingPublicKey == signingPublicKey
            }
            while authenticatedSigningKeys.count >= Self.maxTrackedPeers {
                guard let victim = authenticatedSigningOrder.first(where: { key in
                    !noiseSessions.hasEstablishedSession(peerId: key) && !isProtectedNoisePeer(key)
                }) else { break }
                authenticatedSigningKeys.removeValue(forKey: victim)
                if let idx = authenticatedSigningOrder.firstIndex(of: victim) {
                    authenticatedSigningOrder.remove(at: idx)
                }
            }
            authenticatedSigningKeys[normalized] = AuthenticatedKeyBinding(
                noisePublicKey: remoteStaticPublicKey,
                signingPublicKey: signingPublicKey
            )
            if let idx = authenticatedSigningOrder.firstIndex(of: normalized) {
                authenticatedSigningOrder.remove(at: idx)
            }
            authenticatedSigningOrder.append(normalized)

            let candidates = unauthenticatedCandidates.removeValue(forKey: normalized)
            let matchingCandidate = candidates?[signingHex]
            let currentPeer = peers[normalized]
            if let matchingCandidate {
                peers[normalized] = matchingCandidate
                promotedPeer = matchingCandidate
            } else if let currentPeer, currentPeer.signingPublicKey != signingPublicKey {
                peers.removeValue(forKey: normalized)
            }
            return true
        }
        if let promotedPeer {
            callbacks?.onPeerAnnounced(promotedPeer)
        }
        return accepted
    }

    func hasEstablishedNoise(_ peerId: String) -> Bool {
        noiseSessions.hasEstablishedSession(peerId: peerId)
    }

    func authenticatedRemoteStaticKey(_ peerId: String) -> Data? {
        noiseSessions.authenticatedRemoteStaticKey(peerId: peerId)
    }

    /// The established Noise session's handshake hash, for the emoji check.
    func handshakeHash(_ peerId: String) -> Data? {
        noiseSessions.handshakeHash(peerId: peerId)
    }

    func sessionEstablishedAtMs(_ peerId: String) -> Int64? {
        noiseSessions.sessionEstablishedAtMs(peerId: peerId)
    }

    @discardableResult
    func pruneIdleNoiseSessions(maxIdleMs: Int64) -> Int {
        noiseSessions.pruneIdleSessions(maxIdleMs: maxIdleMs, isProtectedPeer: isProtectedNoisePeer)
    }

    func broadcastAnnounce(targetLinkId: String? = nil) {
        let nick = currentNickname()
        guard let announcement = BitchatIdentityAnnouncement(
            nickname: nick,
            noisePublicKey: identity.noisePublicKey,
            signingPublicKey: identity.signingPublicKey
        ).encode() else { return }

        guard let packet = signPacket(
            BitchatPacket(
                version: 1,
                type: BitchatMessageType.announce.rawValue,
                senderID: identity.peerIdBytes,
                recipientID: nil,
                timestamp: UInt64(max(clockMs(), 0)),
                payload: announcement,
                ttl: BitchatBleConstants.defaultTTLHops
            )
        ) else { return }

        _ = transmitPacket(packet, targetLinkId: targetLinkId)
    }

    func broadcastLeave() {
        guard let packet = signPacket(
            BitchatPacket(
                version: 1,
                type: BitchatMessageType.leave.rawValue,
                senderID: identity.peerIdBytes,
                recipientID: nil,
                timestamp: UInt64(max(clockMs(), 0)),
                payload: Data(),
                ttl: BitchatBleConstants.defaultTTLHops
            )
        ) else { return }
        _ = transmitPacket(packet)
    }

    @discardableResult
    func broadcastSignedCashuPacket(
        type: BitchatMessageType,
        payload: Data,
        targetLinkId: String? = nil
    ) -> Bool {
        precondition(type == .cashuPaymentRequest || type == .cashuPaymentCancel)
        guard let packet = signPacket(
            BitchatPacket(
                version: 1,
                type: type.rawValue,
                senderID: identity.peerIdBytes,
                recipientID: BitchatSpecialRecipients.broadcast,
                timestamp: UInt64(max(clockMs(), 0)),
                payload: payload,
                ttl: BitchatBleConstants.defaultTTLHops
            )
        ) else { return false }
        return transmitPacket(packet, targetLinkId: targetLinkId)
    }

    func initiateNoiseHandshake(peerId: String) throws -> Data {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let msg1 = try noiseSessions.initiateHandshake(peerId: normalized)
        sendNoiseHandshake(peerId: normalized, handshakeBytes: msg1)
        return msg1
    }

    /// Re-sends a previously generated Noise handshake message with a fresh timestamp so
    /// mesh deduplication forwards it if the original message or its reply was lost on BLE.
    func resendNoiseHandshake(peerId: String, handshakeBytes: Data) {
        sendNoiseHandshake(
            peerId: peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            handshakeBytes: handshakeBytes
        )
    }

    @discardableResult
    func sendNoisePayload(peerId: String, payload: BitchatNoisePayload) -> Bool {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard noiseSessions.hasEstablishedSession(peerId: normalized),
              let encrypted = try? noiseSessions.encrypt(peerId: normalized, plaintext: payload.encode())
        else { return false }

        let packet = BitchatPacket(
            version: 1,
            type: BitchatMessageType.noiseEncrypted.rawValue,
            senderID: identity.peerIdBytes,
            recipientID: BitchatHex.peerIdToBytes(normalized),
            timestamp: UInt64(max(clockMs(), 0)),
            payload: encrypted,
            ttl: BitchatBleConstants.defaultTTLHops
        )
        return transmitPacket(packet, targetLinkId: nil)
    }

    func resetNoiseSession(peerId: String) {
        let normalized = peerId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        stateLock.withLock {
            peerStateEchoedHash.removeValue(forKey: normalized)
        }
        noiseSessions.removeSession(peerId: normalized)
    }

    // MARK: - MeshTransportListener

    func onLinkReady(linkId: String, rssi: Int?) {
        broadcastAnnounce(targetLinkId: linkId)
        callbacks?.onLinkReady(linkId: linkId)
    }

    func onLinkClosed(linkId: String) {
        stateLock.withLock {
            peerLinkMap = peerLinkMap.filter { $0.value != linkId }
        }
    }

    func onTransportError(reason: String) {}

    func onBluetoothDisabled() {
        stateLock.withLock {
            started = false
            peers.removeAll()
            unauthenticatedCandidates.removeAll()
            authenticatedSigningKeys.removeAll()
            authenticatedSigningOrder.removeAll()
            peerStateEchoedHash.removeAll()
            peerLinkMap.removeAll()
        }
        noiseSessions.clearAll()
        fragmenter.clear()
        callbacks?.onBluetoothDisabled()
    }

    func onFrameReceived(_ frame: InboundMeshFrame) {
        let isStarted = stateLock.withLock { started }
        guard isStarted, let packet = BitchatBinaryProtocol.decode(frame.rawBytes) else { return }
        handlePacket(packet, linkId: frame.linkId, rssi: frame.rssi, fromReassembly: false)
    }

    // MARK: - Packet Handling

    private func handlePacket(
        _ packet: BitchatPacket,
        linkId: String,
        rssi: Int?,
        fromReassembly: Bool
    ) {
        let senderPeerId = packet.senderPeerId.lowercased()
        if senderPeerId == identity.peerId { return }

        // Clamp inbound TTL so crafted packets cannot bypass hop limits or bounce indefinitely.
        var normalizedPacket = packet
        if normalizedPacket.ttl > BitchatBleConstants.defaultTTLHops {
            normalizedPacket.ttl = BitchatBleConstants.defaultTTLHops
        }

        // Handle fragmentation first, deduplicating each fragment before relaying to prevent mesh loops.
        if normalizedPacket.type == BitchatMessageType.fragment.rawValue {
            if fromReassembly { return } // forbid nested FRAGMENT packets
            let fragDedupKey = dedupId(normalizedPacket, senderPeerId: senderPeerId)
            guard recordSeenStatus(fragDedupKey, allowDuplicate: false) != .duplicateDrop else { return }

            let addressedToMe = isAddressedToMe(normalizedPacket)
            if !addressedToMe {
                relayIfEligible(normalizedPacket, ingressLinkId: linkId)
            }
            if addressedToMe || normalizedPacket.isBroadcast {
                if var reassembled = fragmenter.onFragment(normalizedPacket) {
                    reassembled.ttl = min(reassembled.ttl, normalizedPacket.ttl)
                    handlePacket(reassembled, linkId: linkId, rssi: rssi, fromReassembly: true)
                }
            }
            return
        }

        let messageType = BitchatMessageType(rawValue: normalizedPacket.type)

        // Enforce timestamp freshness on signed/state-mutating broadcasts (5-minute window).
        if let messageType, Self.timestampCheckedTypes.contains(messageType), !isTimestampFresh(normalizedPacket.timestamp) {
            return
        }

        // Deduplicate packets (allow fresh direct ANNOUNCE or direct Cashu request broadcasts
        // to refresh hops/RSSI locally, but never re-relay a duplicate).
        let dedupKey = dedupId(normalizedPacket, senderPeerId: senderPeerId)
        let allowFreshDirect =
            (messageType == .announce || messageType == .cashuPaymentRequest) &&
            normalizedPacket.ttl >= BitchatBleConstants.defaultTTLHops
        let seenState = recordSeenStatus(dedupKey, allowDuplicate: allowFreshDirect)
        if seenState == .duplicateDrop { return }

        let hops = max(0, Int(BitchatBleConstants.defaultTTLHops) - Int(normalizedPacket.ttl))
        stateLock.withLock {
            let existingPeer = peers[senderPeerId] ?? unauthenticatedCandidates[senderPeerId]?.values.max(by: { $0.lastSeenMs < $1.lastSeenMs })
            if existingPeer == nil || hops <= existingPeer!.hops {
                peerLinkMap[senderPeerId] = linkId
            }
        }

        let valid: Bool
        switch messageType {
        case .announce:
            valid = handleAnnounce(normalizedPacket, senderPeerId: senderPeerId, linkId: linkId, rssi: rssi, hops: hops)
        case .leave:
            valid = handleLeave(normalizedPacket, senderPeerId: senderPeerId)
        case .cashuPaymentRequest:
            valid = handleCashuBroadcast(normalizedPacket, senderPeerId: senderPeerId, hops: hops, rssi: rssi, isCancel: false)
        case .cashuPaymentCancel:
            valid = handleCashuBroadcast(normalizedPacket, senderPeerId: senderPeerId, hops: hops, rssi: rssi, isCancel: true)
        case .noiseHandshake:
            if isAddressedToMe(normalizedPacket) {
                handleNoiseHandshake(normalizedPacket, senderPeerId: senderPeerId)
                return
            }
            valid = true
        case .noiseEncrypted:
            if isAddressedToMe(normalizedPacket) {
                handleNoiseEncrypted(normalizedPacket, senderPeerId: senderPeerId)
                return
            }
            valid = true
        default:
            valid = !isAddressedToMe(normalizedPacket)
        }

        if valid &&
            seenState == .new &&
            !fromReassembly &&
            !isAddressedToMe(normalizedPacket) {
            relayIfEligible(normalizedPacket, ingressLinkId: linkId)
        }
    }

    private func handleAnnounce(
        _ packet: BitchatPacket,
        senderPeerId: String,
        linkId: String,
        rssi: Int?,
        hops: Int
    ) -> Bool {
        guard let signature = packet.signature,
              let announcement = BitchatIdentityAnnouncement.decode(packet.payload)
        else { return false }

        // 1. Bind peerID == SHA-256(noisePublicKey)[0..<8]
        guard BitchatIdentity.matchesPeerId(senderPeerId, noiseStaticPublicKey: announcement.noisePublicKey) else {
            return false
        }
        // 2. Verify Ed25519 signature over canonical unsigned packet with TTL=0
        guard let preimage = packet.toBinaryDataForSigning(),
              BitchatIdentity.verifyEd25519(signature: signature, data: preimage, publicKey: announcement.signingPublicKey)
        else { return false }

        let noiseHex = BitchatHex.encode(announcement.noisePublicKey)
        let signingHex = BitchatHex.encode(announcement.signingPublicKey)
        let rawTrusted = trustedSigningKeyProvider?(noiseHex)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let trustedSigningHex = (rawTrusted?.isEmpty == false) ? rawTrusted : nil
        if let trustedSigningHex, trustedSigningHex.caseInsensitiveCompare(signingHex) != .orderedSame {
            return false
        }

        let info: VerifiedPeerInfo? = stateLock.withLock {
            let authBinding = authenticatedSigningKeys[senderPeerId]
            if let authBinding {
                if authBinding.noisePublicKey != announcement.noisePublicKey ||
                    authBinding.signingPublicKey != announcement.signingPublicKey {
                    return nil
                }
            }

            let isAuthoritative = authBinding != nil || trustedSigningHex != nil
            let existing = isAuthoritative
                ? peers[senderPeerId]
                : unauthenticatedCandidates[senderPeerId]?[signingHex]
            if let existing, existing.noisePublicKey != announcement.noisePublicKey {
                return nil
            }

            let trimmedNick = announcement.nickname.trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedNick = trimmedNick.isEmpty ? BitchatIdentity.defaultNicknameForPeerId(senderPeerId) : trimmedNick
            let built = VerifiedPeerInfo(
                peerId: senderPeerId,
                nickname: resolvedNick,
                noisePublicKey: announcement.noisePublicKey,
                signingPublicKey: announcement.signingPublicKey,
                lastLinkId: linkId,
                rssi: rssi ?? existing?.rssi,
                hops: hops,
                lastSeenMs: clockMs()
            )
            if isAuthoritative {
                if peers.count >= Self.maxTrackedPeers && peers[senderPeerId] == nil {
                    evictOldestPeerLocked()
                }
                peers[senderPeerId] = built
                unauthenticatedCandidates.removeValue(forKey: senderPeerId)
            } else {
                if unauthenticatedCandidates.count >= Self.maxTrackedPeers && unauthenticatedCandidates[senderPeerId] == nil {
                    if let oldestPeer = unauthenticatedCandidates.min(by: { lhs, rhs in
                        let lMax = lhs.value.values.map(\.lastSeenMs).max() ?? 0
                        let rMax = rhs.value.values.map(\.lastSeenMs).max() ?? 0
                        return lMax < rMax
                    })?.key {
                        unauthenticatedCandidates.removeValue(forKey: oldestPeer)
                    }
                }
                var candidates = unauthenticatedCandidates[senderPeerId] ?? [:]
                if candidates.count >= Self.maxUnauthenticatedCandidatesPerPeer && candidates[signingHex] == nil {
                    if let oldestSigning = candidates.min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?.key {
                        candidates.removeValue(forKey: oldestSigning)
                    }
                }
                candidates[signingHex] = built
                unauthenticatedCandidates[senderPeerId] = candidates
            }
            peerLinkMap[senderPeerId] = linkId
            return built
        }

        guard let info else { return false }
        callbacks?.onPeerAnnounced(info)
        return true
    }

    private func handleLeave(_ packet: BitchatPacket, senderPeerId: String) -> Bool {
        var shouldNotifyLeft = false
        var shouldDropNoise = false
        let accepted: Bool = stateLock.withLock {
            let authBinding = authenticatedSigningKeys[senderPeerId]
            let authoritativePeer = peers[senderPeerId]
            let hasEstablishedNoise = noiseSessions.hasEstablishedSession(peerId: senderPeerId)

            if let authBinding {
                guard verifySignedPacket(packet, signingPublicKey: authBinding.signingPublicKey) else { return false }
                peers.removeValue(forKey: senderPeerId)
                unauthenticatedCandidates.removeValue(forKey: senderPeerId)
                peerLinkMap.removeValue(forKey: senderPeerId)
                peerStateEchoedHash.removeValue(forKey: senderPeerId)
                shouldDropNoise = true
                shouldNotifyLeft = true
                return true
            }

            if let authoritativePeer {
                let rawTrusted = trustedSigningKeyProvider?(authoritativePeer.noisePublicKeyHex)?
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .lowercased()
                let isTrusted = rawTrusted.map { !$0.isEmpty && $0.caseInsensitiveCompare(authoritativePeer.signingPublicKeyHex) == .orderedSame } ?? false
                guard verifySignedPacket(packet, signingPublicKey: authoritativePeer.signingPublicKey) else { return false }
                if hasEstablishedNoise && !isTrusted {
                    return false
                }
                peers.removeValue(forKey: senderPeerId)
                unauthenticatedCandidates.removeValue(forKey: senderPeerId)
                peerLinkMap.removeValue(forKey: senderPeerId)
                if isTrusted || !hasEstablishedNoise {
                    peerStateEchoedHash.removeValue(forKey: senderPeerId)
                    shouldDropNoise = true
                }
                shouldNotifyLeft = true
                return true
            }

            guard var candidates = unauthenticatedCandidates[senderPeerId] else { return false }
            guard let matchingKey = candidates.first(where: { verifySignedPacket(packet, signingPublicKey: $0.value.signingPublicKey) })?.key else {
                return false
            }
            candidates.removeValue(forKey: matchingKey)
            if candidates.isEmpty {
                unauthenticatedCandidates.removeValue(forKey: senderPeerId)
            } else {
                unauthenticatedCandidates[senderPeerId] = candidates
            }
            if hasEstablishedNoise {
                return false
            }
            if candidates.isEmpty {
                peerLinkMap.removeValue(forKey: senderPeerId)
                shouldNotifyLeft = true
            }
            return true
        }

        if shouldDropNoise {
            noiseSessions.removeSession(peerId: senderPeerId)
        }
        if shouldNotifyLeft {
            callbacks?.onPeerLeft(peerId: senderPeerId)
        }
        return accepted
    }

    private func handleCashuBroadcast(
        _ packet: BitchatPacket,
        senderPeerId: String,
        hops: Int,
        rssi: Int?,
        isCancel: BooleanLiteralType
    ) -> Bool {
        let updatedPeer: VerifiedPeerInfo? = stateLock.withLock {
            let authBinding = authenticatedSigningKeys[senderPeerId]
            let authoritative = peers[senderPeerId]
            if let authBinding {
                guard let peer = authoritative,
                      peer.signingPublicKey == authBinding.signingPublicKey,
                      verifySignedPacket(packet, signingPublicKey: authBinding.signingPublicKey)
                else { return nil }
                let updated = VerifiedPeerInfo(
                    peerId: peer.peerId,
                    nickname: peer.nickname,
                    noisePublicKey: peer.noisePublicKey,
                    signingPublicKey: peer.signingPublicKey,
                    lastLinkId: peer.lastLinkId,
                    rssi: rssi ?? peer.rssi,
                    hops: min(peer.hops, hops),
                    lastSeenMs: clockMs()
                )
                peers[senderPeerId] = updated
                return updated
            } else if let authoritative {
                guard verifySignedPacket(packet, signingPublicKey: authoritative.signingPublicKey) else { return nil }
                let updated = VerifiedPeerInfo(
                    peerId: authoritative.peerId,
                    nickname: authoritative.nickname,
                    noisePublicKey: authoritative.noisePublicKey,
                    signingPublicKey: authoritative.signingPublicKey,
                    lastLinkId: authoritative.lastLinkId,
                    rssi: rssi ?? authoritative.rssi,
                    hops: min(authoritative.hops, hops),
                    lastSeenMs: clockMs()
                )
                peers[senderPeerId] = updated
                return updated
            } else {
                guard var candidates = unauthenticatedCandidates[senderPeerId],
                      let matched = candidates.first(where: { verifySignedPacket(packet, signingPublicKey: $0.value.signingPublicKey) })
                else { return nil }
                let updated = VerifiedPeerInfo(
                    peerId: matched.value.peerId,
                    nickname: matched.value.nickname,
                    noisePublicKey: matched.value.noisePublicKey,
                    signingPublicKey: matched.value.signingPublicKey,
                    lastLinkId: matched.value.lastLinkId,
                    rssi: rssi ?? matched.value.rssi,
                    hops: min(matched.value.hops, hops),
                    lastSeenMs: clockMs()
                )
                candidates[matched.key] = updated
                unauthenticatedCandidates[senderPeerId] = candidates
                return updated
            }
        }
        guard let updatedPeer else { return false }

        if isCancel {
            callbacks?.onCashuPaymentCancelBroadcast(peer: updatedPeer, payload: packet.payload)
        } else {
            callbacks?.onCashuPaymentRequestBroadcast(peer: updatedPeer, payload: packet.payload, hops: hops, rssi: updatedPeer.rssi)
        }
        return true
    }

    private func handleNoiseHandshake(_ packet: BitchatPacket, senderPeerId: String) {
        do {
            let result = try noiseSessions.processHandshakeMessage(
                peerId: senderPeerId,
                payload: packet.payload,
                acceptInboundResponder: acceptInboundHandshakes,
                isProtectedPeer: isProtectedNoisePeer
            )
            if let reply = result.outboundMessage {
                sendNoiseHandshake(peerId: senderPeerId, handshakeBytes: reply)
            }
            if result.establishedNow, let remoteStatic = result.remoteStaticPublicKey {
                stateLock.withLock {
                    peerStateEchoedHash.removeValue(forKey: senderPeerId)
                }
                sendLocalPeerState(peerId: senderPeerId)
                callbacks?.onNoiseEstablished(peerId: senderPeerId, remoteStaticPublicKey: remoteStatic)
            }
        } catch {
            // Drop invalid handshake frames without tearing down active sessions.
        }
    }

    private func handleNoiseEncrypted(_ packet: BitchatPacket, senderPeerId: String) {
        guard noiseSessions.hasEstablishedSession(peerId: senderPeerId),
              let remoteStatic = noiseSessions.authenticatedRemoteStaticKey(peerId: senderPeerId)
        else { return }
        do {
            let decrypted = try noiseSessions.decrypt(peerId: senderPeerId, ciphertext: packet.payload)
            guard let noisePayload = BitchatNoisePayload.decode(decrypted) else { return }
            if noisePayload.type == .peerState {
                guard let state = AuthenticatedPeerStatePayload.decode(noisePayload.body) else { return }
                guard recordAuthenticatedSigningKey(
                    peerId: senderPeerId,
                    remoteStaticPublicKey: remoteStatic,
                    signingPublicKey: state.signingPublicKey
                ) else { return }
                if let currentHash = noiseSessions.handshakeHash(peerId: senderPeerId) {
                    let shouldEcho = stateLock.withLock { () -> Bool in
                        if peerStateEchoedHash[senderPeerId] == currentHash {
                            return false
                        }
                        peerStateEchoedHash[senderPeerId] = currentHash
                        return true
                    }
                    if shouldEcho {
                        sendLocalPeerState(peerId: senderPeerId)
                    }
                }
                return
            }
            callbacks?.onNoisePayloadReceived(
                peerId: senderPeerId,
                remoteStaticPublicKey: remoteStatic,
                payload: noisePayload
            )
        } catch {
            // Silently drop invalid/replayed encrypted packets on the open BLE mesh.
        }
    }

    private func sendLocalPeerState(peerId: String) {
        guard let body = AuthenticatedPeerStatePayload(signingPublicKey: identity.signingPublicKey).encode() else {
            return
        }
        _ = sendNoisePayload(peerId: peerId, payload: BitchatNoisePayload(type: .peerState, body: body))
    }

    private func evictOldestPeerLocked() {
        let preferred = peers
            .filter { key, _ in
                !noiseSessions.hasEstablishedSession(peerId: key) &&
                    authenticatedSigningKeys[key] == nil &&
                    !isProtectedNoisePeer(key)
            }
            .min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?
            .key
        let fallback = peers
            .filter { key, _ in
                !noiseSessions.hasEstablishedSession(peerId: key) &&
                    !isProtectedNoisePeer(key)
            }
            .min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?
            .key
        if let victim = preferred ?? fallback {
            peers.removeValue(forKey: victim)
            peerLinkMap.removeValue(forKey: victim)
        }
    }

    private func sendNoiseHandshake(peerId: String, handshakeBytes: Data) {
        let packet = BitchatPacket(
            version: 1,
            type: BitchatMessageType.noiseHandshake.rawValue,
            senderID: identity.peerIdBytes,
            recipientID: BitchatHex.peerIdToBytes(peerId),
            timestamp: UInt64(max(clockMs(), 0)),
            payload: handshakeBytes,
            ttl: BitchatBleConstants.defaultTTLHops
        )
        _ = transmitPacket(packet, targetLinkId: nil)
    }

    private func signPacket(_ packet: BitchatPacket) -> BitchatPacket? {
        guard let preimage = packet.toBinaryDataForSigning(),
              let sig = identity.sign(preimage)
        else { return nil }
        var signed = packet
        signed.signature = sig
        return signed
    }

    private func verifySignedPacket(_ packet: BitchatPacket, signingPublicKey: Data) -> Bool {
        guard let sig = packet.signature,
              let preimage = packet.toBinaryDataForSigning()
        else { return false }
        return BitchatIdentity.verifyEd25519(signature: sig, data: preimage, publicKey: signingPublicKey)
    }

    @discardableResult
    private func transmitPacket(
        _ packet: BitchatPacket,
        targetLinkId: String? = nil,
        excludeLinkId: String? = nil
    ) -> Bool {
        let attCap = max(transport.maxFrameBytes(), BitchatFragmentReassembler.minFragmentWireBytes)
        let threshold = min(BitchatFragmentReassembler.defaultFragmentThresholdBytes, attCap)
        let parts = fragmenter.fragmentIfNeeded(packet, mtuThresholdBytes: threshold)
        let encodedFrames: [Data] = parts.compactMap { part in
            // Apply PKCS#7 padding on unfragmented Noise packets only when the resulting
            // padded block fits within the negotiated ATT payload limit.
            let usePadding = parts.count == 1 && part.type == BitchatMessageType.noiseEncrypted.rawValue
            return BitchatBinaryProtocol.encode(
                part,
                padding: usePadding,
                maxPaddedBytes: usePadding ? attCap : nil
            )
        }
        guard !encodedFrames.isEmpty else { return false }
        return transport.broadcastRawFrames(
            encodedFrames,
            targetLinkId: targetLinkId,
            excludeLinkId: excludeLinkId
        )
    }

    private func relayIfEligible(_ packet: BitchatPacket, ingressLinkId: String) {
        guard enableRelay, packet.ttl > 0 else { return }
        var relayed = packet
        relayed.ttl = packet.ttl - 1
        _ = transmitPacket(relayed, targetLinkId: nil, excludeLinkId: ingressLinkId)
    }

    private func isAddressedToMe(_ packet: BitchatPacket) -> Bool {
        guard let recipient = packet.recipientID,
              recipient != BitchatSpecialRecipients.broadcast
        else { return false }
        return BitchatHex.bytesToPeerId(recipient).caseInsensitiveCompare(identity.peerId) == .orderedSame
    }

    private func isTimestampFresh(_ timestampMs: UInt64) -> Bool {
        let now = UInt64(max(clockMs(), 0))
        let skew = timestampMs >= now ? (timestampMs - now) : (now - timestampMs)
        return skew <= UInt64(BitchatBleConstants.messageReplayWindowMs)
    }

    private func dedupId(_ packet: BitchatPacket, senderPeerId: String) -> String {
        let payloadHash = BitchatIdentity.sha256(packet.payload).prefix(8)
        return "\(senderPeerId):\(packet.type):\(packet.timestamp):\(BitchatHex.encode(payloadHash))"
    }

    private enum SeenStatus {
        case new
        case refreshLocalOnly
        case duplicateDrop
    }

    private func recordSeenStatus(_ key: String, allowDuplicate: Bool) -> SeenStatus {
        stateLock.withLock {
            let now = clockMs()
            if let seenAt = seenPackets[key], now - seenAt <= BitchatBleConstants.messageReplayWindowMs {
                return allowDuplicate ? .refreshLocalOnly : .duplicateDrop
            }
            if seenPackets[key] == nil {
                seenOrder.append(key)
            }
            seenPackets[key] = now
            if seenPackets.count > BitchatBleConstants.maxSeenPackets {
                let toRemove = min(512, seenOrder.count)
                for i in 0..<toRemove {
                    seenPackets.removeValue(forKey: seenOrder[i])
                }
                seenOrder.removeFirst(toRemove)
            }
            return .new
        }
    }
}
