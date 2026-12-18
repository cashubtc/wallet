package com.cashu.me.bitchat.session

import com.cashu.me.bitchat.ble.BitchatBleConstants
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
import com.cashu.me.bitchat.ble.RetryingPacketSender
import com.cashu.me.bitchat.ble.VerifiedPeerInfo
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.CashuPaymentCancelBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentOfferPayload
import com.cashu.me.bitchat.protocol.CashuPaymentReceiptPayload
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentSelectPayload
import com.cashu.me.bitchat.protocol.CashuPaymentTokenPayload
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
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
 */
class BitchatReceiveSession(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val settlementHandler: BitchatTokenSettlementHandler,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val controlRetryDelayMs: Long = 350L,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class ActiveRequest(
        val requestId: String,
        val encodedRequest: String,
        val unit: String,
    )

    private val mutableState = MutableStateFlow(
        BitchatReceiveState(
            phase = BitchatReceivePhase.Inactive,
            localNickname = identity.defaultNickname,
            safetyCode = identity.safetyCode,
            shortFingerprint = identity.shortFingerprint,
        ),
    )
    val state: StateFlow<BitchatReceiveState> = mutableState.asStateFlow()

    private val inFlightTokens = ConcurrentHashMap.newKeySet<String>()
    private val settledReceipts = ConcurrentHashMap<String, CashuPaymentReceiptPayload>()
    private var scope: CoroutineScope? = null
    private var broadcastJob: Job? = null
    private var controlSender: RetryingPacketSender? = null

    @Volatile private var activeRequest: ActiveRequest? = null
    @Volatile private var armed: Boolean = false
    private val processingSlot = AtomicBoolean(false)
    private val processing: Boolean get() = processingSlot.get()

    private val router = MeshPacketRouter(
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
                val req = activeRequest ?: return
                if (!armed || processing) return
                // Proactively send authenticated offer as soon as Noise XX establishes.
                sendAuthenticatedOffer(peerId, req)
                if (!processing) {
                    val senderHex = BitchatHex.encode(remoteStaticPublicKey)
                    val senderNickname = announcedNickname(peerId, remoteStaticPublicKey)
                    mutableState.update { current ->
                        if (current.phase == BitchatReceivePhase.Broadcasting ||
                            current.phase == BitchatReceivePhase.Connected
                        ) {
                            current.copy(
                                phase = BitchatReceivePhase.Connected,
                                message = "Sender connected",
                                senderPeerId = peerId,
                                senderNoisePublicKeyHex = senderHex,
                                senderNickname = senderNickname,
                            )
                        } else {
                            current
                        }
                    }
                }
            }

            override fun onPeerAnnounced(peer: VerifiedPeerInfo) {
                // The sender's announcement can land after the handshake: name
                // the connected sender then, but only for the key it proved.
                mutableState.update { current ->
                    if (current.phase == BitchatReceivePhase.Connected &&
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
        clockMs = clockMs,
    )

    /** The nickname [peerId] announced, if that announcement carried [noiseStaticPublicKey]. */
    private fun announcedNickname(peerId: String, noiseStaticPublicKey: ByteArray): String? =
        router.peerInfo(peerId)
            ?.takeIf { it.noisePublicKey.contentEquals(noiseStaticPublicKey) }
            ?.nickname
            ?.takeIf { it.isNotBlank() }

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
                    safetyCode = identity.safetyCode,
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
                    if (armed && !processing) {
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

        if (!processing) {
            mutableState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Broadcasting,
                message = "Visible nearby",
                localNickname = cleanNick,
                safetyCode = identity.safetyCode,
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

    fun resetToBroadcasting() {
        val req = activeRequest ?: return
        if (processing) return
        armed = true
        mutableState.value = BitchatReceiveState(
            phase = BitchatReceivePhase.Broadcasting,
            message = "Visible nearby",
            localNickname = router.currentNickname(),
            safetyCode = identity.safetyCode,
            shortFingerprint = identity.shortFingerprint,
            connectedPeers = transport.connectedLinkCount(),
            unit = req.unit,
        )
        scope?.launch { broadcastActiveRequest() }
    }

    fun stop() {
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
        if (!processing) {
            mutableState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Inactive,
                localNickname = router.currentNickname(),
                safetyCode = identity.safetyCode,
                shortFingerprint = identity.shortFingerprint,
            )
        }
    }

    private fun handleBluetoothDisabled() {
        armed = false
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
                current.phase == BitchatReceivePhase.Connected
            ) {
                BitchatReceiveState(
                    phase = BitchatReceivePhase.BluetoothOff,
                    message = "Turn on Bluetooth to be paid nearby.",
                    localNickname = current.localNickname,
                    safetyCode = identity.safetyCode,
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
                if (select.requestId == req.requestId && armed) {
                    sendAuthenticatedOffer(peerId, req)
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
            else -> Unit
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
        // Reject obviously malformed/junk tokens BEFORE disarming or taking over the screen
        // so an unauthenticated peer cannot DoS a broadcasting receiver.
        if (!settlementHandler.isPlausibleToken(tokenPayload.token)) {
            sendReceiptRedundantly(
                peerId = peerId,
                receipt = CashuPaymentReceiptPayload(
                    requestId = req.requestId,
                    status = PaymentReceiptStatus.REJECTED,
                    reason = PaymentReceiptReason.INVALID_TOKEN,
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

        mutableState.update {
            it.copy(
                phase = BitchatReceivePhase.Receiving,
                message = "Receiving payment",
                senderPeerId = peerId,
                senderNoisePublicKeyHex = senderNoiseHex,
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
                        mutableState.update { current ->
                            current.copy(
                                phase = BitchatReceivePhase.Failure,
                                message = outcome.message,
                            )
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

    private fun sendAuthenticatedOffer(peerId: String, req: ActiveRequest) {
        val body = CashuPaymentOfferPayload(req.requestId, req.encodedRequest).encode() ?: return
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

    private fun updateConnectedCount() {
        val count = transport.connectedLinkCount()
        mutableState.update { current ->
            if (current.connectedPeers != count) current.copy(connectedPeers = count) else current
        }
    }
}
