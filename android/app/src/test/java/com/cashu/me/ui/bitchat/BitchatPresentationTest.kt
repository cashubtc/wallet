package com.cashu.me.ui.bitchat

import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitchatPresentationTest {
    private val saved = RememberedBitchatPeer(
        noisePublicKeyHex = "00",
        signingPublicKeyHex = "00",
        savedLabel = "Coffee Cart",
        lastSeenNickname = "Coffee Cart",
        createdAtEpochMs = 0L,
    )

    private fun request(
        id: String,
        peer: String = "peer-$id",
        hops: Int = 0,
        rssi: Int? = -50,
        unit: String = "sat",
        amount: Long? = 21,
        trust: PeerTrustState = PeerTrustState.New,
    ) = NearbyPaymentRequest(
        requestId = id,
        encodedRequest = "creqA$id",
        peerId = peer,
        noisePublicKeyHex = "00",
        signingPublicKeyHex = "00",
        advertisedNickname = "Name $id",
        safetyCode = "000 000",
        shortFingerprint = "",
        amount = amount,
        unit = unit,
        mints = emptyList(),
        description = null,
        trustState = trust,
        rssi = rssi,
        hops = hops,
        lastSeenMs = 0L,
    )

    @Test
    fun `two rings, placed by signal alone`() {
        assertEquals(0, BitchatPresentation.ringFor(request("a", rssi = -50)))
        assertEquals(0, BitchatPresentation.ringFor(request("b", rssi = BitchatPresentation.StrongRssiDbm)))
        assertEquals(1, BitchatPresentation.ringFor(request("c", rssi = -80)))
        assertEquals(1, BitchatPresentation.ringFor(request("d", rssi = null)))
        // Hops no longer push a receiver outward.
        assertEquals(0, BitchatPresentation.ringFor(request("e", hops = 3, rssi = -50)))
        val rings = BitchatPresentation.radarPlacements((0 until 12).map { request("r$it", rssi = -40 - it * 5) })
            .map { it.ring }.toSet()
        assertTrue(rings.all { it in 0 until BitchatPresentation.RingCount })
    }

    @Test
    fun `radar placement is stable across refreshes and list order`() {
        val list = listOf(request("a"), request("b", rssi = -80), request("c", rssi = null))
        val first = BitchatPresentation.radarPlacements(list).associateBy { it.requestId }
        val second = BitchatPresentation.radarPlacements(list.reversed()).associateBy { it.requestId }
        assertEquals(first, second)
    }

    @Test
    fun `nodes on one ring are spread apart`() {
        // Same peer, two requests: the base angles nearly coincide.
        val inner = listOf(request("a", peer = "same"), request("b", peer = "same"))
        val innerAngles = BitchatPresentation.radarPlacements(inner).map { it.angleDegrees }.sorted()
        assertTrue(innerAngles[1] - innerAngles[0] >= 70f - 0.001f)
        val outer = listOf(request("a", peer = "same", rssi = -90), request("b", peer = "same", rssi = -90))
        val outerAngles = BitchatPresentation.radarPlacements(outer).map { it.angleDegrees }.sorted()
        assertTrue(outerAngles[1] - outerAngles[0] >= 42f - 0.001f)
    }

    @Test
    fun `trust is a glyph and words, never a colour`() {
        assertEquals(BitchatTrustMark.Remembered, BitchatPresentation.trustMark(PeerTrustState.Remembered(saved)))
        assertEquals(BitchatTrustMark.New, BitchatPresentation.trustMark(PeerTrustState.New))
        assertEquals(BitchatTrustMark.Caution, BitchatPresentation.trustMark(PeerTrustState.PossibleImpersonation("Coffee Cart")))
        assertEquals("Remembered", BitchatPresentation.trustWords(PeerTrustState.Remembered(saved)))
        assertNull(BitchatPresentation.trustWords(PeerTrustState.New))
        assertEquals(
            "Caution. Not the Coffee Cart you saved",
            BitchatPresentation.trustWords(PeerTrustState.PossibleImpersonation("Coffee Cart")),
        )
        assertEquals("Coffee Cart", BitchatPresentation.impersonatedName(PeerTrustState.PossibleImpersonation("Coffee Cart")))
        assertNull(BitchatPresentation.impersonatedName(PeerTrustState.New))
    }

    @Test
    fun `safety code and remember only for an unverified key`() {
        val remembered = PeerTrustState.Remembered(saved)
        val impersonation = PeerTrustState.PossibleImpersonation("Coffee Cart")
        assertFalse(BitchatPresentation.showsSafetyCode(remembered))
        assertTrue(BitchatPresentation.showsSafetyCode(PeerTrustState.New))
        assertTrue(BitchatPresentation.showsSafetyCode(impersonation))
        assertFalse(BitchatPresentation.offersRemember(remembered))
        assertTrue(BitchatPresentation.offersRemember(impersonation))
        assertTrue(BitchatPresentation.rememberByDefault(PeerTrustState.New))
        assertFalse(BitchatPresentation.rememberByDefault(impersonation))
    }

    @Test
    fun `faces follow the session, connecting stays on the list`() {
        assertEquals(BitchatFace.Setup, BitchatPresentation.face(BitchatSendPhase.PermissionRequired))
        assertEquals(BitchatFace.Setup, BitchatPresentation.face(BitchatSendPhase.Unavailable))
        assertEquals(BitchatFace.Nearby, BitchatPresentation.face(BitchatSendPhase.Scanning))
        assertEquals(BitchatFace.Nearby, BitchatPresentation.face(BitchatSendPhase.Handshaking))
        assertEquals(BitchatFace.Pay, BitchatPresentation.face(BitchatSendPhase.ReadyToConfirm))
        assertEquals(BitchatFace.Status, BitchatPresentation.face(BitchatSendPhase.ReadyToConfirm, submitting = true))
        assertEquals(BitchatFace.Status, BitchatPresentation.face(BitchatSendPhase.WaitingReceipt))
        assertTrue(BitchatPresentation.usesCompactSheet(BitchatSendPhase.BluetoothOff))
        assertFalse(BitchatPresentation.usesCompactSheet(BitchatSendPhase.Scanning))
    }

    @Test
    fun `a receiver the wallet cannot pay is blocked before the amount`() {
        assertEquals(NearbyPayBlock.UnsupportedUnit, BitchatPresentation.payBlock(request("a", unit = "eur"), 2))
        assertEquals(NearbyPayBlock.NoAcceptedMint, BitchatPresentation.payBlock(request("a"), 0))
        assertNull(BitchatPresentation.payBlock(request("a", unit = "SAT"), 1))
    }

    @Test
    fun `status words match Send`() {
        val sending = BitchatSendState(phase = BitchatSendPhase.Sending)
        assertEquals("Processing…", BitchatPresentation.statusTitle(sending))
        assertNull(BitchatPresentation.statusDetail(sending))

        val receipt = BitchatSendState(phase = BitchatSendPhase.Success, receiptAcknowledged = true)
        assertEquals("Payment sent", BitchatPresentation.statusTitle(receipt))
        assertNull(BitchatPresentation.statusDetail(receipt))
        assertFalse(BitchatPresentation.settlementPending(receipt))

        val unconfirmed = receipt.copy(receiptAcknowledged = false)
        assertEquals("Payment sent", BitchatPresentation.statusTitle(unconfirmed))
        assertEquals("Not confirmed yet.", BitchatPresentation.statusDetail(unconfirmed))
        assertTrue(BitchatPresentation.settlementPending(unconfirmed))

        val beforeOffer = BitchatSendState(phase = BitchatSendPhase.Failure, selectedRequest = request("a"))
        assertEquals("Couldn't connect", BitchatPresentation.statusTitle(beforeOffer))
        assertTrue(BitchatPresentation.failedBeforeOffer(beforeOffer))

        val afterOffer = beforeOffer.copy(confirmedOffer = request("a"), error = "Rejected.")
        assertEquals("Payment failed", BitchatPresentation.statusTitle(afterOffer))
        assertEquals("Rejected.", BitchatPresentation.statusDetail(afterOffer))
        assertFalse(BitchatPresentation.failedBeforeOffer(afterOffer))
    }

    @Test
    fun `a rejection is shown in this device's words`() {
        val rejected = BitchatSendState(
            phase = BitchatSendPhase.Failure,
            confirmedOffer = request("a"),
            rejection = PaymentReceiptReason.RECEIVER_BUSY,
        )
        assertEquals("Payment failed", BitchatPresentation.statusTitle(rejected))
        assertEquals(
            "They're receiving another payment. Try again in a moment.",
            BitchatPresentation.statusDetail(rejected),
        )
        PaymentReceiptReason.entries.forEach { reason ->
            assertTrue(BitchatCopy.rejection(reason).isNotBlank())
        }
    }

    @Test
    fun `only moving money locks the sheet`() {
        assertTrue(BitchatPresentation.locksDismissal(BitchatSendPhase.Sending))
        assertTrue(BitchatPresentation.locksDismissal(BitchatSendPhase.WaitingReceipt))
        assertFalse(BitchatPresentation.locksDismissal(BitchatSendPhase.ReadyToConfirm))
        assertFalse(BitchatPresentation.releasesInBackground(BitchatSendPhase.Sending))
        assertTrue(BitchatPresentation.releasesInBackground(BitchatSendPhase.Scanning))
    }

    @Test
    fun `receiver pill says who connected and spells the code out`() {
        val idle = BitchatReceiveState(
            phase = BitchatReceivePhase.Broadcasting,
            localNickname = "Quiet Otter",
            safetyCode = "243 593",
        )
        assertEquals("Visible nearby as Quiet Otter. Edit name", idle.indicatorDescription())
        val connected = idle.copy(phase = BitchatReceivePhase.Connected, senderNickname = "Brave Heron")
        assertEquals("Brave Heron connected. Safety code 2 4 3, 5 9 3", connected.indicatorDescription())
        assertEquals(
            "Sender connected. Safety code 2 4 3, 5 9 3",
            connected.copy(senderNickname = null).indicatorDescription(),
        )
        assertEquals("Allow Bluetooth for Nearby", idle.copy(phase = BitchatReceivePhase.PermissionRequired).indicatorDescription())
        assertEquals("Turn on Bluetooth for Nearby", idle.copy(phase = BitchatReceivePhase.BluetoothOff).indicatorDescription())
    }

    @Test
    fun `copy stays short`() {
        assertEquals("Looking for people nearby", BitchatCopy.radarSummary(0))
        assertEquals("1 person nearby", BitchatCopy.radarSummary(1))
        assertEquals("4 people nearby", BitchatCopy.radarSummary(4))
        assertEquals("Not the Coffee Cart you saved. Pay only if the codes match.", BitchatCopy.impersonation("Coffee Cart"))
        assertEquals("Recipient Tip Jar", BitchatCopy.recipient("Tip Jar", null))
        assertEquals("Recipient Tip Jar, Remembered", BitchatCopy.recipient("Tip Jar", "Remembered"))
    }
}
