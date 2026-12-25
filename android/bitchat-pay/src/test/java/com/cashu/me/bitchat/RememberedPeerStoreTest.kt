package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatDefaultNames
import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BitchatHex
import com.cashu.me.bitchat.store.InMemoryRememberedPeerPersistence
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedPeerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RememberedPeerStoreTest {

    @Test
    fun `recognizes remembered receiver, detects nickname impersonation, and persists across reload`() {
        val persistence = InMemoryRememberedPeerPersistence()
        val alice = BitchatIdentity.generateRandom()
        val impostor = BitchatIdentity.generateRandom()
        val bob = BitchatIdentity.generateRandom()

        val store1 = RememberedPeerStore(persistence)
        assertEquals(PeerTrustState.New, store1.evaluateTrust(alice.noisePublicKeyHex, "Alice"))

        store1.remember(
            noisePublicKeyHex = alice.noisePublicKeyHex,
            signingPublicKeyHex = alice.signingPublicKeyHex,
            label = "Alice (Cafe)",
            lastSeenNickname = "Alice",
            markPaidNow = true,
        )

        // Reload from persistence
        val store2 = RememberedPeerStore(persistence)
        val remembered = store2.evaluateTrust(alice.noisePublicKeyHex, "Alice")
        assertTrue(remembered is PeerTrustState.Remembered)
        assertEquals("Alice (Cafe)", (remembered as PeerTrustState.Remembered).peer.savedLabel)

        // Different key advertising Alice's nickname or saved label triggers impersonation warning
        val imp1 = store2.evaluateTrust(impostor.noisePublicKeyHex, "Alice")
        assertTrue(imp1 is PeerTrustState.PossibleImpersonation)
        assertEquals("Alice (Cafe)", (imp1 as PeerTrustState.PossibleImpersonation).conflictingLabel)

        val imp2 = store2.evaluateTrust(impostor.noisePublicKeyHex, "alice (cafe)")
        assertTrue(imp2 is PeerTrustState.PossibleImpersonation)

        // Distinct unrelated peer with non-colliding nickname stays New
        assertEquals(PeerTrustState.New, store2.evaluateTrust(bob.noisePublicKeyHex, "Bob"))

        // Forgetting clears trust & collision
        store2.forget(alice.noisePublicKeyHex)
        assertEquals(PeerTrustState.New, store2.evaluateTrust(alice.noisePublicKeyHex, "Alice"))
        assertEquals(PeerTrustState.New, store2.evaluateTrust(impostor.noisePublicKeyHex, "Alice"))
    }

    @Test
    fun `any other key using a saved default name is flagged`() {
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val alice = BitchatIdentity.generateRandom()
        store.remember(
            noisePublicKeyHex = alice.noisePublicKeyHex,
            signingPublicKeyHex = alice.signingPublicKeyHex,
            label = alice.defaultNickname,
            lastSeenNickname = alice.defaultNickname,
        )

        // Another key advertising Alice's generated name is claiming her identity.
        val impostor = BitchatIdentity.generateRandom()
        val copied = store.evaluateTrust(impostor.noisePublicKeyHex, alice.defaultNickname)
        assertTrue(copied is PeerTrustState.PossibleImpersonation)

        // So is a key whose own default happens to be the same two words:
        // such a key is cheap to find, as this search shows.
        val random = Random(11)
        val twin = generateSequence { BitchatHex.encode(random.nextBytes(32)) }
            .first { key ->
                key != alice.noisePublicKeyHex &&
                    BitchatDefaultNames.forNoiseKeyHex(key) == alice.defaultNickname
            }
        assertTrue(store.evaluateTrust(twin, alice.defaultNickname) is PeerTrustState.PossibleImpersonation)
    }

    @Test
    fun `confirming a new key that uses a saved name forgets the namesakes only`() {
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val old = BitchatIdentity.generateRandom()
        val renamed = BitchatIdentity.generateRandom()
        val other = BitchatIdentity.generateRandom()
        val newKey = BitchatIdentity.generateRandom()
        store.remember(old.noisePublicKeyHex, old.signingPublicKeyHex, label = "Coffee Cart", lastSeenNickname = "Coffee Cart")
        // Saved under another label, but last seen with the same name.
        store.remember(renamed.noisePublicKeyHex, renamed.signingPublicKeyHex, label = "Ana", lastSeenNickname = "coffee cart")
        store.remember(other.noisePublicKeyHex, other.signingPublicKeyHex, label = "Bakery", lastSeenNickname = "Bakery")

        assertTrue(store.evaluateTrust(newKey.noisePublicKeyHex, "Coffee Cart") is PeerTrustState.PossibleImpersonation)
        store.remember(newKey.noisePublicKeyHex, newKey.signingPublicKeyHex, label = "Coffee Cart", lastSeenNickname = "Coffee Cart")
        assertEquals(2, store.forgetNamesakes(" Coffee Cart ", keepNoisePublicKeyHex = newKey.noisePublicKeyHex.uppercase()))

        assertEquals(
            setOf(newKey.noisePublicKeyHex, other.noisePublicKeyHex),
            store.peers.value.map { it.noisePublicKeyHex }.toSet(),
        )
        assertTrue(store.evaluateTrust(newKey.noisePublicKeyHex, "Coffee Cart") is PeerTrustState.Remembered)
        assertEquals(0, store.forgetNamesakes("Coffee Cart", keepNoisePublicKeyHex = newKey.noisePublicKeyHex))
        assertEquals(0, store.forgetNamesakes("  ", keepNoisePublicKeyHex = newKey.noisePublicKeyHex))
    }

    @Test
    fun `evaluateTrust checks signingPublicKeyHex for remembered noise keys`() {
        val store = RememberedPeerStore(InMemoryRememberedPeerPersistence())
        val alice = BitchatIdentity.generateRandom()
        val other = BitchatIdentity.generateRandom()
        store.remember(
            noisePublicKeyHex = alice.noisePublicKeyHex,
            signingPublicKeyHex = alice.signingPublicKeyHex,
            label = "Alice Cafe",
            lastSeenNickname = "Alice",
        )

        val matched = store.evaluateTrust(
            noisePublicKeyHex = alice.noisePublicKeyHex,
            advertisedNickname = "Alice",
            signingPublicKeyHex = alice.signingPublicKeyHex,
        )
        assertTrue(matched is PeerTrustState.Remembered)

        val mismatched = store.evaluateTrust(
            noisePublicKeyHex = alice.noisePublicKeyHex,
            advertisedNickname = "Alice",
            signingPublicKeyHex = other.signingPublicKeyHex,
        )
        assertEquals(PeerTrustState.PossibleImpersonation("Alice Cafe"), mismatched)
    }
}
