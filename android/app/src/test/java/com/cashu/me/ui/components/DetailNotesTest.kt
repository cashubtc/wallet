package com.cashu.me.ui.components

import androidx.compose.ui.unit.dp
import com.cashu.me.ui.receive.ReceiveMintTrust
import com.cashu.me.ui.receive.newMintNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Notes after what a screen says ([DetailNotes]): no glyph, so the words
 * carry the tier, and TalkBack hears it first (iOS `DetailNotesTests`).
 */
class DetailNotesTest {
    @Test
    fun `a caution says so in its title and keeps its body secondary`() {
        assertEquals(DetailNoteInk.Tier, detailNoteTitleInk(NoticeSeverity.Caution))
        assertEquals(DetailNoteInk.Secondary, detailNoteTextInk(NoticeSeverity.Caution, hasTitle = true))
    }

    @Test
    fun `an error says so in its title, or in its words when it has none`() {
        assertEquals(DetailNoteInk.Tier, detailNoteTitleInk(NoticeSeverity.Error))
        assertEquals(DetailNoteInk.Secondary, detailNoteTextInk(NoticeSeverity.Error, hasTitle = true))
        // With no glyph and no title, plain secondary words would hide that
        // anything broke.
        assertEquals(DetailNoteInk.Tier, detailNoteTextInk(NoticeSeverity.Error, hasTitle = false))
        assertEquals(DetailNoteInk.Tier, detailNoteTextInk(NoticeSeverity.Caution, hasTitle = false))
    }

    @Test
    fun `information and success wear the plain ink`() {
        for (severity in listOf(NoticeSeverity.Info, NoticeSeverity.Success)) {
            assertEquals(DetailNoteInk.Primary, detailNoteTitleInk(severity))
            assertEquals(DetailNoteInk.Secondary, detailNoteTextInk(severity, hasTitle = true))
            assertEquals(DetailNoteInk.Secondary, detailNoteTextInk(severity, hasTitle = false))
        }
    }

    @Test
    fun `TalkBack hears the tier before the words`() {
        assertEquals(
            "Caution. New mint. Receiving adds it.",
            DetailNote(title = "New mint", text = "Receiving adds it.", severity = NoticeSeverity.Caution).spokenText(),
        )
        assertEquals(
            "Error. Couldn't reach the mint. Try again.",
            DetailNote(text = "Couldn't reach the mint.", detail = "Try again.", severity = NoticeSeverity.Error)
                .spokenText(),
        )
        assertEquals(
            "The fee was updated.",
            DetailNote(text = "The fee was updated.", severity = NoticeSeverity.Info).spokenText(),
        )
    }

    @Test
    fun `the notes stand a paragraph apart from the lines, and from each other`() {
        assertEquals(16.dp, DetailNotesTopGap)
        assertEquals(0.dp, detailNoteGap(0))
        assertEquals(12.dp, detailNoteGap(1))
        assertEquals(12.dp, detailNoteGap(2))
    }

    @Test
    fun `the New mint note reads as iOS's does, and only for a new mint`() {
        val note = ReceiveMintTrust(host = "mint.coinos.io", mintKnown = false).newMintNote()
        assertEquals("New mint", note?.title)
        assertEquals(
            "You haven't used mint.coinos.io before. Receiving adds it to your wallet, so only continue if you trust it.",
            note?.text,
        )
        assertEquals(NoticeSeverity.Caution, note?.severity)
        assertNull(ReceiveMintTrust(host = "mint.coinos.io", mintKnown = true).newMintNote())
    }
}
