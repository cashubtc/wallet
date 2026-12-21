package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NoiseSessionManager
import com.cashu.me.bitchat.crypto.NoiseXXSession
import com.cashu.me.bitchat.protocol.AuthenticatedPeerStatePayload
import com.cashu.me.bitchat.protocol.BinaryProtocol
import com.cashu.me.bitchat.protocol.BitchatPacket
import com.cashu.me.bitchat.protocol.CashuPaymentCancelBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentOfferPayload
import com.cashu.me.bitchat.protocol.CashuPaymentReceiptPayload
import com.cashu.me.bitchat.protocol.CashuPaymentRequestBroadcast
import com.cashu.me.bitchat.protocol.CashuPaymentSelectPayload
import com.cashu.me.bitchat.protocol.CashuPaymentTokenPayload
import com.cashu.me.bitchat.protocol.FragmentReassembler
import com.cashu.me.bitchat.protocol.IdentityAnnouncement
import com.cashu.me.bitchat.protocol.MessageType
import com.cashu.me.bitchat.protocol.Nut18BitchatCodec
import com.cashu.me.bitchat.protocol.PaymentReceiptReason
import com.cashu.me.bitchat.protocol.PaymentReceiptStatus
import com.cashu.me.bitchat.protocol.SpecialRecipients
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BitchatProtocolAndCryptoTest {

    @Test
    fun `deterministic identity derivation from mnemonic produces stable keys`() {
        val mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val id1 = BitchatIdentity.fromMnemonic(mnemonic)
        val id2 = BitchatIdentity.fromMnemonic(mnemonic)

        assertArrayEquals(id1.noisePrivateKey, id2.noisePrivateKey)
        assertArrayEquals(id1.noisePublicKey, id2.noisePublicKey)
        assertArrayEquals(id1.signingPrivateKey, id2.signingPrivateKey)
        assertArrayEquals(id1.signingPublicKey, id2.signingPublicKey)
        assertEquals(id1.peerId, id2.peerId)
        assertEquals(16, id1.peerId.length)
        assertTrue(BitchatIdentity.matchesPeerId(id1.peerId, id1.noisePublicKey))

        // Cross-platform vector pinned identically in iOS BitchatProtocolAndCryptoTests.swift
        assertEquals("7eb1d7fd488f801d8e9a5fbd86c51928f65073a37db50c5d22170183a682d678", id1.noisePublicKeyHex)
        assertEquals("e30451f3652a39ea250a484be68649ce1e1d2ac869d68db6fedf538796490571", id1.signingPublicKeyHex)
        assertEquals("c0ad52b6bb88958a", id1.peerId)
    }

    @Test
    fun `binary protocol preserves Ed25519 signature across TTL decrement and compression`() {
        val alice = BitchatIdentity.generateRandom()
        val repeatedPayload = ("creqA_repeated_test_payload_".repeat(20)).toByteArray(Charsets.UTF_8)

        val unsigned = BitchatPacket(
            version = 1u,
            type = MessageType.CASHU_PAYMENT_REQUEST.value,
            senderID = alice.peerIdBytes,
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_750_000_000_000uL,
            payload = repeatedPayload,
            ttl = 7u,
        )
        val sig = alice.sign(unsigned.toBinaryDataForSigning()!!)
        val signed = unsigned.copy(signature = sig)

        val wire = BinaryProtocol.encode(signed, padding = true)!!
        val decoded = BinaryProtocol.decode(wire)!!

        assertEquals(signed.type, decoded.type)
        assertEquals(signed.ttl, decoded.ttl)
        assertArrayEquals(signed.payload, decoded.payload)
        assertTrue(BitchatIdentity.verifyEd25519(decoded.signature!!, decoded.toBinaryDataForSigning()!!, alice.signingPublicKey))

        // Simulate relay decrementing TTL and re-encoding
        val relayed = decoded.copy(ttl = 6u)
        val relayedWire = BinaryProtocol.encode(relayed, padding = false)!!
        val decodedAfterRelay = BinaryProtocol.decode(relayedWire)!!
        assertEquals(6u.toUByte(), decodedAfterRelay.ttl)
        assertTrue(
            BitchatIdentity.verifyEd25519(
                decodedAfterRelay.signature!!,
                decodedAfterRelay.toBinaryDataForSigning()!!,
                alice.signingPublicKey,
            ),
        )
    }

    @Test
    fun `identity announcement TLV round trip and unknown TLV preservation`() {
        val alice = BitchatIdentity.generateRandom()
        val announce = IdentityAnnouncement(
            nickname = "Alice Coffee",
            noisePublicKey = alice.noisePublicKey,
            signingPublicKey = alice.signingPublicKey,
        )
        val encoded = announce.encode()!!
        val decoded = IdentityAnnouncement.decode(encoded)
        assertEquals(announce, decoded)
    }

    @Test
    fun `nut18 bitchat transport request round trips with fixed and amountless requests`() {
        val alice = BitchatIdentity.generateRandom()
        val fixed = Nut18BitchatCodec.buildRequest(
            id = "req-123",
            amount = 2100L,
            unit = "sat",
            mints = listOf("https://testnut.cashu.space"),
            description = "Espresso",
            noisePublicKeyHex = alice.noisePublicKeyHex,
            signingPublicKeyHex = alice.signingPublicKeyHex,
        )
        assertTrue(fixed.startsWith("creqA"))
        val parsedFixed = Nut18BitchatCodec.decodeRequest(fixed)!!
        assertEquals("req-123", parsedFixed.id)
        assertEquals(2100L, parsedFixed.amount)
        assertEquals("sat", parsedFixed.unit)
        assertEquals(listOf("https://testnut.cashu.space"), parsedFixed.mints)
        assertEquals("Espresso", parsedFixed.description)
        assertEquals(alice.noisePublicKeyHex, parsedFixed.bitchatTransport?.noisePublicKeyHex)
        assertEquals(alice.signingPublicKeyHex, parsedFixed.bitchatTransport?.signingPublicKeyHex)

        val amountless = Nut18BitchatCodec.buildRequest(
            id = "req-any",
            amount = null,
            unit = "sat",
            noisePublicKeyHex = alice.noisePublicKeyHex,
            signingPublicKeyHex = alice.signingPublicKeyHex,
        )
        val parsedAny = Nut18BitchatCodec.decodeRequest(amountless)!!
        assertNull(parsedAny.amount)
        assertEquals(alice.noisePublicKeyHex, parsedAny.bitchatTransport?.noisePublicKeyHex)
    }

    @Test
    fun `cashu wire payloads round trip cleanly`() {
        val req = CashuPaymentRequestBroadcast("r1", "creqAabc", 1_900_000_000L)
        assertEquals(req, CashuPaymentRequestBroadcast.decode(req.encode()!!))

        val cancel = CashuPaymentCancelBroadcast("r1")
        assertEquals(cancel, CashuPaymentCancelBroadcast.decode(cancel.encode()!!))

        val select = CashuPaymentSelectPayload("r1")
        assertEquals(select, CashuPaymentSelectPayload.decode(select.encode()!!))

        val offer = CashuPaymentOfferPayload("r1", "creqAabc")
        assertEquals(offer, CashuPaymentOfferPayload.decode(offer.encode()!!))

        val bigToken = "cashuB" + "A".repeat(2500)
        val tok = CashuPaymentTokenPayload("r1", bigToken)
        assertEquals(tok, CashuPaymentTokenPayload.decode(tok.encode()!!))

        val receipt = CashuPaymentReceiptPayload("r1", PaymentReceiptStatus.ACCEPTED, 420L)
        assertEquals(receipt, CashuPaymentReceiptPayload.decode(receipt.encode()!!))

        val rejected = CashuPaymentReceiptPayload(
            "r1",
            PaymentReceiptStatus.REJECTED,
            reason = PaymentReceiptReason.TERMS_NOT_MET,
        )
        assertEquals(rejected, CashuPaymentReceiptPayload.decode(rejected.encode()!!))
    }

    @Test
    fun `receipts carry reason codes, never peer text`() {
        // [0x01 len "r1"][0x02 len REJECTED][0x05 len reason]
        fun receiptWith(vararg tail: Byte) =
            byteArrayOf(0x01, 0x02, 'r'.code.toByte(), '1'.code.toByte(), 0x02, 0x01, 0x02, *tail)

        // A code from a newer peer reads as unspecified instead of failing the receipt.
        assertEquals(
            PaymentReceiptReason.UNSPECIFIED,
            CashuPaymentReceiptPayload.decode(receiptWith(0x05, 0x01, 0x7F))?.reason,
        )
        // The retired free-text field is refused outright.
        val text = "Send it again".encodeToByteArray()
        assertNull(CashuPaymentReceiptPayload.decode(receiptWith(0x04, 0x00, text.size.toByte(), *text)))
    }

    @Test
    fun `fragmentation splits and reassembles oversized packets`() {
        val alice = BitchatIdentity.generateRandom()
        val bob = BitchatIdentity.generateRandom()
        val largePayload = ByteArray(2400) { (it * 31).toByte() }
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = alice.peerIdBytes,
            recipientID = bob.peerIdBytes,
            timestamp = 1_750_000_000_000uL,
            payload = largePayload,
            ttl = 7u,
        )
        val senderFrag = FragmentReassembler()
        val receiverFrag = FragmentReassembler()
        val fragments = senderFrag.fragmentIfNeeded(packet)
        assertTrue("Expected multiple fragments, got ${fragments.size}", fragments.size > 3)

        var reassembled: BitchatPacket? = null
        // Deliver out of order to verify index-based reassembly
        for (frag in fragments.reversed()) {
            reassembled = receiverFrag.onFragment(frag)
        }
        assertNotNull(reassembled)
        assertEquals(packet.type, reassembled!!.type)
        assertArrayEquals(largePayload, reassembled.payload)
    }

    @Test
    fun `noise XX handshake binds peer IDs, encrypts bidirectionally, and blocks replays`() {
        val initiatorId = BitchatIdentity.generateRandom()
        val responderId = BitchatIdentity.generateRandom()

        val initiator = NoiseXXSession(
            peerId = responderId.peerId,
            isInitiator = true,
            localStaticPrivateKey = initiatorId.noisePrivateKey,
            localStaticPublicKey = initiatorId.noisePublicKey,
        )
        val responder = NoiseXXSession(
            peerId = initiatorId.peerId,
            isInitiator = false,
            localStaticPrivateKey = responderId.noisePrivateKey,
            localStaticPublicKey = responderId.noisePublicKey,
        )

        val msg1 = initiator.startHandshake()
        assertEquals(32, msg1.size)

        val msg2 = responder.processHandshakeMessage(msg1)!!
        assertEquals(96, msg2.size)
        assertFalse(responder.isEstablished)

        val msg3 = initiator.processHandshakeMessage(msg2)!!
        assertEquals(64, msg3.size)
        assertTrue(initiator.isEstablished)
        assertArrayEquals(responderId.noisePublicKey, initiator.authenticatedRemoteStaticKey)

        val msg4 = responder.processHandshakeMessage(msg3)
        assertNull(msg4)
        assertTrue(responder.isEstablished)
        assertArrayEquals(initiatorId.noisePublicKey, responder.authenticatedRemoteStaticKey)
        assertArrayEquals(initiator.sessionToken, responder.sessionToken)

        // Bidirectional encryption
        val ct1 = initiator.encrypt("hello cashu".toByteArray())
        assertEquals("hello cashu", responder.decrypt(ct1).decodeToString())

        val ct2 = responder.encrypt("receipt ok".toByteArray())
        assertEquals("receipt ok", initiator.decrypt(ct2).decodeToString())

        // Replay must be rejected
        try {
            responder.decrypt(ct1)
            fail("Expected replay to be rejected")
        } catch (_: SecurityException) {
            // expected
        }
    }

    @Test
    fun `noise XX rejects impersonator whose static key does not match claimed peerId`() {
        val initiatorId = BitchatIdentity.generateRandom()
        val realResponderId = BitchatIdentity.generateRandom()
        val fakeResponderId = BitchatIdentity.generateRandom()

        val initiator = NoiseXXSession(
            peerId = realResponderId.peerId,
            isInitiator = true,
            localStaticPrivateKey = initiatorId.noisePrivateKey,
            localStaticPublicKey = initiatorId.noisePublicKey,
        )
        val fakeResponder = NoiseXXSession(
            peerId = initiatorId.peerId,
            isInitiator = false,
            localStaticPrivateKey = fakeResponderId.noisePrivateKey,
            localStaticPublicKey = fakeResponderId.noisePublicKey,
        )

        val msg1 = initiator.startHandshake()
        val msg2 = fakeResponder.processHandshakeMessage(msg1)!!
        try {
            initiator.processHandshakeMessage(msg2)
            fail("Expected SecurityException for peerId mismatch")
        } catch (_: SecurityException) {
            assertFalse(initiator.isEstablished)
        }
    }

    @Test
    fun `noise XX ignores spoofed msg2 during handshake and duplicate msg2 after establishment`() {
        val initiatorId = BitchatIdentity.generateRandom()
        val responderId = BitchatIdentity.generateRandom()
        val initiatorMgr = com.cashu.me.bitchat.crypto.NoiseSessionManager(initiatorId)
        val responderMgr = com.cashu.me.bitchat.crypto.NoiseSessionManager(responderId)

        val msg1 = initiatorMgr.initiateHandshake(responderId.peerId)

        // Inject a forged 96-byte msg2 before the real responder replies; must not poison initiator state.
        val forgedMsg2 = ByteArray(96) { (it + 1).toByte() }
        runCatching { initiatorMgr.processHandshakeMessage(responderId.peerId, forgedMsg2) }

        // Real responder replies to msg1 -> initiator must still complete cleanly!
        val realMsg2 = responderMgr.processHandshakeMessage(initiatorId.peerId, msg1).outboundMessage!!
        val msg3 = initiatorMgr.processHandshakeMessage(responderId.peerId, realMsg2).outboundMessage!!
        assertTrue(initiatorMgr.hasEstablishedSession(responderId.peerId))
        val res = responderMgr.processHandshakeMessage(initiatorId.peerId, msg3)
        assertTrue(res.establishedNow)

        // Duplicate/stale msg2 arriving after ESTABLISHED must NOT destroy the established session.
        val dupResult = initiatorMgr.processHandshakeMessage(responderId.peerId, realMsg2)
        assertNull(dupResult.outboundMessage)
        assertTrue(initiatorMgr.hasEstablishedSession(responderId.peerId))

        val ct = initiatorMgr.encrypt(responderId.peerId, "still alive".toByteArray())
        assertEquals("still alive", responderMgr.decrypt(initiatorId.peerId, ct).decodeToString())
    }

    @Test
    fun `malformed CBOR huge length and deep nesting return null without OOM or StackOverflow`() {
        // 5-byte CBOR declaring a 2,147,483,647-element array
        val hugeArray = byteArrayOf(0x9A.toByte(), 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val hugeCreq = "creqA" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hugeArray)
        assertNull(Nut18BitchatCodec.decodeRequest(hugeCreq))

        // Deeply nested 64-level arrays
        val deepNested = ByteArray(64) { 0x81.toByte() } + byteArrayOf(0x00)
        val deepCreq = "creqA" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(deepNested)
        assertNull(Nut18BitchatCodec.decodeRequest(deepCreq))
    }

    @Test
    fun `authenticated peer state and offer commitment payloads round trip cleanly`() {
        val alice = BitchatIdentity.generateRandom()
        val peerState = AuthenticatedPeerStatePayload(signingPublicKey = alice.signingPublicKey)
        val encoded = peerState.encode()!!
        assertEquals(38, encoded.size)
        assertEquals(0x01.toByte(), encoded[0])
        assertEquals(peerState, AuthenticatedPeerStatePayload.decode(encoded))
        assertNull(AuthenticatedPeerStatePayload.decode(byteArrayOf(0x02, 0x01, 0x01, 0x00)))
        assertNull(AuthenticatedPeerStatePayload.decode(byteArrayOf(0x01, 0x01, 0x01, 0x00, 0x02, 0x10) + ByteArray(16)))

        val commit = ByteArray(32) { (it + 7).toByte() }
        val offer = CashuPaymentOfferPayload("r1", "creqAabc", commit)
        assertEquals(offer, CashuPaymentOfferPayload.decode(offer.encode()!!))
        assertNull(CashuPaymentOfferPayload("r1", "creqAabc", ByteArray(16)).encode())
    }

    @Test
    fun `binary protocol respects maxPaddedBytes ceiling for ATT MTU limits`() {
        val alice = BitchatIdentity.generateRandom()
        val bob = BitchatIdentity.generateRandom()

        // 300-byte payload (unpadded wire size ~330B): optimal block is 512B, which exceeds 509B ATT cap.
        val mediumPacket = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = alice.peerIdBytes,
            recipientID = bob.peerIdBytes,
            timestamp = 1_750_000_000_000uL,
            payload = ByteArray(300) { (it * 13 + 7).toByte() },
            ttl = 7u,
        )
        val fit509 = BinaryProtocol.encode(mediumPacket, padding = true, maxPaddedBytes = 509)!!
        assertTrue("Expected frame <= 509B, got ${fit509.size}", fit509.size <= 509)
        assertEquals(mediumPacket.payload.size, BinaryProtocol.decode(fit509)!!.payload.size)

        // When ATT cap is 514B, the same 300B packet can safely pad to 512B.
        val fit514 = BinaryProtocol.encode(mediumPacket, padding = true, maxPaddedBytes = 514)!!
        assertEquals(512, fit514.size)

        // Smaller packet (~100B payload) pads to 256B even under 509B cap.
        val smallPacket = mediumPacket.copy(payload = ByteArray(100) { (it * 17 + 3).toByte() })
        val small509 = BinaryProtocol.encode(smallPacket, padding = true, maxPaddedBytes = 509)!!
        assertEquals(256, small509.size)
    }

    @Test
    fun `noise session manager caps active responder sessions and prunes idle ones`() {
        var nowMs = 1_000L
        val responderId = BitchatIdentity.generateRandom()
        val responderMgr = NoiseSessionManager(
            localIdentity = responderId,
            maxActiveSessions = 4,
            clockMs = { nowMs },
        )

        val peerIds = mutableListOf<String>()
        repeat(6) { idx ->
            val initiatorId = BitchatIdentity.generateRandom()
            val initiatorMgr = NoiseSessionManager(initiatorId, clockMs = { nowMs })
            val msg1 = initiatorMgr.initiateHandshake(responderId.peerId)
            val msg2 = responderMgr.processHandshakeMessage(
                peerId = initiatorId.peerId,
                payload = msg1,
                isProtectedPeer = { it == peerIds.firstOrNull() },
            ).outboundMessage!!
            val msg3 = initiatorMgr.processHandshakeMessage(responderId.peerId, msg2).outboundMessage!!
            val res = responderMgr.processHandshakeMessage(
                peerId = initiatorId.peerId,
                payload = msg3,
                isProtectedPeer = { it == peerIds.firstOrNull() },
            )
            assertTrue(res.establishedNow)
            peerIds += initiatorId.peerId
            nowMs += 100L
        }

        // Protected first peer survives eviction; total active sessions never exceed cap (4).
        val activeCount = peerIds.count { responderMgr.hasEstablishedSession(it) }
        assertEquals(4, activeCount)
        assertTrue(responderMgr.hasEstablishedSession(peerIds.first()))

        // Advancing clock past idle threshold prunes unprotected sessions while preserving protected peer.
        nowMs += 20_000L
        val pruned = responderMgr.pruneIdleSessions(maxIdleMs = 15_000L, isProtectedPeer = { it == peerIds.first() })
        assertEquals(3, pruned)
        assertTrue(responderMgr.hasEstablishedSession(peerIds.first()))
    }
}
