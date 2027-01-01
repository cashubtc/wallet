package com.cashu.me.bitchat

import com.cashu.me.bitchat.ble.BitchatBleConstants
import com.cashu.me.bitchat.ble.InboundMeshFrame
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
import com.cashu.me.bitchat.ble.MeshTransportListener
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NearbyEmojiCode
import com.cashu.me.bitchat.protocol.BinaryProtocol
import com.cashu.me.bitchat.protocol.BitchatPacket
import com.cashu.me.bitchat.protocol.CashuPaymentOfferPayload
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentSelectPayload
import com.cashu.me.bitchat.protocol.CashuPaymentTokenPayload
import com.cashu.me.bitchat.protocol.CashuPaymentVerifyPayload
import com.cashu.me.bitchat.protocol.IdentityAnnouncement
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.Nut18BitchatCodec
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentVerifyStatus
import com.cashu.me.bitchat.protocol.SpecialRecipients
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveSession
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendSession
import com.cashu.me.bitchat.session.BitchatTokenSettlementHandler
import com.cashu.me.bitchat.session.DeliveryReclaimOutcome
import com.cashu.me.bitchat.session.NearbyCheckStop
import com.cashu.me.bitchat.session.TokenSettlementResult
import com.cashu.me.bitchat.store.InMemoryRememberedPeerPersistence
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedPeerStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end 3-node simulated bitchat mesh test:
 * `Receiver <--> Intermediate Relay Node <--> Sender`
 *
 * Verifies:
 * 1. Multi-hop relay of signed `ANNOUNCE` + `CASHU_PAYMENT_REQUEST`
 * 2. Forged/spoofed payment requests are rejected
 * 3. Noise XX handshake + Noise-authenticated `CASHU_PAYMENT_OFFER` across relay hop
 * 4. Fragmented large Cashu token delivery (`CASHU_PAYMENT_TOKEN`) + encrypted settlement receipt
 * 5. The emoji check for a receiver that is not remembered, remembering it on a match, and
 *    recognizing it on the next payment
 */
class BitchatEndToEndSessionTest {

    private class FakeBleLink(
        val id: String,
        val rssi: Int = -55,
    ) {
        var peerTransport: FakeMeshTransport? = null
        var peerLinkId: String = ""
    }

    private class FakeMeshTransport(
        private val maxFrameLimitBytes: Int = MeshTransport.DEFAULT_MAX_FRAME_BYTES,
    ) : MeshTransport {
        @Volatile private var listener: MeshTransportListener? = null
        @Volatile private var started = false
        @Volatile var dropOutbound: ((ByteArray) -> Boolean)? = null
        @Volatile var maxObservedFrameBytes: Int = 0
        private val links = CopyOnWriteArrayList<FakeBleLink>()

        fun connectTo(other: FakeMeshTransport, rssi: Int = -55) {
            val idA = "link-${links.size}-to-${other.hashCode()}"
            val idB = "link-${other.links.size}-to-${this.hashCode()}"
            val a = FakeBleLink(idA, rssi).apply { peerTransport = other; peerLinkId = idB }
            val b = FakeBleLink(idB, rssi).apply { peerTransport = this@FakeMeshTransport; peerLinkId = idA }
            links += a
            other.links += b
            if (started) listener?.onLinkReady(idA, rssi)
            if (other.started) other.listener?.onLinkReady(idB, rssi)
        }

        override fun setListener(listener: MeshTransportListener?) {
            this.listener = listener
        }

        override fun start(localPeerId: String): Boolean {
            started = true
            links.forEach { link -> listener?.onLinkReady(link.id, link.rssi) }
            return true
        }

        override fun stop() {
            started = false
        }

        override fun sendToAll(data: ByteArray, excludeLinkId: String?): Boolean {
            if (!started) return false
            if (data.size > maxObservedFrameBytes) maxObservedFrameBytes = data.size
            if (data.size > maxFrameLimitBytes) return false
            if (dropOutbound?.invoke(data) == true) return true
            var sent = false
            links.forEach { link ->
                if (link.id != excludeLinkId) {
                    link.peerTransport?.deliver(link.peerLinkId, data, link.rssi)
                    sent = true
                }
            }
            return sent
        }

        override fun sendToLink(linkId: String, data: ByteArray): Boolean {
            if (!started) return false
            if (data.size > maxObservedFrameBytes) maxObservedFrameBytes = data.size
            if (data.size > maxFrameLimitBytes) return false
            if (dropOutbound?.invoke(data) == true) return true
            val link = links.firstOrNull { it.id == linkId } ?: return false
            link.peerTransport?.deliver(link.peerLinkId, data, link.rssi)
            return true
        }

        override fun connectedLinkCount(): Int = links.size

        override fun maxFrameBytes(): Int = maxFrameLimitBytes

        fun simulateBluetoothOff() {
            started = false
            listener?.onBluetoothDisabled()
        }

        fun deliver(linkId: String, raw: ByteArray, rssi: Int) {
            if (!started) return
            listener?.onFrameReceived(InboundMeshFrame(raw.copyOf(), linkId, rssi))
        }
    }

    @Test
    fun `full multi-hop payment flow with fragmented token, receipt, and remembered peer`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val relayId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()

        val receiverTransport = FakeMeshTransport()
        val relayTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()

        // Receiver <-> Relay <-> Sender (no direct link between Receiver and Sender!)
        receiverTransport.connectTo(relayTransport, rssi = -52)
        relayTransport.connectTo(senderTransport, rssi = -60)

        // Intermediate relay acts like an ordinary bitchat node (no Cashu app callbacks)
        val relayRouter = MeshPacketRouter(
            identity = relayId,
            transport = relayTransport,
            callbacks = object : MeshRouterCallbacks {},
            enableRelay = true,
        )
        relayRouter.start()

