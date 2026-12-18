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

    private class FakeMeshTransport : MeshTransport {
        @Volatile private var listener: MeshTransportListener? = null
        @Volatile private var started = false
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

        override fun sendToAll(data: ByteArray, excludeLinkId: String?) {
            if (!started) return
            links.forEach { link ->
                if (link.id != excludeLinkId) {
                    link.peerTransport?.deliver(link.peerLinkId, data, link.rssi)
                }
            }
        }

        override fun sendToLink(linkId: String, data: ByteArray): Boolean {
            if (!started) return false
            val link = links.firstOrNull { it.id == linkId } ?: return false
            link.peerTransport?.deliver(link.peerLinkId, data, link.rssi)
            return true
        }

        override fun connectedLinkCount(): Int = links.size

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

    private suspend fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
