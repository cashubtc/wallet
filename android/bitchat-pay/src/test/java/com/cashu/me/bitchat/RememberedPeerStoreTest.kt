package com.cashu.me.bitchat

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.store.InMemoryRememberedPeerPersistence
import com.cashu.me.bitchat.store.PeerTrustState
import com.cashu.me.bitchat.store.RememberedPeerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
