package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatDefaultNames
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BitchatHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

class BitchatDefaultNamesTest {

    @Test
    fun `word lists hold 64 distinct title-case words each`() {
        listOf(BitchatDefaultNames.ADJECTIVES, BitchatDefaultNames.NOUNS).forEach { words ->
            assertEquals(64, words.size)
            assertEquals(64, words.toSet().size)
            words.forEach { word ->
                assertTrue("'$word' must be one plain word", word.matches(Regex("^[A-Z][a-z]+$")))
            }
        }
    }

    @Test
    fun `the first two digest bytes pick the words`() {
        // A fixed key, so this test pins the derivation iOS must reproduce.
        val key = ByteArray(32) { it.toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val expected = BitchatDefaultNames.ADJECTIVES[digest[0].toInt() and 0x3F] + " " +
            BitchatDefaultNames.NOUNS[digest[1].toInt() and 0x3F]
        assertEquals(expected, BitchatDefaultNames.forNoiseKey(key))
        assertEquals(expected, BitchatDefaultNames.forNoiseKeyHex(BitchatHex.encode(key)))
    }

    @Test
    fun `a key keeps its name across launches and the peer id gives the same name`() {
        repeat(50) {
            val identity = BitchatIdentity.generateRandom()
            val again = BitchatDefaultNames.forNoiseKey(identity.noisePublicKey.copyOf())
            assertEquals(identity.defaultNickname, again)
            assertEquals(identity.defaultNickname, BitchatIdentity.defaultNicknameForPeerId(identity.peerId))
            assertEquals(identity.defaultNickname, BitchatDefaultNames.forPeerId(identity.peerId.uppercase()))
        }
    }

    @Test
    fun `names are never blank, even for a malformed peer id`() {
        listOf("", "z", "zz", "not hex at all", "abc").forEach { peerId ->
            val name = BitchatDefaultNames.forPeerId(peerId)
            assertTrue(name.isNotBlank())
            assertEquals(2, name.split(' ').size)
            assertEquals(name, BitchatDefaultNames.forPeerId(peerId))
        }
        assertNull(BitchatDefaultNames.forNoiseKeyHex("abcd"))
        assertNull(BitchatDefaultNames.forNoiseKeyHex("not hex"))
    }

    @Test
    fun `names spread across both lists`() {
        val random = Random(7)
        val names = List(8_192) { BitchatDefaultNames.forNoiseKey(random.nextBytes(32)) }
        val adjectives = names.map { it.substringBefore(' ') }.groupingBy { it }.eachCount()
        val nouns = names.map { it.substringAfter(' ') }.groupingBy { it }.eachCount()
        // Every word turns up, and none is wildly over-represented (expected 128 each).
        assertEquals(64, adjectives.size)
        assertEquals(64, nouns.size)
        assertTrue(adjectives.values.all { it in 60..220 })
        assertTrue(nouns.values.all { it in 60..220 })
        // Thousands of combinations, not a handful.
        assertTrue(names.toSet().size > 3_000)
        assertFalse(names.any { it.isBlank() })
    }
}
