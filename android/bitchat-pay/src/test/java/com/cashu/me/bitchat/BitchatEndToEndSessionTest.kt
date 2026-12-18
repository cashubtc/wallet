package com.cashu.me.bitchat

import com.cashu.me.bitchat.ble.InboundMeshFrame
import com.cashu.me.bitchat.ble.MeshPacketRouter
import com.cashu.me.bitchat.ble.MeshRouterCallbacks
import com.cashu.me.bitchat.ble.MeshTransport
import com.cashu.me.bitchat.ble.MeshTransportListener
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BinaryProtocol
import com.cashu.me.bitchat.protocol.BitchatPacket
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.Nut18BitchatCodec
import com.cashu.me.bitchat.protocol.SpecialRecipients
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveSession
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendSession
import com.cashu.me.bitchat.session.BitchatTokenSettlementHandler
import com.cashu.me.bitchat.session.TokenSettlementResult
import com.cashu.me.bitchat.store.InMemoryRememberedPeerPersistence
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedPeerStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end 3-node simulated bitchat mesh test:
 * `Receiver <--> Intermediate Relay Node <--> Sender`
 *
 * Verifies:
 * 1. Multi-hop relay of signed `ANNOUNCE` + `CASHU_PAYMENT_REQUEST`
 * 2. Forged/spoofed payment requests are rejected
 * 3. Noise XX handshake + Noise-authenticated `CASHU_PAYMENT_OFFER` across relay hop
 * 4. Fragmented large Cashu token delivery (`CASHU_PAYMENT_TOKEN`) + encrypted settlement receipt
 * 5. Saving receiver as remembered and recognizing them on the next payment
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

        // Select receiver -> Noise XX handshake + Noise-authenticated CASHU_PAYMENT_OFFER
        sendSession.selectReceiver(requestId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }
        val confirmed = sendSession.state.value.confirmedOffer!!
        assertEquals(requestId, confirmed.requestId)
        assertEquals(receiverId.safetyCode, confirmed.safetyCode)
        // The receiver can name who connected, from the sender's signed announcement.
        waitUntil(3_000) { receiveSession.state.value.senderNickname == "Bob" }
        assertEquals(BitchatReceivePhase.Connected, receiveSession.state.value.phase)

        // Deliver a large token (>1200 bytes) to exercise BLE fragmentation across relay hop!
        val largeToken = "cashuBo2F0" + "x".repeat(1400)
        val ok = sendSession.deliverToken(
            token = largeToken,
            amount = 100L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
            rememberLabel = "Alice's Coffee",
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
        assertEquals("Alice's Coffee", second.displayName)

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
            label = "Pixel 9",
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

        sendSession.startScanning(nickname = "Pixel 6")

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
                rememberLabel = null,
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

        sendSession.selectReceiver(reqId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }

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
            rememberLabel = null,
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

        sendSession.selectReceiver(reqId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }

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
            rememberLabel = "Alice",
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
        waitUntil(3_500) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }
        assertEquals(reqId, sendSession.state.value.confirmedOffer?.requestId)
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

        sendSession.selectReceiver(reqId)
        waitUntil(3_000) { sendSession.state.value.phase == BitchatSendPhase.ReadyToConfirm }

        val largeToken = "cashuBo2F0" + "q".repeat(1400)
        val ok = sendSession.deliverToken(
            token = largeToken,
            amount = 42L,
            unit = "sat",
            mintUrl = "https://testnut.cashu.space",
            rememberLabel = null,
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

    private suspend fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
