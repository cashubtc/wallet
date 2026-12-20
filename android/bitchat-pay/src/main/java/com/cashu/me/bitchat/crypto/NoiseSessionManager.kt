package com.cashu.me.bitchat.crypto

/**
 * Result of processing an inbound `NOISE_HANDSHAKE (0x10)` packet.
 */
data class HandshakeStepResult(
    val outboundMessage: ByteArray?,
    val establishedNow: Boolean,
    val remoteStaticPublicKey: ByteArray?,
)

/**
 * Thread-safe manager of per-peer [NoiseXXSession] instances.
 *
 * Keeps inbound responder replacements isolated from any already-established session
 * until the replacement completes and passes peer-ID binding.
 */
class NoiseSessionManager(
    private val localIdentity: BitchatIdentity,
) {
    private val lock = Any()
    private val activeSessions = LinkedHashMap<String, NoiseXXSession>()
    private val responderCandidates = LinkedHashMap<String, NoiseXXSession>()

    fun initiateHandshake(peerId: String): ByteArray = synchronized(lock) {
        val normalized = peerId.trim().lowercase()
        responderCandidates.remove(normalized)?.destroy()
        activeSessions.remove(normalized)?.destroy()
        val session = NoiseXXSession(
            peerId = normalized,
            isInitiator = true,
            localStaticPrivateKey = localIdentity.noisePrivateKey,
            localStaticPublicKey = localIdentity.noisePublicKey,
        )
        activeSessions[normalized] = session
        session.startHandshake()
    }

    fun processHandshakeMessage(
        peerId: String,
        payload: ByteArray,
        acceptInboundResponder: Boolean = true,
    ): HandshakeStepResult = synchronized(lock) {
        val normalized = peerId.trim().lowercase()

        // 32-byte XX msg1 is always a fresh initiator request from the remote peer.
        if (payload.size == 32) {
            if (!acceptInboundResponder) {
                return HandshakeStepResult(null, false, null)
            }
            val candidate = NoiseXXSession(
                peerId = normalized,
                isInitiator = false,
                localStaticPrivateKey = localIdentity.noisePrivateKey,
                localStaticPublicKey = localIdentity.noisePublicKey,
            )
            responderCandidates.remove(normalized)?.destroy()
            while (responderCandidates.size >= MAX_RESPONDER_CANDIDATES) {
                val oldestKey = responderCandidates.keys.firstOrNull() ?: break
                responderCandidates.remove(oldestKey)?.destroy()
            }
            val response = candidate.processHandshakeMessage(payload)
            responderCandidates[normalized] = candidate
            return HandshakeStepResult(
                outboundMessage = response,
                establishedNow = false,
                remoteStaticPublicKey = null,
            )
        }

        // 64-byte XX msg3 completes a pending responder candidate.
        if (payload.size == 64) {
            if (!acceptInboundResponder) {
                return HandshakeStepResult(null, false, null)
            }
            val candidate = responderCandidates[normalized]
                ?: return HandshakeStepResult(null, false, null)
            try {
                val response = candidate.processHandshakeMessage(payload)
                if (candidate.isEstablished) {
                    responderCandidates.remove(normalized)
                    while (activeSessions.size >= MAX_ACTIVE_SESSIONS && !activeSessions.containsKey(normalized)) {
                        val oldestKey = activeSessions.keys.firstOrNull() ?: break
                        activeSessions.remove(oldestKey)?.destroy()
                    }
                    activeSessions.put(normalized, candidate)?.destroy()
                    return HandshakeStepResult(
                        outboundMessage = response,
                        establishedNow = true,
                        remoteStaticPublicKey = candidate.authenticatedRemoteStaticKey,
                    )
                }
                return HandshakeStepResult(response, false, null)
            } catch (e: Exception) {
                responderCandidates.remove(normalized)?.destroy()
                throw e
            }
        }

        // 96-byte XX msg2 advances our active initiator session and completes it.
        // Ignore duplicate/stale msg2 on an already-established session and ignore unknown lengths.
        if (payload.size != 96) {
            return HandshakeStepResult(null, false, null)
        }
        val session = activeSessions[normalized]
            ?: return HandshakeStepResult(null, false, null)
        if (session.isEstablished) {
            return HandshakeStepResult(null, false, null)
        }
        val response = session.processHandshakeMessage(payload)
        return HandshakeStepResult(
            outboundMessage = response,
            establishedNow = session.isEstablished,
            remoteStaticPublicKey = session.authenticatedRemoteStaticKey,
        )
    }

    fun hasEstablishedSession(peerId: String): Boolean = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.isEstablished == true
    }

    fun authenticatedRemoteStaticKey(peerId: String): ByteArray? = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.authenticatedRemoteStaticKey
    }

    /**
     * The final Noise `h` of the established session with [peerId], the value
     * both ends hold and the emoji check is derived from; null until established.
     */
    fun handshakeHash(peerId: String): ByteArray? = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.sessionToken
    }

    fun encrypt(peerId: String, plaintext: ByteArray): ByteArray = synchronized(lock) {
        val session = activeSessions[peerId.trim().lowercase()]
            ?: throw IllegalStateException("No Noise session for $peerId")
        session.encrypt(plaintext)
    }

    fun decrypt(peerId: String, ciphertext: ByteArray): ByteArray = synchronized(lock) {
        val session = activeSessions[peerId.trim().lowercase()]
            ?: throw IllegalStateException("No Noise session for $peerId")
        session.decrypt(ciphertext)
    }

    fun removeSession(peerId: String) = synchronized(lock) {
        val normalized = peerId.trim().lowercase()
        activeSessions.remove(normalized)?.destroy()
        responderCandidates.remove(normalized)?.destroy()
    }

    fun clearAll() = synchronized(lock) {
        activeSessions.values.forEach(NoiseXXSession::destroy)
        responderCandidates.values.forEach(NoiseXXSession::destroy)
        activeSessions.clear()
        responderCandidates.clear()
    }

    companion object {
        private const val MAX_ACTIVE_SESSIONS = 64
        private const val MAX_RESPONDER_CANDIDATES = 32
    }
}
