package com.cashu.me.ui.mints

import com.cashu.me.format.fiatText
import com.cashu.me.settings.SettingsState
import com.cashu.me.format.PriceState
import com.cashu.me.format.AmountFormatter
import com.cashu.me.format.AmountDisplayContext
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The fiat caption beneath the mint detail's sat balance mirrors the global
 * fiat-balance preference and needs a usable BTC price; sub-cent conversions
 * stay hidden (iOS `showFiat`).
 */
class MintSatBalanceFiatSecondaryTest {
    private fun caption(balanceSats: Long, showFiat: Boolean, btcPrice: Double): String? =
        AmountFormatter(Locale.US).fiatText(
            balanceSats,
            "sat",
            AmountDisplayContext.of(SettingsState(showFiatBalance = showFiat), PriceState(btcPrice = btcPrice)),
        )

    @Test
    fun preferenceOffHidesTheCaption() {
        assertNull(caption(balanceSats = 100_000, showFiat = false, btcPrice = 50_000.0))
    }

    @Test
    fun missingPriceHidesTheCaption() {
        assertNull(caption(balanceSats = 100_000, showFiat = true, btcPrice = 0.0))
    }

    @Test
    fun subCentConversionHidesTheCaption() {
        assertNull(caption(balanceSats = 1, showFiat = true, btcPrice = 50_000.0))
    }

    @Test
    fun enabledWithPriceShowsTheConversion() {
        assertEquals(
            "$50.00",
            caption(balanceSats = 100_000, showFiat = true, btcPrice = 50_000.0),
        )
    }
}
