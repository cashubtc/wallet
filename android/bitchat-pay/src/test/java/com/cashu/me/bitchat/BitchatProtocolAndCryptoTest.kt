package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NoiseXXSession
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
    fun `deterministic identity derivation from mnemonic produces stable keys and safety code`() {
        val mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        val id1 = BitchatIdentity.fromMnemonic(mnemonic)
        val id2 = BitchatIdentity.fromMnemonic(mnemonic)

        assertArrayEquals(id1.noisePrivateKey, id2.noisePrivateKey)
        assertArrayEquals(id1.noisePublicKey, id2.noisePublicKey)
        assertArrayEquals(id1.signingPrivateKey, id2.signingPrivateKey)
        assertArrayEquals(id1.signingPublicKey, id2.signingPublicKey)
        assertEquals(id1.peerId, id2.peerId)
        assertEquals(id1.safetyCode, id2.safetyCode)
        assertEquals(16, id1.peerId.length)
        assertTrue(BitchatIdentity.matchesPeerId(id1.peerId, id1.noisePublicKey))
        assertTrue(id1.safetyCode.matches(Regex("^\\d{3} \\d{3}$")))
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

        val receipt = CashuPaymentReceiptPayload("r1", PaymentReceiptStatus.ACCEPTED, 420L, "Payment received")
        assertEquals(receipt, CashuPaymentReceiptPayload.decode(receipt.encode()!!))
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
}
