package com.cashu.me.bitchat.ble

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NoiseSessionManager
import com.cashu.me.bitchat.protocol.BinaryProtocol
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.BitchatPacket
import com.cashu.me.bitchat.protocol.FragmentReassembler
import com.cashu.me.bitchat.protocol.IdentityAnnouncement
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.SpecialRecipients
import java.util.concurrent.ConcurrentHashMap

data class VerifiedPeerInfo(
    val peerId: String,
    val nickname: String,
    val noisePublicKey: ByteArray,
    val signingPublicKey: ByteArray,
    val lastLinkId: String?,
    val rssi: Int?,
    val hops: Int,
    val lastSeenMs: Long,
) {
    val noisePublicKeyHex: String get() = BitchatHex.encode(noisePublicKey)
    val signingPublicKeyHex: String get() = BitchatHex.encode(signingPublicKey)
}

interface MeshRouterCallbacks {
    fun onPeerAnnounced(peer: VerifiedPeerInfo) {}
    fun onPeerLeft(peerId: String) {}
    fun onCashuPaymentRequestBroadcast(
        peer: VerifiedPeerInfo,
        payload: ByteArray,
        hops: Int,
        rssi: Int?,
    ) {}
    fun onCashuPaymentCancelBroadcast(peer: VerifiedPeerInfo, payload: ByteArray) {}
    fun onNoiseEstablished(peerId: String, remoteStaticPublicKey: ByteArray) {}
    fun onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: ByteArray, payload: NoisePayload) {}
    fun onNoiseFailed(peerId: String, reason: String) {}
    fun onLinkReady(linkId: String) {}
}

/**
 * Core bitchat mesh packet router:
 * - Ed25519 signature verification on all signed broadcast & leave packets
 * - Strict peer-ID binding (`peerId == SHA-256(noiseStaticPublicKey)[0..<8]`)
 * - Fragmentation & reassembly (`FRAGMENT 0x20`)
 * - TTL-decremented multi-hop relay across links
 * - Noise XX handshake & authenticated encrypted payload dispatch
 */
