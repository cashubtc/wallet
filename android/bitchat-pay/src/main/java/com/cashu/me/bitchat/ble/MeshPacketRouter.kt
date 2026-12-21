package com.cashu.me.bitchat.ble

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NoiseSessionManager
import com.cashu.me.bitchat.protocol.AuthenticatedPeerStatePayload
import com.cashu.me.bitchat.protocol.BinaryProtocol
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.BitchatPacket
import com.cashu.me.bitchat.protocol.FragmentReassembler
import com.cashu.me.bitchat.protocol.IdentityAnnouncement
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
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
    fun onBluetoothDisabled() {}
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
    private val acceptInboundHandshakes: Boolean = true,
    private val maxActiveNoiseSessions: Int = NoiseSessionManager.DEFAULT_MAX_ACTIVE_SESSIONS,
    private val trustedSigningKeyProvider: ((noisePublicKeyHex: String) -> String?)? = null,
    private val isProtectedNoisePeer: (String) -> Boolean = { false },
    private val clockMs: () -> Long = System::currentTimeMillis,
) : MeshTransportListener {

    private data class AuthenticatedKeyBinding(
        val noisePublicKey: ByteArray,
        val signingPublicKey: ByteArray,
    ) {
        val signingPublicKeyHex: String get() = BitchatHex.encode(signingPublicKey)
    }

    private val noiseSessions = NoiseSessionManager(
        localIdentity = identity,
        maxActiveSessions = maxActiveNoiseSessions,
        clockMs = clockMs,
    )
    private val fragmenter = FragmentReassembler(clockMs = clockMs)
    private val peerLock = Any()
    private val peers = LinkedHashMap<String, VerifiedPeerInfo>()
    private val unauthenticatedCandidates = LinkedHashMap<String, LinkedHashMap<String, VerifiedPeerInfo>>()
    private val authenticatedSigningKeys = LinkedHashMap<String, AuthenticatedKeyBinding>()
    private val peerStateEchoedHash = ConcurrentHashMap<String, ByteArray>()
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
        synchronized(peerLock) {
            peers.clear()
            unauthenticatedCandidates.clear()
            authenticatedSigningKeys.clear()
        }
        peerStateEchoedHash.clear()
        peerLinkMap.clear()
        synchronized(seenLock) { seenPackets.clear() }
    }

    fun peerInfo(peerId: String): VerifiedPeerInfo? = synchronized(peerLock) {
        val normalized = peerId.trim().lowercase()
        peers[normalized] ?: unauthenticatedCandidates[normalized]?.values?.maxByOrNull { it.lastSeenMs }
    }

    fun peerInfoForSigningKey(peerId: String, signingPublicKeyHex: String): VerifiedPeerInfo? = synchronized(peerLock) {
        val normalized = peerId.trim().lowercase()
        val targetSigning = signingPublicKeyHex.trim().lowercase()
        peers[normalized]?.takeIf { it.signingPublicKeyHex.equals(targetSigning, ignoreCase = true) }
            ?: unauthenticatedCandidates[normalized]?.get(targetSigning)
    }

    fun authenticatedSigningKey(peerId: String): ByteArray? = synchronized(peerLock) {
        authenticatedSigningKeys[peerId.trim().lowercase()]?.signingPublicKey?.copyOf()
    }

    /**
     * Records a Noise-authenticated `(noisePublicKey, signingPublicKey)` binding (from Noise
     * `PEER_STATE` or an authenticated `CASHU_PAYMENT_OFFER`). Purges any conflicting
     * unauthenticated announcement candidates for [peerId]. Returns `false` if [peerId] is
     * already authenticated to a different signing key.
     */
    fun recordAuthenticatedSigningKey(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        signingPublicKey: ByteArray,
    ): Boolean {
        val normalized = peerId.trim().lowercase()
        if (remoteStaticPublicKey.size != 32 || signingPublicKey.size != 32) return false
        if (!BitchatIdentity.matchesPeerId(normalized, remoteStaticPublicKey)) return false
        val signingHex = BitchatHex.encode(signingPublicKey)
        var promotedPeer: VerifiedPeerInfo? = null
        val accepted = synchronized(peerLock) {
            val existingBinding = authenticatedSigningKeys[normalized]
            if (existingBinding != null) {
                if (!existingBinding.noisePublicKey.contentEquals(remoteStaticPublicKey) ||
                    !existingBinding.signingPublicKey.contentEquals(signingPublicKey)
                ) {
                    return@synchronized false
                }
                return@synchronized true
            }
            while (authenticatedSigningKeys.size >= MAX_TRACKED_PEERS) {
                val victim = authenticatedSigningKeys.keys.firstOrNull { key ->
                    !noiseSessions.hasEstablishedSession(key) && !isProtectedNoisePeer(key)
                } ?: break
                authenticatedSigningKeys.remove(victim)
            }
            authenticatedSigningKeys[normalized] = AuthenticatedKeyBinding(
                noisePublicKey = remoteStaticPublicKey.copyOf(),
                signingPublicKey = signingPublicKey.copyOf(),
            )
            val candidates = unauthenticatedCandidates.remove(normalized)
            val matchingCandidate = candidates?.get(signingHex)
            val currentPeer = peers[normalized]
            if (matchingCandidate != null) {
                peers[normalized] = matchingCandidate
                promotedPeer = matchingCandidate
            } else if (currentPeer != null && !currentPeer.signingPublicKey.contentEquals(signingPublicKey)) {
                peers.remove(normalized)
            }
            true
        }
        promotedPeer?.let(callbacks::onPeerAnnounced)
        return accepted
    }

    fun hasEstablishedNoise(peerId: String): Boolean = noiseSessions.hasEstablishedSession(peerId)

    fun authenticatedRemoteStaticKey(peerId: String): ByteArray? =
        noiseSessions.authenticatedRemoteStaticKey(peerId)

    /** The final handshake hash of the established Noise session with [peerId], if any. */
    fun handshakeHash(peerId: String): ByteArray? = noiseSessions.handshakeHash(peerId)

    fun sessionEstablishedAtMs(peerId: String): Long? = noiseSessions.sessionEstablishedAtMs(peerId)

    fun pruneIdleNoiseSessions(maxIdleMs: Long): Int =
        noiseSessions.pruneIdleSessions(maxIdleMs = maxIdleMs, isProtectedPeer = isProtectedNoisePeer)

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
        return transmitPacket(packet, targetLinkId = targetLinkId)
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
        val encrypted = try {
            noiseSessions.encrypt(normalized, payload.encode())
        } catch (_: IllegalStateException) {
            return false
        }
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
        return transmitPacket(packet, targetLinkId = null)
    }

    fun resetNoiseSession(peerId: String) {
        val normalized = peerId.trim().lowercase()
        peerStateEchoedHash.remove(normalized)
        noiseSessions.removeSession(normalized)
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

    override fun onBluetoothDisabled() {
        started = false
        noiseSessions.clearAll()
        fragmenter.clear()
        synchronized(peerLock) {
            peers.clear()
            unauthenticatedCandidates.clear()
            authenticatedSigningKeys.clear()
        }
        peerStateEchoedHash.clear()
        peerLinkMap.clear()
        callbacks.onBluetoothDisabled()
    }

    override fun onFrameReceived(frame: InboundMeshFrame) {
        if (!started) return
        val packet = BinaryProtocol.decode(frame.rawBytes) ?: return
        handlePacket(packet, frame.linkId, frame.rssi)
    }

    private fun handlePacket(
        packet: BitchatPacket,
        linkId: String,
        rssi: Int?,
        fromReassembly: Boolean = false,
    ) {
        val senderPeerId = packet.senderPeerId.lowercase()
        if (senderPeerId == identity.peerId) return

        // Clamp inbound TTL so crafted packets cannot bypass hop limits or bounce indefinitely.
        val clampedTtl = minOf(packet.ttl.toInt(), BitchatBleConstants.DEFAULT_TTL_HOPS.toInt()).toUByte()
        val normalizedPacket = if (clampedTtl != packet.ttl) packet.copy(ttl = clampedTtl) else packet

        // Handle fragmentation first, deduplicating each fragment before relaying to prevent mesh loops.
        if (normalizedPacket.type == MessageType.FRAGMENT.value) {
            if (fromReassembly) return // forbid nested FRAGMENT packets
            val fragDedupKey = dedupId(normalizedPacket, senderPeerId)
            val isNewFragment = recordSeen(fragDedupKey, allowDuplicate = false)
            if (!isNewFragment) return

            val addressedToMe = isAddressedToMe(normalizedPacket)
            if (!addressedToMe) {
                relayIfEligible(normalizedPacket, linkId)
            }
            if (addressedToMe || normalizedPacket.isBroadcast()) {
                val reassembled = fragmenter.onFragment(normalizedPacket)
                if (reassembled != null) {
                    val effectiveTtl = minOf(reassembled.ttl.toInt(), normalizedPacket.ttl.toInt()).toUByte()
                    handlePacket(
                        if (effectiveTtl != reassembled.ttl) reassembled.copy(ttl = effectiveTtl) else reassembled,
                        linkId,
                        rssi,
                        fromReassembly = true,
                    )
                }
            }
            return
        }

        val messageType = MessageType.fromValue(normalizedPacket.type)

        // Enforce timestamp freshness on signed/state-mutating broadcasts (5-minute window).
        if (messageType in TIMESTAMP_CHECKED_TYPES && !isTimestampFresh(normalizedPacket.timestamp)) {
            return
        }

        // Deduplicate packets (allow fresh direct ANNOUNCE or direct Cashu request broadcasts
        // to refresh hops/RSSI locally, but never re-relay a duplicate).
        val dedupKey = dedupId(normalizedPacket, senderPeerId)
        val allowFreshDirect =
            (messageType == MessageType.ANNOUNCE || messageType == MessageType.CASHU_PAYMENT_REQUEST) &&
                normalizedPacket.ttl >= BitchatBleConstants.DEFAULT_TTL_HOPS
        val seenState = recordSeenStatus(dedupKey, allowFreshDirect)
        if (seenState == SeenStatus.DUPLICATE_DROP) {
            return
        }

        // Remember freshest link toward this sender (prefer lower-hop / direct links).
        val hops = (BitchatBleConstants.DEFAULT_TTL_HOPS.toInt() - normalizedPacket.ttl.toInt()).coerceAtLeast(0)
        val existingPeer = peerInfo(senderPeerId)
        if (existingPeer == null || hops <= existingPeer.hops) {
            peerLinkMap[senderPeerId] = linkId
        }

        val valid = when (messageType) {
            MessageType.ANNOUNCE -> handleAnnounce(normalizedPacket, senderPeerId, linkId, rssi, hops)
            MessageType.LEAVE -> handleLeave(normalizedPacket, senderPeerId)
            MessageType.CASHU_PAYMENT_REQUEST -> handleCashuBroadcast(normalizedPacket, senderPeerId, hops, rssi, isCancel = false)
            MessageType.CASHU_PAYMENT_CANCEL -> handleCashuBroadcast(normalizedPacket, senderPeerId, hops, rssi, isCancel = true)
            MessageType.NOISE_HANDSHAKE -> {
                if (isAddressedToMe(normalizedPacket)) {
                    handleNoiseHandshake(normalizedPacket, senderPeerId)
                    return // addressed to us; never relay
                }
                true
            }
            MessageType.NOISE_ENCRYPTED -> {
                if (isAddressedToMe(normalizedPacket)) {
                    handleNoiseEncrypted(normalizedPacket, senderPeerId)
                    return // addressed to us; never relay
                }
                true
            }
            else -> {
                // Unknown or chat-only packet types: never process locally, but relay if not addressed to us.
                !isAddressedToMe(normalizedPacket)
            }
        }

        // Never re-relay duplicates (allowFreshDirect) or already-relayed reassembled broadcast fragments.
        if (valid &&
            seenState == SeenStatus.NEW &&
            !fromReassembly &&
            !isAddressedToMe(normalizedPacket)
        ) {
            relayIfEligible(normalizedPacket, linkId)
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

        val noiseHex = BitchatHex.encode(announcement.noisePublicKey)
        val signingHex = BitchatHex.encode(announcement.signingPublicKey)
        val trustedSigningHex = trustedSigningKeyProvider?.invoke(noiseHex)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (trustedSigningHex != null && !trustedSigningHex.equals(signingHex, ignoreCase = true)) {
            return false
        }

        val info = synchronized(peerLock) {
            val authBinding = authenticatedSigningKeys[senderPeerId]
            if (authBinding != null) {
                if (!authBinding.noisePublicKey.contentEquals(announcement.noisePublicKey) ||
                    !authBinding.signingPublicKey.contentEquals(announcement.signingPublicKey)
                ) {
                    return false
                }
            }

            val isAuthoritative = authBinding != null || trustedSigningHex != null
            val existing = if (isAuthoritative) {
                peers[senderPeerId]
            } else {
                unauthenticatedCandidates[senderPeerId]?.get(signingHex)
            }
            if (existing != null && !existing.noisePublicKey.contentEquals(announcement.noisePublicKey)) {
                return false
            }

            val built = VerifiedPeerInfo(
                peerId = senderPeerId,
                nickname = announcement.nickname.ifBlank { BitchatIdentity.defaultNicknameForPeerId(senderPeerId) },
                noisePublicKey = announcement.noisePublicKey,
                signingPublicKey = announcement.signingPublicKey,
                lastLinkId = linkId,
                rssi = rssi ?: existing?.rssi,
                hops = hops,
                lastSeenMs = clockMs(),
            )
            if (isAuthoritative) {
                if (peers.size >= MAX_TRACKED_PEERS && !peers.containsKey(senderPeerId)) {
                    evictOldestPeerLocked()
                }
                peers[senderPeerId] = built
                unauthenticatedCandidates.remove(senderPeerId)
            } else {
                if (unauthenticatedCandidates.size >= MAX_TRACKED_PEERS && !unauthenticatedCandidates.containsKey(senderPeerId)) {
                    val oldestPeer = unauthenticatedCandidates.entries
                        .minByOrNull { (_, map) -> map.values.maxOfOrNull { it.lastSeenMs } ?: 0L }
                        ?.key
                    if (oldestPeer != null) {
                        unauthenticatedCandidates.remove(oldestPeer)
                    }
                }
                val candidates = unauthenticatedCandidates.getOrPut(senderPeerId) { LinkedHashMap() }
                if (candidates.size >= MAX_UNAUTHENTICATED_CANDIDATES_PER_PEER && !candidates.containsKey(signingHex)) {
                    val oldestSigning = candidates.entries.minByOrNull { it.value.lastSeenMs }?.key
                    if (oldestSigning != null) candidates.remove(oldestSigning)
                }
                candidates[signingHex] = built
            }
            peerLinkMap[senderPeerId] = linkId
            built
        }
        callbacks.onPeerAnnounced(info)
        return true
    }

    private fun handleLeave(packet: BitchatPacket, senderPeerId: String): Boolean {
        var shouldNotifyLeft = false
        var shouldDropNoise = false
        val accepted = synchronized(peerLock) {
            val authBinding = authenticatedSigningKeys[senderPeerId]
            val authoritativePeer = peers[senderPeerId]
            val hasEstablishedNoise = noiseSessions.hasEstablishedSession(senderPeerId)

            if (authBinding != null) {
                if (!verifySignedPacket(packet, authBinding.signingPublicKey)) return false
                peers.remove(senderPeerId)
                unauthenticatedCandidates.remove(senderPeerId)
                peerLinkMap.remove(senderPeerId)
                shouldDropNoise = true
                shouldNotifyLeft = true
                return@synchronized true
            }

            if (authoritativePeer != null) {
                val trustedSigning = trustedSigningKeyProvider?.invoke(authoritativePeer.noisePublicKeyHex)
                    ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                val isTrusted = trustedSigning != null &&
                    trustedSigning.equals(authoritativePeer.signingPublicKeyHex, ignoreCase = true)
                if (!verifySignedPacket(packet, authoritativePeer.signingPublicKey)) return false
                if (hasEstablishedNoise && !isTrusted) {
                    // Do not drop an established Noise session on an unauthenticated signing key.
                    return false
                }
                peers.remove(senderPeerId)
                unauthenticatedCandidates.remove(senderPeerId)
                peerLinkMap.remove(senderPeerId)
                shouldDropNoise = isTrusted || !hasEstablishedNoise
                shouldNotifyLeft = true
                return@synchronized true
            }

            val candidates = unauthenticatedCandidates[senderPeerId] ?: return false
            val matchingKey = candidates.entries.firstOrNull { (_, info) ->
                verifySignedPacket(packet, info.signingPublicKey)
            }?.key ?: return false
            if (hasEstablishedNoise) {
                // Only remove the matching unauthenticated candidate; never tear down the Noise session.
                candidates.remove(matchingKey)
                if (candidates.isEmpty()) unauthenticatedCandidates.remove(senderPeerId)
                return@synchronized false
            }
            candidates.remove(matchingKey)
            if (candidates.isEmpty()) {
                unauthenticatedCandidates.remove(senderPeerId)
                peerLinkMap.remove(senderPeerId)
                shouldNotifyLeft = true
            }
            true
        }
        if (shouldDropNoise) {
            peerStateEchoedHash.remove(senderPeerId)
            noiseSessions.removeSession(senderPeerId)
        }
        if (shouldNotifyLeft) {
            callbacks.onPeerLeft(senderPeerId)
        }
        return accepted
    }

    private fun handleCashuBroadcast(
        packet: BitchatPacket,
        senderPeerId: String,
        hops: Int,
        rssi: Int?,
        isCancel: Boolean,
    ): Boolean {
        val updatedPeer = synchronized(peerLock) {
            val authBinding = authenticatedSigningKeys[senderPeerId]
            val authoritative = peers[senderPeerId]
            if (authBinding != null) {
                val peer = authoritative?.takeIf { it.signingPublicKey.contentEquals(authBinding.signingPublicKey) }
                    ?: return false
                if (!verifySignedPacket(packet, authBinding.signingPublicKey)) return false
                val updated = peer.copy(
                    rssi = rssi ?: peer.rssi,
                    hops = minOf(peer.hops, hops),
                    lastSeenMs = clockMs(),
                )
                peers[senderPeerId] = updated
                updated
            } else if (authoritative != null) {
                if (!verifySignedPacket(packet, authoritative.signingPublicKey)) return false
                val updated = authoritative.copy(
                    rssi = rssi ?: authoritative.rssi,
                    hops = minOf(authoritative.hops, hops),
                    lastSeenMs = clockMs(),
                )
                peers[senderPeerId] = updated
                updated
            } else {
                val candidates = unauthenticatedCandidates[senderPeerId] ?: return false
                val matched = candidates.entries.firstOrNull { (_, info) ->
                    verifySignedPacket(packet, info.signingPublicKey)
                } ?: return false
                val updated = matched.value.copy(
                    rssi = rssi ?: matched.value.rssi,
                    hops = minOf(matched.value.hops, hops),
                    lastSeenMs = clockMs(),
                )
                candidates[matched.key] = updated
                updated
            }
        }
        if (isCancel) {
            callbacks.onCashuPaymentCancelBroadcast(updatedPeer, packet.payload)
        } else {
            callbacks.onCashuPaymentRequestBroadcast(updatedPeer, packet.payload, hops, updatedPeer.rssi)
        }
        return true
    }

    private fun handleNoiseHandshake(packet: BitchatPacket, senderPeerId: String) {
        try {
            val result = noiseSessions.processHandshakeMessage(
                peerId = senderPeerId,
                payload = packet.payload,
                acceptInboundResponder = acceptInboundHandshakes,
                isProtectedPeer = isProtectedNoisePeer,
            )
            result.outboundMessage?.let { reply ->
                sendNoiseHandshake(senderPeerId, reply)
            }
            if (result.establishedNow && result.remoteStaticPublicKey != null) {
                peerStateEchoedHash.remove(senderPeerId)
                sendLocalPeerState(senderPeerId)
                callbacks.onNoiseEstablished(senderPeerId, result.remoteStaticPublicKey)
            }
        } catch (_: Exception) {
            // Drop malformed/spoofed handshake frames without tearing down active sessions.
        }
    }

    private fun handleNoiseEncrypted(packet: BitchatPacket, senderPeerId: String) {
        if (!noiseSessions.hasEstablishedSession(senderPeerId)) return
        val remoteStatic = noiseSessions.authenticatedRemoteStaticKey(senderPeerId) ?: return
        try {
            val decrypted = noiseSessions.decrypt(senderPeerId, packet.payload)
            val noisePayload = NoisePayload.decode(decrypted) ?: return
            if (noisePayload.type == NoisePayloadType.PEER_STATE) {
                val state = AuthenticatedPeerStatePayload.decode(noisePayload.body) ?: return
                if (!recordAuthenticatedSigningKey(senderPeerId, remoteStatic, state.signingPublicKey)) {
                    return
                }
                val currentHash = noiseSessions.handshakeHash(senderPeerId)
                if (currentHash != null) {
                    val prev = peerStateEchoedHash[senderPeerId]
                    if (prev == null || !prev.contentEquals(currentHash)) {
                        peerStateEchoedHash[senderPeerId] = currentHash.copyOf()
                        sendLocalPeerState(senderPeerId)
                    }
                }
                return
            }
            callbacks.onNoisePayloadReceived(senderPeerId, remoteStatic, noisePayload)
        } catch (_: Exception) {
            // Silently drop spoofed/corrupted/replayed encrypted packets on the open BLE mesh
            // so a single forged frame can never abort an active payment session.
        }
    }

    private fun sendLocalPeerState(peerId: String) {
        val body = AuthenticatedPeerStatePayload(signingPublicKey = identity.signingPublicKey).encode() ?: return
        sendNoisePayload(peerId, NoisePayload(NoisePayloadType.PEER_STATE, body))
    }

    private fun evictOldestPeerLocked() {
        val victim = peers.entries
            .filter { (key, _) ->
                !noiseSessions.hasEstablishedSession(key) &&
                    !authenticatedSigningKeys.containsKey(key) &&
                    !isProtectedNoisePeer(key)
            }
            .minByOrNull { it.value.lastSeenMs }
            ?.key
            ?: peers.entries
                .filter { (key, _) -> !noiseSessions.hasEstablishedSession(key) && !isProtectedNoisePeer(key) }
                .minByOrNull { it.value.lastSeenMs }
                ?.key
        if (victim != null) {
            peers.remove(victim)
            peerLinkMap.remove(victim)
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
    ): Boolean {
        val attCap = transport.maxFrameBytes().coerceAtLeast(FragmentReassembler.MIN_FRAGMENT_WIRE_BYTES)
        val threshold = minOf(FragmentReassembler.DEFAULT_FRAGMENT_THRESHOLD_BYTES, attCap)
        val parts = fragmenter.fragmentIfNeeded(packet, mtuThresholdBytes = threshold)
        val encodedFrames = parts.mapNotNull { part ->
            // Apply PKCS#7 padding on unfragmented Noise packets only when the resulting
            // padded block fits within the negotiated ATT payload limit.
            val usePadding = parts.size == 1 && part.type == MessageType.NOISE_ENCRYPTED.value
            BinaryProtocol.encode(
                packet = part,
                padding = usePadding,
                maxPaddedBytes = if (usePadding) attCap else null,
            )
        }
        if (encodedFrames.isEmpty()) return false
        return transport.broadcastRawFrames(
            frames = encodedFrames,
            targetLinkId = targetLinkId,
            excludeLinkId = excludeLinkId,
        )
    }

    private fun relayIfEligible(packet: BitchatPacket, ingressLinkId: String) {
        if (!enableRelay) return
        if (packet.ttl == 0u.toUByte()) return
        val relayed = packet.copy(ttl = (packet.ttl - 1u).toUByte())
        transmitPacket(relayed, targetLinkId = null, excludeLinkId = ingressLinkId)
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

    private enum class SeenStatus { NEW, REFRESH_LOCAL_ONLY, DUPLICATE_DROP }

    private fun recordSeen(key: String, allowDuplicate: Boolean): Boolean =
        recordSeenStatus(key, allowDuplicate) != SeenStatus.DUPLICATE_DROP

    private fun recordSeenStatus(key: String, allowDuplicate: Boolean): SeenStatus = synchronized(seenLock) {
        val now = clockMs()
        if (seenPackets.containsKey(key)) {
            val seenAt = seenPackets[key] ?: 0L
            if (now - seenAt <= BitchatBleConstants.MESSAGE_REPLAY_WINDOW_MS) {
                return if (allowDuplicate) SeenStatus.REFRESH_LOCAL_ONLY else SeenStatus.DUPLICATE_DROP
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
        SeenStatus.NEW
    }

    companion object {
        private const val MAX_TRACKED_PEERS = 128
        private const val MAX_UNAUTHENTICATED_CANDIDATES_PER_PEER = 4
        private val TIMESTAMP_CHECKED_TYPES = setOf(
            MessageType.ANNOUNCE,
            MessageType.LEAVE,
            MessageType.CASHU_PAYMENT_REQUEST,
            MessageType.CASHU_PAYMENT_CANCEL,
        )
    }
}
