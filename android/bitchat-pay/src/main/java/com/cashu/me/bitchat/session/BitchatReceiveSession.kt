package com.cashu.me.bitchat.session

import com.cashu.me.bitchat.ble.BitchatBleConstants
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
import com.cashu.me.bitchat.ble.RetryingPacketSender
import com.cashu.me.bitchat.ble.VerifiedPeerInfo
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NearbyEmojiCode
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.CashuPaymentCancelBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentOfferPayload
import com.cashu.me.bitchat.protocol.CashuPaymentReceiptPayload
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentSelectPayload
import com.cashu.me.bitchat.protocol.CashuPaymentTokenPayload
import com.cashu.me.bitchat.protocol.CashuPaymentVerifyPayload
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
import com.cashu.me.bitchat.protocol.PaymentVerifyStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Receiver-side bitchat payment session state machine.
 *
 * Broadcasts a signed `CASHU_PAYMENT_REQUEST (0x30)` over the live bitchat BLE mesh,
 * completes Noise XX handshakes with interested senders, re-confirms the active request
 * via `CASHU_PAYMENT_OFFER (0x30)`, handles `CASHU_PAYMENT_TOKEN (0x31)` idempotently
 * (caching receipts so sender retries self-heal dropped BLE receipts), and sends
 * `CASHU_PAYMENT_RECEIPT (0x32)` redundantly across active links.
 *
 * While a payer that has not remembered this phone compares the emojis, `CASHU_PAYMENT_VERIFY
 * (0x34)` STARTED puts the session in [BitchatReceivePhase.Verifying] with the same four emojis
 * (derived from the same handshake hash). MATCHED, or a TOKEN, moves it to a matched
 * [BitchatReceivePhase.Connected]; STOPPED from the payer, or [stopVerification] here, resets
 * that Noise session and goes back to [BitchatReceivePhase.Broadcasting] with the request open.
 * The receiver never remembers anyone.
 */
