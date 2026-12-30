package com.cashu.me.ui.components

import androidx.compose.ui.text.AnnotatedString
import com.cashu.me.format.AmountFormatter
import com.cashu.me.ui.theme.CashuFonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenDigitsTest {
    /** In tabular figures an asterisk is as wide as a digit, and the mask falls apart. */
    @Test
    fun `the mask is set to its own width and its sign is left alone`() {
        val styled = AnnotatedString(AmountFormatter.HiddenDelta).withLoweredHiddenDigits(CashuFonts.App)
        val span = styled.spanStyles.single()
        assertEquals("'tnum' 0", span.item.fontFeatureSettings)
        assertEquals(AmountFormatter.HiddenDigits, styled.text.substring(span.start, span.end))
    }

    @Test
    fun `an amount keeps its tabular figures`() {
        assertTrue(AnnotatedString("₿21,480").withLoweredHiddenDigits(CashuFonts.App).spanStyles.isEmpty())
    }
}
