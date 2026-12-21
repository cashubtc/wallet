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
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.Nut18BitchatCodec
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
import com.cashu.me.bitchat.protocol.PaymentVerifyStatus
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedPeerStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Sender-side bitchat payment session state machine.
 *
 * Scans the live bitchat BLE mesh for Ed25519-signed `CASHU_PAYMENT_REQUEST (0x30)` broadcasts,
 * binds them against [RememberedPeerStore] (detecting remembered identities and impersonators),
 * establishes a Noise XX session when the user selects a receiver, retries dropped handshake /
 * `SELECT` / `TOKEN` steps cleanly until their response arrives, and updates all state via
 * atomic [MutableStateFlow.update] transitions so concurrent trust refreshes can never clobber
 * active or terminal payment phases.
 *
 * A receiver that is not remembered is checked first (docs/product/nearby-pairing.md): after
 * its OFFER the session enters [BitchatSendPhase.Verifying] with four emojis derived from the
 * Noise handshake hash, and tells the receiver with `CASHU_PAYMENT_VERIFY` STARTED every
 * [verifyResendIntervalMs]. [confirmMatch] remembers the receiver and moves on to
 * [BitchatSendPhase.ReadyToConfirm]; [stopVerification] (or the receiver's STOPPED) ends the
 * session with nothing sent or saved.
 */
class BitchatSendSession(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val rememberedPeers: RememberedPeerStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val handshakeTimeoutMs: Long = 12_000L,
    private val handshakeRetryIntervalMs: Long = 2_000L,
    private val receiptTimeoutMs: Long = 15_000L,
    private val tokenRetryIntervalMs: Long = 3_500L,
    private val verifyResendIntervalMs: Long = 2_000L,
    private val controlRetryDelayMs: Long = 350L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    /** An OFFER that arrived over Noise, with its session hash and SAS commitment. */
    private data class AuthenticatedOffer(
        val request: NearbyPaymentRequest,
        val handshakeHash: ByteArray?,
        val sasCommit: ByteArray?,
    )

    private class PendingRevealContext(
        val peerId: String,
        val requestId: String,
        val handshakeHash: ByteArray,
        val sasCommit: ByteArray,
        val gate: CompletableDeferred<ByteArray>,
    )

    private val mutableState = MutableStateFlow(
        BitchatSendState(
            phase = BitchatSendPhase.Idle,
            localNickname = identity.defaultNickname,
        ),
    )
    val state: StateFlow<BitchatSendState> = mutableState.asStateFlow()

    private val discoveredByRequestId = ConcurrentHashMap<String, NearbyPaymentRequest>()
    private var scope: CoroutineScope? = null
    private var housekeepingJob: Job? = null
    private var trustObserverJob: Job? = null
    private var handshakeJob: Job? = null
    private var verifyJob: Job? = null
    private var controlSender: RetryingPacketSender? = null
    private val stopResetJobs = ConcurrentHashMap<String, Job>()

    @Volatile private var activeHandshakePeerId: String? = null
    @Volatile private var activeExpectedNoiseKeyHex: String? = null
    @Volatile private var activeRequestId: String? = null
    @Volatile private var pendingOfferGate: CompletableDeferred<AuthenticatedOffer>? = null
    @Volatile private var pendingRevealContext: PendingRevealContext? = null
    @Volatile private var pendingReceiptGate: CompletableDeferred<CashuPaymentReceiptPayload>? = null
    @Volatile private var pendingRejectionReason: PaymentReceiptReason? = null
    private val verifyLock = Any()
    /** The receiver whose emojis are on screen, while [BitchatSendPhase.Verifying]. */
    @Volatile private var verifyingOffer: NearbyPaymentRequest? = null
    @Volatile private var verifyingPayerNonce: ByteArray? = null
    /** The key remembered by this session's [confirmMatch], until a payment starts. */
    @Volatile private var matchedNoiseKeyHex: String? = null
    /** Remembered peers removed by [RememberedPeerStore.forgetNamesakes] during a match, restored on crossing STOPPED. */
    private var forgottenNamesakesOnMatch: List<com.cashu.me.bitchat.store.RememberedBitchatPeer> = emptyList()

    private val router = MeshPacketRouter(
        identity = identity,
        transport = transport,
        callbacks = object : MeshRouterCallbacks {
            override fun onPeerLeft(peerId: String) {
                var removed = false
                discoveredByRequestId.entries.removeIf { (_, req) ->
                    val match = req.peerId.equals(peerId, ignoreCase = true)
                    if (match) removed = true
                    match
                }
                if (removed) publishNearby()
            }

            override fun onCashuPaymentRequestBroadcast(
                peer: VerifiedPeerInfo,
                payload: ByteArray,
                hops: Int,
                rssi: Int?,
            ) {
                handlePaymentRequestBroadcast(peer, payload, hops, rssi)
            }

            override fun onCashuPaymentCancelBroadcast(peer: VerifiedPeerInfo, payload: ByteArray) {
                val cancel = CashuPaymentCancelBroadcast.decode(payload) ?: return
                val existing = discoveredByRequestId[cancel.requestId] ?: return
                if (existing.peerId.equals(peer.peerId, ignoreCase = true)) {
                    discoveredByRequestId.remove(cancel.requestId)
                    publishNearby()
                }
            }

            override fun onNoiseEstablished(peerId: String, remoteStaticPublicKey: ByteArray) {
                val reqId = activeRequestId ?: return
                if (!peerId.equals(activeHandshakePeerId, ignoreCase = true)) return
                sendSelectRequest(peerId, reqId)
            }

            override fun onNoisePayloadReceived(
                peerId: String,
                remoteStaticPublicKey: ByteArray,
                payload: NoisePayload,
            ) {
                handleNoisePayload(peerId, remoteStaticPublicKey, payload)
            }

            override fun onNoiseFailed(peerId: String, reason: String) {
                if (peerId.equals(activeHandshakePeerId, ignoreCase = true)) {
                    pendingOfferGate?.completeExceptionally(IllegalStateException(reason))
                    pendingRevealContext?.gate?.completeExceptionally(IllegalStateException(reason))
                    pendingReceiptGate?.completeExceptionally(IllegalStateException(reason))
                }
            }

            override fun onBluetoothDisabled() {
                handleBluetoothDisabled()
            }
        },
        acceptInboundHandshakes = false,
        trustedSigningKeyProvider = { noiseHex ->
            rememberedPeers.findByNoiseKey(noiseHex)?.signingPublicKeyHex
        },
        clockMs = clockMs,
    )

    fun startScanning(nickname: String = identity.defaultNickname): Boolean {
        val cleanNick = nickname.trim().ifEmpty { identity.defaultNickname }
        router.setNickname(cleanNick)
        if (scope != null) {
            mutableState.update { current ->
                if (current.phase == BitchatSendPhase.Idle) {
                    current.copy(
                        phase = BitchatSendPhase.Scanning,
                        localNickname = cleanNick,
                        error = null,
                        rejection = null,
                    )
                } else {
                    current
                }
            }
            return true
        }
        if (!router.start()) {
            mutableState.value = BitchatSendState(
                phase = BitchatSendPhase.BluetoothOff,
                localNickname = cleanNick,
                error = "Turn on Bluetooth to find people nearby.",
            )
            return false
        }

        val sessionScope = CoroutineScope(SupervisorJob() + dispatcher)
        scope = sessionScope
        controlSender = RetryingPacketSender(
            scope = sessionScope,
            retryCount = 2,
            retryDelayMs = controlRetryDelayMs,
        )
        mutableState.value = BitchatSendState(
            phase = BitchatSendPhase.Scanning,
            localNickname = cleanNick,
            nearbyRequests = sortedNearby(),
        )

        trustObserverJob = sessionScope.launch {
            rememberedPeers.peers.collect {
                refreshTrustStates()
            }
        }

        housekeepingJob = sessionScope.launch {
            router.broadcastAnnounce()
            while (isActive) {
                delay(BitchatBleConstants.ANNOUNCE_INTERVAL_MS)
                router.broadcastAnnounce()
                pruneStaleRequests()
            }
        }
        return true
    }

    fun selectReceiver(requestId: String) {
        val selected = discoveredByRequestId[requestId] ?: return
        val sessionScope = scope ?: return

        handshakeJob?.cancel()
        verifyJob?.cancel()
        verifyJob = null
        val abandoned = synchronized(verifyLock) {
            val prev = verifyingOffer?.takeIf { mutableState.value.phase == BitchatSendPhase.Verifying }
            verifyingOffer = null
            verifyingPayerNonce = null
            matchedNoiseKeyHex = null
            forgottenNamesakesOnMatch = emptyList()
            prev
        }
        val abandonedReveal = pendingRevealContext
        pendingRevealContext = null
        abandonedReveal?.gate?.cancel()
        if (abandonedReveal != null) {
            runCatching { sendVerify(abandonedReveal.peerId, abandonedReveal.requestId, PaymentVerifyStatus.STOPPED) }
            router.resetNoiseSession(abandonedReveal.peerId)
        }
        // A check stopped a moment ago is still closing its session; a new
        // attempt starts from a fresh handshake, and so with fresh emojis.
        stopResetJobs.remove(selected.peerId.lowercase())?.let { pending ->
            pending.cancel()
            router.resetNoiseSession(selected.peerId)
        }
        if (abandoned != null) {
            if (abandoned.peerId.equals(selected.peerId, ignoreCase = true)) {
                runCatching { sendVerify(abandoned.peerId, abandoned.requestId, PaymentVerifyStatus.STOPPED) }
                router.resetNoiseSession(abandoned.peerId)
            } else {
                sendStopThenReset(abandoned.peerId, abandoned.requestId)
            }
        }
        activeHandshakePeerId = selected.peerId
        activeExpectedNoiseKeyHex = selected.noisePublicKeyHex
        activeRequestId = selected.requestId
        pendingRejectionReason = null
        val offerGate = CompletableDeferred<AuthenticatedOffer>()
        pendingOfferGate?.cancel()
        pendingOfferGate = offerGate

        mutableState.update { current ->
            current.copy(
                phase = BitchatSendPhase.Handshaking,
                selectedRequest = selected,
                confirmedOffer = null,
                message = "Securing Noise session…",
                error = null,
                rejection = null,
                fundsReclaimed = false,
                fundsAlreadyClaimed = false,
                reclaimUnconfirmed = false,
                emojiCode = null,
                stoppedBy = null,
            )
        }

        handshakeJob = sessionScope.launch {
            val startedAtMs = clockMs()
            try {
                // Announce first, so the receiver can name who is connecting
                // without waiting for the next periodic announcement.
                router.broadcastAnnounce()
                var initialMsg1: ByteArray? = null
                val canReuseNoise = selected.trustState is PeerTrustState.Remembered &&
                    router.hasEstablishedNoise(selected.peerId)
                if (canReuseNoise) {
                    sendSelectRequest(selected.peerId, selected.requestId)
                } else {
                    if (router.hasEstablishedNoise(selected.peerId)) {
                        router.resetNoiseSession(selected.peerId)
                    }
                    initialMsg1 = router.initiateNoiseHandshake(selected.peerId)
                }

                val offer = withTimeoutOrNull(handshakeTimeoutMs) {
                    coroutineScope {
                        val retryJob = launch {
                            var selectRetries = 0
                            while (isActive && !offerGate.isCompleted) {
                                delay(handshakeRetryIntervalMs)
                                if (offerGate.isCompleted) break
                                if (router.hasEstablishedNoise(selected.peerId)) {
                                    if (selectRetries == 0) {
                                        selectRetries++
                                        sendSelectRequest(selected.peerId, selected.requestId)
                                    } else {
                                        // If SELECT still received no OFFER, either msg3 dropped
                                        // or the receiver restarted its session; re-initiate cleanly.
                                        selectRetries = 0
                                        initialMsg1 = router.initiateNoiseHandshake(selected.peerId)
                                    }
                                } else {
                                    initialMsg1 = initialMsg1?.also { msg1 ->
                                        router.resendNoiseHandshake(selected.peerId, msg1)
                                    } ?: router.initiateNoiseHandshake(selected.peerId)
                                }
                            }
                        }
                        try {
                            offerGate.await()
                        } finally {
                            retryJob.cancel()
                        }
                    }
                }

                if (offer != null && offer.request.trustState is PeerTrustState.Remembered) {
                    // A remembered key was compared once already: straight to paying.
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.ReadyToConfirm,
                            selectedRequest = offer.request,
                            confirmedOffer = offer.request,
                            message = null,
                            error = null,
                            rejection = null,
                        )
                    }
                } else if (offer != null &&
                    offer.handshakeHash != null &&
                    offer.sasCommit != null &&
                    offer.sasCommit.size == NearbyEmojiCode.COMMITMENT_SIZE_BYTES
                ) {
                    val payerNonce = NearbyEmojiCode.generateNonce()
                    val revealGate = CompletableDeferred<ByteArray>()
                    val revealCtx = PendingRevealContext(
                        peerId = offer.request.peerId,
                        requestId = offer.request.requestId,
                        handshakeHash = offer.handshakeHash.copyOf(),
                        sasCommit = offer.sasCommit.copyOf(),
                        gate = revealGate,
                    )
                    pendingRevealContext = revealCtx
                    val remainingTimeoutMs = (handshakeTimeoutMs - (clockMs() - startedAtMs))
                        .coerceAtLeast(minOf(handshakeTimeoutMs, 3_000L))
                    val receiverNonce = try {
                        withTimeoutOrNull(remainingTimeoutMs) {
                            coroutineScope {
                                sendVerify(offer.request.peerId, offer.request.requestId, PaymentVerifyStatus.STARTED, payerNonce)
                                val retryJob = launch {
                                    while (isActive && !revealGate.isCompleted) {
                                        delay(handshakeRetryIntervalMs)
                                        if (revealGate.isCompleted) break
                                        sendVerify(
                                            offer.request.peerId,
                                            offer.request.requestId,
                                            PaymentVerifyStatus.STARTED,
                                            payerNonce,
                                        )
                                    }
                                }
                                try {
                                    revealGate.await()
                                } finally {
                                    retryJob.cancel()
                                }
                            }
                        }
                    } finally {
                        if (pendingRevealContext === revealCtx) pendingRevealContext = null
                    }
                    if (receiverNonce != null) {
                        val emojiCode = NearbyEmojiCode.indexesFor(
                            handshakeHash = offer.handshakeHash,
                            requestId = offer.request.requestId,
                            payerNonce = payerNonce,
                            receiverNonce = receiverNonce,
                        )
                        beginVerifying(offer.request, emojiCode, payerNonce)
                    } else if (mutableState.value.phase == BitchatSendPhase.Handshaking) {
                        runCatching {
                            sendVerify(offer.request.peerId, offer.request.requestId, PaymentVerifyStatus.STOPPED)
                        }
                        router.resetNoiseSession(selected.peerId)
                        mutableState.update { current ->
                            current.copy(
                                phase = BitchatSendPhase.Failure,
                                error = "Timed out establishing a secure session. Make sure the receiver's request screen is open.",
                            )
                        }
                    }
                } else if (offer != null) {
                    // Missing handshake hash or SAS commitment: cannot run the emoji check.
                    router.resetNoiseSession(selected.peerId)
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = "Failed to establish Noise session.",
                        )
                    }
                } else {
                    router.resetNoiseSession(selected.peerId)
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = "Timed out establishing a secure session. Make sure the receiver's request screen is open.",
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                router.resetNoiseSession(selected.peerId)
                mutableState.update { current ->
                    if (current.phase == BitchatSendPhase.Failure && current.stoppedBy != null) {
                        current
                    } else {
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = e.message ?: "Failed to establish Noise session.",
                        )
                    }
                }
            } finally {
                if (pendingOfferGate === offerGate) pendingOfferGate = null
            }
        }
    }

    /**
     * The payer saw the same four emojis: remembers the receiver now (saved
     * label = the name it advertised), tells it MATCHED, and moves on to
     * [BitchatSendPhase.ReadyToConfirm]. For a key that borrowed a saved
     * receiver's name, every other saved entry with that name is forgotten so
     * the warning does not come back. Returns false when no check is showing.
     */
    fun confirmMatch(): Boolean {
        val offer = synchronized(verifyLock) {
            val current = verifyingOffer ?: return false
            if (mutableState.value.phase != BitchatSendPhase.Verifying) return false
            verifyingOffer = null
            verifyingPayerNonce = null
            matchedNoiseKeyHex = current.noisePublicKeyHex
            forgottenNamesakesOnMatch = emptyList()
            current
        }
        verifyJob?.cancel()
        verifyJob = null

        val wasImpersonation = offer.trustState is PeerTrustState.PossibleImpersonation
        val removedNamesakes = if (wasImpersonation) {
            val targetLower = offer.advertisedNickname.trim().lowercase()
            val keyLower = offer.noisePublicKeyHex.lowercase()
            rememberedPeers.peers.value.filter { peer ->
                peer.noisePublicKeyHex.lowercase() != keyLower &&
                    (peer.savedLabel.trim().lowercase() == targetLower ||
                        peer.lastSeenNickname.trim().lowercase() == targetLower)
            }
        } else {
            emptyList()
        }
        rememberedPeers.remember(
            noisePublicKeyHex = offer.noisePublicKeyHex,
            signingPublicKeyHex = offer.signingPublicKeyHex,
            label = offer.advertisedNickname,
            lastSeenNickname = offer.advertisedNickname,
        )
        if (wasImpersonation) {
            rememberedPeers.forgetNamesakes(offer.advertisedNickname, keepNoisePublicKeyHex = offer.noisePublicKeyHex)
        }

        // If a crossing STOPPED arrived while persistence ran, roll back and fail cleanly.
        val stillMatched = synchronized(verifyLock) {
            if (matchedNoiseKeyHex?.equals(offer.noisePublicKeyHex, ignoreCase = true) != true) {
                false
            } else {
                forgottenNamesakesOnMatch = removedNamesakes
                true
            }
        }
        if (!stillMatched) {
            rememberedPeers.forget(offer.noisePublicKeyHex)
            restoreForgottenNamesakes(removedNamesakes)
            return false
        }

        val trusted = offer.copy(
            trustState = rememberedPeers.evaluateTrust(
                noisePublicKeyHex = offer.noisePublicKeyHex,
                advertisedNickname = offer.advertisedNickname,
                signingPublicKeyHex = offer.signingPublicKeyHex,
            ),
        )
        var moved = false
        mutableState.update { current ->
            if (current.phase != BitchatSendPhase.Verifying) {
                current
            } else {
                moved = true
                current.copy(
                    phase = BitchatSendPhase.ReadyToConfirm,
                    selectedRequest = trusted,
                    confirmedOffer = trusted,
                    emojiCode = null,
                    message = null,
                    error = null,
                    rejection = null,
                    stoppedBy = null,
                )
            }
        }
        if (!moved) {
            synchronized(verifyLock) {
                if (matchedNoiseKeyHex?.equals(offer.noisePublicKeyHex, ignoreCase = true) == true) {
                    matchedNoiseKeyHex = null
                    forgottenNamesakesOnMatch = emptyList()
                }
            }
            rememberedPeers.forget(offer.noisePublicKeyHex)
            restoreForgottenNamesakes(removedNamesakes)
            return false
        }
        sendVerifyRedundantly(offer.peerId, offer.requestId, PaymentVerifyStatus.MATCHED)
        return true
    }

    private fun restoreForgottenNamesakes(peers: List<com.cashu.me.bitchat.store.RememberedBitchatPeer>) {
        for (peer in peers) {
            rememberedPeers.remember(
                noisePublicKeyHex = peer.noisePublicKeyHex,
                signingPublicKeyHex = peer.signingPublicKeyHex,
                label = peer.savedLabel,
                lastSeenNickname = peer.lastSeenNickname,
            )
        }
    }

    /**
     * "They don't match": tells the receiver STOPPED (redundantly), closes the
     * Noise session once that has gone, and ends in [BitchatSendPhase.Failure]
     * marked [NearbyCheckStop.Local]. Nothing is sent or saved.
     */
    fun stopVerification() {
        val offer = synchronized(verifyLock) {
            val current = verifyingOffer ?: return
            if (mutableState.value.phase != BitchatSendPhase.Verifying) return
            verifyingOffer = null
            verifyingPayerNonce = null
            matchedNoiseKeyHex = null
            forgottenNamesakesOnMatch = emptyList()
            current
        }
        endCheck(offer, NearbyCheckStop.Local)
    }

    fun returnToNearbyList() {
        // Leaving the emojis is not a match: the receiver stops showing them too.
        verifyingOffer?.takeIf { mutableState.value.phase == BitchatSendPhase.Verifying }?.let { offer ->
            verifyJob?.cancel()
            sendStopThenReset(offer.peerId, offer.requestId)
        }
        pendingRevealContext?.let { ctx ->
            pendingRevealContext = null
            ctx.gate.cancel()
            sendStopThenReset(ctx.peerId, ctx.requestId)
        }
        verifyJob?.cancel()
        verifyJob = null
        verifyingOffer = null
        verifyingPayerNonce = null
        matchedNoiseKeyHex = null
        pendingRejectionReason = null
        handshakeJob?.cancel()
        handshakeJob = null
        pendingOfferGate?.cancel()
        pendingOfferGate = null
        pendingReceiptGate?.cancel()
        pendingReceiptGate = null
        activeRequestId = null
        activeHandshakePeerId = null
        activeExpectedNoiseKeyHex = null
        mutableState.update { current ->
            current.copy(
                phase = BitchatSendPhase.Scanning,
                selectedRequest = null,
                confirmedOffer = null,
                message = null,
                error = null,
                rejection = null,
                fundsReclaimed = false,
                fundsAlreadyClaimed = false,
                reclaimUnconfirmed = false,
                emojiCode = null,
                stoppedBy = null,
                nearbyRequests = sortedNearby(),
            )
        }
    }

    /**
     * Delivers a prepared Cashu token over the established Noise session and awaits
     * the receiver's encrypted settlement receipt.
     *
     * When [deferRejection] is true, a peer `REJECTED` receipt is recorded without
     * finalizing [BitchatSendPhase.Failure] until the wallet coordinator verifies
     * whether the sent proofs were reclaimed or already claimed via [finalizeRejectedDelivery].
     */
    suspend fun deliverToken(
        token: String,
        amount: Long,
        unit: String,
        mintUrl: String?,
        deferRejection: Boolean = false,
    ): Boolean {
        val offer = mutableState.value.confirmedOffer
            ?: throw IllegalStateException("No authenticated receiver offer to pay.")
        // From here a late STOPPED no longer undoes the match.
        matchedNoiseKeyHex = null
        pendingRejectionReason = null
        val peerId = offer.peerId
        if (!router.hasEstablishedNoise(peerId) || transport.connectedLinkCount() <= 0) {
            throw IllegalStateException("Receiver is no longer connected over Bluetooth.")
        }

        val tokenBody = CashuPaymentTokenPayload(offer.requestId, token).encode()
            ?: throw IllegalArgumentException("This payment is too large to send nearby.")

        val receiptGate = CompletableDeferred<CashuPaymentReceiptPayload>()
        pendingReceiptGate?.cancel()
        pendingReceiptGate = receiptGate

        var tokenTransmitted = false
        var deferredPeerRejection = false
        try {
            mutableState.update { current ->
                current.copy(
                    phase = BitchatSendPhase.Sending,
                    message = "Sending encrypted ecash…",
                    error = null,
                    rejection = null,
                    fundsReclaimed = false,
                    fundsAlreadyClaimed = false,
                    reclaimUnconfirmed = false,
                )
            }

            val sent = router.sendNoisePayload(
                peerId = peerId,
                payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody),
            )
            if (!sent) {
                if (!deferRejection) {
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = "The payment could not be sent.",
                        )
                    }
                } else {
                    deferredPeerRejection = true
                }
                return false
            }
            tokenTransmitted = true

            mutableState.update { current ->
                current.copy(
                    phase = BitchatSendPhase.WaitingReceipt,
                    message = "Waiting for receiver confirmation…",
                )
            }

            val receipt = try {
                withTimeoutOrNull(receiptTimeoutMs) {
                    coroutineScope {
                        // Periodically re-send TOKEN (fresh Noise frame) until RECEIPT arrives.
                        // Receiver deduplicates by (requestId, tokenHash) and immediately replays
                        // its cached receipt if the token was already settled.
                        val retryJob = launch {
                            while (isActive && !receiptGate.isCompleted) {
                                delay(tokenRetryIntervalMs)
                                if (receiptGate.isCompleted || !router.hasEstablishedNoise(peerId)) break
                                router.sendNoisePayload(
                                    peerId = peerId,
                                    payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody),
                                )
                            }
                        }
                        try {
                            receiptGate.await()
                        } finally {
                            retryJob.cancel()
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            // Commit terminal UI state FIRST using atomic update(), BEFORE updating
            // RememberedPeerStore (whose Flow collector runs refreshTrustStates() concurrently).
            val accepted = when {
                receipt == null -> {
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Success,
                            paidAmount = amount,
                            paidUnit = unit,
                            paidMintUrl = mintUrl,
                            receiptAcknowledged = false,
                            message = "Ecash sent. Check History if confirmation didn't return over Bluetooth.",
                        )
                    }
                    true
                }
                receipt.status == PaymentReceiptStatus.ACCEPTED -> {
                    discoveredByRequestId.remove(offer.requestId)
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Success,
                            // What left this wallet, matching History. The receiver's
                            // reported net (after its mint fee) is peer-supplied.
                            paidAmount = amount,
                            paidUnit = unit,
                            paidMintUrl = mintUrl,
                            receiptAcknowledged = true,
                            message = null,
                            nearbyRequests = sortedNearby(),
                        )
                    }
                    true
                }
                else -> {
                    val reason = receipt.reason ?: PaymentReceiptReason.UNSPECIFIED
                    if (deferRejection) {
                        pendingRejectionReason = reason
                        deferredPeerRejection = true
                    } else {
                        mutableState.update { current ->
                            current.copy(
                                phase = BitchatSendPhase.Failure,
                                error = null,
                                rejection = reason,
                            )
                        }
                    }
                    false
                }
            }

            // Remembering happened at the emoji check; a payment only dates it.
            if (rememberedPeers.findByNoiseKey(offer.noisePublicKeyHex) != null &&
                receipt?.status != PaymentReceiptStatus.REJECTED
            ) {
                rememberedPeers.markPaid(offer.noisePublicKeyHex, offer.advertisedNickname)
            }

            return accepted
        } finally {
            if (pendingReceiptGate === receiptGate) pendingReceiptGate = null
            // Invariant: deliverToken must never exit while leaving the UI locked in Sending/WaitingReceipt,
            // except when deferRejection hands finalization to the coordinator after wallet reclaim.
            if (!deferredPeerRejection) {
                mutableState.update { current ->
                    if (current.phase == BitchatSendPhase.Sending || current.phase == BitchatSendPhase.WaitingReceipt) {
                        if (tokenTransmitted) {
                            current.copy(
                                phase = BitchatSendPhase.Success,
                                paidAmount = amount,
                                paidUnit = unit,
                                paidMintUrl = mintUrl,
                                receiptAcknowledged = false,
                                message = "Ecash sent. Check History if confirmation didn't return over Bluetooth.",
                            )
                        } else {
                            current.copy(
                                phase = BitchatSendPhase.Failure,
                                error = current.error ?: "The payment could not be completed.",
                            )
                        }
                    } else {
                        current
                    }
                }
            }
        }
    }

    /**
     * Finalizes a deferred delivery rejection once wallet revocation / proof-state verification
     * has completed. Only surfaces the peer's rejection reason if proofs were confirmed reclaimed.
     */
    fun finalizeRejectedDelivery(
        outcome: DeliveryReclaimOutcome,
        fallbackError: String? = null,
    ) {
        val peerReason = pendingRejectionReason
        pendingRejectionReason = null
        mutableState.update { current ->
            if (current.phase == BitchatSendPhase.Success) {
                current
            } else {
                when (outcome) {
                    DeliveryReclaimOutcome.Reclaimed -> current.copy(
                        phase = BitchatSendPhase.Failure,
                        error = if (peerReason == null) (fallbackError ?: "The payment could not be sent.") else null,
                        rejection = peerReason,
                        fundsReclaimed = true,
                        fundsAlreadyClaimed = false,
                        reclaimUnconfirmed = false,
                    )
                    DeliveryReclaimOutcome.AlreadyClaimed -> current.copy(
                        phase = BitchatSendPhase.Failure,
                        error = null,
                        rejection = null,
                        fundsReclaimed = false,
                        fundsAlreadyClaimed = true,
                        reclaimUnconfirmed = false,
                    )
                    DeliveryReclaimOutcome.Unconfirmed -> current.copy(
                        phase = BitchatSendPhase.Failure,
                        error = null,
                        rejection = null,
                        fundsReclaimed = false,
                        fundsAlreadyClaimed = false,
                        reclaimUnconfirmed = true,
                    )
                }
            }
        }
    }

    fun updateNickname(nickname: String) {
        val cleanNick = nickname.trim().ifEmpty { identity.defaultNickname }
        router.setNickname(cleanNick)
        mutableState.update { it.copy(localNickname = cleanNick) }
        scope?.launch {
            router.broadcastAnnounce()
        }
    }

    /**
     * Records a local wallet/mint failure (e.g. token preparation failed before BLE delivery)
     * directly in session state so it stays the single source of truth and never overwrites
     * an already-completed [BitchatSendPhase.Success].
     */
    fun markSendFailed(reason: String, fundsReclaimed: Boolean = false) {
        pendingRejectionReason = null
        mutableState.update { current ->
            if (current.phase == BitchatSendPhase.Success || current.phase == BitchatSendPhase.Failure) {
                current
            } else {
                current.copy(
                    phase = BitchatSendPhase.Failure,
                    error = reason,
                    rejection = null,
                    fundsReclaimed = fundsReclaimed,
                    fundsAlreadyClaimed = false,
                    reclaimUnconfirmed = false,
                )
            }
        }
    }

    fun stop() {
        // Closing the sheet mid-check is not a match: tell the receiver once.
        verifyingOffer?.takeIf { mutableState.value.phase == BitchatSendPhase.Verifying }?.let { offer ->
            runCatching { sendVerify(offer.peerId, offer.requestId, PaymentVerifyStatus.STOPPED) }
        }
        pendingRevealContext?.let { ctx ->
            pendingRevealContext = null
            ctx.gate.cancel()
            runCatching { sendVerify(ctx.peerId, ctx.requestId, PaymentVerifyStatus.STOPPED) }
        }
        verifyJob?.cancel()
        verifyJob = null
        verifyingOffer = null
        verifyingPayerNonce = null
        matchedNoiseKeyHex = null
        pendingRejectionReason = null
        controlSender?.cancelAll()
        controlSender = null
        stopResetJobs.values.forEach(Job::cancel)
        stopResetJobs.clear()
        handshakeJob?.cancel()
        handshakeJob = null
        pendingOfferGate?.cancel()
        pendingOfferGate = null
        pendingReceiptGate?.cancel()
        pendingReceiptGate = null
        activeRequestId = null
        activeHandshakePeerId = null
        activeExpectedNoiseKeyHex = null
        housekeepingJob?.cancel()
        housekeepingJob = null
        trustObserverJob?.cancel()
        trustObserverJob = null
        scope?.cancel()
        scope = null
        router.stop(sendLeave = true)
        discoveredByRequestId.clear()
        mutableState.value = BitchatSendState(
            phase = BitchatSendPhase.Idle,
            localNickname = router.currentNickname(),
        )
    }

    private fun handleBluetoothDisabled() {
        verifyJob?.cancel()
        verifyJob = null
        verifyingOffer = null
        verifyingPayerNonce = null
        pendingRevealContext?.gate?.completeExceptionally(IllegalStateException("Bluetooth was turned off."))
        pendingRevealContext = null
        controlSender?.cancelAll()
        controlSender = null
        handshakeJob?.cancel()
        handshakeJob = null
        pendingOfferGate?.completeExceptionally(IllegalStateException("Bluetooth was turned off."))
        pendingOfferGate = null
        housekeepingJob?.cancel()
        housekeepingJob = null
        trustObserverJob?.cancel()
        trustObserverJob = null
        scope?.cancel()
        scope = null
        discoveredByRequestId.clear()
        mutableState.update { current ->
            if (current.phase == BitchatSendPhase.Success ||
                current.phase == BitchatSendPhase.Failure ||
                current.phase == BitchatSendPhase.Sending ||
                current.phase == BitchatSendPhase.WaitingReceipt
            ) {
                current
            } else {
                BitchatSendState(
                    phase = BitchatSendPhase.BluetoothOff,
                    localNickname = current.localNickname,
                    error = "Turn on Bluetooth to find people nearby.",
                )
            }
        }
    }

    private fun handlePaymentRequestBroadcast(
        peer: VerifiedPeerInfo,
        payload: ByteArray,
        hops: Int,
        rssi: Int?,
    ) {
        val broadcast = CashuPaymentRequestBroadcast.decode(payload) ?: return
        val now = clockMs()
        if (broadcast.expiresAtEpochSec != null && broadcast.expiresAtEpochSec < now / 1000L) {
            return
        }
        val decoded = Nut18BitchatCodec.decodeRequest(broadcast.encodedRequest) ?: return
        val transportInfo = decoded.bitchatTransport ?: return

        // Anti-spoofing binding: the request's bitchat transport MUST match the Ed25519-verified announcing peer.
        if (decoded.id != broadcast.requestId) return
        if (!transportInfo.noisePublicKeyHex.equals(peer.noisePublicKeyHex, ignoreCase = true)) return
        if (transportInfo.signingPublicKeyHex != null &&
            !transportInfo.signingPublicKeyHex.equals(peer.signingPublicKeyHex, ignoreCase = true)
        ) {
            return
        }

        val existing = discoveredByRequestId[broadcast.requestId]
        // Anti-hijacking: never let a different peer overwrite or evict an active requestId.
        if (existing != null && !existing.peerId.equals(peer.peerId, ignoreCase = true)) {
            val existingStale = now - existing.lastSeenMs > BitchatBleConstants.NEARBY_STALE_TIMEOUT_MS
            if (!existingStale) return
        }
        if (existing == null) {
            val samePeerCount = discoveredByRequestId.values.count {
                it.peerId.equals(peer.peerId, ignoreCase = true)
            }
            if (samePeerCount >= MAX_REQUESTS_PER_PEER) {
                discoveredByRequestId.entries
                    .filter { it.value.peerId.equals(peer.peerId, ignoreCase = true) }
                    .minByOrNull { it.value.lastSeenMs }
                    ?.key
                    ?.let(discoveredByRequestId::remove)
            }
            if (discoveredByRequestId.size >= MAX_DISCOVERED_REQUESTS) {
                discoveredByRequestId.entries
                    .minByOrNull { it.value.lastSeenMs }
                    ?.key
                    ?.let(discoveredByRequestId::remove)
            }
        }
        val bestHops = if (existing != null && existing.peerId.equals(peer.peerId, ignoreCase = true)) {
            minOf(existing.hops, hops)
        } else {
            hops
        }
        val bestRssi = rssi ?: existing?.takeIf { it.peerId.equals(peer.peerId, ignoreCase = true) }?.rssi
        val trust = rememberedPeers.evaluateTrust(
            noisePublicKeyHex = peer.noisePublicKeyHex,
            advertisedNickname = peer.nickname,
            signingPublicKeyHex = peer.signingPublicKeyHex,
        )
        val item = NearbyPaymentRequest(
            requestId = broadcast.requestId,
            encodedRequest = broadcast.encodedRequest,
            peerId = peer.peerId,
            noisePublicKeyHex = peer.noisePublicKeyHex,
            signingPublicKeyHex = peer.signingPublicKeyHex,
            advertisedNickname = peer.nickname,
            shortFingerprint = BitchatIdentity.formatShortFingerprint(peer.noisePublicKeyHex),
            amount = decoded.amount,
            unit = decoded.unit ?: "sat",
            mints = decoded.mints,
            description = decoded.description,
            trustState = trust,
            rssi = bestRssi,
            hops = bestHops,
            lastSeenMs = now,
        )
        discoveredByRequestId[broadcast.requestId] = item
        publishNearby()
    }

    private fun handleNoisePayload(
        peerId: String,
        remoteStaticPublicKey: ByteArray,
        payload: NoisePayload,
    ) {
        val expectedPeerId = activeHandshakePeerId ?: return
        val expectedNoiseHex = activeExpectedNoiseKeyHex ?: return
        val remoteNoiseHex = BitchatHex.encode(remoteStaticPublicKey)
        // Strict sender binding: ONLY accept offers/receipts from the exact Noise-authenticated
        // peer and static key the user selected. Prevents offer hijacking and forged receipts.
        if (!peerId.equals(expectedPeerId, ignoreCase = true) ||
            !remoteNoiseHex.equals(expectedNoiseHex, ignoreCase = true)
        ) {
            return
        }
        when (payload.type) {
            NoisePayloadType.CASHU_PAYMENT_OFFER -> {
                val offer = CashuPaymentOfferPayload.decode(payload.body) ?: return
                val expectedReqId = activeRequestId ?: return
                if (offer.requestId != expectedReqId) return
                val decoded = Nut18BitchatCodec.decodeRequest(offer.encodedRequest) ?: return
                val bt = decoded.bitchatTransport ?: return
                // Critical: bind the Noise-authenticated static key to the offer's transport target.
                if (!bt.noisePublicKeyHex.equals(remoteNoiseHex, ignoreCase = true)) {
                    pendingOfferGate?.completeExceptionally(
                        SecurityException("Receiver's payment request key did not match Noise identity."),
                    )
                    return
                }
                val authSigningHex = router.authenticatedSigningKey(peerId)?.let(BitchatHex::encode)
                if (bt.signingPublicKeyHex != null &&
                    authSigningHex != null &&
                    !bt.signingPublicKeyHex.equals(authSigningHex, ignoreCase = true)
                ) {
                    pendingOfferGate?.completeExceptionally(
                        SecurityException("Receiver's signing key did not match Noise-authenticated identity."),
                    )
                    return
                }
                val resolvedSigningHex = bt.signingPublicKeyHex ?: authSigningHex
                if (resolvedSigningHex != null) {
                    val signingBytes = BitchatHex.decode(resolvedSigningHex)
                    if (signingBytes == null ||
                        !router.recordAuthenticatedSigningKey(peerId, remoteStaticPublicKey, signingBytes)
                    ) {
                        pendingOfferGate?.completeExceptionally(
                            SecurityException("Receiver's signing key did not match Noise-authenticated identity."),
                        )
                        return
                    }
                }
                if (decoded.id != offer.requestId) return

                val signingHex = resolvedSigningHex.orEmpty()
                val peer = if (signingHex.isNotEmpty()) {
                    router.peerInfoForSigningKey(peerId, signingHex)
                } else {
                    router.peerInfo(peerId)
                }
                val advertisedNickname = peer?.nickname ?: BitchatIdentity.defaultNicknameForPeerId(peerId)
                val trust = rememberedPeers.evaluateTrust(
                    noisePublicKeyHex = remoteNoiseHex,
                    advertisedNickname = advertisedNickname,
                    signingPublicKeyHex = signingHex.takeIf { it.isNotEmpty() },
                )
                val authenticated = NearbyPaymentRequest(
                    requestId = offer.requestId,
                    encodedRequest = offer.encodedRequest,
                    peerId = peerId,
                    noisePublicKeyHex = remoteNoiseHex,
                    signingPublicKeyHex = signingHex,
                    advertisedNickname = advertisedNickname,
                    shortFingerprint = BitchatIdentity.formatShortFingerprint(remoteNoiseHex),
                    amount = decoded.amount,
                    unit = decoded.unit ?: "sat",
                    mints = decoded.mints,
                    description = decoded.description,
                    trustState = trust,
                    rssi = peer?.rssi,
                    hops = peer?.hops ?: 0,
                    lastSeenMs = clockMs(),
                )
                val handshakeHash = router.handshakeHash(peerId)
                pendingOfferGate?.complete(AuthenticatedOffer(authenticated, handshakeHash, offer.sasCommit))
            }
            NoisePayloadType.CASHU_PAYMENT_VERIFY -> {
                val verify = CashuPaymentVerifyPayload.decode(payload.body) ?: return
                if (verify.requestId != activeRequestId) return
                when (verify.status) {
                    PaymentVerifyStatus.STOPPED -> handleReceiverStopped(peerId)
                    PaymentVerifyStatus.REVEAL -> {
                        val ctx = pendingRevealContext ?: return
                        if (!ctx.peerId.equals(peerId, ignoreCase = true) || ctx.requestId != verify.requestId) return
                        val currentHash = router.handshakeHash(peerId) ?: return
                        if (!currentHash.contentEquals(ctx.handshakeHash)) return
                        val receiverNonce = verify.nonce ?: return
                        if (!NearbyEmojiCode.verifyCommitment(ctx.sasCommit, ctx.handshakeHash, ctx.requestId, receiverNonce)) {
                            ctx.gate.completeExceptionally(SecurityException("Emoji check commitment verification failed."))
                            return
                        }
                        ctx.gate.complete(receiverNonce)
                    }
                    else -> Unit
                }
            }
            NoisePayloadType.CASHU_PAYMENT_RECEIPT -> {
                val receipt = CashuPaymentReceiptPayload.decode(payload.body) ?: return
                if (receipt.requestId == activeRequestId) {
                    pendingReceiptGate?.complete(receipt)
                }
            }
            else -> Unit
        }
    }

    private fun beginVerifying(
        offer: NearbyPaymentRequest,
        emojiCode: List<Int>,
        payerNonce: ByteArray,
    ) {
        verifyingOffer = offer
        verifyingPayerNonce = payerNonce.copyOf()
        mutableState.update { current ->
            current.copy(
                phase = BitchatSendPhase.Verifying,
                selectedRequest = offer,
                confirmedOffer = null,
                emojiCode = emojiCode,
                message = null,
                error = null,
                rejection = null,
                stoppedBy = null,
            )
        }
        verifyJob?.cancel()
        // STARTED with the same payerNonce is idempotent: re-sent as keepalive while verifying.
        verifyJob = scope?.launch {
            while (isActive && verifyingOffer === offer) {
                delay(verifyResendIntervalMs)
                if (!isActive || verifyingOffer !== offer) break
                sendVerify(offer.peerId, offer.requestId, PaymentVerifyStatus.STARTED, payerNonce)
            }
        }
    }

    /** The receiver said the emojis don't match. */
    private fun handleReceiverStopped(peerId: String) {
        val pendingReveal = pendingRevealContext
        if (pendingReveal != null && pendingReveal.peerId.equals(peerId, ignoreCase = true)) {
            pendingRevealContext = null
            pendingReveal.gate.cancel()
            router.resetNoiseSession(peerId)
            clearActive()
            mutableState.update { current ->
                if (current.phase != BitchatSendPhase.Handshaking) {
                    current
                } else {
                    current.copy(
                        phase = BitchatSendPhase.Failure,
                        confirmedOffer = null,
                        emojiCode = null,
                        message = null,
                        error = null,
                        rejection = null,
                        stoppedBy = NearbyCheckStop.Peer,
                    )
                }
            }
            return
        }
        val outcome = synchronized(verifyLock) {
            val phase = mutableState.value.phase
            val checking = verifyingOffer?.takeIf { phase == BitchatSendPhase.Verifying }
            if (checking != null) {
                if (!checking.peerId.equals(peerId, ignoreCase = true)) return
                verifyingOffer = null
                verifyingPayerNonce = null
                return@synchronized Triple(checking, null as String?, emptyList<com.cashu.me.bitchat.store.RememberedBitchatPeer>())
            }
            // A STOPPED that crossed the payer's own MATCHED (either mid-remember or once ReadyToConfirm).
            val matchedKey = matchedNoiseKeyHex ?: return
            if (phase != BitchatSendPhase.Verifying && phase != BitchatSendPhase.ReadyToConfirm) return
            val selectedOrConfirmed = mutableState.value.confirmedOffer ?: mutableState.value.selectedRequest
            if (selectedOrConfirmed != null && !selectedOrConfirmed.peerId.equals(peerId, ignoreCase = true)) return
            matchedNoiseKeyHex = null
            val toRestore = forgottenNamesakesOnMatch
            forgottenNamesakesOnMatch = emptyList()
            Triple(null as NearbyPaymentRequest?, matchedKey, toRestore)
        }
        val (checking, matchedKey, toRestore) = outcome
        if (checking != null) {
            endCheck(checking, NearbyCheckStop.Peer)
            return
        }
        if (matchedKey != null) {
            rememberedPeers.forget(matchedKey)
            restoreForgottenNamesakes(toRestore)
            router.resetNoiseSession(peerId)
            clearActive()
            mutableState.update { current ->
                if (current.phase != BitchatSendPhase.Verifying && current.phase != BitchatSendPhase.ReadyToConfirm) {
                    current
                } else {
                    current.copy(
                        phase = BitchatSendPhase.Failure,
                        confirmedOffer = null,
                        emojiCode = null,
                        error = null,
                        rejection = null,
                        stoppedBy = NearbyCheckStop.Peer,
                    )
                }
            }
        }
    }

    /** Ends the emoji check for [offer]; a local stop also tells the receiver. */
    private fun endCheck(offer: NearbyPaymentRequest, stoppedBy: NearbyCheckStop) {
        verifyJob?.cancel()
        verifyJob = null
        verifyingOffer = null
        verifyingPayerNonce = null
        if (stoppedBy == NearbyCheckStop.Local) {
            sendStopThenReset(offer.peerId, offer.requestId)
        } else {
            router.resetNoiseSession(offer.peerId)
        }
        clearActive()
        mutableState.update { current ->
            if (current.phase != BitchatSendPhase.Verifying) {
                current
            } else {
                current.copy(
                    phase = BitchatSendPhase.Failure,
                    selectedRequest = offer,
                    confirmedOffer = null,
                    emojiCode = null,
                    message = null,
                    error = null,
                    rejection = null,
                    stoppedBy = stoppedBy,
                )
            }
        }
    }

    private fun clearActive() {
        pendingOfferGate?.cancel()
        pendingOfferGate = null
        pendingRevealContext?.gate?.cancel()
        pendingRevealContext = null
        activeRequestId = null
        activeHandshakePeerId = null
        activeExpectedNoiseKeyHex = null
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

    /** MATCHED and STOPPED go out like receipts: once now, then fresh retries. */
    private fun sendVerifyRedundantly(peerId: String, requestId: String, status: PaymentVerifyStatus) {
        if (!sendVerify(peerId, requestId, status)) return
        controlSender?.scheduleRetries("verify:$peerId:$requestId") {
            sendVerify(peerId, requestId, status)
        }
    }

    /**
     * Sends STOPPED redundantly, then resets the Noise session: the retries
     * still need it to encrypt, and the next attempt must not reuse it.
     */
    private fun sendStopThenReset(peerId: String, requestId: String) {
        val sessionScope = scope
        val key = peerId.lowercase()
        if (sessionScope == null) {
            runCatching { sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED) }
            router.resetNoiseSession(peerId)
            return
        }
        stopResetJobs.remove(key)?.cancel()
        val job = sessionScope.launch {
            try {
                sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED)
                repeat(STOP_RETRIES) {
                    delay(controlRetryDelayMs)
                    sendVerify(peerId, requestId, PaymentVerifyStatus.STOPPED)
                }
                router.resetNoiseSession(peerId)
            } finally {
                stopResetJobs.remove(key, coroutineContext[Job])
            }
        }
        stopResetJobs[key] = job
    }

    private fun sendSelectRequest(peerId: String, requestId: String) {
        val body = CashuPaymentSelectPayload(requestId).encode() ?: return
        router.sendNoisePayload(
            peerId = peerId,
            payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_SELECT, body),
        )
    }

    private fun refreshTrustStates() {
        var listChanged = false
        discoveredByRequestId.entries.forEach { (id, req) ->
            val updatedTrust = rememberedPeers.evaluateTrust(
                noisePublicKeyHex = req.noisePublicKeyHex,
                advertisedNickname = req.advertisedNickname,
                signingPublicKeyHex = req.signingPublicKeyHex.takeIf { it.isNotEmpty() },
            )
            if (updatedTrust != req.trustState) {
                discoveredByRequestId[id] = req.copy(trustState = updatedTrust)
                listChanged = true
            }
        }
        val nearby = if (listChanged) sortedNearby() else null
        // Atomic CAS update: patches ONLY trust metadata on nearby/selected/offer and can
        // never clobber concurrent phase/status transitions (e.g. WaitingReceipt -> Success).
        mutableState.update { current ->
            val updatedSelected = current.selectedRequest?.let { req ->
                req.copy(
                    trustState = rememberedPeers.evaluateTrust(
                        noisePublicKeyHex = req.noisePublicKeyHex,
                        advertisedNickname = req.advertisedNickname,
                        signingPublicKeyHex = req.signingPublicKeyHex.takeIf { it.isNotEmpty() },
                    ),
                )
            }
            val updatedOffer = current.confirmedOffer?.let { req ->
                req.copy(
                    trustState = rememberedPeers.evaluateTrust(
                        noisePublicKeyHex = req.noisePublicKeyHex,
                        advertisedNickname = req.advertisedNickname,
                        signingPublicKeyHex = req.signingPublicKeyHex.takeIf { it.isNotEmpty() },
                    ),
                )
            }
            if (nearby != null || updatedSelected != current.selectedRequest || updatedOffer != current.confirmedOffer) {
                current.copy(
                    nearbyRequests = nearby ?: current.nearbyRequests,
                    selectedRequest = updatedSelected,
                    confirmedOffer = updatedOffer,
                )
            } else {
                current
            }
        }
    }

    private fun pruneStaleRequests() {
        val now = clockMs()
        var removed = false
        discoveredByRequestId.entries.removeIf { (_, req) ->
            val stale = now - req.lastSeenMs > BitchatBleConstants.NEARBY_STALE_TIMEOUT_MS
            if (stale) removed = true
            stale
        }
        if (removed) publishNearby()
    }

    private fun publishNearby() {
        val snapshot = sortedNearby()
        mutableState.update { current -> current.copy(nearbyRequests = snapshot) }
    }

    private fun sortedNearby(): List<NearbyPaymentRequest> =
        discoveredByRequestId.values.sortedWith(
            compareBy<NearbyPaymentRequest> { it.hops }
                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                .thenByDescending { it.lastSeenMs },
        )

    companion object {
        private const val MAX_DISCOVERED_REQUESTS = 64
        private const val MAX_REQUESTS_PER_PEER = 4
        private const val STOP_RETRIES = 2
    }
}
