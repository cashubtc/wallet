package com.cashu.me.ui.components

import androidx.compose.ui.graphics.Color
import com.cashu.me.ui.theme.DarkCashuColors
import com.cashu.me.ui.theme.DarkInkColorScheme
import com.cashu.me.ui.theme.LightCashuColors
import com.cashu.me.ui.theme.LightInkColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A note said in words with no glyph (under an amount, after a screen's
 * details, a mint's problem on Transfer) takes its colour from its severity. A caution is
 * never red, and only native colours: the plain ink in light mode, the system
 * orange in dark (iOS `NoteColorTests`).
 */
class NoteColorTest {
    private val systemOrangeDark = Color(0xFFFF9F0A)

    private fun light(severity: NoticeSeverity) = noteColor(severity, LightInkColorScheme, LightCashuColors)
    private fun dark(severity: NoticeSeverity) = noteColor(severity, DarkInkColorScheme, DarkCashuColors)

    @Test
    fun `a caution is the plain ink in light mode`() {
        assertEquals(LightInkColorScheme.onSurface, light(NoticeSeverity.Caution))
        assertNotEquals(LightInkColorScheme.error, light(NoticeSeverity.Caution))
        // Not the darkened amber the caution glyphs and pending fills keep.
        assertNotEquals(LightCashuColors.onPendingContainer, light(NoticeSeverity.Caution))
    }

    @Test
    fun `a caution is the system orange in dark mode`() {
        assertEquals(systemOrangeDark, dark(NoticeSeverity.Caution))
        assertNotEquals(DarkInkColorScheme.error, dark(NoticeSeverity.Caution))
    }

    @Test
    fun `an error stays red in both themes`() {
        assertEquals(LightInkColorScheme.error, light(NoticeSeverity.Error))
        assertEquals(DarkInkColorScheme.error, dark(NoticeSeverity.Error))
    }

    @Test
    fun `information and success stay secondary`() {
        for (severity in listOf(NoticeSeverity.Info, NoticeSeverity.Success)) {
            assertEquals(LightInkColorScheme.onSurfaceVariant, light(severity))
            assertEquals(DarkInkColorScheme.onSurfaceVariant, dark(severity))
        }
    }
}
