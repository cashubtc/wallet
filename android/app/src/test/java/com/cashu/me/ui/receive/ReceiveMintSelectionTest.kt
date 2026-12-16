package com.cashu.me.ui.receive

import com.cashu.me.Models.MintInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiveMintSelectionTest {
    private val alpha = MintInfo(url = "https://alpha.example", name = "Alpha")
    private val beta = MintInfo(url = "https://beta.example", name = "Beta")

    @Test
    fun opensOnTheDefaultMint() {
        assertEquals(beta, receiveMintSelection(listOf(alpha, beta), pickedMintUrl = null, defaultMint = beta))
    }

    @Test
    fun aPickOverridesTheDefaultForThisReceive() {
        assertEquals(alpha, receiveMintSelection(listOf(alpha, beta), pickedMintUrl = alpha.url, defaultMint = beta))
    }

    @Test
    fun aRemovedPickFallsBackToTheDefault() {
        assertEquals(beta, receiveMintSelection(listOf(beta), pickedMintUrl = alpha.url, defaultMint = beta))
    }

    @Test
    fun noDefaultFallsBackToTheFirstMint() {
        assertEquals(alpha, receiveMintSelection(listOf(alpha, beta), pickedMintUrl = null, defaultMint = null))
    }

    @Test
    fun noMintsMeansNoSelection() {
        assertNull(receiveMintSelection(emptyList(), pickedMintUrl = "https://alpha.example", defaultMint = null))
    }

    @Test
    fun usesTheLatestRecordForThePickedMint() {
        val refreshed = alpha.copy(balance = 42)
        assertEquals(42L, receiveMintSelection(listOf(refreshed, beta), alpha.url, beta)?.balance)
    }
}
