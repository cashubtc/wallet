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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
    /** An OFFER that arrived over Noise, with its session hash and paired SAS nonces. */
    private data class AuthenticatedOffer(
        val request: NearbyPaymentRequest,
        val handshakeHash: ByteArray?,
        val payerNonce: ByteArray?,
        val receiverNonce: ByteArray?,
    )

    private class PendingSelectContext(
        val peerId: String,
        val requestId: String,
        val handshakeHash: ByteArray,
        val payerNonce: ByteArray,
        val sasCommit: ByteArray,
    )

    /** The receiver turned down a SELECT, so no OFFER will come. */
    private class SelectRejectedException : Exception()

    private class UnpaidReceiver(val peerId: String, val requestId: String)

    /** What [checkReceiverReachable] found out before any ecash is sent. */
    private enum class ReceiverCheck { Reachable, Rejected, Unreachable }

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
    /** Kept until the receiver is left: a repeated SELECT must carry the same commitment. */
    private var pendingSelectContext: PendingSelectContext? = null
    @Volatile private var pendingReceiptGate: CompletableDeferred<CashuPaymentReceiptPayload>? = null

    /**
     * Decides who comes first when the receiver leaves just as the ecash goes out. Guards
     * [ecashOnItsWay], which is set right before the first token packet, while the phase is still
     * [BitchatSendPhase.Sending].
     */
    private val deliveryLock = Any()
    private var ecashOnItsWay = false
    @Volatile private var pendingRejectionReason: PaymentReceiptReason? = null
    /** When the selected receiver last sent anything over its Noise session. */
    @Volatile private var lastHeardFromReceiverMs: Long = 0L
    private val verifyLock = Any()
    /** The receiver whose emojis are on screen, while [BitchatSendPhase.Verifying]. */
    @Volatile private var verifyingOffer: NearbyPaymentRequest? = null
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
                handleReceiverGone(peerId, requestId = null)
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
                val existing = discoveredByRequestId[cancel.requestId]
                if (existing != null && existing.peerId.equals(peer.peerId, ignoreCase = true)) {
                    discoveredByRequestId.remove(cancel.requestId)
                    publishNearby()
                }
                handleReceiverGone(peer.peerId, cancel.requestId)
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
        val abandoned = takeUnpaidReceiver()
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
            try {
                // Announce first, so the receiver can name who is connecting
                // without waiting for the next periodic announcement.
                router.broadcastAnnounce()
                // Always a new handshake: the receiver accepts one commitment per session, so a
                // second selection on an open session would get no OFFER.
                if (router.hasEstablishedNoise(selected.peerId)) {
                    router.resetNoiseSession(selected.peerId)
                }
                val initialMsg1 = router.initiateNoiseHandshake(selected.peerId)

                val offer = withTimeoutOrNull(handshakeTimeoutMs) {
                    coroutineScope {
                        val retryJob = launch {
                            retryUntilOffer(selected.peerId, selected.requestId, offerGate, initialMsg1)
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
                    offer.payerNonce != null &&
                    offer.payerNonce.size == NearbyEmojiCode.NONCE_SIZE_BYTES &&
                    offer.receiverNonce != null &&
                    offer.receiverNonce.size == NearbyEmojiCode.NONCE_SIZE_BYTES
                ) {
                    val emojiCode = NearbyEmojiCode.indexesFor(
                        handshakeHash = offer.handshakeHash,
                        requestId = offer.request.requestId,
                        payerNonce = offer.payerNonce,
                        receiverNonce = offer.receiverNonce,
                    )
                    beginVerifying(offer.request, emojiCode, offer.payerNonce)
                } else if (offer != null) {
                    synchronized(verifyLock) { pendingSelectContext = null }
                    // Missing handshake hash or SAS nonces: cannot run the emoji check.
                    router.resetNoiseSession(selected.peerId)
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = "Failed to establish Noise session.",
                        )
                    }
                } else {
                    synchronized(verifyLock) { pendingSelectContext = null }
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
                synchronized(verifyLock) { pendingSelectContext = null }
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
     * Until [offerGate] completes: resends [initialMsg1] while the handshake is open, and once a
     * session is up alternates between one more SELECT and a new handshake. A session that gets
     * no OFFER either lost msg3 or was dropped by the receiver.
     */
    private suspend fun retryUntilOffer(
        peerId: String,
        requestId: String,
        offerGate: CompletableDeferred<AuthenticatedOffer>,
        initialMsg1: ByteArray?,
        selectAlreadyRetried: Boolean = false,
    ) {
        var msg1 = initialMsg1
        var retrySelect = !selectAlreadyRetried
        while (!offerGate.isCompleted) {
            delay(handshakeRetryIntervalMs)
            if (offerGate.isCompleted) break
            if (router.hasEstablishedNoise(peerId)) {
                if (retrySelect) {
                    retrySelect = false
                    sendSelectRequest(peerId, requestId)
                } else {
                    retrySelect = true
                    msg1 = router.initiateNoiseHandshake(peerId)
                }
            } else {
                msg1 = msg1?.also { router.resendNoiseHandshake(peerId, it) }
                    ?: router.initiateNoiseHandshake(peerId)
            }
        }
    }

    /**
     * Makes sure the receiver still holds a session before ecash goes out. A receiver drops
     * quiet sessions without a word and ignores packets it cannot decrypt, so a TOKEN sent on
     * a dropped session would be lost while this side reports it as sent.
     *
     * Skipped when the receiver was heard from recently. Otherwise SELECT is repeated, then a
     * new handshake with the same static key is tried, until an OFFER confirms the request.
     */
    private suspend fun checkReceiverReachable(offer: NearbyPaymentRequest): ReceiverCheck {
        if (clockMs() - lastHeardFromReceiverMs in 0..RECEIVER_SILENCE_LIMIT_MS) return ReceiverCheck.Reachable
        val offerGate = CompletableDeferred<AuthenticatedOffer>()
        pendingOfferGate?.cancel()
        pendingOfferGate = offerGate
        return try {
            val confirmed = withTimeoutOrNull(handshakeTimeoutMs) {
                coroutineScope {
                    val retryJob = launch {
                        sendSelectRequest(offer.peerId, offer.requestId)
                        retryUntilOffer(
                            offer.peerId,
                            offer.requestId,
                            offerGate,
                            initialMsg1 = null,
                            selectAlreadyRetried = true,
                        )
                    }
                    try {
                        offerGate.await()
                    } finally {
                        retryJob.cancel()
                    }
                }
            }
            if (confirmed != null) ReceiverCheck.Reachable else ReceiverCheck.Unreachable
        } catch (_: SelectRejectedException) {
            ReceiverCheck.Rejected
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Only the gate was cancelled (the payer left the screen): nothing has been sent.
            currentCoroutineContext().ensureActive()
            ReceiverCheck.Unreachable
        } catch (_: Exception) {
            ReceiverCheck.Unreachable
        } finally {
            if (pendingOfferGate === offerGate) pendingOfferGate = null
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
            matchedNoiseKeyHex = null
            forgottenNamesakesOnMatch = emptyList()
            current
        }
        endCheck(offer, NearbyCheckStop.Local)
    }

    fun returnToNearbyList() {
        // Leaving the emojis or the review is not a payment: the receiver stops waiting for one.
        val abandoned = takeUnpaidReceiver()
        verifyJob?.cancel()
        verifyJob = null
        pendingRejectionReason = null
        abandoned?.let { receiver ->
            sendStopThenReset(receiver.peerId, receiver.requestId)
        }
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
        synchronized(deliveryLock) {
            ecashOnItsWay = false
            pendingReceiptGate = receiptGate
        }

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

            val reached = checkReceiverReachable(offer)
            // The receiver may have withdrawn its request in the meantime. Once the ecash is on
            // its way, a receiver that leaves no longer turns the payment down.
            val check = synchronized(deliveryLock) {
                if (receiptGate.isCompleted) {
                    ReceiverCheck.Rejected
                } else {
                    ecashOnItsWay = reached == ReceiverCheck.Reachable
                    reached
                }
            }
            // After a rejected SELECT the receipt is already in: handle it without sending ecash.
            val sent = check == ReceiverCheck.Reachable && router.sendNoisePayload(
                peerId = peerId,
                payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody),
            )
            if (!sent && check != ReceiverCheck.Rejected) {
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
            tokenTransmitted = sent

            if (sent) {
                mutableState.update { current ->
                    current.copy(
                        phase = BitchatSendPhase.WaitingReceipt,
                        message = "Waiting for receiver confirmation…",
                    )
                }
            }

            val receipt = try {
                withTimeoutOrNull(receiptTimeoutMs) {
                    coroutineScope {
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
        // Closing the sheet before paying: tell the receiver once.
        takeUnpaidReceiver()?.let { receiver ->
            runCatching { sendVerify(receiver.peerId, receiver.requestId, PaymentVerifyStatus.STOPPED) }
        }
        verifyJob?.cancel()
        verifyJob = null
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
        synchronized(verifyLock) {
            verifyingOffer = null
            pendingSelectContext = null
        }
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
        lastHeardFromReceiverMs = clockMs()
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
                val payerNonce = if (handshakeHash != null) {
                    synchronized(verifyLock) {
                        pendingSelectContext?.takeIf { ctx ->
                            ctx.peerId.equals(peerId, ignoreCase = true) &&
                                ctx.requestId == offer.requestId &&
                                ctx.handshakeHash.contentEquals(handshakeHash)
                        }?.payerNonce?.copyOf()
                    }
                } else {
                    null
                }
                pendingOfferGate?.complete(
                    AuthenticatedOffer(
                        request = authenticated,
                        handshakeHash = handshakeHash,
                        payerNonce = payerNonce,
                        receiverNonce = offer.receiverNonce,
                    ),
                )
            }
            NoisePayloadType.CASHU_PAYMENT_VERIFY -> {
                val verify = CashuPaymentVerifyPayload.decode(payload.body) ?: return
                if (verify.requestId != activeRequestId) return
                if (verify.status == PaymentVerifyStatus.STOPPED) {
                    handleReceiverStopped(peerId)
                }
            }
            NoisePayloadType.CASHU_PAYMENT_RECEIPT -> {
                val receipt = CashuPaymentReceiptPayload.decode(payload.body) ?: return
                if (receipt.requestId == activeRequestId) {
                    val receiptGate = pendingReceiptGate ?: return
                    receiptGate.complete(receipt)
                    // Ends a reachability check: this answered its SELECT, not a TOKEN.
                    if (receipt.status == PaymentReceiptStatus.REJECTED) {
                        pendingOfferGate?.completeExceptionally(SelectRejectedException())
                    }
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
        val began = synchronized(verifyLock) {
            if (mutableState.value.phase != BitchatSendPhase.Handshaking ||
                activeRequestId != offer.requestId ||
                !activeHandshakePeerId.equals(offer.peerId, ignoreCase = true)
            ) {
                false
            } else {
                verifyingOffer = offer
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
                true
            }
        }
        if (!began) return
        verifyJob?.cancel()
        // Reveal payerNonce in STARTED immediately, then re-send idempotently as keepalive.
        sendVerify(offer.peerId, offer.requestId, PaymentVerifyStatus.STARTED, payerNonce)
        verifyJob = scope?.launch {
            while (isActive && verifyingOffer === offer) {
                delay(verifyResendIntervalMs)
                if (!isActive || verifyingOffer !== offer) break
                sendVerify(offer.peerId, offer.requestId, PaymentVerifyStatus.STARTED, payerNonce)
            }
        }
    }

    /**
     * The receiver this phone connected to and has not paid, to be told that no payment is coming;
     * null when there is none, or when ecash may already be on its way. Forgets the emoji check.
     */
    private fun takeUnpaidReceiver(): UnpaidReceiver? = synchronized(verifyLock) {
        verifyingOffer = null
        pendingSelectContext = null
        matchedNoiseKeyHex = null
        forgottenNamesakesOnMatch = emptyList()
        val peerId = activeHandshakePeerId ?: return null
        val requestId = activeRequestId ?: return null
        when (mutableState.value.phase) {
            BitchatSendPhase.Sending, BitchatSendPhase.WaitingReceipt, BitchatSendPhase.Success -> null
            else -> UnpaidReceiver(peerId, requestId)
        }
    }

    /**
     * The receiver withdrew [requestId] or left (null: whatever it was asking for). Before ecash
     * goes out the payment ends here, and says why. Afterwards only its receipt, or the mint, can
     * say what became of the ecash, so nothing changes.
     */
    private fun handleReceiverGone(peerId: String, requestId: String?) {
        if (!peerId.equals(activeHandshakePeerId, ignoreCase = true)) return
        val activeId = activeRequestId ?: return
        if (requestId != null && requestId != activeId) return
        val before = mutableState.value.phase
        if (before == BitchatSendPhase.Sending) {
            synchronized(deliveryLock) {
                if (ecashOnItsWay) return
                // deliverToken is still making sure the receiver is there: answer in its place.
                pendingReceiptGate?.complete(
                    CashuPaymentReceiptPayload(
                        requestId = activeId,
                        status = PaymentReceiptStatus.REJECTED,
                        reason = PaymentReceiptReason.REQUEST_INACTIVE,
                    ),
                )
            }
            pendingOfferGate?.completeExceptionally(SelectRejectedException())
            return
        }
        var ended = false
        mutableState.update { current ->
            ended = current.phase == BitchatSendPhase.Handshaking ||
                current.phase == BitchatSendPhase.Verifying ||
                current.phase == BitchatSendPhase.ReadyToConfirm
            if (!ended) {
                current
            } else {
                current.copy(
                    phase = BitchatSendPhase.Failure,
                    confirmedOffer = null,
                    emojiCode = null,
                    message = null,
                    error = null,
                    rejection = PaymentReceiptReason.REQUEST_INACTIVE,
                    stoppedBy = null,
                )
            }
        }
        if (!ended) return
        // For a token the wallet is preparing right now: it is taken back for the same reason.
        pendingRejectionReason = PaymentReceiptReason.REQUEST_INACTIVE
        verifyJob?.cancel()
        verifyJob = null
        handshakeJob?.cancel()
        handshakeJob = null
        synchronized(verifyLock) {
            verifyingOffer = null
            matchedNoiseKeyHex = null
            forgottenNamesakesOnMatch = emptyList()
        }
        router.resetNoiseSession(peerId)
        clearActive()
    }

    /** The receiver said the emojis don't match. */
    private fun handleReceiverStopped(peerId: String) {
        val outcome = synchronized(verifyLock) {
            val phase = mutableState.value.phase
            val checking = verifyingOffer?.takeIf { phase == BitchatSendPhase.Verifying }
            if (checking != null) {
                if (!checking.peerId.equals(peerId, ignoreCase = true)) return
                verifyingOffer = null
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
        synchronized(verifyLock) {
            pendingSelectContext = null
        }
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
        val handshakeHash = router.handshakeHash(peerId) ?: return
        val sasCommit = synchronized(verifyLock) {
            val existing = pendingSelectContext
            if (existing != null &&
                existing.peerId.equals(peerId, ignoreCase = true) &&
                existing.requestId == requestId &&
                existing.handshakeHash.contentEquals(handshakeHash)
            ) {
                existing.sasCommit
            } else {
                val payerNonce = NearbyEmojiCode.generateNonce()
                val commit = NearbyEmojiCode.commitment(
                    handshakeHash = handshakeHash,
                    requestId = requestId,
                    payerNonce = payerNonce,
                )
                pendingSelectContext = PendingSelectContext(
                    peerId = peerId,
                    requestId = requestId,
                    handshakeHash = handshakeHash.copyOf(),
                    payerNonce = payerNonce,
                    sasCommit = commit,
                )
                commit
            }
        }
        val body = CashuPaymentSelectPayload(requestId, sasCommit).encode() ?: return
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
        /** Shorter than the receiver's idle limit for sessions, so a dropped one is always noticed. */
        private const val RECEIVER_SILENCE_LIMIT_MS = 10_000L
    }
}