        val receivedTokens = CopyOnWriteArrayList<String>()
        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult {
                    onStage(BitchatReceivePhase.Validating, "Checking payment")
                    receivedTokens += token
                    onStage(BitchatReceivePhase.Redeeming, "Securing ecash")
                    return TokenSettlementResult.Accepted(
                        amountReceived = 100L,
                        unit = "sat",
                        sourceMint = "https://testnut.cashu.space",
                        settlementMint = "https://testnut.cashu.space",
                        transactionId = "tx-ble-1",
                    )
                }
            },
            dispatcher = Dispatchers.Default,
        )

        val rememberedStore = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = rememberedStore,
            dispatcher = Dispatchers.Default,
        )

        val requestId = "req-cafe-100"
        val creq = Nut18BitchatCodec.buildRequest(
            id = requestId,
            amount = 100L,
            unit = "sat",
            mints = listOf("https://testnut.cashu.space"),
            description = "Flat white",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )

        sendSession.startScanning(nickname = "Bob")
        receiveSession.start(
            requestId = requestId,
            encodedRequest = creq,
            unit = "sat",
            nickname = "Alice Cafe",
        )

        // Wait for multi-hop discovery
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == requestId } }
        val discovered = sendSession.state.value.nearbyRequests.first { it.requestId == requestId }
        assertEquals("Alice Cafe", discovered.displayName)
        assertEquals(100L, discovered.amount)
        assertEquals(1, discovered.hops) // relayed through 1 intermediate node!
        assertEquals(PeerTrustState.New, discovered.trustState)

        // Inject a forged/unsigned payment request claiming to be from receiverId — must be ignored
        val forgedCreq = Nut18BitchatCodec.buildRequest(
            id = "req-forged",
            amount = 999_999L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        val forgedPacket = BitchatPacket(
            version = 1u,
            type = MessageType.CASHU_PAYMENT_REQUEST.value,
            senderID = receiverId.peerIdBytes,
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = System.currentTimeMillis().toULong(),
            payload = CashuPaymentRequestBroadcast("req-forged", forgedCreq).encode()!!,
            signature = ByteArray(64) { 0x42 }, // bad signature
            ttl = 7u,
        )
        senderTransport.deliver("spoof-link", BinaryProtocol.encode(forgedPacket, padding = false)!!, -40)
        delay(100)
        assertTrue(sendSession.state.value.nearbyRequests.none { it.requestId == "req-forged" })

        // Select receiver -> Noise XX handshake + Noise-authenticated CASHU_PAYMENT_OFFER,
        // then the emoji check across the relay hop: both phones show the same four.
        sendSession.selectReceiver(requestId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.Verifying }
        waitUntil(3_000) { receiveSession.state.value.phase == BitchatReceivePhase.Verifying }
        assertEquals(sendSession.state.value.emojiCode, receiveSession.state.value.emojiCode)
        // The receiver can name who is paying, from the sender's signed announcement.
        waitUntil(3_000) { receiveSession.state.value.senderNickname == "Bob" }
        assertTrue(sendSession.confirmMatch())
        val confirmed = sendSession.state.value.confirmedOffer!!
        assertEquals(requestId, confirmed.requestId)
        assertEquals(BitchatSendPhase.ReadyToConfirm, sendSession.state.value.phase)
        waitUntil(3_000) { receiveSession.state.value.phase == BitchatReceivePhase.Connected }
        assertTrue(receiveSession.state.value.matched)

        // Deliver a large token (>1200 bytes) to exercise BLE fragmentation across relay hop!
        val largeToken = "cashuBo2F0" + "x".repeat(1400)
        val ok = sendSession.deliverToken(
            token = largeToken,
            amount = 100L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
        )
        assertTrue(ok)
        waitUntil(2_000) { receiveSession.state.value.phase == BitchatReceivePhase.Success }

        assertEquals(listOf(largeToken), receivedTokens.toList())
        assertEquals(BitchatSendPhase.Success, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.receiptAcknowledged)
        assertEquals(100L, sendSession.state.value.paidAmount)
        assertEquals(100L, receiveSession.state.value.amountReceived)

        // Verify Alice was remembered and recognized on a second request
        val req2Id = "req-cafe-200"
        val creq2 = Nut18BitchatCodec.buildRequest(
            id = req2Id,
            amount = 200L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        sendSession.returnToNearbyList()
        receiveSession.start(req2Id, creq2, unit = "sat", nickname = "Alice Cafe")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == req2Id } }
        val second = sendSession.state.value.nearbyRequests.first { it.requestId == req2Id }
        assertTrue(second.trustState is PeerTrustState.Remembered)
        // Remembered under the name it advertised, at the moment the emojis matched.
        assertEquals("Alice Cafe", second.displayName)
        assertTrue(rememberedStore.findByNoiseKey(receiverId.noisePublicKeyHex)!!.lastPaidAtEpochMs != null)

        receiveSession.stop()
        sendSession.stop()
        relayRouter.stop()
    }

    @Test
    fun `deliverToken to remembered receiver never regresses from Success to WaitingReceipt`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -48)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Accepted(
                    amountReceived = 250L,
                    unit = "sat",
                    sourceMint = "https://testnut.cashu.space",
                    settlementMint = "https://testnut.cashu.space",
                    transactionId = "tx-$requestId",
                )
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
        )

        val rememberedStore = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        // Pre-remember receiver so every deliverToken triggers markPaid() -> trustObserverJob -> refreshTrustStates().
        rememberedStore.remember(
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
            label = "Cafe",
            lastSeenNickname = receiverId.defaultNickname,
        )

        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = rememberedStore,
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            tokenRetryIntervalMs = 250L,
        )

        sendSession.startScanning(nickname = "Payer")

        // Stress-test 25 consecutive sends to an already-remembered peer on multi-threaded Dispatchers.Default.
        repeat(25) { idx ->
            val reqId = "req-race-$idx"
            val creq = Nut18BitchatCodec.buildRequest(
                id = reqId,
                amount = 250L,
                unit = "sat",
                noisePublicKeyHex = receiverId.noisePublicKeyHex,
                signingPublicKeyHex = receiverId.signingPublicKeyHex,
            )
            receiveSession.start(reqId, creq, unit = "sat", nickname = receiverId.defaultNickname)
            waitUntil(2_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

            sendSession.selectReceiver(reqId)
            waitUntil(2_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }

            val ok = sendSession.deliverToken(
                token = "cashuBo2F0_race_$idx",
                amount = 250L,
                unit = "sat",
                mintUrl = "https://testnut.cashu.space",
            )
            assertTrue("Iteration $idx failed", ok)
            assertEquals("Iteration $idx phase mismatch immediately after return", BitchatSendPhase.Success, sendSession.state.value.phase)
            assertTrue("Iteration $idx receipt not acknowledged", sendSession.state.value.receiptAcknowledged)

            // Let background trustObserverJob / refreshTrustStates() finish and confirm Success was never clobbered.
            delay(15)
            assertEquals("Iteration $idx regressed after refreshTrustStates()", BitchatSendPhase.Success, sendSession.state.value.phase)

            sendSession.returnToNearbyList()
        }

        receiveSession.stop()
        sendSession.stop()
    }

    @Test
    fun `dropped BLE fragment of fragmented token self-heals via sender retry`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val relayId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()

        val receiverTransport = FakeMeshTransport()
        val relayTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(relayTransport, rssi = -50)
        relayTransport.connectTo(senderTransport, rssi = -55)

        val relayRouter = MeshPacketRouter(
            identity = relayId,
            transport = relayTransport,
            callbacks = object : MeshRouterCallbacks {},
            enableRelay = true,
        )
        relayRouter.start()

        val settledCount = AtomicInteger(0)
        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult {
                    settledCount.incrementAndGet()
                    return TokenSettlementResult.Accepted(
                        amountReceived = 77L,
                        unit = "sat",
                        sourceMint = "https://testnut.cashu.space",
                        settlementMint = "https://testnut.cashu.space",
                        transactionId = "tx-frag-1",
                    )
                }
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 80L,
        )

        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            tokenRetryIntervalMs = 200L,
            receiptTimeoutMs = 4_000L,
        )

        val reqId = "req-frag-drop"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 77L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )

        sendSession.startScanning("Bob")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Alice")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        selectAndMatch(sendSession, reqId)

        // Drop the 2nd fragment of the first TOKEN attempt to simulate a lost BLE write/notification.
        val fragmentsSeen = AtomicInteger(0)
        senderTransport.dropOutbound = { raw ->
            val decoded = BinaryProtocol.decode(raw)
            if (decoded?.type == MessageType.FRAGMENT.value) {
                fragmentsSeen.incrementAndGet() == 2
            } else {
                false
            }
        }

        val largeToken = "cashuBo2F0" + "z".repeat(1500)
        val ok = sendSession.deliverToken(
            token = largeToken,
            amount = 77L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
        )
        assertTrue(ok)
        assertEquals(BitchatSendPhase.Success, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.receiptAcknowledged)
        assertEquals(1, settledCount.get())
        assertTrue("Expected retry fragments to be sent after drop", fragmentsSeen.get() > 3)

        receiveSession.stop()
        sendSession.stop()
        relayRouter.stop()
    }

    @Test
    fun `dropped receipts self-heal via cached receipt replay without double settlement`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val settledCount = AtomicInteger(0)
        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult {
                    settledCount.incrementAndGet()
                    return TokenSettlementResult.Accepted(
                        amountReceived = 55L,
                        unit = "sat",
                        sourceMint = "https://testnut.cashu.space",
                        settlementMint = "https://testnut.cashu.space",
                        transactionId = "tx-receipt-drop",
                    )
                }
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 60L,
        )

        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            tokenRetryIntervalMs = 250L,
            receiptTimeoutMs = 4_000L,
        )

        val reqId = "req-receipt-drop"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 55L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )

        sendSession.startScanning("Bob")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Alice")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        selectAndMatch(sendSession, reqId)

        // Drop the first 3 encrypted packets from receiver (initial receipt + both RetryingPacketSender retries),
        // forcing the sender's TOKEN retry to hit the receiver's settledReceipts cache.
        val droppedReceipts = AtomicInteger(0)
        receiverTransport.dropOutbound = { raw ->
            val decoded = BinaryProtocol.decode(raw)
            if (decoded?.type == MessageType.NOISE_ENCRYPTED.value) {
                droppedReceipts.incrementAndGet() <= 3
            } else {
                false
            }
        }

        val ok = sendSession.deliverToken(
            token = "cashuBo2F0_receipt_drop_test",
            amount = 55L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
        )
        assertTrue(ok)
        assertEquals(BitchatSendPhase.Success, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.receiptAcknowledged)
        assertEquals("Receiver must never double-settle a retried token", 1, settledCount.get())
        assertTrue("Expected all 3 initial receipt sends to be dropped before cached replay", droppedReceipts.get() >= 4)

        receiveSession.stop()
        sendSession.stop()
    }

    @Test
    fun `dropped handshake msg1 and msg3 recover automatically`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Rejected("unused")
            },
            dispatcher = Dispatchers.Default,
        )

        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            handshakeTimeoutMs = 4_000L,
        )

        val reqId = "req-hs-drop"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 21L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )

        sendSession.startScanning("Bob")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Alice")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        val msg1Count = AtomicInteger(0)
        val msg3Count = AtomicInteger(0)
        senderTransport.dropOutbound = { raw ->
            val decoded = BinaryProtocol.decode(raw)
            if (decoded?.type == MessageType.NOISE_HANDSHAKE.value) {
                when (decoded.payload.size) {
                    32 -> msg1Count.incrementAndGet() == 1 // drop first msg1
                    64 -> msg3Count.incrementAndGet() == 1 // drop first msg3
                    else -> false
                }
            } else {
                false
            }
        }

        sendSession.selectReceiver(reqId)
        waitUntil(3_500) { sendSession.state.value.phase == BitchatSendPhase.Verifying }
        assertEquals(reqId, sendSession.state.value.selectedRequest?.requestId)
        assertTrue("Expected msg1 retry", msg1Count.get() >= 2)
        assertTrue("Expected msg3 recovery after re-initiation", msg3Count.get() >= 2)

        receiveSession.stop()
        sendSession.stop()
    }

    @Test
    fun `low MTU 182B link fragments all packets within ATT payload limit and completes payment`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport(maxFrameLimitBytes = 182)
        val senderTransport = FakeMeshTransport(maxFrameLimitBytes = 182)
        receiverTransport.connectTo(senderTransport, rssi = -54)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Accepted(
                    amountReceived = 42L,
                    unit = "sat",
                    sourceMint = "https://testnut.cashu.space",
                    settlementMint = "https://testnut.cashu.space",
                    transactionId = "tx-low-mtu",
                )
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 60L,
        )

        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
        )

        val reqId = "req-ios-mtu"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 42L,
            unit = "sat",
            mints = listOf("https://testnut.cashu.space"),
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )

        sendSession.startScanning("Bob")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Alice iOS")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        selectAndMatch(sendSession, reqId)

        val largeToken = "cashuBo2F0" + "q".repeat(1400)
        val ok = sendSession.deliverToken(
            token = largeToken,
            amount = 42L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
        )
        assertTrue(ok)
        assertEquals(BitchatSendPhase.Success, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.receiptAcknowledged)
        assertTrue(
            "Sender frame ${senderTransport.maxObservedFrameBytes} exceeded 182B MTU",
            senderTransport.maxObservedFrameBytes in 1..182,
        )
        assertTrue(
            "Receiver frame ${receiverTransport.maxObservedFrameBytes} exceeded 182B MTU",
            receiverTransport.maxObservedFrameBytes in 1..182,
        )

        receiveSession.stop()
        sendSession.stop()
    }

    @Test
    fun `mid-session bluetooth toggle transitions active send and receive sessions to BluetoothOff`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Rejected("unused")
            },
            dispatcher = Dispatchers.Default,
        )
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
        )

        val creq = Nut18BitchatCodec.buildRequest(
            id = "req-bt-off",
            amount = 10L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        sendSession.startScanning("Bob")
        receiveSession.start("req-bt-off", creq, unit = "sat", nickname = "Alice")
        assertEquals(BitchatSendPhase.Scanning, sendSession.state.value.phase)
        assertEquals(BitchatReceivePhase.Broadcasting, receiveSession.state.value.phase)

        senderTransport.simulateBluetoothOff()
        receiverTransport.simulateBluetoothOff()

        assertEquals(BitchatSendPhase.BluetoothOff, sendSession.state.value.phase)
        assertEquals(BitchatReceivePhase.BluetoothOff, receiveSession.state.value.phase)

        receiveSession.stop()
        sendSession.stop()
    }

    /** Two phones on one link, a receiver broadcasting one request, a payer scanning. */
    private class TwoPhones(
        val receiverId: BitchatIdentity,
        val receiverTransport: FakeMeshTransport,
        val senderTransport: FakeMeshTransport,
        val receiveSession: BitchatReceiveSession,
        val sendSession: BitchatSendSession,
        val store: RememberedPeerStore,
        val receivedTokens: MutableList<String>,
        val requestId: String,
    ) {
        fun stop() {
            receiveSession.stop()
            sendSession.stop()
        }
    }

    private suspend fun twoPhones(
        receiverName: String = "Alice",
        store: RememberedPeerStore = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
        receiverId: BitchatIdentity = BitchatIdentity.generateRandom(),
        verifyResendIntervalMs: Long = 2_000L,
        handshakeRetryIntervalMs: Long = 150L,
        handshakeTimeoutMs: Long = 12_000L,
        clockMs: () -> Long = System::currentTimeMillis,
    ): TwoPhones {
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)
        val receivedTokens = CopyOnWriteArrayList<String>()
        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult {
                    receivedTokens += token
                    return TokenSettlementResult.Accepted(
                        amountReceived = 21L,
                        unit = "sat",
                        sourceMint = "https://testnut.cashu.space",
                        settlementMint = "https://testnut.cashu.space",
                        transactionId = "tx-$requestId",
                    )
                }
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
            clockMs = clockMs,
        )
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = store,
            dispatcher = Dispatchers.Default,
            handshakeTimeoutMs = handshakeTimeoutMs,
            handshakeRetryIntervalMs = handshakeRetryIntervalMs,
            tokenRetryIntervalMs = 250L,
            verifyResendIntervalMs = verifyResendIntervalMs,
            controlRetryDelayMs = 40L,
            clockMs = clockMs,
        )
        val requestId = "req-${receiverName.lowercase().replace(' ', '-')}"
        val creq = Nut18BitchatCodec.buildRequest(
            id = requestId,
            amount = 21L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        sendSession.startScanning("Bob")
        receiveSession.start(requestId, creq, unit = "sat", nickname = receiverName)
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == requestId } }
        return TwoPhones(receiverId, receiverTransport, senderTransport, receiveSession, sendSession, store, receivedTokens, requestId)
    }

    /** Selects [reqId] and, when the receiver is not remembered, confirms the emojis match. */
    private suspend fun selectAndMatch(sendSession: BitchatSendSession, reqId: String) {
        sendSession.selectReceiver(reqId)
        waitUntil(3_000) {
            sendSession.state.value.phase == BitchatSendPhase.Verifying ||
                sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm
        }
        if (sendSession.state.value.phase == BitchatSendPhase.Verifying) {
            assertTrue(sendSession.confirmMatch())
        }
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }
    }

    @Test
    fun `first payment checks the emojis, a match remembers the receiver, then pays`() = runBlocking {
        val phones = twoPhones(receiverName = "Market Stall", verifyResendIntervalMs = 100L)
        val send = phones.sendSession
        val receive = phones.receiveSession

        send.selectReceiver(phones.requestId)
        waitUntil(3_000) { send.state.value.phase == BitchatSendPhase.Verifying }
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Verifying }
        val code = send.state.value.emojiCode!!
        assertEquals(4, code.size)
        assertTrue(code.all { it in 0..255 })
        assertEquals(code, receive.state.value.emojiCode)
        // Nothing is paid or saved while the emojis are up.
        assertNull(send.state.value.confirmedOffer)
        assertEquals(phones.requestId, send.state.value.selectedRequest?.requestId)
        assertTrue(phones.store.peers.value.isEmpty())
        waitUntil(3_000) { receive.state.value.senderNickname == "Bob" }
        // STARTED keeps coming while the payer looks, and changes nothing.
        delay(350)
        assertEquals(BitchatReceivePhase.Verifying, receive.state.value.phase)
        assertEquals(code, receive.state.value.emojiCode)

        assertTrue(send.confirmMatch())
        assertFalse("A second confirm is a no-op", send.confirmMatch())
        assertEquals(BitchatSendPhase.ReadyToConfirm, send.state.value.phase)
        assertNull(send.state.value.emojiCode)
        val saved = phones.store.findByNoiseKey(phones.receiverId.noisePublicKeyHex)!!
        assertEquals("Market Stall", saved.savedLabel)
        assertNull("Remembered at the match, not paid yet", saved.lastPaidAtEpochMs)
        assertTrue(send.state.value.confirmedOffer!!.trustState is PeerTrustState.Remembered)
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Connected }
        assertTrue(receive.state.value.matched)
        // A STARTED still in flight after the match doesn't bring the emojis back.
        delay(300)
        assertEquals(BitchatReceivePhase.Connected, receive.state.value.phase)

        assertTrue(send.deliverToken("cashuBo2F0_match_then_pay", amount = 21L, unit = "sat", mintUrl = null))
        waitUntil(2_000) { receive.state.value.phase == BitchatReceivePhase.Success }
        assertEquals(listOf("cashuBo2F0_match_then_pay"), phones.receivedTokens.toList())
        assertTrue(phones.store.findByNoiseKey(phones.receiverId.noisePublicKeyHex)!!.lastPaidAtEpochMs != null)
        phones.stop()
    }

    @Test
    fun `payer says they don't match - nothing is sent or saved and the receiver keeps its request open`() = runBlocking {
        val phones = twoPhones()
        val send = phones.sendSession
        val receive = phones.receiveSession

        send.selectReceiver(phones.requestId)
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Verifying }
        val firstCode = send.state.value.emojiCode!!

        send.stopVerification()
        assertEquals(BitchatSendPhase.Failure, send.state.value.phase)
        assertEquals(NearbyCheckStop.Local, send.state.value.stoppedBy)
        assertNull(send.state.value.confirmedOffer)
        assertNull(send.state.value.emojiCode)
        waitUntil(2_000) { receive.state.value.phase == BitchatReceivePhase.Broadcasting }
        assertNull(receive.state.value.emojiCode)
        assertFalse(receive.state.value.matched)
        assertTrue(phones.store.peers.value.isEmpty())
        assertTrue(phones.receivedTokens.isEmpty())

        // The request is still open: trying again runs a fresh handshake, so a fresh check.
        send.returnToNearbyList()
        waitUntil(3_000) { send.state.value.nearbyRequests.any { it.requestId == phones.requestId } }
        send.selectReceiver(phones.requestId)
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Verifying }
        waitUntil(3_000) { send.state.value.phase == BitchatSendPhase.Verifying }
        assertEquals(send.state.value.emojiCode, receive.state.value.emojiCode)
        // Four random bytes: a fresh handshake all but never repeats the old code.
        assertTrue("Expected a fresh session", firstCode != send.state.value.emojiCode)
        phones.stop()
    }

    @Test
    fun `receiver says they don't match - the payer stops and is told why`() = runBlocking {
        val phones = twoPhones()
        val send = phones.sendSession
        val receive = phones.receiveSession

        send.selectReceiver(phones.requestId)
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Verifying }
        waitUntil(3_000) { send.state.value.phase == BitchatSendPhase.Verifying }

        receive.stopVerification()
        assertEquals(BitchatReceivePhase.Broadcasting, receive.state.value.phase)
        waitUntil(2_000) { send.state.value.phase == BitchatSendPhase.Failure }
        assertEquals(NearbyCheckStop.Peer, send.state.value.stoppedBy)
        assertNull(send.state.value.confirmedOffer)
        assertFalse("The payer can no longer confirm", send.confirmMatch())
        assertTrue(phones.store.peers.value.isEmpty())
        assertTrue(phones.receivedTokens.isEmpty())
        // The payer's STARTED re-sends have stopped, so the receiver stays put.
        delay(400)
        assertEquals(BitchatReceivePhase.Broadcasting, receive.state.value.phase)
        phones.stop()
    }

    @Test
    fun `a remembered receiver skips the check and never shows the emojis`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        store.remember(receiverId.noisePublicKeyHex, receiverId.signingPublicKeyHex, label = "Coffee Cart", lastSeenNickname = "Alice")
        val phones = twoPhones(receiverName = "Alice", store = store, receiverId = receiverId, verifyResendIntervalMs = 100L)
        val receivePhases = CopyOnWriteArrayList<BitchatReceivePhase>()
        val sendPhases = CopyOnWriteArrayList<BitchatSendPhase>()
        val watchers = listOf(
            launch(Dispatchers.Default) { phones.receiveSession.state.collect { receivePhases += it.phase } },
            launch(Dispatchers.Default) { phones.sendSession.state.collect { sendPhases += it.phase } },
        )

        phones.sendSession.selectReceiver(phones.requestId)
        waitUntil(3_000) { phones.sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }
        assertEquals("Coffee Cart", phones.sendSession.state.value.confirmedOffer!!.displayName)
        delay(400)
        assertTrue(phones.sendSession.deliverToken("cashuBo2F0_remembered", amount = 21L, unit = "sat", mintUrl = null))
        waitUntil(2_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Success }
        watchers.forEach { it.cancel() }

        assertFalse(BitchatSendPhase.Verifying in sendPhases)
        assertFalse(BitchatReceivePhase.Verifying in receivePhases)
        assertNull(phones.receiveSession.state.value.emojiCode)
        assertFalse(phones.sendSession.confirmMatch())
        phones.stop()
    }

    @Test
    fun `confirming a phone that uses a saved name replaces the old entry`() = runBlocking {
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val oldAlice = BitchatIdentity.generateRandom()
        val bakery = BitchatIdentity.generateRandom()
        store.remember(oldAlice.noisePublicKeyHex, oldAlice.signingPublicKeyHex, label = "Alice", lastSeenNickname = "Alice")
        store.remember(bakery.noisePublicKeyHex, bakery.signingPublicKeyHex, label = "Bakery", lastSeenNickname = "Bakery")
        val phones = twoPhones(receiverName = "Alice", store = store)
        val listed = phones.sendSession.state.value.nearbyRequests.first { it.requestId == phones.requestId }
        assertEquals(PeerTrustState.PossibleImpersonation("Alice"), listed.trustState)

        phones.sendSession.selectReceiver(phones.requestId)
        // The check is mandatory for a borrowed name.
        waitUntil(3_000) { phones.sendSession.state.value.phase == BitchatSendPhase.Verifying }
        assertTrue(phones.sendSession.state.value.selectedRequest!!.trustState is PeerTrustState.PossibleImpersonation)
        assertTrue(phones.sendSession.confirmMatch())

        assertEquals(
            setOf(phones.receiverId.noisePublicKeyHex, bakery.noisePublicKeyHex),
            store.peers.value.map { it.noisePublicKeyHex }.toSet(),
        )
        assertTrue(store.evaluateTrust(phones.receiverId.noisePublicKeyHex, "Alice") is PeerTrustState.Remembered)
        // The warning does not come back for anyone else's view of the list either.
        waitUntil(2_000) {
            phones.sendSession.state.value.nearbyRequests.first { it.requestId == phones.requestId }.trustState is PeerTrustState.Remembered
        }
        phones.stop()
    }

    @Test
    fun `a token arriving while the receiver shows the emojis counts as matched`() = runBlocking {
        val phones = twoPhones(verifyResendIntervalMs = 100L)
        val send = phones.sendSession
        val receive = phones.receiveSession

        send.selectReceiver(phones.requestId)
        waitUntil(3_000) { receive.state.value.phase == BitchatReceivePhase.Verifying }
        waitUntil(3_000) { send.state.value.phase == BitchatSendPhase.Verifying }

        // Lose MATCHED and its retries (small encrypted frames), as a bad link would.
        phones.senderTransport.dropOutbound = { raw ->
            val decoded = BinaryProtocol.decode(raw)
            decoded?.type == MessageType.NOISE_ENCRYPTED.value && decoded.payload.size < 96
        }
        assertTrue(send.confirmMatch())
        delay(300)
        assertEquals(BitchatReceivePhase.Verifying, receive.state.value.phase)
        phones.senderTransport.dropOutbound = null

        val token = "cashuBo2F0_token_during_verify_" + "t".repeat(120)
        assertTrue(send.deliverToken(token, amount = 21L, unit = "sat", mintUrl = null))
        waitUntil(2_000) { receive.state.value.phase == BitchatReceivePhase.Success }
        assertTrue(receive.state.value.matched)
        assertEquals(listOf(token), phones.receivedTokens.toList())
        assertTrue(send.state.value.receiptAcknowledged)
        phones.stop()
    }

    @Test
    fun `non-Cashu Bitchat peer establishing Noise does not flip receiver to Connected or receive an offer`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val chatPeerId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val chatTransport = FakeMeshTransport()
        receiverTransport.connectTo(chatTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ) = TokenSettlementResult.Accepted(10L, "sat", null, "https://testnut.cashu.space", "tx-coexist")
            },
            controlRetryDelayMs = 40L,
            dispatcher = Dispatchers.Default,
        )
        val receivedPayloads = CopyOnWriteArrayList<NoisePayload>()
        val chatRouter = MeshPacketRouter(
            identity = chatPeerId,
            transport = chatTransport,
            callbacks = object : MeshRouterCallbacks {
                override fun onNoisePayloadReceived(
                    peerId: String,
                    remoteStaticPublicKey: ByteArray,
                    payload: NoisePayload,
                ) {
                    receivedPayloads.add(payload)
                }
            },
        )

        val requestId = "req-mesh-coexist"
        val creq = Nut18BitchatCodec.buildRequest(
            id = requestId,
            amount = 10L,
            unit = "sat",
            mints = listOf("https://testnut.cashu.space"),
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        assertTrue(receiveSession.start(requestId, creq, unit = "sat", nickname = "Calm Orchid"))
        assertTrue(chatRouter.start())
        chatRouter.setNickname("chat-node")
        chatRouter.broadcastAnnounce()
        delay(80)

        chatRouter.initiateNoiseHandshake(receiverId.peerId)
        waitUntil(2_000) { chatRouter.hasEstablishedNoise(receiverId.peerId) }
        delay(200)

        assertEquals(BitchatReceivePhase.Broadcasting, receiveSession.state.value.phase)
        assertNull(receiveSession.state.value.senderPeerId)
        assertNull(receiveSession.state.value.senderNickname)
        assertTrue(receivedPayloads.none { it.type == NoisePayloadType.CASHU_PAYMENT_OFFER })

        chatRouter.stop()
        receiveSession.stop()
    }

    @Test
    fun `509B ATT limit never pads encrypted offers past link MTU and completes payment`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport(maxFrameLimitBytes = 509)
        val senderTransport = FakeMeshTransport(maxFrameLimitBytes = 509)
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Accepted(
                    amountReceived = 100L,
                    unit = "sat",
                    sourceMint = "https://testnut.cashu.space",
                    settlementMint = "https://testnut.cashu.space",
                    transactionId = "tx-mtu-509",
                )
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
        )
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            tokenRetryIntervalMs = 200L,
            controlRetryDelayMs = 40L,
        )

        val reqId = "req-mtu-509-offer-test"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 100L,
            unit = "sat",
            mints = listOf("https://mint.example.com/bitcoin"),
            description = "Espresso and croissant",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        sendSession.startScanning("Bob")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Cafe iOS")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        selectAndMatch(sendSession, reqId)
        assertTrue(sendSession.deliverToken("cashuBo2F0_509_test", 100L, "sat", "https://mint.example.com/bitcoin"))
        waitUntil(2_000) { receiveSession.state.value.phase == BitchatReceivePhase.Success }
        assertTrue(
            "Receiver frame ${receiverTransport.maxObservedFrameBytes} exceeded 509B ATT limit",
            receiverTransport.maxObservedFrameBytes in 1..509,
        )
        assertTrue(
            "Sender frame ${senderTransport.maxObservedFrameBytes} exceeded 509B ATT limit",
            senderTransport.maxObservedFrameBytes in 1..509,
        )
        receiveSession.stop()
        sendSession.stop()
    }

    /** Lets the receiver's housekeeping run once after the clock moved. */
    private suspend fun awaitReceiverHousekeeping() = delay(BitchatBleConstants.REQUEST_REBROADCAST_INTERVAL_MS + 500)

    @Test
    fun `going back and choosing the same receiver again connects without waiting for a retry`() = runBlocking {
        val phones = twoPhones(handshakeRetryIntervalMs = 5_000L)
        selectAndMatch(phones.sendSession, phones.requestId)

        phones.sendSession.returnToNearbyList()
        phones.sendSession.selectReceiver(phones.requestId)

        waitUntil(2_000) { phones.sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }
        assertTrue(phones.sendSession.deliverToken("cashuBo2F0_again", amount = 21L, unit = "sat", mintUrl = null))
        assertEquals(listOf("cashuBo2F0_again"), phones.receivedTokens.toList())
        phones.stop()
    }

    /** MATCHED is repeated a few times; those must not land after the clock moved and look like activity. */
    private suspend fun selectMatchAndSettle(phones: TwoPhones) {
        selectAndMatch(phones.sendSession, phones.requestId)
        delay(400)
    }

    @Test
    fun `a payer that waits on the pay screen keeps its session and the payment arrives`() = runBlocking {
        val clockOffset = AtomicLong(0L)
        val phones = twoPhones(clockMs = { System.currentTimeMillis() + clockOffset.get() })
        selectMatchAndSettle(phones)

        clockOffset.addAndGet(30_000L)
        awaitReceiverHousekeeping()

        val startedAt = System.currentTimeMillis()
        assertTrue(phones.sendSession.deliverToken("cashuBo2F0_waited", amount = 21L, unit = "sat", mintUrl = null))
        assertTrue(System.currentTimeMillis() - startedAt < 1_500)
        assertEquals(listOf("cashuBo2F0_waited"), phones.receivedTokens.toList())
        assertTrue(phones.sendSession.state.value.receiptAcknowledged)
        phones.stop()
    }

    @Test
    fun `a payer whose session the receiver dropped reconnects before sending ecash`() = runBlocking {
        val clockOffset = AtomicLong(0L)
        val phones = twoPhones(clockMs = { System.currentTimeMillis() + clockOffset.get() })
        selectMatchAndSettle(phones)

        // Past the receiver's limit for a selected payer: its side of the session is gone.
        clockOffset.addAndGet(300_000L)
        awaitReceiverHousekeeping()

        assertTrue(phones.sendSession.deliverToken("cashuBo2F0_reconnected", amount = 21L, unit = "sat", mintUrl = null))
        assertEquals(listOf("cashuBo2F0_reconnected"), phones.receivedTokens.toList())
        assertTrue(phones.sendSession.state.value.receiptAcknowledged)
        phones.stop()
    }

    @Test
    fun `no ecash is sent when a quiet receiver cannot be reached`() = runBlocking {
        val clockOffset = AtomicLong(0L)
        val phones = twoPhones(
            handshakeTimeoutMs = 600L,
            clockMs = { System.currentTimeMillis() + clockOffset.get() },
        )
        selectMatchAndSettle(phones)

        clockOffset.addAndGet(30_000L)
        phones.senderTransport.dropOutbound = { true }

        assertFalse(phones.sendSession.deliverToken("cashuBo2F0_unsent", amount = 21L, unit = "sat", mintUrl = null))
        assertEquals(BitchatSendPhase.Failure, phones.sendSession.state.value.phase)
        phones.senderTransport.dropOutbound = null
        delay(500)
        assertTrue(phones.receivedTokens.isEmpty())
        phones.stop()
    }

    @Test
    fun `a receiver that stopped asking turns a waiting payer down`() = runBlocking {
        val clockOffset = AtomicLong(0L)
        val phones = twoPhones(clockMs = { System.currentTimeMillis() + clockOffset.get() })
        selectMatchAndSettle(phones)
        val replacement = Nut18BitchatCodec.buildRequest(
            id = "req-replacement",
            amount = 30L,
            unit = "sat",
            noisePublicKeyHex = phones.receiverId.noisePublicKeyHex,
            signingPublicKeyHex = phones.receiverId.signingPublicKeyHex,
        )
        // The withdrawal itself is lost on the way: only asking the receiver finds out.
        phones.receiverTransport.dropOutbound = { raw ->
            BinaryProtocol.decode(raw)?.type == MessageType.CASHU_PAYMENT_CANCEL.value
        }
        phones.receiveSession.start("req-replacement", replacement, unit = "sat", nickname = "Alice")

        clockOffset.addAndGet(12_000L)

        assertFalse(phones.sendSession.deliverToken("cashuBo2F0_stale", amount = 21L, unit = "sat", mintUrl = null))
        assertEquals(BitchatSendPhase.Failure, phones.sendSession.state.value.phase)
        assertEquals(PaymentReceiptReason.REQUEST_INACTIVE, phones.sendSession.state.value.rejection)
        assertTrue(phones.receivedTokens.isEmpty())
        phones.stop()
    }

    @Test
    fun `a payer on the pay screen is told when the receiver closes its request`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)

        phones.receiveSession.stop()

        waitUntil(1_000) { phones.sendSession.state.value.phase == BitchatSendPhase.Failure }
        assertEquals(PaymentReceiptReason.REQUEST_INACTIVE, phones.sendSession.state.value.rejection)
        assertNull(phones.sendSession.state.value.stoppedBy)
        assertTrue(phones.sendSession.state.value.nearbyRequests.isEmpty())
        phones.stop()
    }

    @Test
    fun `a request withdrawn while the token is prepared names the reason once the ecash is back`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)

        phones.receiveSession.stop()
        waitUntil(1_000) { phones.sendSession.state.value.phase == BitchatSendPhase.Failure }
        val delivery = runCatching {
            phones.sendSession.deliverToken("cashuBo2F0_late", 21L, "sat", mintUrl = null, deferRejection = true)
        }
        assertTrue(delivery.isFailure)
        phones.sendSession.finalizeRejectedDelivery(DeliveryReclaimOutcome.Reclaimed)

        assertEquals(PaymentReceiptReason.REQUEST_INACTIVE, phones.sendSession.state.value.rejection)
        assertTrue(phones.sendSession.state.value.fundsReclaimed)
        assertTrue(phones.receivedTokens.isEmpty())
        phones.stop()
    }

    @Test
    fun `a receiver that closes after the ecash went out does not turn it into a failure`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)
        phones.receiverTransport.dropOutbound = { raw ->
            BinaryProtocol.decode(raw)?.type == MessageType.NOISE_ENCRYPTED.value
        }
        val delivery = launch(Dispatchers.Default) {
            phones.sendSession.deliverToken("cashuBo2F0_sent", 21L, "sat", mintUrl = null)
        }
        waitUntil(2_000) { phones.receivedTokens.isNotEmpty() }
        phones.receiveSession.stop()
        delay(200)

        assertEquals(BitchatSendPhase.WaitingReceipt, phones.sendSession.state.value.phase)
        delivery.cancel()
        phones.stop()
    }

    @Test
    fun `a receiver that closes while the ecash goes out does not turn it into a failure`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)
        // The request is withdrawn while the first token packet is on the air.
        val closed = AtomicInteger(0)
        phones.senderTransport.dropOutbound = { raw ->
            if (BinaryProtocol.decode(raw)?.type == MessageType.NOISE_ENCRYPTED.value && closed.getAndIncrement() == 0) {
                phones.receiveSession.stop()
            }
            false
        }
        val delivery = launch(Dispatchers.Default) {
            phones.sendSession.deliverToken("cashuBo2F0_sent", 21L, "sat", mintUrl = null)
        }
        waitUntil(2_000) { closed.get() > 0 }
        waitUntil(2_000) { phones.sendSession.state.value.phase != BitchatSendPhase.Sending }
        delay(200)

        assertEquals(BitchatSendPhase.WaitingReceipt, phones.sendSession.state.value.phase)
        assertNull(phones.sendSession.state.value.rejection)
        delivery.cancel()
        phones.stop()
    }

    @Test
    fun `leaving the pay screen frees the receiver at once`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)
        waitUntil(1_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Connected }

        phones.sendSession.returnToNearbyList()

        waitUntil(1_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Broadcasting }
        assertNull(phones.receiveSession.state.value.senderPeerId)
        phones.stop()
    }

    @Test
    fun `closing the sheet on the pay screen frees the receiver at once`() = runBlocking {
        val phones = twoPhones()
        selectMatchAndSettle(phones)
        waitUntil(1_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Connected }

        phones.sendSession.stop()

        waitUntil(1_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Broadcasting }
        phones.stop()
    }

    @Test
    fun `a payer that vanished is no longer shown as connected, one that waits still is`() = runBlocking {
        val clockOffset = AtomicLong(0L)
        val phones = twoPhones(clockMs = { System.currentTimeMillis() + clockOffset.get() })
        selectMatchAndSettle(phones)
        waitUntil(1_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Connected }

        delay(BitchatBleConstants.ANNOUNCE_INTERVAL_MS + BitchatBleConstants.REQUEST_REBROADCAST_INTERVAL_MS)
        assertEquals(BitchatReceivePhase.Connected, phones.receiveSession.state.value.phase)

        phones.senderTransport.dropOutbound = { true }
        clockOffset.addAndGet(16_000L)
        waitUntil(5_000) { phones.receiveSession.state.value.phase == BitchatReceivePhase.Broadcasting }

        // It was only out of reach: its payment is still taken.
        phones.senderTransport.dropOutbound = null
        assertTrue(phones.sendSession.deliverToken("cashuBo2F0_back", amount = 21L, unit = "sat", mintUrl = null))
        assertEquals(listOf("cashuBo2F0_back"), phones.receivedTokens.toList())
        phones.stop()
    }

    private suspend fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun `deferRejection waits for wallet reclaim outcome and never surfaces peer rejection when already claimed`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult = TokenSettlementResult.Rejected(
                    message = "Could not claim",
                    reason = PaymentReceiptReason.NOT_CLAIMED,
                )
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
        )
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            tokenRetryIntervalMs = 200L,
            controlRetryDelayMs = 40L,
        )

        val reqId = "req-defer-reclaim"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 50L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        sendSession.startScanning("Payer")
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Merchant")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }
        selectAndMatch(sendSession, reqId)

        val accepted = sendSession.deliverToken(
            token = "cashuB_claimed_then_rejected",
            amount = 50L,
            unit = "sat",
            mintUrl = "https://mint.example",
            deferRejection = true,
        )
        assertFalse(accepted)
        assertEquals(BitchatSendPhase.WaitingReceipt, sendSession.state.value.phase)
        assertNull(sendSession.state.value.rejection)

        sendSession.finalizeRejectedDelivery(DeliveryReclaimOutcome.AlreadyClaimed)
        assertEquals(BitchatSendPhase.Failure, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.fundsAlreadyClaimed)
        assertFalse(sendSession.state.value.fundsReclaimed)
        assertNull(sendSession.state.value.rejection)

        sendSession.finalizeRejectedDelivery(DeliveryReclaimOutcome.Unconfirmed)
        assertEquals(BitchatSendPhase.Failure, sendSession.state.value.phase)
        assertTrue(sendSession.state.value.reclaimUnconfirmed)
        assertFalse(sendSession.state.value.fundsAlreadyClaimed)
        assertFalse(sendSession.state.value.fundsReclaimed)

        receiveSession.stop()
        sendSession.stop()
    }

    @Test
    fun `receiver rejects unsolicited token without prior SELECT and stays armed for legitimate payer`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val unsolicitedId = BitchatIdentity.generateRandom()
        val legitSenderId = BitchatIdentity.generateRandom()

        val receiverTransport = FakeMeshTransport()
        val unsolicitedTransport = FakeMeshTransport()
        val legitTransport = FakeMeshTransport()
        receiverTransport.connectTo(unsolicitedTransport, rssi = -50)

        val settleCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override fun prevalidateToken(requestId: String, token: String): PaymentReceiptReason? =
                    if (token.contains("unknown-mint")) PaymentReceiptReason.TERMS_NOT_MET else null

                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ): TokenSettlementResult {
                    settleCalls.incrementAndGet()
                    return TokenSettlementResult.Accepted(50L, "sat", "https://mint.example", "https://mint.example", "tx-ok")
                }
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
        )

        val unsolicitedReceipts = CopyOnWriteArrayList<PaymentReceiptReason?>()
        val unsolicitedRouter = MeshPacketRouter(
            identity = unsolicitedId,
            transport = unsolicitedTransport,
            callbacks = object : MeshRouterCallbacks {
                override fun onNoisePayloadReceived(
                    peerId: String,
                    remoteStaticPublicKey: ByteArray,
                    payload: NoisePayload,
                ) {
                    if (payload.type == NoisePayloadType.CASHU_PAYMENT_RECEIPT) {
                        val r = com.cashu.me.bitchat.protocol.CashuPaymentReceiptPayload.decode(payload.body)
                        if (r != null) unsolicitedReceipts += r.reason
                    }
                }
            },
        )

        val reqId = "req-unsolicited-guard"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 50L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Shop")
        unsolicitedRouter.start()
        unsolicitedRouter.initiateNoiseHandshake(receiverId.peerId)
        waitUntil(2_000) { unsolicitedRouter.hasEstablishedNoise(receiverId.peerId) }

        val tokenBody = CashuPaymentTokenPayload(reqId, "cashuB_unsolicited").encode()!!
        unsolicitedRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, tokenBody))
        waitUntil(2_000) { unsolicitedReceipts.contains(PaymentReceiptReason.REQUEST_INACTIVE) }
        assertEquals(0, settleCalls.get())
        assertEquals(BitchatReceivePhase.Broadcasting, receiveSession.state.value.phase)

        val selectBody = CashuPaymentSelectPayload(reqId).encode()!!
        unsolicitedRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_SELECT, selectBody))
        delay(100)
        val badMintBody = CashuPaymentTokenPayload(reqId, "cashuB_unknown-mint").encode()!!
        unsolicitedRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_TOKEN, badMintBody))
        waitUntil(2_000) { unsolicitedReceipts.contains(PaymentReceiptReason.TERMS_NOT_MET) }
        assertEquals(0, settleCalls.get())
        assertTrue(
            receiveSession.state.value.phase == BitchatReceivePhase.Broadcasting ||
                receiveSession.state.value.phase == BitchatReceivePhase.Connected,
        )

        val sendSession = BitchatSendSession(
            identity = legitSenderId,
            transport = legitTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            tokenRetryIntervalMs = 200L,
            controlRetryDelayMs = 40L,
        )
        sendSession.startScanning("Legit")
        receiverTransport.connectTo(legitTransport, rssi = -52)
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }
        selectAndMatch(sendSession, reqId)
        assertTrue(sendSession.deliverToken("cashuB_legit", 50L, "sat", "https://mint.example"))
        waitUntil(2_000) { receiveSession.state.value.phase == BitchatReceivePhase.Success }
        assertEquals(1, settleCalls.get())

        unsolicitedRouter.stop()
        sendSession.stop()
        receiveSession.stop()
    }

    @Test
    fun `mismatched signing key announce and LEAVE do not disrupt authenticated peer`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val otherSigner = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ) = TokenSettlementResult.Accepted(33L, "sat", "https://mint.example", "https://mint.example", "tx-real")
            },
            dispatcher = Dispatchers.Default,
            controlRetryDelayMs = 40L,
        )
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = store,
            dispatcher = Dispatchers.Default,
            handshakeRetryIntervalMs = 150L,
            tokenRetryIntervalMs = 200L,
            controlRetryDelayMs = 40L,
        )

        sendSession.startScanning("Payer")

        val mismatchedAnnouncePayload = IdentityAnnouncement(
            nickname = "Other Peer",
            noisePublicKey = receiverId.noisePublicKey,
            signingPublicKey = otherSigner.signingPublicKey,
        ).encode()!!
        val mismatchedAnnounceUnsigned = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = receiverId.peerIdBytes,
            recipientID = null,
            timestamp = System.currentTimeMillis().toULong(),
            payload = mismatchedAnnouncePayload,
            ttl = 7u,
        )
        val mismatchedAnnounce = mismatchedAnnounceUnsigned.copy(
            signature = otherSigner.sign(mismatchedAnnounceUnsigned.toBinaryDataForSigning()!!),
        )
        senderTransport.deliver("other-link", BinaryProtocol.encode(mismatchedAnnounce, padding = false)!!, -45)
        delay(80)

        val realReqId = "req-real-peer"
        val realCreq = Nut18BitchatCodec.buildRequest(
            id = realReqId,
            amount = 33L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        receiveSession.start(realReqId, realCreq, unit = "sat", nickname = "Real Peer")
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == realReqId } }

        selectAndMatch(sendSession, realReqId)
        assertEquals("Real Peer", sendSession.state.value.confirmedOffer?.displayName)

        val mismatchedLeaveUnsigned = BitchatPacket(
            version = 1u,
            type = MessageType.LEAVE.value,
            senderID = receiverId.peerIdBytes,
            recipientID = null,
            timestamp = System.currentTimeMillis().toULong(),
            payload = ByteArray(0),
            ttl = 7u,
        )
        val mismatchedLeave = mismatchedLeaveUnsigned.copy(
            signature = otherSigner.sign(mismatchedLeaveUnsigned.toBinaryDataForSigning()!!),
        )
        senderTransport.deliver("other-link", BinaryProtocol.encode(mismatchedLeave, padding = false)!!, -45)
        delay(100)

        assertTrue(sendSession.deliverToken("cashuB_after_leave", 33L, "sat", "https://mint.example"))
        waitUntil(2_000) { receiveSession.state.value.phase == BitchatReceivePhase.Success }

        sendSession.returnToNearbyList()
        val mismatchedReqId = "req-mismatched-remembered"
        val mismatchedCreq = Nut18BitchatCodec.buildRequest(
            id = mismatchedReqId,
            amount = 9999L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = otherSigner.signingPublicKeyHex,
        )
        val mismatchedReqUnsigned = BitchatPacket(
            version = 1u,
            type = MessageType.CASHU_PAYMENT_REQUEST.value,
            senderID = receiverId.peerIdBytes,
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (System.currentTimeMillis() + 10L).toULong(),
            payload = CashuPaymentRequestBroadcast(mismatchedReqId, mismatchedCreq).encode()!!,
            ttl = 7u,
        )
        val mismatchedReq = mismatchedReqUnsigned.copy(
            signature = otherSigner.sign(mismatchedReqUnsigned.toBinaryDataForSigning()!!),
        )
        senderTransport.deliver("other-link", BinaryProtocol.encode(mismatchedReq, padding = false)!!, -45)
        delay(100)
        assertTrue(sendSession.state.value.nearbyRequests.none { it.requestId == mismatchedReqId })

        sendSession.stop()
        receiveSession.stop()
    }

    @Test
    fun `receiver rejects VERIFY STARTED without prior SELECT or on stale session`() = runBlocking {
        var nowMs = 10_000L
        val receiverId = BitchatIdentity.generateRandom()
        val peerId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val peerTransport = FakeMeshTransport()
        receiverTransport.connectTo(peerTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ) = TokenSettlementResult.Rejected("unused")
            },
            dispatcher = Dispatchers.Default,
            maxVerifySessionAgeMs = 5_000L,
            clockMs = { nowMs },
        )
        val peerRouter = MeshPacketRouter(
            identity = peerId,
            transport = peerTransport,
            callbacks = object : MeshRouterCallbacks {},
            clockMs = { nowMs },
        )

        val reqId = "req-verify-freshness"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 10L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Merchant")
        peerRouter.start()
        peerRouter.initiateNoiseHandshake(receiverId.peerId)
        waitUntil(2_000) { peerRouter.hasEstablishedNoise(receiverId.peerId) }

        val payerNonce = NearbyEmojiCode.generateNonce()
        val handshakeHash = peerRouter.handshakeHash(receiverId.peerId)!!
        val sasCommit = NearbyEmojiCode.commitment(handshakeHash, reqId, payerNonce)
        val startedBody = CashuPaymentVerifyPayload(
            reqId,
            PaymentVerifyStatus.STARTED,
            payerNonce,
        ).encode()!!
        peerRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, startedBody))
        delay(150)
        assertEquals(BitchatReceivePhase.Broadcasting, receiveSession.state.value.phase)

        nowMs += 6_000L
        peerRouter.sendNoisePayload(
            receiverId.peerId,
            NoisePayload(NoisePayloadType.CASHU_PAYMENT_SELECT, CashuPaymentSelectPayload(reqId, sasCommit).encode()!!),
        )
        delay(100)
        peerRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, startedBody))
        delay(150)
        assertTrue(receiveSession.state.value.phase != BitchatReceivePhase.Verifying)

        peerRouter.stop()
        receiveSession.stop()
    }

    @Test
    fun `receiver rejects mismatched payer nonce reveal and ignores recommit on same handshake`() = runBlocking {
        val receiverId = BitchatIdentity.generateRandom()
        val peerId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val peerTransport = FakeMeshTransport()
        receiverTransport.connectTo(peerTransport, rssi = -50)

        val receiveSession = BitchatReceiveSession(
            identity = receiverId,
            transport = receiverTransport,
            settlementHandler = object : BitchatTokenSettlementHandler {
                override suspend fun settleToken(
                    requestId: String,
                    token: String,
                    onStage: (BitchatReceivePhase, String) -> Unit,
                ) = TokenSettlementResult.Rejected("unused")
            },
            dispatcher = Dispatchers.Default,
        )
        val receivedOffers = CopyOnWriteArrayList<CashuPaymentOfferPayload>()
        val peerRouter = MeshPacketRouter(
            identity = peerId,
            transport = peerTransport,
            callbacks = object : MeshRouterCallbacks {
                override fun onNoisePayloadReceived(
                    peerId: String,
                    remoteStaticPublicKey: ByteArray,
                    payload: NoisePayload,
                ) {
                    if (payload.type == NoisePayloadType.CASHU_PAYMENT_OFFER) {
                        CashuPaymentOfferPayload.decode(payload.body)?.let(receivedOffers::add)
                    }
                }
            },
        )

        val reqId = "req-payer-commit"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 21L,
            unit = "sat",
            noisePublicKeyHex = receiverId.noisePublicKeyHex,
            signingPublicKeyHex = receiverId.signingPublicKeyHex,
        )
        receiveSession.start(reqId, creq, unit = "sat", nickname = "Merchant")
        peerRouter.start()
        peerRouter.initiateNoiseHandshake(receiverId.peerId)
        waitUntil(2_000) { peerRouter.hasEstablishedNoise(receiverId.peerId) }

        val handshakeHash = peerRouter.handshakeHash(receiverId.peerId)!!
        val originalNonce = ByteArray(32) { 0x11 }
        val alternateNonce = ByteArray(32) { 0x22 }
        val originalCommit = NearbyEmojiCode.commitment(handshakeHash, reqId, originalNonce)
        val alternateCommit = NearbyEmojiCode.commitment(handshakeHash, reqId, alternateNonce)

        peerRouter.sendNoisePayload(
            receiverId.peerId,
            NoisePayload(NoisePayloadType.CASHU_PAYMENT_SELECT, CashuPaymentSelectPayload(reqId, originalCommit).encode()!!),
        )
        waitUntil(2_000) { receivedOffers.size == 1 }
        val receiverNonce = receivedOffers[0].receiverNonce!!
        assertEquals(32, receiverNonce.size)

        // Attempting to overwrite the commitment on the same handshake must be ignored.
        peerRouter.sendNoisePayload(
            receiverId.peerId,
            NoisePayload(NoisePayloadType.CASHU_PAYMENT_SELECT, CashuPaymentSelectPayload(reqId, alternateCommit).encode()!!),
        )
        delay(150)
        assertEquals(1, receivedOffers.size)

        // Revealing a nonce that does not match the locked commitment must not enter Verifying.
        val badStarted = CashuPaymentVerifyPayload(reqId, PaymentVerifyStatus.STARTED, alternateNonce).encode()!!
        peerRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, badStarted))
        delay(150)
        assertTrue(receiveSession.state.value.phase != BitchatReceivePhase.Verifying)

        // Revealing the originally committed nonce enters Verifying with the expected emojis.
        val goodStarted = CashuPaymentVerifyPayload(reqId, PaymentVerifyStatus.STARTED, originalNonce).encode()!!
        peerRouter.sendNoisePayload(receiverId.peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, goodStarted))
        waitUntil(2_000) { receiveSession.state.value.phase == BitchatReceivePhase.Verifying }
        assertEquals(
            NearbyEmojiCode.indexesFor(handshakeHash, reqId, originalNonce, receiverNonce),
            receiveSession.state.value.emojiCode,
        )

        peerRouter.stop()
        receiveSession.stop()
    }

    @Test
    fun `sender fails emoji check when unremembered receiver omits receiverNonce in OFFER`() = runBlocking {
        val fakeReceiverId = BitchatIdentity.generateRandom()
        val senderId = BitchatIdentity.generateRandom()
        val receiverTransport = FakeMeshTransport()
        val senderTransport = FakeMeshTransport()
        receiverTransport.connectTo(senderTransport, rssi = -50)

        val reqId = "req-missing-nonce"
        val creq = Nut18BitchatCodec.buildRequest(
            id = reqId,
            amount = 21L,
            unit = "sat",
            noisePublicKeyHex = fakeReceiverId.noisePublicKeyHex,
            signingPublicKeyHex = fakeReceiverId.signingPublicKeyHex,
        )
        lateinit var fakeRouter: MeshPacketRouter
        fakeRouter = MeshPacketRouter(
            identity = fakeReceiverId,
            transport = receiverTransport,
            callbacks = object : MeshRouterCallbacks {
                override fun onNoisePayloadReceived(
                    peerId: String,
                    remoteStaticPublicKey: ByteArray,
                    payload: NoisePayload,
                ) {
                    if (payload.type == NoisePayloadType.CASHU_PAYMENT_SELECT) {
                        val offerBody = CashuPaymentOfferPayload(
                            requestId = reqId,
                            encodedRequest = creq,
                            receiverNonce = null,
                        ).encode()!!
                        fakeRouter.sendNoisePayload(peerId, NoisePayload(NoisePayloadType.CASHU_PAYMENT_OFFER, offerBody))
                    }
                }
            },
        )
        val sendSession = BitchatSendSession(
            identity = senderId,
            transport = senderTransport,
            rememberedPeers = RememberedPeerStore(InMemoryRememberedPeerPersistence()),
            dispatcher = Dispatchers.Default,
            handshakeTimeoutMs = 3_000L,
            handshakeRetryIntervalMs = 150L,
        )

        fakeRouter.start()
        sendSession.startScanning("Payer")
        fakeRouter.broadcastAnnounce()
        val reqBody = CashuPaymentRequestBroadcast(reqId, creq).encode()!!
        fakeRouter.broadcastSignedCashuPacket(MessageType.CASHU_PAYMENT_REQUEST, reqBody)
        waitUntil(3_000) { sendSession.state.value.nearbyRequests.any { it.requestId == reqId } }

        sendSession.selectReceiver(reqId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.Failure }
        assertNull(sendSession.state.value.emojiCode)
        assertNull(sendSession.state.value.confirmedOffer)

        fakeRouter.stop()
        sendSession.stop()
    }
}
