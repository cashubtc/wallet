package com.cashu.me.format

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sat amounts group the way the device's region writes numbers. Runs on a
 * device because the locale rules come from the platform's ICU, which a JVM
 * unit test does not have. iOS `AmountLocaleGroupingTests` pins the same cases,
 * so the two platforms render one locale identically.
 */
@RunWith(AndroidJUnit4::class)
class AmountFormatterLocaleInstrumentedTest {
    private fun grouped(value: Long, tag: String): String =
        AmountFormatter(Locale.forLanguageTag(tag)).grouped(value)

    @Test
    fun groupsWithTheLocaleSeparator() {
        assertEquals("1,337", grouped(1_337, "en-US"))
        assertEquals("1,234,567", grouped(1_234_567, "en-US"))
        assertEquals("1.337", grouped(1_337, "de-DE"))
        assertEquals("1.234.567", grouped(1_234_567, "de-DE"))
        assertEquals("1\u00A0337", grouped(1_337, "sv-SE"))
    }

    @Test
    fun honoursTheLocaleGroupSizes() {
        assertEquals("12,34,567", grouped(1_234_567, "en-IN"))
    }

    @Test
    fun satsCarryTheLocaleGroupingInBothUnitModes() {
        val german = AmountFormatter(Locale.GERMANY)
        assertEquals("₿1.337", german.formatWalletSats(1_337, useBitcoinSymbol = true))
        assertEquals("1.337 sat", german.formatWalletSats(1_337, useBitcoinSymbol = false))
    }
}
