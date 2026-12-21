package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.crypto.NearbyEmojiCode
import com.cashu.me.bitchat.crypto.NoiseXXSession
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.protocol.CashuPaymentVerifyPayload
import com.cashu.me.bitchat.protocol.NoisePayload
import com.cashu.me.bitchat.protocol.NoisePayloadType
import com.cashu.me.bitchat.protocol.PaymentVerifyStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The emoji check's contract pieces (docs/product/nearby-pairing.md): the code and the wire. */
class NearbyPairingProtocolTest {

    @Test
    fun `emoji code matches the cross-platform vectors`() {
        val counting = ByteArray(32) { it.toByte() }
        assertEquals(listOf(0x90, 0x44, 0x7c, 0x70), NearbyEmojiCode.indexesFor(counting))
        assertEquals(
            listOf("🎾" to "Tennis", "🍍" to "Pineapple", "⛄" to "Snowman", "🍺" to "Beer"),
            NearbyEmojiCode.emojisFor(counting).map { it.glyph to it.label },
        )

        val ones = ByteArray(32) { 0xFF.toByte() }
        assertEquals(listOf(0x14, 0x97, 0x67, 0x00), NearbyEmojiCode.indexesFor(ones))
        assertEquals(
            listOf("🦉" to "Owl", "🎿" to "Ski", "🍪" to "Cookie", "🐶" to "Dog"),
            NearbyEmojiCode.emojisFor(ones).map { it.glyph to it.label },
        )
    }

    @Test
    fun `emoji list has 256 distinct glyphs and 256 distinct labels`() {
        val list = NearbyEmojiCode.EMOJIS
        assertEquals(256, list.size)
        assertEquals(256, list.map { it.glyph }.toSet().size)
        assertEquals(256, list.map { it.label.lowercase() }.toSet().size)
        // One code point each, so no variation selector or joiner is needed to draw it.
        list.forEach { emoji -> assertEquals(emoji.label, 1, emoji.glyph.codePointCount(0, emoji.glyph.length)) }
    }

    @Test
    fun `both ends of a Noise session derive the same emojis`() {
        val alice = BitchatIdentity.generateRandom()
        val bob = BitchatIdentity.generateRandom()
        val initiator = NoiseXXSession(bob.peerId, true, alice.noisePrivateKey, alice.noisePublicKey)
        val responder = NoiseXXSession(alice.peerId, false, bob.noisePrivateKey, bob.noisePublicKey)
        val msg1 = initiator.startHandshake()
        val msg2 = responder.processHandshakeMessage(msg1)!!
        val msg3 = initiator.processHandshakeMessage(msg2)!!
        responder.processHandshakeMessage(msg3)

        val initiatorHash = initiator.sessionToken!!
        val responderHash = responder.sessionToken!!
        assertArrayEquals(initiatorHash, responderHash)
        assertEquals(NearbyEmojiCode.indexesFor(initiatorHash), NearbyEmojiCode.indexesFor(responderHash))
    }

    @Test
    fun `commit-reveal emoji code matches cross-platform vectors`() {
        val counting = ByteArray(32) { it.toByte() }
        val payerNonce = ByteArray(32) { 0x11 }
        val receiverNonce = ByteArray(32) { 0x22 }
        val commit = NearbyEmojiCode.commitment(counting, "req-1", receiverNonce)
        assertEquals(
            "0b995219fa519c8447d58ae5c2f03eeb96983c190a32758b72c2b135765af30a",
            BitchatHex.encode(commit),
        )
        assertTrue(NearbyEmojiCode.verifyCommitment(commit, counting, "req-1", receiverNonce))
        assertFalse(NearbyEmojiCode.verifyCommitment(commit, counting, "req-2", receiverNonce))
        assertFalse(NearbyEmojiCode.verifyCommitment(commit, counting, "req-1", ByteArray(32) { 0x23 }))

        assertEquals(
            listOf(0xa0, 0xc4, 0x0f, 0x87),
            NearbyEmojiCode.indexesFor(counting, "req-1", payerNonce, receiverNonce),
        )
        assertEquals(
            listOf("🎺" to "Trumpet", "📮" to "Mailbox", "🐔" to "Chicken", "🌋" to "Volcano"),
            NearbyEmojiCode.emojisFor(counting, "req-1", payerNonce, receiverNonce).map { it.glyph to it.label },
        )
    }

    @Test
    fun `verify payload round trips every status`() {
        val nonce = ByteArray(32) { (it + 1).toByte() }
        val samples = listOf(
            CashuPaymentVerifyPayload("req-1", PaymentVerifyStatus.STARTED),
            CashuPaymentVerifyPayload("req-1", PaymentVerifyStatus.STARTED, nonce),
            CashuPaymentVerifyPayload("req-1", PaymentVerifyStatus.MATCHED),
            CashuPaymentVerifyPayload("req-1", PaymentVerifyStatus.STOPPED),
            CashuPaymentVerifyPayload("req-1", PaymentVerifyStatus.REVEAL, nonce),
        )
        samples.forEach { payload ->
            val wire = payload.encode()!!
            assertEquals(listOf<Byte>(0x01, 5), wire.take(2))
            assertEquals(payload, CashuPaymentVerifyPayload.decode(wire))
        }
        assertEquals(0x01.toByte(), PaymentVerifyStatus.STARTED.code)
        assertEquals(0x02.toByte(), PaymentVerifyStatus.MATCHED.code)
        assertEquals(0x03.toByte(), PaymentVerifyStatus.STOPPED.code)
        assertEquals(0x04.toByte(), PaymentVerifyStatus.REVEAL.code)

        val envelope = NoisePayload(NoisePayloadType.CASHU_PAYMENT_VERIFY, CashuPaymentVerifyPayload("r", PaymentVerifyStatus.MATCHED).encode()!!)
        val raw = envelope.encode()
        assertEquals(0x34.toByte(), raw[0])
        assertEquals(envelope, NoisePayload.decode(raw))
    }

    @Test
    fun `verify payload rejects unknown statuses, unknown TLVs, invalid nonces and missing fields`() {
        fun verifyWith(vararg tail: Byte) = byteArrayOf(0x01, 0x02, 'r'.code.toByte(), '1'.code.toByte(), *tail)

        val validNonce = ByteArray(32) { 0x33 }
        assertNotNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x03)))
        assertNotNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x04, 0x03, 32, *validNonce)))
        // REVEAL without a 32-byte nonce is rejected.
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x04)))
        assertNull(CashuPaymentVerifyPayload("r1", PaymentVerifyStatus.REVEAL, null).encode())
        // Nonce is rejected on MATCHED and STOPPED, and wrong nonce lengths are rejected.
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x02, 0x03, 32, *validNonce)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x03, 0x03, 32, *validNonce)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x01, 0x03, 16, *ByteArray(16))))
        // A status this build doesn't know is not read as one it does.
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x00)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x05)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x7F)))
        // Status must be exactly one byte.
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x02, 0x01, 0x01)))
        // No text, or anything else, rides along.
        val text = "match".encodeToByteArray()
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x02, 0x03, text.size.toByte(), *text)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01, 0x02, 0x04, text.size.toByte(), *text)))
        // Both fields are required, and truncation is refused.
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith()))
        assertNull(CashuPaymentVerifyPayload.decode(byteArrayOf(0x02, 0x01, 0x01)))
        assertNull(CashuPaymentVerifyPayload.decode(verifyWith(0x02, 0x01)))
        assertNull(CashuPaymentVerifyPayload("", PaymentVerifyStatus.STARTED).encode())
    }
}
