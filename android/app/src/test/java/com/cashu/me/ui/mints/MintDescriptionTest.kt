package com.cashu.me.ui.mints

import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintSoftware
import com.cashu.me.Models.NutSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the mint page quotes of a mint's own words, and when it waits for them. */
class MintDescriptionTest {
    private fun mint(short: String? = null, long: String? = null) =
        MintInfo(url = "https://mint.example", description = short, descriptionLong = long)

    @Test
    fun theShortDescriptionLeadsAndTheLongOneIsReadOn() {
        assertEquals(
            MintDescription("A mint for tests.", more = "Run by volunteers."),
            mintDescription(mint("A mint for tests.", "Run by volunteers.")),
        )
    }

    @Test
    fun eitherOneAloneIsTheQuote() {
        assertEquals(MintDescription("Run by volunteers."), mintDescription(mint(long = "Run by volunteers.")))
        assertEquals(MintDescription("Run by volunteers."), mintDescription(mint(" ", " Run by volunteers.\n")))
        assertNull(mintDescription(mint()))
        assertNull(mintDescription(mint("", "  ")))
    }

    @Test
    fun aDescriptionGivenTwiceIsSaidOnce() {
        assertEquals(MintDescription("A mint."), mintDescription(mint("A mint.", "A mint. ")))
    }

    @Test
    fun aMintThatOnceAnsweredHasASavedReport() {
        assertFalse(mint().hasSavedReport)
        assertTrue(mint().copy(software = MintSoftware("nutshell", "0.16.5")).hasSavedReport)
        assertTrue(mint().copy(nutSupport = NutSupport(p2pk = true)).hasSavedReport)
    }

    @Test
    fun theConnectionOpensTheLineAsAWord() {
        assertEquals(
            listOf("Checking…", "Checking…", "Online.", "Offline."),
            MintConnectionState.entries.map { it.words },
        )
        assertEquals(listOf(true, true, false, false), MintConnectionState.entries.map { it.isPending })
    }
}
