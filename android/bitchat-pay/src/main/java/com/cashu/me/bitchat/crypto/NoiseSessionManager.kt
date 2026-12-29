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
    private val maxActiveSessions: Int = DEFAULT_MAX_ACTIVE_SESSIONS,
    private val maxResponderCandidates: Int = DEFAULT_MAX_RESPONDER_CANDIDATES,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class ActiveSessionEntry(
        val session: NoiseXXSession,
        val createdAtMs: Long,
        var establishedAtMs: Long? = null,
        var lastActivityAtMs: Long = createdAtMs,
    )

    private data class CandidateEntry(
        val session: NoiseXXSession,
        val createdAtMs: Long,
    )

    private val lock = Any()
    private val activeSessions = LinkedHashMap<String, ActiveSessionEntry>()
    private val responderCandidates = LinkedHashMap<String, CandidateEntry>()

    fun initiateHandshake(peerId: String): ByteArray = synchronized(lock) {
        val normalized = peerId.trim().lowercase()
        val now = clockMs()
        responderCandidates.remove(normalized)?.session?.destroy()
        activeSessions.remove(normalized)?.session?.destroy()
        val session = NoiseXXSession(
            peerId = normalized,
            isInitiator = true,
            localStaticPrivateKey = localIdentity.noisePrivateKey,
            localStaticPublicKey = localIdentity.noisePublicKey,
        )
        while (activeSessions.size >= maxActiveSessions) {
            val oldestKey = activeSessions.keys.firstOrNull() ?: break
            activeSessions.remove(oldestKey)?.session?.destroy()
        }
        activeSessions[normalized] = ActiveSessionEntry(session = session, createdAtMs = now)
        session.startHandshake()
    }

    fun processHandshakeMessage(
        peerId: String,
        payload: ByteArray,
        acceptInboundResponder: Boolean = true,
        isProtectedPeer: (String) -> Boolean = { false },
    ): HandshakeStepResult = synchronized(lock) {
        val normalized = peerId.trim().lowercase()
        val now = clockMs()
        pruneStaleCandidatesLocked(now)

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
            responderCandidates.remove(normalized)?.session?.destroy()
            while (responderCandidates.size >= maxResponderCandidates) {
                val oldestKey = responderCandidates.keys.firstOrNull() ?: break
                responderCandidates.remove(oldestKey)?.session?.destroy()
            }
            val response = candidate.processHandshakeMessage(payload)
            responderCandidates[normalized] = CandidateEntry(session = candidate, createdAtMs = now)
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
            val candidateEntry = responderCandidates[normalized]
                ?: return HandshakeStepResult(null, false, null)
            val candidate = candidateEntry.session
            try {
                val response = candidate.processHandshakeMessage(payload)
                if (candidate.isEstablished) {
                    responderCandidates.remove(normalized)
                    if (!activeSessions.containsKey(normalized) && activeSessions.size >= maxActiveSessions) {
                        val victim = activeSessions.keys.firstOrNull { !isProtectedPeer(it) }
                        if (victim == null) {
                            candidate.destroy()
                            return HandshakeStepResult(null, false, null)
                        }
                        activeSessions.remove(victim)?.session?.destroy()
                    }
                    activeSessions.put(
                        normalized,
                        ActiveSessionEntry(
                            session = candidate,
                            createdAtMs = candidateEntry.createdAtMs,
                            establishedAtMs = now,
                            lastActivityAtMs = now,
                        ),
                    )?.session?.destroy()
                    return HandshakeStepResult(
                        outboundMessage = response,
                        establishedNow = true,
                        remoteStaticPublicKey = candidate.authenticatedRemoteStaticKey,
                    )
                }
                return HandshakeStepResult(response, false, null)
            } catch (e: Exception) {
                responderCandidates.remove(normalized)?.session?.destroy()
                throw e
            }
        }

        // 96-byte XX msg2 advances our active initiator session and completes it.
        // Ignore duplicate/stale msg2 on an already-established session and ignore unknown lengths.
        if (payload.size != 96) {
            return HandshakeStepResult(null, false, null)
        }
        val entry = activeSessions[normalized]
            ?: return HandshakeStepResult(null, false, null)
        val session = entry.session
        if (session.isEstablished) {
            return HandshakeStepResult(null, false, null)
        }
        val response = session.processHandshakeMessage(payload)
        if (session.isEstablished) {
            entry.establishedAtMs = now
            entry.lastActivityAtMs = now
        }
        return HandshakeStepResult(
            outboundMessage = response,
            establishedNow = session.isEstablished,
            remoteStaticPublicKey = session.authenticatedRemoteStaticKey,
        )
    }

    fun hasEstablishedSession(peerId: String): Boolean = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.session?.isEstablished == true
    }

    fun authenticatedRemoteStaticKey(peerId: String): ByteArray? = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.session?.authenticatedRemoteStaticKey
    }

    /**
     * The final Noise `h` of the established session with [peerId], the value
     * both ends hold and the emoji check is derived from; null until established.
     */
    fun handshakeHash(peerId: String): ByteArray? = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.session?.sessionToken
    }

    fun sessionEstablishedAtMs(peerId: String): Long? = synchronized(lock) {
        val entry = activeSessions[peerId.trim().lowercase()] ?: return@synchronized null
        if (entry.session.isEstablished) entry.establishedAtMs else null
    }

    fun touchSession(peerId: String) = synchronized(lock) {
        activeSessions[peerId.trim().lowercase()]?.lastActivityAtMs = clockMs()
    }

    /** Expires idle responder sessions that are not protected by an active payment flow. */
    fun pruneIdleSessions(
        maxIdleMs: Long,
        isProtectedPeer: (String) -> Boolean = { false },
    ): Int = synchronized(lock) {
        val now = clockMs()
        pruneStaleCandidatesLocked(now)
        var removed = 0
        val iter = activeSessions.entries.iterator()
        while (iter.hasNext()) {
            val (peerId, entry) = iter.next()
            if (!entry.session.isInitiator &&
                entry.session.isEstablished &&
                !isProtectedPeer(peerId) &&
                now - entry.lastActivityAtMs > maxIdleMs
            ) {
                entry.session.destroy()
                iter.remove()
                removed++
            }
        }
        removed
    }

    fun encrypt(peerId: String, plaintext: ByteArray): ByteArray = synchronized(lock) {
        val entry = activeSessions[peerId.trim().lowercase()]
            ?: throw IllegalStateException("No Noise session for $peerId")
        entry.lastActivityAtMs = clockMs()
        entry.session.encrypt(plaintext)
    }

    fun decrypt(peerId: String, ciphertext: ByteArray): ByteArray = synchronized(lock) {
        val entry = activeSessions[peerId.trim().lowercase()]
            ?: throw IllegalStateException("No Noise session for $peerId")
        val plain = entry.session.decrypt(ciphertext)
        entry.lastActivityAtMs = clockMs()
        plain
    }

    fun removeSession(peerId: String) = synchronized(lock) {
        val normalized = peerId.trim().lowercase()
        activeSessions.remove(normalized)?.session?.destroy()
        responderCandidates.remove(normalized)?.session?.destroy()
    }

    fun clearAll() = synchronized(lock) {
        activeSessions.values.forEach { it.session.destroy() }
        responderCandidates.values.forEach { it.session.destroy() }
        activeSessions.clear()
        responderCandidates.clear()
    }

    private fun pruneStaleCandidatesLocked(now: Long) {
        val iter = responderCandidates.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next().value
            if (now - entry.createdAtMs > RESPONDER_CANDIDATE_TTL_MS) {
                entry.session.destroy()
                iter.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ACTIVE_SESSIONS = 8
        const val DEFAULT_MAX_RESPONDER_CANDIDATES = 8
        private const val RESPONDER_CANDIDATE_TTL_MS = 15_000L
    }
}
