package com.cashu.me.bitchat.session

import com.cashu.me.bitchat.ble.BitchatBleConstants
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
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
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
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
import java.util.concurrent.ConcurrentHashMap

/**
 * Receiver-side bitchat payment session state machine.
 *
 * Broadcasts a signed `CASHU_PAYMENT_REQUEST (0x30)` over the live bitchat BLE mesh,
 * completes Noise XX handshakes with interested senders, re-confirms the active request
 * via `CASHU_PAYMENT_OFFER (0x30)`, receives `CASHU_PAYMENT_TOKEN (0x31)`, delegates
 * redemption to [settlementHandler], and replies with `CASHU_PAYMENT_RECEIPT (0x32)`.
 */
class BitchatReceiveSession(
    val identity: BitchatIdentity,
    private val transport: MeshTransport,
    private val settlementHandler: BitchatTokenSettlementHandler,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    private var scope: CoroutineScope? = null
    private var broadcastJob: Job? = null

    @Volatile private var activeRequest: ActiveRequest? = null
    @Volatile private var armed: Boolean = false
    @Volatile private var processing: Boolean = false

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
                    mutableState.value = mutableState.value.copy(
                        phase = BitchatReceivePhase.Connected,
                        message = "Sender connected",
                        senderPeerId = peerId,
                        senderNoisePublicKeyHex = BitchatHex.encode(remoteStaticPublicKey),
                    )
                }
            }

            override fun onNoisePayloadReceived(
                peerId: String,
                remoteStaticPublicKey: ByteArray,
                payload: NoisePayload,
            ) {
                handleNoisePayload(peerId, remoteStaticPublicKey, payload)
            }
        },
        clockMs = clockMs,
    )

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
                    message = "Turn on Bluetooth to receive over Bitchat.",
                    localNickname = cleanNick,
                    safetyCode = identity.safetyCode,
                    shortFingerprint = identity.shortFingerprint,
                )
                return false
            }
            val newScope = CoroutineScope(SupervisorJob() + dispatcher)
            scope = newScope
            broadcastJob = newScope.launch {
                // Initial burst so direct peers see us right away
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
            // Request updated (e.g., amount or mint edited while sheet is open).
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
                message = "Visible on Bitchat mesh",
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
        mutableState.value = mutableState.value.copy(localNickname = cleanNick)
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
            message = "Visible on Bitchat mesh",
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
            runCatching { broadcastCancel(req.requestId) }
        }
        armed = false
        activeRequest = null
        broadcastJob?.cancel()
        broadcastJob = null
        scope?.cancel()
        scope = null
        router.stop(sendLeave = true)
        inFlightTokens.clear()
        if (!processing) {
            mutableState.value = BitchatReceiveState(
                phase = BitchatReceivePhase.Inactive,
                localNickname = router.currentNickname(),
                safetyCode = identity.safetyCode,
                shortFingerprint = identity.shortFingerprint,
            )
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
                    sendReceipt(
                        peerId = peerId,
                        requestId = select.requestId,
                        status = PaymentReceiptStatus.REJECTED,
                        message = "This payment request is no longer active.",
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
        if (tokenPayload.requestId != req.requestId) {
            sendReceipt(
                peerId = peerId,
                requestId = tokenPayload.requestId,
                status = PaymentReceiptStatus.REJECTED,
                message = "Payment request mismatch.",
            )
            return
        }
        if (!armed || processing) {
            sendReceipt(
                peerId = peerId,
                requestId = req.requestId,
                status = PaymentReceiptStatus.REJECTED,
                message = "Receiver is already processing a payment.",
            )
            return
        }

        val tokenHash = BitchatHex.encode(BitchatIdentity.sha256(tokenPayload.token.toByteArray(Charsets.UTF_8)))
        if (!inFlightTokens.add(tokenHash)) return

        armed = false
        processing = true
        val senderNoiseHex = BitchatHex.encode(remoteStaticPublicKey)

        mutableState.value = mutableState.value.copy(
            phase = BitchatReceivePhase.Receiving,
            message = "Receiving payment",
            senderPeerId = peerId,
            senderNoisePublicKeyHex = senderNoiseHex,
        )

        scope?.launch {
            try {
                val outcome = settlementHandler.settleToken(
                    requestId = req.requestId,
                    token = tokenPayload.token,
                    onStage = { stage, stageMsg ->
                        mutableState.value = mutableState.value.copy(
                            phase = stage,
                            message = stageMsg,
                        )
                    },
                )
                when (outcome) {
                    is TokenSettlementResult.Accepted -> {
                        sendReceipt(
                            peerId = peerId,
                            requestId = req.requestId,
                            status = PaymentReceiptStatus.ACCEPTED,
                            amountReceived = outcome.amountReceived,
                            message = "Payment received",
                        )
                        broadcastCancel(req.requestId)
                        mutableState.value = mutableState.value.copy(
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
                    is TokenSettlementResult.Rejected -> {
                        sendReceipt(
                            peerId = peerId,
                            requestId = req.requestId,
                            status = PaymentReceiptStatus.REJECTED,
                            message = outcome.reason,
                        )
                        mutableState.value = mutableState.value.copy(
                            phase = BitchatReceivePhase.Failure,
                            message = outcome.reason,
                        )
                    }
                }
            } catch (e: Throwable) {
                val msg = e.message ?: "Bitchat payment failed."
                runCatching {
                    sendReceipt(
                        peerId = peerId,
                        requestId = req.requestId,
                        status = PaymentReceiptStatus.REJECTED,
                        message = msg,
                    )
                }
                mutableState.value = mutableState.value.copy(
                    phase = BitchatReceivePhase.Failure,
                    message = msg,
                )
            } finally {
                processing = false
                inFlightTokens.remove(tokenHash)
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

    private fun sendReceipt(
        peerId: String,
        requestId: String,
        status: PaymentReceiptStatus,
        amountReceived: Long? = null,
        message: String? = null,
    ) {
        val body = CashuPaymentReceiptPayload(
            requestId = requestId,
            status = status,
            amountReceived = amountReceived,
            message = message,
        ).encode() ?: return
        router.sendNoisePayload(
            peerId = peerId,
            payload = NoisePayload(NoisePayloadType.CASHU_PAYMENT_RECEIPT, body),
        )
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

    private fun broadcastCancel(requestId: String) {
        val payload = CashuPaymentCancelBroadcast(requestId).encode() ?: return
        router.broadcastSignedCashuPacket(
            type = MessageType.CASHU_PAYMENT_CANCEL,
            payload = payload,
        )
    }

    private fun updateConnectedCount() {
        val count = transport.connectedLinkCount()
        if (mutableState.value.connectedPeers != count) {
            mutableState.value = mutableState.value.copy(connectedPeers = count)
        }
    }
}
