package com.cashu.me.bitchat.session

import com.cashu.me.bitchat.ble.BitchatBleConstants
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
import com.cashu.me.bitchat.ble.VerifiedPeerInfo
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.CashuPaymentCancelBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentOfferPayload
import com.cashu.me.bitchat.protocol.CashuPaymentReceiptPayload
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentSelectPayload
import com.cashu.me.bitchat.protocol.CashuPaymentTokenPayload
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.Nut18BitchatCodec
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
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
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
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

    @Volatile private var activeHandshakePeerId: String? = null
    @Volatile private var activeExpectedNoiseKeyHex: String? = null
    @Volatile private var activeRequestId: String? = null
    @Volatile private var pendingOfferGate: CompletableDeferred<NearbyPaymentRequest>? = null
    @Volatile private var pendingReceiptGate: CompletableDeferred<CashuPaymentReceiptPayload>? = null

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
                    pendingReceiptGate?.completeExceptionally(IllegalStateException(reason))
                }
            }

            override fun onBluetoothDisabled() {
                handleBluetoothDisabled()
            }
        },
        acceptInboundHandshakes = false,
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
        activeHandshakePeerId = selected.peerId
        activeExpectedNoiseKeyHex = selected.noisePublicKeyHex
        activeRequestId = selected.requestId
        val offerGate = CompletableDeferred<NearbyPaymentRequest>()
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
            )
        }

        handshakeJob = sessionScope.launch {
            try {
                // Announce first, so the receiver can name who is connecting
                // without waiting for the next periodic announcement.
                router.broadcastAnnounce()
                var initialMsg1: ByteArray? = null
                if (router.hasEstablishedNoise(selected.peerId)) {
                    sendSelectRequest(selected.peerId, selected.requestId)
                } else {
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

                if (offer != null) {
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.ReadyToConfirm,
                            selectedRequest = offer,
                            confirmedOffer = offer,
                            message = null,
                            error = null,
                            rejection = null,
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
                    current.copy(
                        phase = BitchatSendPhase.Failure,
                        error = e.message ?: "Failed to establish Noise session.",
                    )
                }
            } finally {
                if (pendingOfferGate === offerGate) pendingOfferGate = null
            }
        }
    }

    fun returnToNearbyList() {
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
                nearbyRequests = sortedNearby(),
            )
        }
    }

    /**
     * Delivers a prepared Cashu token over the established Noise session and awaits
     * the receiver's encrypted settlement receipt.
     *
     * Retries `CASHU_PAYMENT_TOKEN` periodically while waiting so dropped BLE fragments
     * or a dropped initial `CASHU_PAYMENT_RECEIPT` self-heal via the receiver's idempotent
     * cached-receipt replay.
     */
    suspend fun deliverToken(
        token: String,
        amount: Long,
        unit: String,
        mintUrl: String?,
        rememberLabel: String?,
    ): Boolean {
        val offer = mutableState.value.confirmedOffer
            ?: throw IllegalStateException("No authenticated receiver offer to pay.")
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
        try {
            mutableState.update { current ->
                current.copy(
                    phase = BitchatSendPhase.Sending,
                    message = "Sending encrypted ecash…",
                    error = null,
                    rejection = null,
                )
            }

            val sent = router.sendNoisePayload(
                peerId = peerId,
                payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody),
            )
            if (!sent) {
                mutableState.update { current ->
                    current.copy(
                        phase = BitchatSendPhase.Failure,
                        error = "The payment could not be sent.",
                    )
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
                    mutableState.update { current ->
                        current.copy(
                            phase = BitchatSendPhase.Failure,
                            error = null,
                            rejection = receipt.reason ?: PaymentReceiptReason.UNSPECIFIED,
                        )
                    }
                    false
                }
            }

            if (!rememberLabel.isNullOrBlank()) {
                rememberedPeers.remember(
                    noisePublicKeyHex = offer.noisePublicKeyHex,
                    signingPublicKeyHex = offer.signingPublicKeyHex,
                    label = rememberLabel,
                    lastSeenNickname = offer.advertisedNickname,
                    markPaidNow = receipt?.status != PaymentReceiptStatus.REJECTED,
                )
            } else if (rememberedPeers.findByNoiseKey(offer.noisePublicKeyHex) != null &&
                receipt?.status != PaymentReceiptStatus.REJECTED
            ) {
                rememberedPeers.markPaid(offer.noisePublicKeyHex, offer.advertisedNickname)
            }

            return accepted
        } finally {
            if (pendingReceiptGate === receiptGate) pendingReceiptGate = null
            // Invariant: deliverToken must never exit while leaving the UI locked in Sending/WaitingReceipt.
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
    fun markSendFailed(reason: String) {
        mutableState.update { current ->
            if (current.phase == BitchatSendPhase.Success || current.phase == BitchatSendPhase.Failure) {
                current
            } else {
                current.copy(
                    phase = BitchatSendPhase.Failure,
                    error = reason,
                    rejection = null,
                )
            }
        }
    }

    fun stop() {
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
        if (broadcast.expiresAtEpochSec != null && broadcast.expiresAtEpochSec * 1000L < now) {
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
        val trust = rememberedPeers.evaluateTrust(peer.noisePublicKeyHex, peer.nickname)
        val item = NearbyPaymentRequest(
            requestId = broadcast.requestId,
            encodedRequest = broadcast.encodedRequest,
            peerId = peer.peerId,
            noisePublicKeyHex = peer.noisePublicKeyHex,
            signingPublicKeyHex = peer.signingPublicKeyHex,
            advertisedNickname = peer.nickname,
            safetyCode = BitchatIdentity.computeSafetyCode(peer.noisePublicKey),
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
                val peer = router.peerInfo(peerId)
                if (bt.signingPublicKeyHex != null &&
                    peer != null &&
                    !bt.signingPublicKeyHex.equals(peer.signingPublicKeyHex, ignoreCase = true)
                ) {
                    pendingOfferGate?.completeExceptionally(
                        SecurityException("Receiver's signing key did not match announced identity."),
                    )
                    return
                }
                if (decoded.id != offer.requestId) return

                val advertisedNickname = peer?.nickname ?: BitchatIdentity.defaultNicknameForPeerId(peerId)
                val signingHex = peer?.signingPublicKeyHex ?: bt.signingPublicKeyHex.orEmpty()
                val trust = rememberedPeers.evaluateTrust(remoteNoiseHex, advertisedNickname)
                val authenticated = NearbyPaymentRequest(
                    requestId = offer.requestId,
                    encodedRequest = offer.encodedRequest,
                    peerId = peerId,
                    noisePublicKeyHex = remoteNoiseHex,
                    signingPublicKeyHex = signingHex,
                    advertisedNickname = advertisedNickname,
                    safetyCode = BitchatIdentity.computeSafetyCode(remoteStaticPublicKey),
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
                pendingOfferGate?.complete(authenticated)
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
            val updatedTrust = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname)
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
                req.copy(trustState = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname))
            }
            val updatedOffer = current.confirmedOffer?.let { req ->
                req.copy(trustState = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname))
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
    }
}
