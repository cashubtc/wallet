package com.cashu.me.ui.components

import com.cashu.me.Models.MintInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MintPickerSameNameTest {
    @Test
    fun mintsWithTheirOwnNamesShowNoAddress() {
        val mints = listOf(
            MintInfo(url = "https://mint.alpha.com", name = "Alpha"),
            MintInfo(url = "https://mint.beta.com", name = "Beta"),
        )
        assertTrue(sameNameAddresses(mints).isEmpty())
    }

    @Test
    fun sameNamedMintsShowTheirHosts() {
        val mints = listOf(
            MintInfo(url = "https://mint.alpha.com", name = "Cashu Mint"),
            MintInfo(url = "https://mint.beta.com/", name = "cashu mint "),
            MintInfo(url = "https://mint.gamma.com", name = "Gamma"),
        )
        assertEquals(
            mapOf(
                "https://mint.alpha.com" to "mint.alpha.com",
                "https://mint.beta.com/" to "mint.beta.com",
            ),
            sameNameAddresses(mints),
        )
    }

    @Test
    fun sameNamedMintsOnOneHostShowTheirPaths() {
        val mints = listOf(
            MintInfo(url = "https://mints.example.com/usd", name = "Example"),
            MintInfo(url = "https://mints.example.com/eur", name = "Example"),
        )
        assertEquals(
            mapOf(
                "https://mints.example.com/usd" to "mints.example.com/usd",
                "https://mints.example.com/eur" to "mints.example.com/eur",
            ),
            sameNameAddresses(mints),
        )
    }
}
