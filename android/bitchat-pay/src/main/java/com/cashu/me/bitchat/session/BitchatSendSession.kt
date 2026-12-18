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
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
import com.cashu.me.bitchat.store.RememberedPeerStore
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Sender-side bitchat payment session state machine.
 *
 * Scans the live bitchat BLE mesh for Ed25519-signed `CASHU_PAYMENT_REQUEST (0x30)` broadcasts,
 * binds them against [RememberedPeerStore] (detecting remembered identities and impersonators),
 * establishes a Noise XX session when the user selects a receiver, verifies the Noise-authenticated
 * `CASHU_PAYMENT_OFFER (0x30)`, delivers `CASHU_PAYMENT_TOKEN (0x31)`, and awaits the receiver's
 * encrypted `CASHU_PAYMENT_RECEIPT (0x32)`.
 */
class BitchatSendSession(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val rememberedPeers: RememberedPeerStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val handshakeTimeoutMs: Long = 12_000L,
    private val receiptTimeoutMs: Long = 20_000L,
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

    @Volatile private var activeHandshakePeerId: String? = null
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
        },
        clockMs = clockMs,
    )

    fun startScanning(nickname: String = identity.defaultNickname): Boolean {
        val cleanNick = nickname.trim().ifEmpty { identity.defaultNickname }
        router.setNickname(cleanNick)
        if (scope != null) {
            if (mutableState.value.phase == BitchatSendPhase.Idle) {
                mutableState.value = mutableState.value.copy(
                    phase = BitchatSendPhase.Scanning,
                    localNickname = cleanNick,
                    error = null,
                )
            }
            return true
        }
        if (!router.start()) {
            mutableState.value = BitchatSendState(
                phase = BitchatSendPhase.BluetoothOff,
                localNickname = cleanNick,
                error = "Turn on Bluetooth to scan for nearby Bitchat receivers.",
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

        activeHandshakePeerId = selected.peerId
        activeRequestId = selected.requestId
        val offerGate = CompletableDeferred<NearbyPaymentRequest>()
        pendingOfferGate?.cancel()
        pendingOfferGate = offerGate

        mutableState.value = mutableState.value.copy(
            phase = BitchatSendPhase.Handshaking,
            selectedRequest = selected,
            confirmedOffer = null,
            message = "Securing Noise session…",
            error = null,
        )

        sessionScope.launch {
            try {
                if (router.hasEstablishedNoise(selected.peerId)) {
                    sendSelectRequest(selected.peerId, selected.requestId)
                } else {
                    router.initiateNoiseHandshake(selected.peerId)
                }

                val offer = withTimeoutOrNull(handshakeTimeoutMs) { offerGate.await() }
                if (offer != null) {
                    mutableState.value = mutableState.value.copy(
                        phase = BitchatSendPhase.ReadyToConfirm,
                        selectedRequest = offer,
                        confirmedOffer = offer,
                        message = null,
                        error = null,
                    )
                } else {
                    router.resetNoiseSession(selected.peerId)
                    mutableState.value = mutableState.value.copy(
                        phase = BitchatSendPhase.Failure,
                        error = "Timed out establishing a secure session. Make sure the receiver's request screen is open.",
                    )
                }
            } catch (e: Exception) {
                router.resetNoiseSession(selected.peerId)
                mutableState.value = mutableState.value.copy(
                    phase = BitchatSendPhase.Failure,
                    error = e.message ?: "Failed to establish Noise session.",
                )
            } finally {
                if (pendingOfferGate === offerGate) pendingOfferGate = null
            }
        }
    }

    fun returnToNearbyList() {
        pendingOfferGate?.cancel()
        pendingOfferGate = null
        pendingReceiptGate?.cancel()
        pendingReceiptGate = null
        activeRequestId = null
        activeHandshakePeerId = null
        mutableState.value = mutableState.value.copy(
            phase = BitchatSendPhase.Scanning,
            selectedRequest = null,
            confirmedOffer = null,
            message = null,
            error = null,
            nearbyRequests = sortedNearby(),
        )
    }

    /**
     * Delivers a prepared Cashu token over the established Noise session and awaits
     * the receiver's encrypted settlement receipt.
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
        if (!router.hasEstablishedNoise(peerId)) {
            throw IllegalStateException("Noise session is no longer active.")
        }

        val tokenBody = CashuPaymentTokenPayload(offer.requestId, token).encode()
            ?: throw IllegalArgumentException("Cashu token exceeds Bitchat payload limits.")

        val receiptGate = CompletableDeferred<CashuPaymentReceiptPayload>()
        pendingReceiptGate?.cancel()
        pendingReceiptGate = receiptGate

        mutableState.value = mutableState.value.copy(
            phase = BitchatSendPhase.Sending,
            message = "Sending encrypted ecash…",
            error = null,
        )

        val sent = router.sendNoisePayload(
            peerId = peerId,
            payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody),
        )
        if (!sent) {
            pendingReceiptGate = null
            mutableState.value = mutableState.value.copy(
                phase = BitchatSendPhase.Failure,
                error = "Could not send payment over Bitchat.",
            )
            return false
        }

        mutableState.value = mutableState.value.copy(
            phase = BitchatSendPhase.WaitingReceipt,
            message = "Waiting for receiver confirmation…",
        )

        val receipt = try {
            withTimeoutOrNull(receiptTimeoutMs) { receiptGate.await() }
        } catch (e: Exception) {
            null
        } finally {
            if (pendingReceiptGate === receiptGate) pendingReceiptGate = null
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

        return when {
            receipt == null -> {
                // Token left our device over encrypted BLE; receiver may still have redeemed it.
                // Keep user informed and let Pending Ecash track final state.
                mutableState.value = mutableState.value.copy(
                    phase = BitchatSendPhase.Success,
                    paidAmount = amount,
                    paidUnit = unit,
                    paidMintUrl = mintUrl,
                    receiptAcknowledged = false,
                    message = "Ecash sent. Check History if confirmation didn't return over Bluetooth.",
                )
                true
            }
            receipt.status == PaymentReceiptStatus.ACCEPTED -> {
                discoveredByRequestId.remove(offer.requestId)
                mutableState.value = mutableState.value.copy(
                    phase = BitchatSendPhase.Success,
                    paidAmount = receipt.amountReceived ?: amount,
                    paidUnit = unit,
                    paidMintUrl = mintUrl,
                    receiptAcknowledged = true,
                    message = receipt.message ?: "Payment received",
                    nearbyRequests = sortedNearby(),
                )
                true
            }
            else -> {
                mutableState.value = mutableState.value.copy(
                    phase = BitchatSendPhase.Failure,
                    error = receipt.message ?: "Receiver rejected the payment.",
                )
                false
            }
        }
    }

    fun stop() {
        pendingOfferGate?.cancel()
        pendingOfferGate = null
        pendingReceiptGate?.cancel()
        pendingReceiptGate = null
        activeRequestId = null
        activeHandshakePeerId = null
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
        val bestHops = if (existing != null) minOf(existing.hops, hops) else hops
        val bestRssi = rssi ?: existing?.rssi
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
        val remoteNoiseHex = BitchatHex.encode(remoteStaticPublicKey)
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
                if (decoded.id != offer.requestId) return

                val peer = router.peerInfo(peerId)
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
        var changed = false
        discoveredByRequestId.entries.forEach { (id, req) ->
            val updatedTrust = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname)
            if (updatedTrust != req.trustState) {
                discoveredByRequestId[id] = req.copy(trustState = updatedTrust)
                changed = true
            }
        }
        val current = mutableState.value
        val updatedSelected = current.selectedRequest?.let { req ->
            req.copy(trustState = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname))
        }
        val updatedOffer = current.confirmedOffer?.let { req ->
            req.copy(trustState = rememberedPeers.evaluateTrust(req.noisePublicKeyHex, req.advertisedNickname))
        }
        if (changed || updatedSelected != current.selectedRequest || updatedOffer != current.confirmedOffer) {
            mutableState.value = current.copy(
                nearbyRequests = sortedNearby(),
                selectedRequest = updatedSelected,
                confirmedOffer = updatedOffer,
            )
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
        mutableState.value = mutableState.value.copy(nearbyRequests = sortedNearby())
    }

    private fun sortedNearby(): List<NearbyPaymentRequest> =
        discoveredByRequestId.values.sortedWith(
            compareBy<NearbyPaymentRequest> { it.hops }
                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                .thenByDescending { it.lastSeenMs },
        )
}
