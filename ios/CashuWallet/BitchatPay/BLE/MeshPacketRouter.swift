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
    private static let timestampCheckedTypes: Set<BitchatMessageType> = [
        .announce,
        .leave,
        .cashuPaymentRequest,
        .cashuPaymentCancel,
    ]

    let identity: BitchatIdentity
    private let transport: MeshTransport
    private weak var callbacks: MeshRouterCallbacks?
    private let enableRelay: Bool
    private let acceptInboundHandshakes: Bool
    private let isProtectedNoisePeer: @Sendable (String) -> Bool
    private let clockMs: @Sendable () -> Int64

    private let noiseSessions: NoiseSessionManager
    private let fragmenter: BitchatFragmentReassembler

    private let stateLock = NSLock()
    private var peers: [String: VerifiedPeerInfo] = [:]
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
        isProtectedNoisePeer: @escaping @Sendable (String) -> Bool = { _ in false },
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.identity = identity
        self.transport = transport
        self.callbacks = callbacks
        self.enableRelay = enableRelay
        self.acceptInboundHandshakes = acceptInboundHandshakes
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
        return stateLock.withLock { peers[normalized] }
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
        noiseSessions.removeSession(peerId: peerId)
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
            let existingPeer = peers[senderPeerId]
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

        // 3. Prevent key replacement on an already-known peerId during the session
        let info: VerifiedPeerInfo? = stateLock.withLock {
            if let existing = peers[senderPeerId] {
                if existing.noisePublicKey != announcement.noisePublicKey ||
                    existing.signingPublicKey != announcement.signingPublicKey {
                    return nil
                }
            }
            let existing = peers[senderPeerId]
            let trimmedNick = announcement.nickname.trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedNick = trimmedNick.isEmpty ? BitchatIdentity.defaultNicknameForPeerId(senderPeerId) : trimmedNick
            let info = VerifiedPeerInfo(
                peerId: senderPeerId,
                nickname: resolvedNick,
                noisePublicKey: announcement.noisePublicKey,
                signingPublicKey: announcement.signingPublicKey,
                lastLinkId: linkId,
                rssi: rssi ?? existing?.rssi,
                hops: hops,
                lastSeenMs: clockMs()
            )
            if peers.count >= Self.maxTrackedPeers && peers[senderPeerId] == nil {
                if let oldest = peers.min(by: { $0.value.lastSeenMs < $1.value.lastSeenMs })?.key {
                    peers.removeValue(forKey: oldest)
                    peerLinkMap.removeValue(forKey: oldest)
                }
            }
            peers[senderPeerId] = info
            peerLinkMap[senderPeerId] = linkId
            return info
        }

        guard let info else { return false }
        callbacks?.onPeerAnnounced(info)
        return true
    }

    private func handleLeave(_ packet: BitchatPacket, senderPeerId: String) -> Bool {
        guard let peer = stateLock.withLock({ peers[senderPeerId] }) else { return false }
        guard verifySignedPacket(packet, signingPublicKey: peer.signingPublicKey) else { return false }
        stateLock.withLock {
            peers.removeValue(forKey: senderPeerId)
            peerLinkMap.removeValue(forKey: senderPeerId)
        }
        noiseSessions.removeSession(peerId: senderPeerId)
        callbacks?.onPeerLeft(peerId: senderPeerId)
        return true
    }

    private func handleCashuBroadcast(
        _ packet: BitchatPacket,
        senderPeerId: String,
        hops: Int,
        rssi: Int?,
        isCancel: BooleanLiteralType
    ) -> Bool {
        guard let peer = stateLock.withLock({ peers[senderPeerId] }) else { return false }
        guard verifySignedPacket(packet, signingPublicKey: peer.signingPublicKey) else { return false }

        let updatedPeer = VerifiedPeerInfo(
            peerId: peer.peerId,
            nickname: peer.nickname,
            noisePublicKey: peer.noisePublicKey,
            signingPublicKey: peer.signingPublicKey,
            lastLinkId: peer.lastLinkId,
            rssi: rssi ?? peer.rssi,
            hops: min(peer.hops, hops),
            lastSeenMs: clockMs()
        )
        stateLock.withLock { peers[senderPeerId] = updatedPeer }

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
                callbacks?.onNoiseEstablished(peerId: senderPeerId, remoteStaticPublicKey: remoteStatic)
            }
        } catch {
            // Drop malformed/spoofed handshake frames without tearing down active sessions.
        }
    }

    private func handleNoiseEncrypted(_ packet: BitchatPacket, senderPeerId: String) {
        guard noiseSessions.hasEstablishedSession(peerId: senderPeerId),
              let remoteStatic = noiseSessions.authenticatedRemoteStaticKey(peerId: senderPeerId)
        else { return }
        do {
            let decrypted = try noiseSessions.decrypt(peerId: senderPeerId, ciphertext: packet.payload)
            guard let noisePayload = BitchatNoisePayload.decode(decrypted) else { return }
            callbacks?.onNoisePayloadReceived(
                peerId: senderPeerId,
                remoteStaticPublicKey: remoteStatic,
                payload: noisePayload
            )
        } catch {
            // Silently drop spoofed/corrupted/replayed encrypted packets on the open BLE mesh.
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
            let usePadding = parts.count == 1 && part.type == BitchatMessageType.noiseEncrypted.rawValue && attCap >= 256
            return BitchatBinaryProtocol.encode(part, padding: usePadding)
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
