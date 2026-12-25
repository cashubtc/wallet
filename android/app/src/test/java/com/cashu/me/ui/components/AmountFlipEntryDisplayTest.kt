package com.cashu.me.ui.components

import com.cashu.me.format.displayEntry
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountEntry
import com.cashu.me.format.AmountFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AmountFlipEntryDisplayTest {
    private val formatter = AmountFormatter(Locale.US)

    @Test
    fun fiatPrimaryKeepsMintUnitSatsVisibleAsSecondary() {
        val display = formatter.displayEntry(AmountEntry("12.50", display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 50_000.0)))

        assertEquals(AmountDisplayPrimary.Fiat, display.effectivePrimary)
        assertEquals("$12.50", display.primary)
        assertEquals("25,000 sat", display.secondary)
    }

    @Test
    fun satsPrimaryKeepsFiatVisibleAsSecondary() {
        val display = formatter.displayEntry(AmountEntry("25000", display = AmountDisplayContext(AmountDisplayPrimary.Sats, btcPrice = 50_000.0)))

        assertEquals(AmountDisplayPrimary.Sats, display.effectivePrimary)
        assertEquals("25,000 sat", display.primary)
        assertNotNull(display.secondary)
        assertTrue(display.secondary!!.contains("12.50") || display.secondary!!.contains("$"))
    }

    @Test
    fun emptyFiatEntryStillExposesMintUnitAlternate() {
        val display = formatter.displayEntry(AmountEntry("", display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 50_000.0)))

        assertEquals(AmountDisplayPrimary.Fiat, display.effectivePrimary)
        // Whole-number-first: an untouched pad has no fraction to show yet.
        assertEquals("$0", display.primary)
        assertEquals("0 sat", display.secondary)
    }

    @Test
    fun unavailablePriceFallsBackToMintUnitOnly() {
        val display = formatter.displayEntry(AmountEntry("12500", display = AmountDisplayContext(AmountDisplayPrimary.Fiat)))

        assertEquals(AmountDisplayPrimary.Sats, display.effectivePrimary)
        assertEquals("12,500 sat", display.primary)
        assertEquals(null, display.secondary)
    }

    @Test
    fun aHeldAmountStandsBesideTextThatOnlyComesCloseToIt() {
        // Max quoted 1,234 sats; the closest typeable fiat is worth 1,240.
        val typed = AmountEntry("0.62", display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 50_000.0))

        val display = formatter.displayEntry(typed, amount = 1_234)

        assertEquals("$0.62", display.primary)
        assertEquals("1,234 sat", display.secondary)
    }

    @Test
    fun aSmallTypedAmountKeepsItsFiatLine() {
        val display = formatter.displayEntry(AmountEntry("1", display = AmountDisplayContext(btcPrice = 50_000.0)))

        assertEquals("1 sat", display.primary)
        assertEquals("$0.00", display.secondary)
    }

    @Test
    fun aMintsOwnUnitHasNoConversion() {
        val display = formatter.displayEntry(
            AmountEntry("12.5", unit = "eur", display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 50_000.0)),
        )

        assertEquals("12.5 EUR", display.primary)
        assertEquals(null, display.secondary)
    }
}
