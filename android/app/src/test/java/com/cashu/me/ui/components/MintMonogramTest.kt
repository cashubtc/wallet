package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A mint's fallback avatar shows the first character of its name. Names come
// from the mint and can open with an emoji, an accent built from two code
// points, or spaces; the avatar must show a whole character, never half of one.
class MintMonogramTest {
    @Test
    fun takesAWholeEmojiNotHalfOfIt() {
        assertEquals("🥜", mintMonogram("🥜 Nutshell Mint"))
        assertEquals("👩🏽‍💻", mintMonogram("👩🏽‍💻 Priya's Mint"))
        assertEquals("🇸🇪", mintMonogram("🇸🇪 Stockholm Mint"))
        assertEquals("❤️", mintMonogram("❤️ Mint"))
    }

    @Test
    fun keepsACombiningAccentWithItsLetter() {
        assertEquals("O\u0301", mintMonogram("o\u0301lafur"))
        assertEquals("Ó", mintMonogram("Ólafur's Mint"))
    }

    @Test
    fun upperCasesAndSkipsLeadingSpaces() {
        assertEquals("D", mintMonogram("  dana's mint"))
    }

    @Test
    fun blankNameHasNoMonogram() {
        assertNull(mintMonogram("   "))
        assertNull(mintMonogram(""))
    }
}
