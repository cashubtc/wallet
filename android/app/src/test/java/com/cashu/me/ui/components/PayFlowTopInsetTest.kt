package com.cashu.me.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The status icon and the amount start at one height on the screen, whether
 * the face is in a sheet under a title or fills the screen. Sizes are a
 * 412 x 915 dp phone with a 24 dp navigation bar.
 */
class PayFlowTopInsetTest {
    private val window = 915f
    private val navBar = 24f
    private val min = 16f

    private fun heroTop(faceTop: Float, height: Float, bottomGap: Float): Float =
        faceTop + payFlowTopInset(height, bottomGap, window, min)

    @Test
    fun sheetAndFullScreenPutTheHeroOnOneLine() {
        // A sheet below a 112 dp title, padded for the navigation bar.
        val sheet = heroTop(faceTop = 112f, height = window - 112f - navBar, bottomGap = navBar)
        // A full screen under the 44 dp status bar, running under the bar.
        val full = heroTop(faceTop = 44f, height = window - 44f, bottomGap = 0f)
        assertEquals(sheet, full, 0.01f)
        assertEquals(window * PayFlowScreenAnchorFraction, sheet, 0.01f)
    }

    @Test
    fun aSheetKeepsWhereItsHeroWasBefore() {
        val height = window - 112f - navBar
        val before = 112f + height * PayFlowFallbackTopFraction
        assertEquals(before, heroTop(faceTop = 112f, height = height, bottomGap = navBar), 2f)
    }

    @Test
    fun theKeyboardDoesNotMoveTheHero() {
        val ime = 300f
        val down = payFlowTopInset(window - 112f - navBar, navBar, window, min)
        val up = payFlowTopInset(window - 112f - ime, ime, window, min)
        assertEquals(down, up, 0.01f)
    }

    @Test
    fun aFaceThatStartsLowKeepsItsOwnShare() {
        // A part-height sheet: its top is well down the window.
        val height = 400f
        assertEquals(
            height * PayFlowFallbackTopFraction,
            payFlowTopInset(height, navBar, window, min),
            0.01f,
        )
    }

    @Test
    fun aFaceAPixelTallerThanItsWindowStillFillsIt() {
        // A window measured in dp can round down where the face rounds up.
        assertEquals(window * PayFlowScreenAnchorFraction, payFlowTopInset(window + 1f, 0f, window, min), 1.01f)
    }

    @Test
    fun noWindowKeepsItsOwnShare() {
        assertEquals(500f * PayFlowFallbackTopFraction, payFlowTopInset(500f, 0f, 0f, min), 0.01f)
    }

    @Test
    fun theSlotHoldsTheAmountWhileRunningAndOnceSent() {
        assertTrue(statusSlotShowsAmount(PaymentStatusPhase.Processing))
        assertTrue(statusSlotShowsAmount(PaymentStatusPhase.Success))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Processing, detail = "Leaving the mint"))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Success, settlementPending = true))
        assertFalse(statusSlotShowsAmount(PaymentStatusPhase.Failure))
    }
}
