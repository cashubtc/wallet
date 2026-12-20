package com.cashu.me.bitchat.crypto

import com.cashu.me.bitchat.protocol.BitchatHex
import java.security.MessageDigest

/**
 * The name a phone goes by nearby until its owner picks one: two plain words,
 * an adjective and an animal or a thing from nature ("Quiet Otter").
 *
 * Derivation (must match on every platform, so the same key gets the same name
 * on iOS and Android):
 *
 * 1. `digest = SHA-256(noiseStaticPublicKey)` over the 32 raw key bytes.
 * 2. `adjective = ADJECTIVES[digest[0] & 0x3F]`
 * 3. `noun = NOUNS[digest[1] & 0x3F]`
 * 4. The name is `"$adjective $noun"`, both words in title case.
 *
 * The first eight digest bytes are also the Bitchat peer ID, so a name can be
 * derived from a peer ID's first four hex characters without the key
 * ([forPeerId]); both routes give the same name.
 *
 * The lists are part of the contract: 64 entries each, order fixed. Append
 * nothing and reorder nothing without changing every platform at once.
 */
object BitchatDefaultNames {

    /** 64 neutral, easy-to-say adjectives. Index = `digest[0] & 0x3F`. */
    val ADJECTIVES: List<String> = listOf(
        "Amber", "Bold", "Brave", "Bright", "Calm", "Clever", "Cosmic", "Cozy",
        "Crisp", "Curious", "Daring", "Dapper", "Eager", "Early", "Fair", "Fancy",
        "Fresh", "Friendly", "Gentle", "Glad", "Golden", "Grand", "Happy", "Hardy",
        "Honest", "Humble", "Jolly", "Keen", "Kind", "Lively", "Lucky", "Merry",
        "Mellow", "Mighty", "Misty", "Modest", "Neat", "Nimble", "Noble", "Patient",
        "Polite", "Proud", "Quick", "Quiet", "Rapid", "Ready", "Rustic", "Shiny",
        "Silver", "Smart", "Snowy", "Steady", "Sunny", "Swift", "Tidy", "Tiny",
        "Velvet", "Warm", "Wise", "Witty", "Zesty", "Breezy", "Cheerful", "Sleepy",
    )

    /** 64 animals and things from nature. Index = `digest[1] & 0x3F`. */
    val NOUNS: List<String> = listOf(
        "Otter", "Badger", "Beaver", "Bison", "Crane", "Dolphin", "Eagle", "Falcon",
        "Finch", "Fox", "Gecko", "Heron", "Koala", "Lark", "Lemur", "Lion",
        "Llama", "Lynx", "Marten", "Moose", "Newt", "Owl", "Panda", "Parrot",
        "Pelican", "Penguin", "Puffin", "Quail", "Rabbit", "Raven", "Robin", "Salmon",
        "Seal", "Sparrow", "Swan", "Tiger", "Toucan", "Turtle", "Walrus", "Whale",
        "Wombat", "Wren", "Yak", "Zebra", "Acorn", "Aspen", "Birch", "Brook",
        "Cedar", "Clover", "Comet", "Coral", "Fern", "Harbor", "Maple", "Meadow",
        "Pebble", "River", "Willow", "Canyon", "Lagoon", "Glacier", "Orchid", "Hedgehog",
    )

    private const val INDEX_MASK = 0x3F

    /** The default name for a 32-byte Noise static public key. */
    fun forNoiseKey(noiseStaticPublicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(noiseStaticPublicKey)
        return nameFor(digest[0], digest[1])
    }

    /** [forNoiseKey] for a hex-encoded key; null when it isn't 32 bytes of hex. */
    fun forNoiseKeyHex(noiseStaticPublicKeyHex: String): String? =
        BitchatHex.decode(noiseStaticPublicKeyHex.trim())
            ?.takeIf { it.size == 32 }
            ?.let(::forNoiseKey)

    /**
     * The same name from a peer ID (`hex(SHA-256(key)[0..<8])`). A peer ID too
     * short or not hex still gets a stable name, from a hash of its text, so
     * the result is never blank.
     */
    fun forPeerId(peerId: String): String {
        val bytes = BitchatHex.decode(peerId.trim().take(4))
        if (bytes != null && bytes.size == 2) return nameFor(bytes[0], bytes[1])
        val digest = MessageDigest.getInstance("SHA-256").digest(peerId.toByteArray(Charsets.UTF_8))
        return nameFor(digest[0], digest[1])
    }

    private fun nameFor(first: Byte, second: Byte): String =
        "${ADJECTIVES[first.toInt() and INDEX_MASK]} ${NOUNS[second.toInt() and INDEX_MASK]}"
}