class MeshPacketRouter(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val callbacks: MeshRouterCallbacks,
    private val enableRelay: Boolean = true,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : MeshTransportListener {

    private val noiseSessions = NoiseSessionManager(identity)
    private val fragmenter = FragmentReassembler(clockMs = clockMs)
    private val peers = ConcurrentHashMap<String, VerifiedPeerInfo>()
    private val peerLinkMap = ConcurrentHashMap<String, String>()
    private val seenPackets = LinkedHashMap<String, Long>(256, 0.75f, false)
    private val seenLock = Any()

    @Volatile private var localNickname: String = identity.defaultNickname
    @Volatile private var started: Boolean = false

    fun setNickname(nickname: String) {
        localNickname = nickname.trim().take(32).ifEmpty { identity.defaultNickname }
    }

    fun currentNickname(): String = localNickname

    fun start(): Boolean {
        if (started) return true
        transport.setListener(this)
        val ok = transport.start(identity.peerId)
        if (ok) {
            started = true
        } else {
            transport.setListener(null)
        }
        return ok
    }

    fun stop(sendLeave: Boolean = true) {
        if (!started) return
        if (sendLeave) {
            runCatching { broadcastLeave() }
        }
        started = false
        transport.stop()
        transport.setListener(null)
        noiseSessions.clearAll()
        fragmenter.clear()
        peers.clear()
        peerLinkMap.clear()
        synchronized(seenLock) { seenPackets.clear() }
    }

    fun peerInfo(peerId: String): VerifiedPeerInfo? = peers[peerId.trim().lowercase()]

    fun hasEstablishedNoise(peerId: String): Boolean = noiseSessions.hasEstablishedSession(peerId)

    fun authenticatedRemoteStaticKey(peerId: String): ByteArray? =
        noiseSessions.authenticatedRemoteStaticKey(peerId)

    fun broadcastAnnounce(targetLinkId: String? = null) {
        val announcement = IdentityAnnouncement(
            nickname = localNickname,
            noisePublicKey = identity.noisePublicKey,
            signingPublicKey = identity.signingPublicKey,
        ).encode() ?: return

        val packet = signPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.ANNOUNCE.value,
                senderID = identity.peerIdBytes,
                recipientID = null,
                timestamp = clockMs().toULong(),
                payload = announcement,
                ttl = BitchatBleConstants.DEFAULT_TTL_HOPS,
            ),
        ) ?: return
        transmitPacket(packet, targetLinkId = targetLinkId)
    }

    fun broadcastLeave() {
        val packet = signPacket(
            BitchatPacket(
                version = 1u,
                type = MessageType.LEAVE.value,
                senderID = identity.peerIdBytes,
                recipientID = null,
                timestamp = clockMs().toULong(),
                payload = ByteArray(0),
                ttl = BitchatBleConstants.DEFAULT_TTL_HOPS,
            ),
        ) ?: return
        transmitPacket(packet)
    }

    fun broadcastSignedCashuPacket(type: MessageType, payload: ByteArray, targetLinkId: String? = null): Boolean {
        require(type == MessageType.CASHU_PAYMENT_REQUEST || type == MessageType.CASHU_PAYMENT_CANCEL)
        val packet = signPacket(
            BitchatPacket(
                version = 1u,
                type = type.value,
                senderID = identity.peerIdBytes,
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = clockMs().toULong(),
                payload = payload,
                ttl = BitchatBleConstants.DEFAULT_TTL_HOPS,
            ),
        ) ?: return false
        return transmitPacket(packet, targetLinkId = targetLinkId).isNotEmpty()
    }

    fun initiateNoiseHandshake(peerId: String): ByteArray {
        val normalized = peerId.trim().lowercase()
        val msg1 = noiseSessions.initiateHandshake(normalized)
        sendNoiseHandshake(normalized, msg1)
        return msg1
    }

    /**
     * Re-sends a previously generated Noise handshake message with a fresh timestamp so
     * mesh deduplication forwards it if the original message or its reply was lost on BLE.
     */
    fun resendNoiseHandshake(peerId: String, handshakeBytes: ByteArray) {
        sendNoiseHandshake(peerId.trim().lowercase(), handshakeBytes)
    }

    fun sendNoisePayload(peerId: String, payload: NoisePayload): Boolean {
        val normalized = peerId.trim().lowercase()
        if (!noiseSessions.hasEstablishedSession(normalized)) return false
        val encrypted = noiseSessions.encrypt(normalized, payload.encode())
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = identity.peerIdBytes,
            recipientID = BitchatHex.peerIdToBytes(normalized),
            timestamp = clockMs().toULong(),
            payload = encrypted,
            ttl = BitchatBleConstants.DEFAULT_TTL_HOPS,
        )
        // Flood across all connected mesh links rather than pinning to one cached linkId:
        // Android BLE links can silently stall before disconnect fires, and recipientID +
        // Noise AEAD ensures only the intended peer decrypts while intermediate nodes relay.
        return transmitPacket(packet, targetLinkId = null).isNotEmpty()
    }

    fun resetNoiseSession(peerId: String) {
        noiseSessions.removeSession(peerId)
    }

    override fun onLinkReady(linkId: String, rssi: Int?) {
        broadcastAnnounce(targetLinkId = linkId)
        callbacks.onLinkReady(linkId)
    }

    override fun onLinkClosed(linkId: String) {
        peerLinkMap.entries.removeIf { it.value == linkId }
    }

    override fun onTransportError(reason: String) {
        // Non-fatal transport log hook; session state machines observe link/timeout progress.
    }

    override fun onFrameReceived(frame: InboundMeshFrame) {
        if (!started) return
        val packet = BinaryProtocol.decode(frame.rawBytes) ?: return
        handlePacket(packet, frame.linkId, frame.rssi)
    }

    private fun handlePacket(packet: BitchatPacket, linkId: String, rssi: Int?) {
        val senderPeerId = packet.senderPeerId.lowercase()
        if (senderPeerId == identity.peerId) return

        // Handle fragmentation first so reassembled packets undergo full dedup + signature checks.
        if (packet.type == MessageType.FRAGMENT.value) {
            // Relay fragments addressed elsewhere or broadcast before reassembly if needed.
            val addressedToMe = isAddressedToMe(packet)
            if (addressedToMe || packet.isBroadcast()) {
                val reassembled = fragmenter.onFragment(packet)
                if (reassembled != null) {
                    handlePacket(reassembled, linkId, rssi)
                    return
                }
            }
            if (!addressedToMe) {
                relayIfEligible(packet, linkId)
            }
            return
        }

        val messageType = MessageType.fromValue(packet.type)

        // Enforce timestamp freshness on signed/state-mutating broadcasts (5-minute window).
        if (messageType in TIMESTAMP_CHECKED_TYPES && !isTimestampFresh(packet.timestamp)) {
            return
        }

        // Deduplicate packets (allow fresh direct ANNOUNCE or direct Cashu request broadcasts to refresh hops/RSSI).
        val dedupKey = dedupId(packet, senderPeerId)
        val allowFreshDirect =
            (messageType == MessageType.ANNOUNCE || messageType == MessageType.CASHU_PAYMENT_REQUEST) &&
                packet.ttl >= BitchatBleConstants.DEFAULT_TTL_HOPS
        if (!recordSeen(dedupKey, allowFreshDirect)) {
            return
        }

        // Remember freshest link toward this sender (prefer lower-hop / direct links).
        val hops = (BitchatBleConstants.DEFAULT_TTL_HOPS.toInt() - packet.ttl.toInt()).coerceAtLeast(0)
        val existingPeer = peers[senderPeerId]
        if (existingPeer == null || hops <= existingPeer.hops) {
            peerLinkMap[senderPeerId] = linkId
        }

        val valid = when (messageType) {
            MessageType.ANNOUNCE -> handleAnnounce(packet, senderPeerId, linkId, rssi, hops)
            MessageType.LEAVE -> handleLeave(packet, senderPeerId)
            MessageType.CASHU_PAYMENT_REQUEST -> handleCashuBroadcast(packet, senderPeerId, hops, rssi, isCancel = false)
            MessageType.CASHU_PAYMENT_CANCEL -> handleCashuBroadcast(packet, senderPeerId, hops, rssi, isCancel = true)
            MessageType.NOISE_HANDSHAKE -> {
                if (isAddressedToMe(packet)) {
                    handleNoiseHandshake(packet, senderPeerId)
                    return // addressed to us; never relay
                }
                true
            }
            MessageType.NOISE_ENCRYPTED -> {
                if (isAddressedToMe(packet)) {
                    handleNoiseEncrypted(packet, senderPeerId)
                    return // addressed to us; never relay
                }
                true
            }
            else -> {
                // Unknown or chat-only packet types: never process locally, but relay if not addressed to us.
                !isAddressedToMe(packet)
            }
        }

        if (valid && !isAddressedToMe(packet)) {
            relayIfEligible(packet, linkId)
        }
    }

    private fun handleAnnounce(
        packet: BitchatPacket,
        senderPeerId: String,
        linkId: String,
        rssi: Int?,
        hops: Int,
    ): Boolean {
        val signature = packet.signature ?: return false
        val announcement = IdentityAnnouncement.decode(packet.payload) ?: return false

        // 1. Bind peerID == SHA-256(noisePublicKey)[0..<8]
        if (!BitchatIdentity.matchesPeerId(senderPeerId, announcement.noisePublicKey)) {
            return false
        }
        // 2. Verify Ed25519 signature over canonical unsigned packet with TTL=0
        val preimage = packet.toBinaryDataForSigning() ?: return false
        if (!BitchatIdentity.verifyEd25519(signature, preimage, announcement.signingPublicKey)) {
            return false
        }
        // 3. Prevent key replacement on an already-known peerId during the session
        val existing = peers[senderPeerId]
        if (existing != null) {
            if (!existing.noisePublicKey.contentEquals(announcement.noisePublicKey)) return false
            if (!existing.signingPublicKey.contentEquals(announcement.signingPublicKey)) return false
        }

        val info = VerifiedPeerInfo(
            peerId = senderPeerId,
            nickname = announcement.nickname,
            noisePublicKey = announcement.noisePublicKey,
            signingPublicKey = announcement.signingPublicKey,
            lastLinkId = linkId,
            rssi = rssi ?: existing?.rssi,
            hops = hops,
            lastSeenMs = clockMs(),
        )
        peers[senderPeerId] = info
        peerLinkMap[senderPeerId] = linkId
        callbacks.onPeerAnnounced(info)
        return true
    }

    private fun handleLeave(packet: BitchatPacket, senderPeerId: String): Boolean {
        val peer = peers[senderPeerId] ?: return false
        if (!verifySignedPacket(packet, peer.signingPublicKey)) return false
        peers.remove(senderPeerId)
        peerLinkMap.remove(senderPeerId)
        noiseSessions.removeSession(senderPeerId)
        callbacks.onPeerLeft(senderPeerId)
        return true
    }

    private fun handleCashuBroadcast(
        packet: BitchatPacket,
        senderPeerId: String,
        hops: Int,
        rssi: Int?,
        isCancel: Boolean,
    ): Boolean {
        val peer = peers[senderPeerId] ?: return false
        if (!verifySignedPacket(packet, peer.signingPublicKey)) return false

        val updatedPeer = peer.copy(
            rssi = rssi ?: peer.rssi,
            hops = minOf(peer.hops, hops),
            lastSeenMs = clockMs(),
        )
        peers[senderPeerId] = updatedPeer
        if (isCancel) {
            callbacks.onCashuPaymentCancelBroadcast(updatedPeer, packet.payload)
        } else {
            callbacks.onCashuPaymentRequestBroadcast(updatedPeer, packet.payload, hops, updatedPeer.rssi)
        }
        return true
    }

    private fun handleNoiseHandshake(packet: BitchatPacket, senderPeerId: String) {
        try {
            val result = noiseSessions.processHandshakeMessage(senderPeerId, packet.payload)
            result.outboundMessage?.let { reply ->
                sendNoiseHandshake(senderPeerId, reply)
            }
            if (result.establishedNow && result.remoteStaticPublicKey != null) {
                callbacks.onNoiseEstablished(senderPeerId, result.remoteStaticPublicKey)
            }
        } catch (e: Exception) {
            callbacks.onNoiseFailed(senderPeerId, e.message ?: "Noise handshake failed.")
        }
    }

    private fun handleNoiseEncrypted(packet: BitchatPacket, senderPeerId: String) {
        if (!noiseSessions.hasEstablishedSession(senderPeerId)) return
        val remoteStatic = noiseSessions.authenticatedRemoteStaticKey(senderPeerId) ?: return
        try {
            val decrypted = noiseSessions.decrypt(senderPeerId, packet.payload)
            val noisePayload = NoisePayload.decode(decrypted) ?: return
            callbacks.onNoisePayloadReceived(senderPeerId, remoteStatic, noisePayload)
        } catch (e: Exception) {
            callbacks.onNoiseFailed(senderPeerId, e.message ?: "Failed to decrypt payment message.")
        }
    }

    private fun sendNoiseHandshake(peerId: String, handshakeBytes: ByteArray) {
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_HANDSHAKE.value,
            senderID = identity.peerIdBytes,
            recipientID = BitchatHex.peerIdToBytes(peerId),
            timestamp = clockMs().toULong(),
            payload = handshakeBytes,
            ttl = BitchatBleConstants.DEFAULT_TTL_HOPS,
        )
        transmitPacket(packet, targetLinkId = null)
    }

    private fun signPacket(packet: BitchatPacket): BitchatPacket? {
        val preimage = packet.toBinaryDataForSigning() ?: return null
        val sig = identity.sign(preimage)
        return packet.copy(signature = sig)
    }

    private fun verifySignedPacket(packet: BitchatPacket, signingPublicKey: ByteArray): Boolean {
        val sig = packet.signature ?: return false
        val preimage = packet.toBinaryDataForSigning() ?: return false
        return BitchatIdentity.verifyEd25519(sig, preimage, signingPublicKey)
    }

    private fun transmitPacket(
        packet: BitchatPacket,
        targetLinkId: String? = null,
        excludeLinkId: String? = null,
    ): List<ByteArray> {
        val parts = fragmenter.fragmentIfNeeded(packet)
        val encodedFrames = parts.mapNotNull { part ->
            // Apply PKCS#7 padding on unfragmented Noise packets; fragments stay compact for MTU.
            val usePadding = parts.size == 1 && part.type == MessageType.NOISE_ENCRYPTED.value
            BinaryProtocol.encode(part, padding = usePadding)
        }
        if (encodedFrames.isNotEmpty()) {
            transport.broadcastRawFrames(
                frames = encodedFrames,
                targetLinkId = targetLinkId,
                excludeLinkId = excludeLinkId,
            )
        }
        return encodedFrames
    }

    private fun relayIfEligible(packet: BitchatPacket, ingressLinkId: String) {
        if (!enableRelay) return
        if (packet.ttl == 0u.toUByte()) return
        val relayed = packet.copy(ttl = (packet.ttl - 1u).toUByte())
        val raw = BinaryProtocol.encode(relayed, padding = false) ?: return
        transport.sendToAll(raw, excludeLinkId = ingressLinkId)
    }

    private fun isAddressedToMe(packet: BitchatPacket): Boolean {
        val recipient = packet.recipientID ?: return false
        if (recipient.contentEquals(SpecialRecipients.BROADCAST)) return false
        return BitchatHex.bytesToPeerId(recipient).equals(identity.peerId, ignoreCase = true)
    }

    private fun isTimestampFresh(timestampMs: ULong): Boolean {
        val now = clockMs().coerceAtLeast(0L).toULong()
        val skew = if (timestampMs >= now) timestampMs - now else now - timestampMs
        return skew <= BitchatBleConstants.MESSAGE_REPLAY_WINDOW_MS.toULong()
    }

    private fun dedupId(packet: BitchatPacket, senderPeerId: String): String {
        val payloadHash = BitchatIdentity.sha256(packet.payload).copyOf(8)
        return "$senderPeerId:${packet.type}:${packet.timestamp}:${BitchatHex.encode(payloadHash)}"
    }

    private fun recordSeen(key: String, allowDuplicate: Boolean): Boolean = synchronized(seenLock) {
        val now = clockMs()
        if (!allowDuplicate && seenPackets.containsKey(key)) {
            val seenAt = seenPackets[key] ?: 0L
            if (now - seenAt <= BitchatBleConstants.MESSAGE_REPLAY_WINDOW_MS) {
                return false
            }
        }
        seenPackets[key] = now
        if (seenPackets.size > BitchatBleConstants.MAX_SEEN_PACKETS) {
            val iter = seenPackets.entries.iterator()
            var removed = 0
            while (iter.hasNext() && removed < 512) {
                iter.next()
                iter.remove()
                removed++
            }
        }
        true
    }

    companion object {
        private val TIMESTAMP_CHECKED_TYPES = setOf(
            MessageType.ANNOUNCE,
            MessageType.LEAVE,
            MessageType.CASHU_PAYMENT_REQUEST,
            MessageType.CASHU_PAYMENT_CANCEL,
        )
    }
}
