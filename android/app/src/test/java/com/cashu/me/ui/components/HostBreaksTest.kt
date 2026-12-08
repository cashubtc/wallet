package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class HostBreaksTest {
    private val z = '\u200B'

    @Test
    fun `a host can wrap before its dots and after its hyphens`() {
        assertEquals(
            "mint$z.northwind-${z}industries-${z}holdings$z.example$z.com",
            withHostBreaks("mint.northwind-industries-holdings.example.com"),
        )
    }

    @Test
    fun `a sentence's full stops and numbers are left alone`() {
        assertEquals(
            "You haven't used mint$z.coinos$z.io before. Version 1.4.0, 2.5 sat.",
            withHostBreaks("You haven't used mint.coinos.io before. Version 1.4.0, 2.5 sat."),
        )
    }

    @Test
    fun `text with nothing to break comes back as it was`() {
        val text = "Insufficient balance"
        assertEquals(text, withHostBreaks(text))
    }
}
