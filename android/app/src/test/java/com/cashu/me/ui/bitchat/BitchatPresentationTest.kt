package com.cashu.me.ui.bitchat

import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.session.BitchatReceivePhase
import com.cashu.me.bitchat.session.BitchatReceiveState
import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.BitchatSendState
import com.cashu.me.bitchat.session.NearbyCheckStop
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedBitchatPeer
import com.cashu.me.nearby.BitchatCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun `an outer node keeps clear of an inner node at the same angle`() {
        fun gap(a: Float, b: Float): Float {
            val d = ((a - b) % 360f + 360f) % 360f
            return minOf(d, 360f - d)
        }
        // Same peer on both rings: the base angles nearly coincide.
        val crossing = listOf(request("a", peer = "same", rssi = -50), request("b", peer = "same", rssi = -90))
        val placed = BitchatPresentation.radarPlacements(crossing).associateBy { it.requestId }
        assertEquals(0, placed.getValue("a").ring)
        assertEquals(1, placed.getValue("b").ring)
        assertTrue(gap(placed.getValue("a").angleDegrees, placed.getValue("b").angleDegrees) >= BitchatPresentation.CrossRingGapDegrees - 0.001f)

        // As many phones as the radar still names: every outer node clears every inner node,
        // and outer nodes still clear each other.
        val busy = (0 until 2).map { request("in$it", rssi = -50) } + (0 until 2).map { request("out$it", rssi = -90) }
        val all = BitchatPresentation.radarPlacements(busy)
        val inner = all.filter { it.ring == 0 }.map { it.angleDegrees }
        val outer = all.filter { it.ring == 1 }.map { it.angleDegrees }
        assertEquals(4, all.size)
        assertTrue(outer.all { o -> inner.all { gap(o, it) >= BitchatPresentation.CrossRingGapDegrees - 0.001f } })
        for (i in outer.indices) for (j in outer.indices) if (i != j) assertTrue(gap(outer[i], outer[j]) >= 42f - 0.001f)
        assertEquals(all, BitchatPresentation.radarPlacements(busy.reversed()))
    }

    @Test
    fun `a radar ping fades with the sweep and is gone once it has faded`() {
        val full = BitchatPresentation.radarPing(20f)
        val half = BitchatPresentation.radarPing(20f, strength = 0.5f)
        assertEquals(full.envelope * 0.5f, half.envelope, 1e-5f)
        // The ring keeps its place as it fades; only its strength drops.
        assertEquals(full.ring, half.ring, 1e-5f)
        assertSame(RadarPing.None, BitchatPresentation.radarPing(20f, strength = 0f))
    }

    @Test
    fun `a radar ping rises over a few degrees, then settles and ends`() {
        // The moment the sweep passes: nothing yet, so it never jumps in one frame.
        assertEquals(RadarPing.None, BitchatPresentation.radarPing(0f))
        // Fully risen at 4 degrees, already settling.
        val risen = BitchatPresentation.radarPing(4f)
        val left = 1f - 4f / 64f
        assertEquals(left * left, risen.envelope, 1e-5f)
        assertEquals(1f - left * left, risen.ring, 1e-5f)
        // Over at the end of its window, and anywhere past it.
        assertEquals(RadarPing.None, BitchatPresentation.radarPing(64f))
        assertEquals(RadarPing.None, BitchatPresentation.radarPing(200f))
        assertEquals(RadarPing.None, BitchatPresentation.radarPing(-1f))
        // Never over full strength, and the ring only spreads outwards.
        var lastRing = 0f
        for (tenth in 0 until 640) {
            val ping = BitchatPresentation.radarPing(tenth / 10f)
            assertTrue(ping.envelope in 0f..1f)
            assertTrue(ping.ring >= lastRing)
            lastRing = ping.ring
        }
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
    fun `the single-phone card names its trust in words`() {
        assertEquals("Remembered", BitchatPresentation.trustLabel(PeerTrustState.Remembered(saved)))
        assertEquals("New", BitchatPresentation.trustLabel(PeerTrustState.New))
        // The caution has its own line in caution ink instead.
        assertNull(BitchatPresentation.trustLabel(PeerTrustState.PossibleImpersonation("Coffee Cart")))
        assertTrue(BitchatPresentation.showsSingleCard(listOf(request("a"))))
        assertFalse(BitchatPresentation.showsSingleCard(emptyList()))
        assertFalse(BitchatPresentation.showsSingleCard(listOf(request("a"), request("b"))))
        assertEquals("Pay Coffee Cart", BitchatCopy.payName("Coffee Cart"))
    }

    @Test
    fun `the emojis read clockwise from the top and TalkBack hears their labels in order`() {
        val code = listOf(0x90, 0x44, 0x7c, 0x70)
        assertEquals(listOf("🎾", "🍍", "⛄", "🍺"), BitchatPresentation.emojis(code).map { it.glyph })
        assertEquals("Tennis, Pineapple, Snowman, Beer", BitchatPresentation.emojiDescription(code))
        assertEquals(0f, BitchatPresentation.orbitSlotDegrees(0, 0f), 0.001f)
        assertEquals(90f, BitchatPresentation.orbitSlotDegrees(1, 0f), 0.001f)
        assertEquals(180f, BitchatPresentation.orbitSlotDegrees(2, 0f), 0.001f)
        assertEquals(270f, BitchatPresentation.orbitSlotDegrees(3, 0f), 0.001f)
        assertEquals(10f, BitchatPresentation.orbitSlotDegrees(3, 100f), 0.001f)
    }

    @Test
    fun `the orbit turns once every four minutes, from the wall clock`() {
        assertEquals(240_000L, BitchatPresentation.OrbitPeriodMs)
        assertEquals(0f, BitchatPresentation.orbitAngleDegrees(0L), 0.001f)
        assertEquals(90f, BitchatPresentation.orbitAngleDegrees(60_000L), 0.001f)
        assertEquals(180f, BitchatPresentation.orbitAngleDegrees(120_000L), 0.001f)
        // Two phones reading the same instant agree, whatever the epoch.
        val now = 1_766_000_123_456L
        assertEquals(BitchatPresentation.orbitAngleDegrees(now), BitchatPresentation.orbitAngleDegrees(now + 240_000L * 7), 0.001f)
        assertTrue(BitchatPresentation.orbitAngleDegrees(now) in 0f..360f)
        assertTrue(BitchatPresentation.orbitAngleDegrees(-1L) in 0f..360f)
    }

    @Test
    fun `check copy`() {
        assertEquals("Check the emojis", BitchatCopy.CheckTitle)
        assertEquals("Market Stall should show the same four.", BitchatCopy.checkPayer("Market Stall"))
        assertEquals(
            "Brave Heron wants to pay you. They should see the same four.",
            BitchatCopy.checkReceiver("Brave Heron"),
        )
        assertEquals("Someone wants to pay you. They should see the same four.", BitchatCopy.checkReceiver(null))
        assertEquals("Someone wants to pay you. They should see the same four.", BitchatCopy.checkReceiver(" "))
    }

    @Test
    fun `a stopped check says who stopped it and that nothing was sent`() {
        val local = BitchatSendState(
            phase = BitchatSendPhase.Failure,
            selectedRequest = request("a"),
            stoppedBy = NearbyCheckStop.Local,
        )
        assertEquals("Stopped", BitchatPresentation.statusTitle(local))
        assertEquals("Nothing was sent.", BitchatPresentation.statusDetail(local))
        // Nothing was spent: a caution, not a red X.
        assertTrue(BitchatPresentation.failedBeforeOffer(local))

        val peer = local.copy(stoppedBy = NearbyCheckStop.Peer)
        assertEquals("Stopped", BitchatPresentation.statusTitle(peer))
        assertEquals("They said the emojis didn't match. Nothing was sent.", BitchatPresentation.statusDetail(peer))
    }

    @Test
    fun `faces follow the session, connecting stays on the list`() {
        assertEquals(BitchatFace.Setup, BitchatPresentation.face(BitchatSendPhase.PermissionRequired))
        assertEquals(BitchatFace.Setup, BitchatPresentation.face(BitchatSendPhase.Unavailable))
        assertEquals(BitchatFace.Nearby, BitchatPresentation.face(BitchatSendPhase.Scanning))
        assertEquals(BitchatFace.Nearby, BitchatPresentation.face(BitchatSendPhase.Handshaking))
        assertEquals(BitchatFace.Verify, BitchatPresentation.face(BitchatSendPhase.Verifying))
        assertFalse(BitchatPresentation.locksDismissal(BitchatSendPhase.Verifying))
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

        // The receiver was reached and withdrew: nothing was sent, but this is no connection problem.
        val withdrawn = beforeOffer.copy(rejection = PaymentReceiptReason.REQUEST_INACTIVE)
        assertEquals("Payment failed", BitchatPresentation.statusTitle(withdrawn))
        assertTrue(BitchatPresentation.failedBeforeOffer(withdrawn))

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
    fun `already claimed and unconfirmed reclaim failures hide peer rejection and are terminal`() {
        val claimed = BitchatSendState(
            phase = BitchatSendPhase.Failure,
            confirmedOffer = request("a"),
            rejection = PaymentReceiptReason.NOT_CLAIMED,
            fundsAlreadyClaimed = true,
        )
        assertEquals(BitchatCopy.AlreadyClaimed, BitchatPresentation.statusTitle(claimed))
        assertEquals(BitchatCopy.AlreadyClaimedDetail, BitchatPresentation.statusDetail(claimed))
        assertTrue(BitchatPresentation.isTerminalFailure(claimed))

        val unconfirmed = BitchatSendState(
            phase = BitchatSendPhase.Failure,
            confirmedOffer = request("a"),
            rejection = PaymentReceiptReason.NOT_CLAIMED,
            reclaimUnconfirmed = true,
        )
        assertEquals(BitchatCopy.PaymentFailed, BitchatPresentation.statusTitle(unconfirmed))
        assertEquals(BitchatCopy.ReclaimUnconfirmedDetail, BitchatPresentation.statusDetail(unconfirmed))
        assertTrue(BitchatPresentation.isTerminalFailure(unconfirmed))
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
    fun `receiver row follows the session, and setup stands in for it`() {
        val idle = BitchatReceiveState(
            phase = BitchatReceivePhase.Broadcasting,
            localNickname = "Quiet Otter",
        )
        assertEquals(NearbyReceiveLook.Visible, idle.nearbyReceiveLook())
        assertNull(idle.connectedLine())
        // Nearby holds still while a payer checks, connects or pays.
        listOf(BitchatReceivePhase.Verifying, BitchatReceivePhase.Connected, BitchatReceivePhase.Receiving).forEach { phase ->
            assertEquals(NearbyReceiveLook.Visible, idle.copy(phase = phase).nearbyReceiveLook())
        }
        val permission = idle.copy(phase = BitchatReceivePhase.PermissionRequired)
        assertEquals(NearbyReceiveLook.NeedsPermission, permission.nearbyReceiveLook())
        val off = idle.copy(phase = BitchatReceivePhase.BluetoothOff)
        assertEquals(NearbyReceiveLook.BluetoothOff, off.nearbyReceiveLook())
        assertEquals(NearbyReceiveLook.Hidden, idle.copy(phase = BitchatReceivePhase.Unavailable).nearbyReceiveLook())
        // Between two sessions the page keeps whatever it showed.
        assertNull(idle.copy(phase = BitchatReceivePhase.Inactive).nearbyReceiveLook())
        // Verifying has its own overlay; it does not take the payment overlay.
        assertFalse(BitchatReceivePhase.Verifying.raisesBitchatOverlay())
    }

    @Test
    fun `receiver status line says who connected while a payer is connected or paying`() {
        val idle = BitchatReceiveState(phase = BitchatReceivePhase.Broadcasting, localNickname = "Quiet Otter")
        val connected = idle.copy(phase = BitchatReceivePhase.Connected, senderNickname = "Brave Heron")
        assertEquals("Brave Heron connected", connected.connectedLine())
        assertEquals("Sender connected", connected.copy(senderNickname = null).connectedLine())
        assertEquals("Sender connected", connected.copy(senderNickname = "  ").connectedLine())
        listOf(
            BitchatReceivePhase.Receiving,
            BitchatReceivePhase.Validating,
            BitchatReceivePhase.Redeeming,
            BitchatReceivePhase.Converting,
        ).forEach { phase -> assertEquals("Brave Heron connected", connected.copy(phase = phase).connectedLine()) }
        // The check has its own screen, and the outcome its own overlay.
        listOf(
            BitchatReceivePhase.Verifying,
            BitchatReceivePhase.Success,
            BitchatReceivePhase.Failure,
            BitchatReceivePhase.Broadcasting,
        ).forEach { phase -> assertNull(connected.copy(phase = phase).connectedLine()) }
    }

    @Test
    fun `copy stays short`() {
        assertEquals("Looking for people nearby", BitchatCopy.radarSummary(0))
        assertEquals("1 person nearby", BitchatCopy.radarSummary(1))
        assertEquals("4 people nearby", BitchatCopy.radarSummary(4))
        assertEquals("Not the Coffee Cart you saved", BitchatCopy.notTheSaved("Coffee Cart"))
        assertEquals("Recipient Tip Jar", BitchatCopy.recipient("Tip Jar", null))
        assertEquals("Recipient Tip Jar, Remembered", BitchatCopy.recipient("Tip Jar", "Remembered"))
    }

    @Test
    fun aPhoneThatLeavesClosesItsRowWhereItWas() {
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { request(it) }
        fun order(shown: List<NearbyPaymentRequest>, current: List<NearbyPaymentRequest>) =
            mergeReceiverRows(shown, current).map { it.requestId }

        assertEquals(listOf("a", "b", "c"), order(listOf(a, b, c), listOf(a, c)))
        assertEquals(listOf("a", "b", "c"), order(listOf(a, b, c), listOf(b, c)))
        assertEquals(listOf("a", "b", "c"), order(listOf(a, b, c), listOf(a, b)))
        // Two neighbours leaving together keep their order; an arrival takes its own place.
        assertEquals(listOf("a", "b", "c", "d"), order(listOf(a, b, c), listOf(a, d)))
        assertEquals(listOf("a", "b"), order(emptyList(), listOf(a, b)))
    }
}
