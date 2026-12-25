package com.cashu.me.wallet

import com.cashu.me.wallet.WalletAreaFixture.Companion.MintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.OtherMintUrl
import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MintRegistryTest {
    @Test
    fun `removing the active mint makes another one active and stays removed`() = withArea {
        hold(OtherMintUrl, 100)
        mints.setActiveMint(state.mints.first())

        mints.removeMint(state.mints.first())

        assertEquals(listOf(OtherMintUrl), state.mints.map { it.url })
        assertEquals(OtherMintUrl, state.activeMint?.url)
        assertTrue(walletStore.isMintRemoved(MintUrl))
        assertEquals(1, mintBackups)

        // A receipt the wallet finds again does not bring it back by itself.
        mints.trackReceivedMintLocally(MintUrl, "sat")
        assertEquals(listOf(OtherMintUrl), walletStore.loadMints().map { it.url })
    }

    @Test
    fun `a mint that cannot forget its wallets stays in the list`() = withArea {
        gateway.removeWalletFailure = IllegalStateException("A send is still open.")

        assertTrue(runCatching { mints.removeMint(state.mints.first()) }.isFailure)

        assertEquals(listOf(MintUrl), state.mints.map { it.url })
        assertFalse(walletStore.isMintRemoved(MintUrl))
        assertEquals(0, mintBackups)
    }

    @Test
    fun `a mint a payment came from keeps its balance and units when its details arrive`() = withArea {
        mints.trackReceivedMintLocally(OtherMintUrl, "usd")
        assertEquals("Unknown Mint", state.mints.last().name)
        gateway.setBalance(OtherMintUrl, 21)
        gateway.beforeMintInfo = {
            // A payment arrives while the mint is being asked.
            mints.trackReceivedMintLocally(OtherMintUrl, "sat")
            ledger.refreshBalance()
        }

        assertEquals(OtherMintUrl, mints.ensureMintTracked(OtherMintUrl))

        val mint = state.mints.last()
        assertEquals("Test Mint", mint.name)
        assertEquals(21L, mint.balance)
        assertEquals(setOf("usd", "sat"), mint.units.toSet())
        assertEquals(state.mints, walletStore.loadMints())
    }

    @Test
    fun `a mint that does not answer is tracked under its host`() = withArea {
        gateway.metadataFailure = IllegalStateException("offline")

        mints.ensureMintTracked(OtherMintUrl)

        assertEquals("second.test", state.mints.last().name)
        assertTrue(mints.isMintKnown("$OtherMintUrl/"))
    }

    @Test
    fun `restoring from a mint shows what came back`() = withArea {
        gateway.setBalance(OtherMintUrl, 77)

        val result = mints.restoreFromMint(OtherMintUrl)

        assertEquals(77L, result.unspent)
        assertEquals(577L, state.balance)
    }
}