class BitchatReceiveSession(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val settlementHandler: BitchatTokenSettlementHandler,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val controlRetryDelayMs: Long = 350L,
    /** A check whose payer has stopped re-sending STARTED for this long is abandoned. */
    private val verifyIdleTimeoutMs: Long = 10_000L,
    /** Maximum age of an established Noise session when starting an emoji check. */
    private val maxVerifySessionAgeMs: Long = DEFAULT_MAX_VERIFY_SESSION_AGE_MS,
    /** Maximum idle time for responder Noise sessions that have not started an active payment. */
    private val idleUnselectedSessionMs: Long = DEFAULT_IDLE_UNSELECTED_SESSION_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class ActiveRequest(
        val requestId: String,
        val encodedRequest: String,
        val unit: String,
    )

    private class SelectedSession(
        val handshakeHash: ByteArray,
        val requestId: String,
        val selectedAtMs: Long,
        val sasCommit: ByteArray?,
        val receiverNonce: ByteArray?,
    ) {
        /** Last SELECT on this session. A payer repeats it to check that this phone still listens. */
        @Volatile var lastSelectAtMs: Long = selectedAtMs
    }

    private val mutableState = MutableStateFlow(
        BitchatReceiveState(
            phase = BitchatReceivePhase.Inactive,
            localNickname = identity.defaultNickname,
            shortFingerprint = identity.shortFingerprint,
        ),
    )
    val state: StateFlow<BitchatReceiveState> = mutableState.asStateFlow()

    private val inFlightTokens = ConcurrentHashMap.newKeySet<String>()
    private val settledReceipts = ConcurrentHashMap<String, CashuPaymentReceiptPayload>()
    private val selectedSessions = ConcurrentHashMap<String, SelectedSession>()
    private var scope: CoroutineScope? = null
    private var broadcastJob: Job? = null
    private var controlSender: RetryingPacketSender? = null

    @Volatile private var activeRequest: ActiveRequest? = null
    @Volatile private var armed: Boolean = false
    private val verifyLock = Any()
    /** Sessions whose check this phone stopped: an in-flight STARTED on one must not re-open it. */
    private val stoppedVerifyHashes = ArrayDeque<ByteArray>()
    /** The payer comparing emojis with this phone, while [BitchatReceivePhase.Verifying]. */
    @Volatile private var verifyingPeerId: String? = null
    @Volatile private var lastStartedAtMs: Long = 0L
    private var verifyWatchdog: Job? = null
    private val processingSlot = AtomicBoolean(false)
    private val processing: Boolean get() = processingSlot.get()

    private val router: MeshPacketRouter = MeshPacketRouter(
        identity = identity,
        transport = transport,
        callbacks = object : MeshRouterCallbacks {
            override fun onLinkReady(linkId: String) {
                scope?.launch {
                    delay(60)
                    broadcastActiveRequest(targetLinkId = linkId)
                    updateConnectedCount()
                }
            }

            override fun onNoiseEstablished(peerId: String, remoteStaticPublicKey: ByteArray) {
                // Do not mark Connected or send an offer on bare Noise mesh establishment:
                // non-Cashu Bitchat chat peers routinely complete Noise XX handshakes
                // over BLE without ever intending to pay this request. Wait for an
                // explicit CASHU_PAYMENT_SELECT targeting our active requestId.
            }

            override fun onPeerLeft(peerId: String) {
                selectedSessions.remove(peerId.lowercase())
                val req = activeRequest ?: return
                if (processing) return
                val wasChecking = verifyingPeerId?.equals(peerId, ignoreCase = true) == true
                val wasConnectedSender = mutableState.value.let {
                    it.phase == BitchatReceivePhase.Connected &&
                        it.senderPeerId?.equals(peerId, ignoreCase = true) == true
                }
                if (wasChecking) {
                    endVerifyTracking()
                    backToBroadcasting(req)
                } else if (wasConnectedSender) {
                    backToBroadcasting(req)
                }
            }

            override fun onPeerAnnounced(peer: VerifiedPeerInfo) {
                // The sender's announcement can land after the handshake: name
                // the connected sender then, but only for the key it proved.
                val authSigning = router.authenticatedSigningKey(peer.peerId)
                if (authSigning != null && !authSigning.contentEquals(peer.signingPublicKey)) {
                    return
                }
                mutableState.update { current ->
                    if ((current.phase == BitchatReceivePhase.Connected || current.phase == BitchatReceivePhase.Verifying) &&
                        current.senderPeerId == peer.peerId &&
                        current.senderNoisePublicKeyHex.equals(peer.noisePublicKeyHex, ignoreCase = true)
                    ) {
                        current.copy(senderNickname = peer.nickname)
                    } else {
                        current
                    }
                }
            }

            override fun onNoisePayloadReceived(
                peerId: String,
                remoteStaticPublicKey: ByteArray,
                payload: NoisePayload,
            ) {
                handleNoisePayload(peerId, remoteStaticPublicKey, payload)
            }

            override fun onBluetoothDisabled() {
                handleBluetoothDisabled()
            }
        },
        maxActiveNoiseSessions = MAX_RESPONDER_SESSIONS,
        isProtectedNoisePeer = { peerId -> isProtectedPaymentPeer(peerId) },
        clockMs = clockMs,
    )

    private fun isProtectedPaymentPeer(peerId: String): Boolean {
        val normalized = peerId.lowercase()
        if (verifyingPeerId?.equals(normalized, ignoreCase = true) == true) return true
        val current = mutableState.value
        if (processing && current.senderPeerId?.equals(normalized, ignoreCase = true) == true) return true
        val activeReqId = activeRequest?.requestId ?: return false
        val selected = selectedSessions[normalized] ?: return false
        return selected.requestId == activeReqId &&
            clockMs() - selected.selectedAtMs <= maxVerifySessionAgeMs
    }

    /**
     * A payer that selected the active request may stay quiet while it enters an amount or
     * reviews the payment, so its session outlives the idle limit for unselected peers.
     * This covers idle pruning only: when every slot is taken, [isProtectedPaymentPeer] still
     * decides which session makes room, so quiet payers cannot hold all the slots.
     */
    private fun isWaitingPayer(peerId: String): Boolean {
        if (isProtectedPaymentPeer(peerId)) return true
        val activeReqId = activeRequest?.requestId ?: return false
        val selected = selectedSessions[peerId.lowercase()] ?: return false
        return selected.requestId == activeReqId &&
            clockMs() - selected.lastSelectAtMs <= SELECTED_SESSION_TTL_MS
    }

    private fun pruneIdleSessions() {
        router.pruneIdleNoiseSessions(idleUnselectedSessionMs, ::isWaitingPayer)
    }

    /** The nickname [peerId] announced, if that announcement carried [noiseStaticPublicKey]. */
    private fun announcedNickname(peerId: String, noiseStaticPublicKey: ByteArray): String? {
        val authSigning = router.authenticatedSigningKey(peerId)
        val info = if (authSigning != null) {
            router.peerInfoForSigningKey(peerId, BitchatHex.encode(authSigning))
        } else {
            router.peerInfo(peerId)
        }
        return info
            ?.takeIf { it.noisePublicKey.contentEquals(noiseStaticPublicKey) }
            ?.nickname
            ?.takeIf { it.isNotBlank() }
    }

    fun start(
        requestId: String,
        encodedRequest: String,
        unit: String = "sat",
        nickname: String = identity.defaultNickname,
    ): Boolean {
        val cleanNick = nickname.trim().ifEmpty { identity.defaultNickname }
        router.setNickname(cleanNick)
        val req = ActiveRequest(requestId = requestId, encodedRequest = encodedRequest, unit = unit)
        val previous = activeRequest
        // Re-arming the same request (the screen resumed) keeps a check that is on screen.
        val keepsCheck = previous?.requestId == requestId &&
            verifyingPeerId != null &&
            mutableState.value.phase == BitchatReceivePhase.Verifying
        if (!keepsCheck) endVerifyTracking()
        if (previous != null && previous.requestId != requestId) {
            selectedSessions.clear()
        }
        activeRequest = req
        armed = true

        if (scope == null) {
            if (!router.start()) {
                armed = false
                activeRequest = null
                mutableState.value = BitchatReceiveState(
                    phase = BitchatReceivePhase.BluetoothOff,
                    message = "Turn on Bluetooth to be paid nearby.",
                    localNickname = cleanNick,
                            shortFingerprint = identity.shortFingerprint,
                )
                return false
            }
            val newScope = CoroutineScope(SupervisorJob() + dispatcher)
            scope = newScope
            controlSender = RetryingPacketSender(
                scope = newScope,
                retryCount = 2,
                retryDelayMs = controlRetryDelayMs,
            )
            broadcastJob = newScope.launch {
                router.broadcastAnnounce()
                delay(60)
                broadcastActiveRequest()
                while (isActive) {
                    delay(BitchatBleConstants.REQUEST_REBROADCAST_INTERVAL_MS)
                    pruneIdleSessions()
                    pruneStaleSelectedSessions()
                    if (armed && !processing) {
                        releaseQuietSender()
                        router.broadcastAnnounce()
                        delay(60)
                        broadcastActiveRequest()
                        updateConnectedCount()
                    }
                }
            }
        } else {
            if (previous != null && previous.requestId != requestId) {
                broadcastCancel(previous.requestId)
            }
            scope?.launch {
                router.broadcastAnnounce()
                delay(60)
                broadcastActiveRequest()
            }
        }

        if (keepsCheck) {
            mutableState.update { it.copy(localNickname = cleanNick) }
        } else if (!processing) {
            mutableState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Broadcasting,
                message = "Visible nearby",
                localNickname = cleanNick,
                    shortFingerprint = identity.shortFingerprint,
                connectedPeers = transport.connectedLinkCount(),
                unit = unit,
            )
        }
        return true
    }

    fun updateNickname(nickname: String) {
        val cleanNick = nickname.trim().ifEmpty { identity.defaultNickname }
        router.setNickname(cleanNick)
        mutableState.update { it.copy(localNickname = cleanNick) }
        scope?.launch {
            router.broadcastAnnounce()
            delay(50)
            broadcastActiveRequest()
        }
    }

    /**
     * "They don't match" on this phone: tells the payer STOPPED (redundantly),
     * resets the Noise session once that has gone, and goes back to
     * [BitchatReceivePhase.Broadcasting] with the request still open.
     */
    fun stopVerification() {
        val req = activeRequest ?: return
        val peerId = verifyingPeerId ?: return
        if (mutableState.value.phase != BitchatReceivePhase.Verifying) return
        val stoppedHash = router.handshakeHash(peerId)?.copyOf()
        if (stoppedHash != null) {
            synchronized(verifyLock) {
                stoppedVerifyHashes.addLast(stoppedHash)
                while (stoppedVerifyHashes.size > 8) stoppedVerifyHashes.removeFirst()
            }
        }
        endVerifyTracking()
        selectedSessions.remove(peerId.lowercase())
        sendStopThenReset(peerId, req.requestId, stoppedHash)
        backToBroadcasting(req)
    }

    fun resetToBroadcasting() {
        val req = activeRequest ?: return
        if (processing) return
        endVerifyTracking()
        armed = true
        mutableState.value = BitchatReceiveState(
            phase = BitchatReceivePhase.Broadcasting,
            message = "Visible nearby",
            localNickname = router.currentNickname(),
            shortFingerprint = identity.shortFingerprint,
            connectedPeers = transport.connectedLinkCount(),
            unit = req.unit,
        )
        scope?.launch { broadcastActiveRequest() }
    }

    fun stop() {
        endVerifyTracking()
        val req = activeRequest
        if (req != null && armed) {
            runCatching { broadcastCancelOnce(req.requestId) }
        }
        armed = false
        activeRequest = null
        controlSender?.cancelAll()
        controlSender = null
        broadcastJob?.cancel()
        broadcastJob = null
        scope?.cancel()
        scope = null
        router.stop(sendLeave = true)
        inFlightTokens.clear()
        settledReceipts.clear()
        selectedSessions.clear()
        if (!processing) {
            mutableState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Inactive,
                localNickname = router.currentNickname(),
                    shortFingerprint = identity.shortFingerprint,
            )
        }
    }

    private fun handleBluetoothDisabled() {
        endVerifyTracking()
        armed = false
        selectedSessions.clear()
        controlSender?.cancelAll()
        controlSender = null
        broadcastJob?.cancel()
        broadcastJob = null
        if (!processing) {
            scope?.cancel()
            scope = null
        }
        mutableState.update { current ->
            if (current.phase == BitchatReceivePhase.Broadcasting ||
                current.phase == BitchatReceivePhase.Verifying ||
                current.phase == BitchatReceivePhase.Connected
            ) {
                BitchatReceiveState(
                    phase = BitchatReceivePhase.BluetoothOff,
                    message = "Turn on Bluetooth to be paid nearby.",
                    localNickname = current.localNickname,
                            shortFingerprint = identity.shortFingerprint,
                )
            } else {
                current
            }
        }
    }

    private fun handleNoisePayload(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        payload: NoisePayload,
    ) {
        val req = activeRequest ?: return
        when (payload.type) {
            NoisePayloadType.CASHU_PAYMENT_SELECT -> {
                val select = CashuPaymentSelectPayload.decode(payload.body) ?: return
                if (select.requestId == req.requestId && armed && !processing) {
                    val handshakeHash = router.handshakeHash(peerId) ?: return
                    pruneIdleSessions()
                    val peerKey = peerId.lowercase()
                    val selected = synchronized(verifyLock) {
                        val existing = selectedSessions[peerKey]
                        if (existing != null &&
                            existing.requestId == req.requestId &&
                            existing.handshakeHash.contentEquals(handshakeHash)
                        ) {
                            val sameCommit = (existing.sasCommit == null && select.sasCommit == null) ||
                                (existing.sasCommit != null &&
                                    select.sasCommit != null &&
                                    existing.sasCommit.contentEquals(select.sasCommit))
                            if (!sameCommit) return
                            existing.lastSelectAtMs = clockMs()
                            existing
                        } else {
                            val commit = select.sasCommit?.copyOf()
                            val receiverNonce = if (commit != null) NearbyEmojiCode.generateNonce() else null
                            SelectedSession(
                                handshakeHash = handshakeHash.copyOf(),
                                requestId = req.requestId,
                                selectedAtMs = clockMs(),
                                sasCommit = commit,
                                receiverNonce = receiverNonce,
                            ).also { selectedSessions[peerKey] = it }
                        }
                    }
                    sendAuthenticatedOffer(peerId, req, selected.receiverNonce)
                    val senderHex = BitchatHex.encode(remoteStaticPublicKey)
                    val senderNickname = announcedNickname(peerId, remoteStaticPublicKey)
                    mutableState.update { current ->
                        if (current.phase == BitchatReceivePhase.Broadcasting ||
                            current.phase == BitchatReceivePhase.Connected
                        ) {
                            val samePeer = current.senderPeerId?.equals(peerId, ignoreCase = true) == true
                            current.copy(
                                phase = BitchatReceivePhase.Connected,
                                message = "Sender connected",
                                senderPeerId = peerId,
                                senderNoisePublicKeyHex = senderHex,
                                senderNickname = senderNickname,
                                matched = if (samePeer) current.matched else false,
                            )
                        } else {
                            current
                        }
                    }
                } else {
                    sendReceiptRedundantly(
                        peerId = peerId,
                        receipt = CashuPaymentReceiptPayload(
                            requestId = select.requestId,
                            status = PaymentReceiptStatus.REJECTED,
                            reason = PaymentReceiptReason.REQUEST_INACTIVE,
                        ),
                    )
                }
            }
            NoisePayloadType.CASHU_PAYMENT_TOKEN -> {
                val tokenPayload = CashuPaymentTokenPayload.decode(payload.body) ?: return
                handleInboundToken(peerId, remoteStaticPublicKey, req, tokenPayload)
            }
            NoisePayloadType.CASHU_PAYMENT_VERIFY -> {
                val verify = CashuPaymentVerifyPayload.decode(payload.body) ?: return
                handleVerify(peerId, remoteStaticPublicKey, req, verify)
            }
            else -> Unit
        }
    }

    /**
     * VERIFY counts only for the active, armed request, from a peer whose
     * Noise session completed SELECT for this request and passed commit-reveal binding.
     */
    private fun handleVerify(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        req: ActiveRequest,
        verify: CashuPaymentVerifyPayload,
    ) {
        if (verify.requestId != req.requestId || !armed || processing) return
        if (!router.hasEstablishedNoise(peerId)) return
        val current = mutableState.value
        val checkingPeer = verifyingPeerId
        val fromCheckingPeer = checkingPeer != null && checkingPeer.equals(peerId, ignoreCase = true)
        when (verify.status) {
            PaymentVerifyStatus.STARTED -> {
                val payerNonce = verify.nonce ?: return
                if (payerNonce.size != NearbyEmojiCode.NONCE_SIZE_BYTES) return
                val currentHash = router.handshakeHash(peerId) ?: return
                val isStoppedSession = synchronized(verifyLock) {
                    stoppedVerifyHashes.any { it.contentEquals(currentHash) }
                }
                if (isStoppedSession) return
                val selected = selectedSessions[peerId.lowercase()] ?: return
                if (selected.requestId != req.requestId || !selected.handshakeHash.contentEquals(currentHash)) {
                    return
                }
                val sasCommit = selected.sasCommit ?: return
                val receiverNonce = selected.receiverNonce ?: return
                if (!NearbyEmojiCode.verifyCommitment(sasCommit, currentHash, req.requestId, payerNonce)) {
                    return
                }
                when {
                    current.phase == BitchatReceivePhase.Verifying && fromCheckingPeer -> {
                        lastStartedAtMs = clockMs()
                    }
                    // A late STARTED from the payer that just matched changes nothing.
                    current.phase == BitchatReceivePhase.Connected && current.matched &&
                        current.senderPeerId.equals(peerId, ignoreCase = true) -> Unit
                    current.phase == BitchatReceivePhase.Broadcasting ||
                        current.phase == BitchatReceivePhase.Connected -> {
                        val now = clockMs()
                        val establishedAt = router.sessionEstablishedAtMs(peerId) ?: return
                        if (now - establishedAt > maxVerifySessionAgeMs ||
                            now - selected.selectedAtMs > maxVerifySessionAgeMs
                        ) {
                            return
                        }
                        val code = NearbyEmojiCode.indexesFor(
                            handshakeHash = currentHash,
                            requestId = req.requestId,
                            payerNonce = payerNonce,
                            receiverNonce = receiverNonce,
                        )
                        beginVerifying(
                            peerId = peerId,
                            remoteStaticPublicKey = remoteStaticPublicKey,
                            code = code,
                        )
                    }
                    // Another payer is already checking: one at a time.
                    else -> Unit
                }
            }
            PaymentVerifyStatus.MATCHED -> {
                if (current.phase != BitchatReceivePhase.Verifying || !fromCheckingPeer) return
                endVerifyTracking()
                mutableState.update { state ->
                    if (state.phase != BitchatReceivePhase.Verifying) {
                        state
                    } else {
                        state.copy(phase = BitchatReceivePhase.Connected, matched = true, message = "Matched")
                    }
                }
            }
            PaymentVerifyStatus.STOPPED -> {
                val fromConnectedSender = current.phase == BitchatReceivePhase.Connected &&
                    current.senderPeerId.equals(peerId, ignoreCase = true)
                val whileChecking = current.phase == BitchatReceivePhase.Verifying && fromCheckingPeer
                selectedSessions.remove(peerId.lowercase())
                router.resetNoiseSession(peerId)
                if (whileChecking) endVerifyTracking()
                if (whileChecking || fromConnectedSender) backToBroadcasting(req)
            }
        }
    }

    private fun beginVerifying(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        code: List<Int>,
    ) {
        verifyingPeerId = peerId
        lastStartedAtMs = clockMs()
        val senderHex = BitchatHex.encode(remoteStaticPublicKey)
        val senderNickname = announcedNickname(peerId, remoteStaticPublicKey)
        var began = false
        mutableState.update { current ->
            if (current.phase != BitchatReceivePhase.Broadcasting && current.phase != BitchatReceivePhase.Connected) {
                current
            } else {
                began = true
                current.copy(
                    phase = BitchatReceivePhase.Verifying,
                    message = "Checking emojis",
                    senderPeerId = peerId,
                    senderNoisePublicKeyHex = senderHex,
                    senderNickname = senderNickname,
                    emojiCode = code,
                    matched = false,
                )
            }
        }
        if (!began) {
            verifyingPeerId = null
            return
        }
        verifyWatchdog?.cancel()
        verifyWatchdog = scope?.launch {
            while (isActive) {
                delay(verifyIdleTimeoutMs / 4)
                if (verifyingPeerId == null) break
                if (clockMs() - lastStartedAtMs >= verifyIdleTimeoutMs) {
                    // The payer went quiet (walked off, closed the app): stop waiting.
                    val req = activeRequest
                    val quietPeer = verifyingPeerId
                    endVerifyTracking(cancelWatchdog = false)
                    quietPeer?.let {
                        selectedSessions.remove(it.lowercase())
                        router.resetNoiseSession(it)
                    }
                    if (req != null && mutableState.value.phase == BitchatReceivePhase.Verifying) backToBroadcasting(req)
                    break
                }
            }
        }
    }

    private fun endVerifyTracking(cancelWatchdog: Boolean = true) {
        verifyingPeerId = null
        if (cancelWatchdog) verifyWatchdog?.cancel()
        verifyWatchdog = null
    }

    private fun pruneStaleSelectedSessions() {
        val now = clockMs()
        val activeReqId = activeRequest?.requestId
        selectedSessions.entries.removeIf { (peerKey, selected) ->
            val currentHash = router.handshakeHash(peerKey)
            val staleRequest = activeReqId == null || selected.requestId != activeReqId
            val hashChanged = currentHash == null || !selected.handshakeHash.contentEquals(currentHash)
            val isActivePeer = verifyingPeerId?.equals(peerKey, ignoreCase = true) == true ||
                (processing && mutableState.value.senderPeerId?.equals(peerKey, ignoreCase = true) == true)
            !isActivePeer && (staleRequest || hashChanged || now - selected.lastSelectAtMs > SELECTED_SESSION_TTL_MS)
        }
    }

    /**
     * A payer's phone announces itself every [BitchatBleConstants.ANNOUNCE_INTERVAL_MS] while its
     * Nearby sheet is open. One that went silent (app closed, out of range) is no longer shown as
     * connected. Its SELECT is kept, so a payment it still sends in time is accepted.
     */
    private fun releaseQuietSender() {
        val req = activeRequest ?: return
        val current = mutableState.value
        if (current.phase != BitchatReceivePhase.Connected) return
        val peerId = current.senderPeerId ?: return
        val lastHeardMs = maxOf(
            router.peerInfo(peerId)?.lastSeenMs ?: 0L,
            selectedSessions[peerId.lowercase()]?.lastSelectAtMs ?: 0L,
        )
        if (clockMs() - lastHeardMs > QUIET_SENDER_LIMIT_MS) backToBroadcasting(req)
    }

    private fun backToBroadcasting(req: ActiveRequest) {
        mutableState.update { current ->
            if (current.phase != BitchatReceivePhase.Verifying &&
                current.phase != BitchatReceivePhase.Connected
            ) {
                current
            } else {
                BitchatReceiveState(
                    phase = BitchatReceivePhase.Broadcasting,
                    message = "Visible nearby",
                    localNickname = current.localNickname,
                    shortFingerprint = identity.shortFingerprint,
                    connectedPeers = transport.connectedLinkCount(),
                    unit = req.unit,
                )
            }
        }
    }

    private fun sendVerify(
        peerId: String,
        requestId: String,
        status: PaymentVerifyStatus,
        nonce: ByteArray? = null,
    ): Boolean {
        val body = CashuPaymentVerifyPayload(requestId, status, nonce).encode() ?: return false
        return router.sendNoisePayload(
            peerId = peerId,
            payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, body),
        )
    }

    /** STOPPED goes out like a receipt, then the session is reset so it can't be reused. */
    private fun sendStopThenReset(peerId: String, requestId: String, stoppedHash: ByteArray?) {
        val sessionScope = scope
        if (sessionScope == null) {
            runCatching { sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED) }
            router.resetNoiseSession(peerId)
            return
        }
        sessionScope.launch {
            sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED)
            repeat(STOP_RETRIES) {
                delay(controlRetryDelayMs)
                if (stoppedHash != null && router.handshakeHash(peerId)?.contentEquals(stoppedHash) != true) {
                    return@launch
                }
                sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED)
            }
            // Drop the stopped session unless a fresh handshake already replaced it.
            val sameSession = if (stoppedHash != null) {
                router.handshakeHash(peerId)?.contentEquals(stoppedHash) == true
            } else {
                verifyingPeerId?.equals(peerId, ignoreCase = true) != true &&
                    mutableState.value.senderPeerId?.equals(peerId, ignoreCase = true) != true
            }
            if (sameSession) {
                router.resetNoiseSession(peerId)
            }
        }
    }

    private fun handleInboundToken(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        req: ActiveRequest,
        tokenPayload: CashuPaymentTokenPayload,
    ) {
        val tokenHash = BitchatHex.encode(BitchatIdentity.sha256(tokenPayload.token.toByteArray(Charsets.UTF_8)))
        val idempotencyKey = "${tokenPayload.requestId}:$tokenHash"

        // 1. Idempotent cached-receipt replay: if this exact token was already settled
        //    (e.g., our initial receipt dropped over BLE and the sender retried TOKEN),
        //    immediately re-send the cached receipt without touching wallet state.
        settledReceipts[idempotencyKey]?.let { cached ->
            sendReceiptRedundantly(peerId, cached)
            return
        }

        // 2. Duplicate while mint settlement is still in flight: silently ignore so we
        //    never reply with a spurious REJECTED receipt while redeeming.
        if (idempotencyKey in inFlightTokens) {
            return
        }

        if (tokenPayload.requestId != req.requestId) {
            sendReceiptRedundantly(
                peerId = peerId,
                receipt = CashuPaymentReceiptPayload(
                    requestId = tokenPayload.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = PaymentReceiptReason.REQUEST_INACTIVE,
                ),
            )
            return
        }
        // Require an active SELECT/OFFER session on this exact Noise handshake before
        // accepting a token or disarming the receiver.
        val currentHash = router.handshakeHash(peerId)
        val selected = selectedSessions[peerId.lowercase()]
        if (currentHash == null ||
            selected == null ||
            selected.requestId != req.requestId ||
            !selected.handshakeHash.contentEquals(currentHash)
        ) {
            sendReceiptRedundantly(
                peerId = peerId,
                receipt = CashuPaymentReceiptPayload(
                    requestId = req.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = PaymentReceiptReason.REQUEST_INACTIVE,
                ),
            )
            return
        }

        // Validate token syntax, request terms, and mint policy BEFORE disarming or
        // taking over the screen so invalid or unsupported tokens leave the receiver armed.
        settlementHandler.prevalidateToken(req.requestId, tokenPayload.token)?.let { rejectionReason ->
            sendReceiptRedundantly(
                peerId = peerId,
                receipt = CashuPaymentReceiptPayload(
                    requestId = req.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = rejectionReason,
                ),
            )
            return
        }

        if (!armed || !processingSlot.compareAndSet(false, true)) {
            sendReceiptRedundantly(
                peerId = peerId,
                receipt = CashuPaymentReceiptPayload(
                    requestId = req.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = PaymentReceiptReason.RECEIVER_BUSY,
                ),
            )
            return
        }

        if (!inFlightTokens.add(idempotencyKey)) {
            processingSlot.set(false)
            return
        }

        armed = false
        val senderNoiseHex = BitchatHex.encode(remoteStaticPublicKey)
        // A TOKEN while the emojis are up means the payer matched them (its
        // MATCHED was lost or overtaken): the check is over.
        val matchedByToken = verifyingPeerId?.equals(peerId, ignoreCase = true) == true
        endVerifyTracking()

        mutableState.update {
            it.copy(
                phase = BitchatReceivePhase.Receiving,
                message = "Receiving payment",
                senderPeerId = peerId,
                senderNoisePublicKeyHex = senderNoiseHex,
                matched = it.matched || matchedByToken,
            )
        }

        scope?.launch {
            try {
                val outcome = settlementHandler.settleToken(
                    requestId = req.requestId,
                    token = tokenPayload.token,
                    onStage = { stage, stageMsg ->
                        mutableState.update { current ->
                            current.copy(phase = stage, message = stageMsg)
                        }
                    },
                )
                when (outcome) {
                    is TokenSettlementResult.Accepted -> {
                        val receipt = CashuPaymentReceiptPayload(
                            requestId = req.requestId,
                            status = PaymentReceiptStatus.ACCEPTED,
                            amountReceived = outcome.amountReceived,
                        )
                        settledReceipts[idempotencyKey] = receipt
                        sendReceiptRedundantly(peerId, receipt)
                        broadcastCancel(req.requestId)
                        mutableState.update { current ->
                            current.copy(
                                phase = BitchatReceivePhase.Success,
                                message = "Payment received",
                                amountReceived = outcome.amountReceived,
                                unit = outcome.unit,
                                sourceMint = outcome.sourceMint,
                                settlementMint = outcome.settlementMint,
                                transactionId = outcome.transactionId,
                                senderPeerId = peerId,
                                senderNoisePublicKeyHex = senderNoiseHex,
                            )
                        }
                    }
                    is TokenSettlementResult.Rejected -> {
                        val receipt = CashuPaymentReceiptPayload(
                            requestId = req.requestId,
                            status = PaymentReceiptStatus.REJECTED,
                            reason = outcome.reason,
                        )
                        settledReceipts[idempotencyKey] = receipt
                        sendReceiptRedundantly(peerId, receipt)
                        val rearmWithoutOverlay = outcome.reason == PaymentReceiptReason.TERMS_NOT_MET ||
                            outcome.reason == PaymentReceiptReason.INVALID_TOKEN ||
                            outcome.reason == PaymentReceiptReason.REQUEST_INACTIVE
                        if (rearmWithoutOverlay && activeRequest?.requestId == req.requestId) {
                            armed = true
                            mutableState.update { current ->
                                BitchatReceiveState(
                                    phase = BitchatReceivePhase.Broadcasting,
                                    message = "Visible nearby",
                                    localNickname = current.localNickname,
                                    shortFingerprint = identity.shortFingerprint,
                                    connectedPeers = transport.connectedLinkCount(),
                                    unit = req.unit,
                                )
                            }
                        } else {
                            mutableState.update { current ->
                                current.copy(
                                    phase = BitchatReceivePhase.Failure,
                                    message = outcome.message,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val msg = e.message ?: "The payment could not be received."
                val receipt = CashuPaymentReceiptPayload(
                    requestId = req.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = PaymentReceiptReason.NOT_CLAIMED,
                )
                settledReceipts[idempotencyKey] = receipt
                runCatching { sendReceiptRedundantly(peerId, receipt) }
                mutableState.update { current ->
                    current.copy(
                        phase = BitchatReceivePhase.Failure,
                        message = msg,
                    )
                }
            } finally {
                processingSlot.set(false)
                inFlightTokens.remove(idempotencyKey)
            }
        }
    }

    private fun sendAuthenticatedOffer(peerId: String, req: ActiveRequest, receiverNonce: ByteArray?) {
        val body = CashuPaymentOfferPayload(req.requestId, req.encodedRequest, receiverNonce).encode() ?: return
        router.sendNoisePayload(
            peerId = peerId,
            payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_OFFER, body),
        )
    }

    private fun sendReceiptRedundantly(
        peerId: String,
        receipt: CashuPaymentReceiptPayload,
    ) {
        val body = receipt.encode() ?: return
        val noisePayload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_RECEIPT, body)
        if (!router.sendNoisePayload(peerId = peerId, payload = noisePayload)) return
        // Schedule fresh encrypted retries spaced by controlRetryDelayMs so single BLE
        // notification drops (on direct links or intermediate relay hops) don't stall the sender.
        // The sender completes its receipt gate once and safely ignores duplicate receipts.
        val sender = controlSender ?: return
        val key = "receipt:$peerId:${receipt.requestId}"
        sender.scheduleRetries(key) {
            router.sendNoisePayload(peerId = peerId, payload = noisePayload)
        }
    }

    private fun broadcastActiveRequest(targetLinkId: String? = null) {
        val req = activeRequest ?: return
        if (!armed) return
        val payload = CashuPaymentRequestBroadcast(
            requestId = req.requestId,
            encodedRequest = req.encodedRequest,
        ).encode() ?: return
        router.broadcastSignedCashuPacket(
            type = MessageType.CASHU_PAYMENT_REQUEST,
            payload = payload,
            targetLinkId = targetLinkId,
        )
    }

    private fun broadcastCancelOnce(requestId: String): Boolean {
        val payload = CashuPaymentCancelBroadcast(requestId).encode() ?: return false
        return router.broadcastSignedCashuPacket(
            type = MessageType.CASHU_PAYMENT_CANCEL,
            payload = payload,
        )
    }

    private fun broadcastCancel(requestId: String) {
        if (!broadcastCancelOnce(requestId)) return
        controlSender?.scheduleRetries("cancel:$requestId") {
            broadcastCancelOnce(requestId)
        }
    }

    private companion object {
        const val STOP_RETRIES = 2
        const val MAX_RESPONDER_SESSIONS = 4
        const val DEFAULT_MAX_VERIFY_SESSION_AGE_MS = 15_000L
        const val DEFAULT_IDLE_UNSELECTED_SESSION_MS = 15_000L
        const val SELECTED_SESSION_TTL_MS = 120_000L
        /** Three announcements missed, with room for a slow one. */
        const val QUIET_SENDER_LIMIT_MS = 15_000L
    }

    private fun updateConnectedCount() {
        val count = transport.connectedLinkCount()
        mutableState.update { current ->
            if (current.connectedPeers != count) current.copy(connectedPeers = count) else current
        }
    }
}
