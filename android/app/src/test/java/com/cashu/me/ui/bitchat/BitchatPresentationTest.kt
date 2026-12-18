package com.cashu.me.ui.bitchat

import com.cashu.me.bitchat.session.BitchatSendPhase
import com.cashu.me.bitchat.session.NearbyPaymentRequest
import com.cashu.me.bitchat.store.PeerTrustState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitchatPresentationTest {
    private fun request(
        id: String,
        peer: String = "peer-$id",
        hops: Int = 0,
        rssi: Int? = -50,
    ) = NearbyPaymentRequest(
        requestId = id,
        encodedRequest = "creqA$id",
        peerId = peer,
        noisePublicKeyHex = "00",
        signingPublicKeyHex = "00",
        advertisedNickname = "Name $id",
        safetyCode = "000 000",
        shortFingerprint = "",
        amount = 21,
        unit = "sat",
        mints = emptyList(),
        description = null,
        trustState = PeerTrustState.New,
        rssi = rssi,
        hops = hops,
        lastSeenMs = 0L,
    )

    @Test
    fun `proximity caption names direct and relayed receivers`() {
        assertEquals("Nearby", BitchatPresentation.proximityCaption(0))
        assertEquals("1 hop away", BitchatPresentation.proximityCaption(1))
        assertEquals("3 hops away", BitchatPresentation.proximityCaption(3))
    }

    @Test
    fun `ring follows signal and hops`() {
        assertEquals(0, BitchatPresentation.ringFor(request("a", rssi = -50)))
        assertEquals(1, BitchatPresentation.ringFor(request("b", rssi = -80)))
        assertEquals(1, BitchatPresentation.ringFor(request("c", rssi = null)))
        assertEquals(2, BitchatPresentation.ringFor(request("d", hops = 2)))
    }

    @Test
    fun `radar placement is stable across refreshes and list order`() {
        val list = listOf(request("a"), request("b", rssi = -80), request("c", hops = 1))
        val first = BitchatPresentation.radarPlacements(list).associateBy { it.requestId }
        val second = BitchatPresentation.radarPlacements(list.reversed()).associateBy { it.requestId }
        assertEquals(first, second)
    }

    @Test
    fun `nodes on one ring are spread apart`() {
        // Same peer, two requests: the base angles nearly coincide.
        val list = listOf(request("a", peer = "same"), request("b", peer = "same"))
        val angles = BitchatPresentation.radarPlacements(list).map { it.angleDegrees }.sorted()
        assertTrue(angles[1] - angles[0] >= 70f - 0.001f)
    }

    @Test
    fun `trust tags and defaults`() {
        assertEquals("New", BitchatPresentation.trustTag(PeerTrustState.New).label)
        assertEquals(
            "Caution · Different key than Coffee Cart",
            BitchatPresentation.trustTag(PeerTrustState.PossibleImpersonation("Coffee Cart")).label,
        )
        assertTrue(BitchatPresentation.rememberByDefault(PeerTrustState.New))
        assertFalse(BitchatPresentation.rememberByDefault(PeerTrustState.PossibleImpersonation("x")))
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
    fun `monogram is the first whole character`() {
        assertEquals("C", BitchatPresentation.monogram("coffee"))
        assertEquals("?", BitchatPresentation.monogram("  "))
        assertEquals("😀", BitchatPresentation.monogram("😀 Stall"))
    }
}
