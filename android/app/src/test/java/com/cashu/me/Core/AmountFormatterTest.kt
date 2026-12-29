package com.cashu.me.Core

import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.Protocols.WalletCurrencies
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmountFormatterTest {
    private val formatter = AmountFormatter(Locale.US)

    @Test
    fun walletSatsUseSatUnitByDefault() {
        assertEquals("1,234 sat", formatter.formatWalletSats(1_234, useBitcoinSymbol = false))
    }

    @Test
    fun walletSatsUseBitcoinSymbolWithSatCount() {
        assertEquals("₿1,234", formatter.formatWalletSats(1_234, useBitcoinSymbol = true))
    }

    @Test
    fun walletSatsCanOmitUnitWhenBitcoinSymbolIsDisabled() {
        assertEquals("1,234", formatter.formatWalletSats(1_234, useBitcoinSymbol = false, includeUnit = false))
    }

    @Test
    fun amountDisplayPrimaryNormalizesStoredValues() {
        assertEquals(AmountDisplayPrimary.Sats, AmountDisplayPrimary.fromRaw(" SATS "))
        assertEquals(AmountDisplayPrimary.Fiat, AmountDisplayPrimary.fromRaw("unknown"))
        assertEquals(AmountDisplayPrimary.Fiat, AmountDisplayPrimary.fromRaw(null))
    }

    @Test
    fun fiatPrimaryFallsBackToSatsWhenPriceIsUnavailable() {
        val display = formatter.displayText(25_000, AmountDisplayContext(AmountDisplayPrimary.Fiat))

        assertEquals("25,000 sat", display.primary)
        assertNull(display.secondary)
        assertEquals(AmountDisplayPrimary.Sats, display.effectivePrimary)
    }

    @Test
    fun fiatPrimaryShowsSatsAsSecondaryWhenPriceIsAvailable() {
        val display = formatter.displayText(100_000_000, AmountDisplayContext(AmountDisplayPrimary.Fiat, useBitcoinSymbol = true, btcPrice = 20_000.0))

        assertEquals("$20,000.00", display.primary)
        assertEquals("₿100,000,000", display.secondary)
        assertEquals(AmountDisplayPrimary.Fiat, display.effectivePrimary)
    }

    @Test
    fun satsPrimaryShowsFiatAsSecondaryWhenPriceIsAvailable() {
        val display = formatter.displayText(100_000_000, AmountDisplayContext(AmountDisplayPrimary.Sats, btcPrice = 20_000.0))

        assertEquals("100,000,000 sat", display.primary)
        assertEquals("$20,000.00", display.secondary)
        assertEquals(AmountDisplayPrimary.Sats, display.effectivePrimary)
    }

    @Test
    fun satsPrimaryHidesFiatWhenDisplayIsDisabled() {
        val display = formatter.displayText(100_000_000, AmountDisplayContext(AmountDisplayPrimary.Sats))

        assertEquals("100,000,000 sat", display.primary)
        assertNull(display.secondary)
        assertEquals(AmountDisplayPrimary.Sats, display.effectivePrimary)
    }

    @Test
    fun formatFiatShowsExactlyOneCent() {
        // 50 sats at $20k/BTC = $0.01 — the smallest displayable amount.
        assertEquals("$0.01", formatter.formatFiat(amountSats = 50, btcPrice = 20_000.0, currencyCode = "USD"))
    }

    @Test
    fun formatFiatHidesSubCentAmounts() {
        // 49 sats at $20k/BTC = $0.0098 — sub-cent conversions are never shown.
        assertNull(formatter.formatFiat(amountSats = 49, btcPrice = 20_000.0, currencyCode = "USD"))
    }

    @Test
    fun fiatEntryPreservesKeypadCentsWithTheCurrencySymbol() {
        assertEquals("$1,234.50", formatter.entryFiatDisplay(raw = "1234.50", currencyCode = "USD"))
    }

    /** Fiat follows the device's region like sats do. iOS `FiatLocaleTests` pins the same strings. */
    @Test
    fun fiatTakesTheRegionsSeparatorsAndSymbolPlacement() {
        val german = AmountFormatter(Locale.GERMANY)
        val british = AmountFormatter(Locale.UK)

        assertEquals("1.234,56\u00A0€", german.formatFiat(6_172_800, 20_000.0, "EUR"))
        assertEquals("1.234,56\u00A0$", german.formatFiat(6_172_800, 20_000.0, "USD"))
        assertEquals("US$1,234.56", british.formatFiat(6_172_800, 20_000.0, "USD"))
        assertEquals(
            AmountParts("1.234,56", AmountParts.Affix.Suffix("€")),
            german.fiatParts(6_172_800, 20_000.0, "EUR"),
        )
        assertEquals(AmountParts.Affix.Suffix("€"), german.currencyAffix("EUR"))
        assertEquals("12,5\u00A0€", german.entryFiatDisplay(raw = "12.5", currencyCode = "EUR"))
    }

    /**
     * The currency decides the decimals, the region the separators: yen and
     * won have none, and rupiah and forint follow iOS's CLDR table with none
     * too, though ISO 4217 lists two.
     */
    @Test
    fun fiatTakesTheCurrencysOwnDecimals() {
        val japan = AmountFormatter(Locale.JAPAN)
        val us = AmountFormatter(Locale.US)
        val german = AmountFormatter(Locale.GERMANY)
        // 0.1 BTC at 15,800,000 = 1,580,000.
        assertEquals("￥1,580,000", japan.formatFiat(10_000_000, 15_800_000.0, "JPY"))
        assertEquals("¥1,580,000", us.formatFiat(10_000_000, 15_800_000.0, "JPY"))
        assertEquals("1.580.000\u00A0¥", german.formatFiat(10_000_000, 15_800_000.0, "JPY"))
        assertEquals("₩1,580,000", us.formatFiat(10_000_000, 15_800_000.0, "KRW"))
        assertEquals("$1,580,000.00", us.formatFiat(10_000_000, 15_800_000.0, "USD"))
        assertEquals(
            AmountParts("1,580,000", AmountParts.Affix.Prefix("¥")),
            us.fiatParts(10_000_000, 15_800_000.0, "JPY"),
        )
        // Less than one yen is dust, as less than a cent is for dollars.
        assertNull(us.formatFiat(amountSats = 1, btcPrice = 15_800_000.0, currencyCode = "JPY"))
        assertEquals("¥1", us.formatFiat(amountSats = 7, btcPrice = 15_800_000.0, currencyCode = "JPY"))
        assertEquals(0, FiatDecimals.of("JPY"))
        assertEquals(0, FiatDecimals.of("KRW"))
        assertEquals(0, FiatDecimals.of("VND"))
        assertEquals(0, FiatDecimals.of("IDR"))
        assertEquals(0, FiatDecimals.of("HUF"))
        assertEquals(0, FiatDecimals.of("IQD"))
        assertEquals(2, FiatDecimals.of("EUR"))
        assertEquals(3, FiatDecimals.of("BHD"))
        assertEquals(2, FiatDecimals.of("USD"))
        assertEquals(2, FiatDecimals.of(null))
        assertEquals(2, FiatDecimals.of("not-a-currency"))
    }

    // ---------------------------------------------------------------------
    // AmountParts
    //
    // The typographic split. The unit must never be baked into the numeral
    // string, or the hero cannot subordinate it. These pin the split against
    // the string API it was derived from, so the two cannot drift.
    // ---------------------------------------------------------------------

    @Test
    fun satsPartsSeparateTheUnitWordFromTheNumerals() {
        val parts = formatter.satsParts(21_000, useBitcoinSymbol = false)
        assertEquals("21,000", parts.value)
        assertEquals(AmountParts.Affix.Suffix("sat"), parts.affix)
        assertEquals("21,000 sat", parts.joined)
    }

    @Test
    fun satsPartsSeparateTheSymbolFromTheNumerals() {
        val parts = formatter.satsParts(21_000, useBitcoinSymbol = true)
        assertEquals("21,000", parts.value)
        assertEquals(AmountParts.Affix.Prefix("₿"), parts.affix)
        assertEquals("₿21,000", parts.joined)
    }

    /**
     * The numerals must be identical either way. If the symbol leaked into
     * `value`, the two heroes would set different strings at different widths
     * for the same amount.
     */
    @Test
    fun satsPartsValueIsUnitAgnostic() {
        assertEquals(
            formatter.satsParts(1_234_567, useBitcoinSymbol = false).value,
            formatter.satsParts(1_234_567, useBitcoinSymbol = true).value,
        )
    }

    @Test
    fun satsPartsJoinMatchesTheStringApi() {
        for (amount in listOf(0L, 1L, 100L, 1_000L, 1_000_000L, 2_100_000_000_000_000L)) {
            for (symbol in listOf(false, true)) {
                assertEquals(
                    "split diverged from formatWalletSats($amount, useBitcoinSymbol = $symbol)",
                    formatter.formatWalletSats(amount, useBitcoinSymbol = symbol),
                    formatter.satsParts(amount, useBitcoinSymbol = symbol).joined,
                )
            }
        }
    }

    /**
     * The region decides the spacing between symbol and number, which the
     * lockup sets with its own gap, so the split must match the full string
     * up to whitespace, for every currency the app offers in several regions.
     */
    @Test
    fun fiatPartsMatchFormatFiat() {
        for (region in listOf(Locale.US, Locale.GERMANY, Locale.UK)) {
            val regional = AmountFormatter(region)
            for (code in SettingsManager.supportedFiatCurrencies) {
                val expected = regional.formatFiat(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code)
                val parts = regional.fiatParts(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code)
                assertEquals(
                    "split diverged from formatFiat for $code in $region",
                    expected?.filterNot { it.isWhitespace() },
                    parts?.joined?.filterNot { it.isWhitespace() },
                )
            }
        }
    }

    @Test
    fun fiatPartsHideSubCentAmountsLikeFormatFiat() {
        assertNull(formatter.fiatParts(amountSats = 49, btcPrice = 20_000.0, currencyCode = "USD"))
        assertNull(formatter.fiatParts(amountSats = 1_000, btcPrice = null, currencyCode = "USD"))
    }

    @Test
    fun entryPartsSeparateTheMintUnitCode() {
        val parts = formatter.entryParts(AmountEntry("12.50", unit = "usd"))
        assertEquals("12.50", parts.value)
        assertEquals(AmountParts.Affix.Suffix("USD"), parts.affix)
    }

    @Test
    fun entryFiatPartsSeparateTheCurrencySymbol() {
        val fiat = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 20_000.0)
        val parts = formatter.entryParts(AmountEntry("1234.50", display = fiat))
        assertEquals("1,234.50", parts.value)
        assertEquals(AmountParts.Affix.Prefix("$"), parts.affix)
    }

    /** The region decides which side the symbol sits; the digits stay as typed. */
    @Test
    fun entryPartsTakeTheRegionsSymbolPlacement() {
        val euros = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 20_000.0, currencyCode = "EUR")
        assertEquals(
            AmountParts("1.234,5", AmountParts.Affix.Suffix("€")),
            AmountFormatter(Locale.GERMANY).entryParts(AmountEntry("1234.5", display = euros)),
        )
    }

    @Test
    fun mintUnitTextKnowsSatsFromAMintsOwnUnit() {
        listOf("sat", "SAT", " sats ", "satoshi").forEach { unit ->
            assertEquals("1,234 sat", formatter.mintUnitText(1_234, unit, useBitcoinSymbol = false))
            assertEquals("₿1,234", formatter.mintUnitText(1_234, unit, useBitcoinSymbol = true))
        }
        assertEquals("$12.34", formatter.mintUnitText(1_234, "usd", useBitcoinSymbol = true))
        assertEquals("1,234 PTS", formatter.mintUnitText(1_234, "pts", useBitcoinSymbol = true))
    }

    /** iOS `fiatThreshold` parity: the floor is the currency's own smallest step. */
    @Test
    fun aPaymentWorthLessThanOneStepSaysSoInItsCurrency() {
        fun shown(currency: String, price: Double) = formatter
            .displayMintUnitAmount(1, "sat", AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = price, currencyCode = currency))
            .primary
        assertEquals("<$0.01", shown("USD", 20_000.0))
        assertEquals("<¥1", shown("JPY", 15_800_000.0))
        assertEquals("<₩1", shown("KRW", 15_800_000.0))
    }

    @Test
    fun aContextShowsFiatOnlyWithTheSettingOnAndAPrice() {
        val on = SettingsState(showFiatBalance = true, amountDisplayPrimary = "fiat", bitcoinPriceCurrency = "EUR")
        val priced = PriceState(btcPrice = 20_000.0, currencyCode = "USD")
        val shown = AmountDisplayContext.of(on, priced)
        assertEquals(AmountDisplayPrimary.Fiat, shown.primary)
        // The price is in dollars until the euro one arrives.
        assertEquals("USD", shown.currencyCode)
        listOf(
            AmountDisplayContext.of(on.copy(showFiatBalance = false), priced),
            AmountDisplayContext.of(on, priced.copy(btcPrice = 0.0)),
            AmountDisplayContext.of(on, priced.copy(btcPrice = Double.NaN)),
        ).forEach { hidden ->
            assertNull(hidden.btcPrice)
            assertEquals(AmountDisplayPrimary.Sats, hidden.primary)
            assertNull(formatter.fiatText(100_000, "sat", hidden))
        }
        assertEquals("$20.00", formatter.fiatText(100_000, "sat", shown))
        assertNull(formatter.fiatText(100_000, "usd", shown))
        assertNull(formatter.fiatText(1, "sat", shown))
    }

    /** TalkBack reads the word, never the glyph. */
    @Test
    fun spokenFormExpandsTheBitcoinSymbol() {
        assertEquals("500 sats", formatter.satsParts(500, useBitcoinSymbol = true).spoken)
        assertEquals("500 sat", formatter.satsParts(500, useBitcoinSymbol = false).spoken)
    }

    @Test
    fun hiddenBalanceIsTheAsterisksAloneWithNoUnit() {
        val hidden = AmountFormatter.HiddenBalance
        assertEquals("****", hidden.primary)
        assertEquals(AmountParts("****", AmountParts.Affix.None), hidden.primaryParts)
        assertNull(hidden.secondary)
        assertEquals("+****", AmountFormatter.HiddenDelta)
    }

    @Test
    fun cachedFiatFormattersStayAccurateAcrossInterleavedCurrenciesAndParts() {
        val expectedByCode = mutableMapOf<String, String>()
        for (code in SettingsManager.supportedFiatCurrencies) {
            val full = formatter.formatFiat(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code)
            expectedByCode[code] = requireNotNull(full)
            val parts = formatter.fiatParts(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code)
            assertEquals(full, parts?.joined)
            assertEquals(
                "fiatParts must not mutate cached full currency formatter for $code",
                full,
                formatter.formatFiat(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code),
            )
        }

        for (code in SettingsManager.supportedFiatCurrencies.reversed()) {
            assertEquals(
                expectedByCode[code],
                formatter.formatFiat(amountSats = 300_000, btcPrice = 20_000.0, currencyCode = code),
            )
        }
    }

    @Test
    fun defaultLocaleFormatterRespectsLocaleDefaultChanges() {
        val originalLocale = Locale.getDefault()
        val dynamicFormatter = AmountFormatter()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("1,234 sat", dynamicFormatter.formatWalletSats(1_234, useBitcoinSymbol = false))
            assertEquals(".", dynamicFormatter.decimalSeparator)
            assertEquals("$60.00", dynamicFormatter.formatFiat(300_000, 20_000.0, "USD"))

            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.234 sat", dynamicFormatter.formatWalletSats(1_234, useBitcoinSymbol = false))
            assertEquals(",", dynamicFormatter.decimalSeparator)
            assertEquals("60,00\u00A0$", dynamicFormatter.formatFiat(300_000, 20_000.0, "USD"))

            Locale.setDefault(Locale.US)
            assertEquals("1,234 sat", dynamicFormatter.formatWalletSats(1_234, useBitcoinSymbol = false))
            assertEquals(".", dynamicFormatter.decimalSeparator)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun currencyAmountCachedFormattersRespectLocaleAndDecimals() {
        assertEquals("₿12,345", CurrencyAmount(12_345, WalletCurrencies.Satoshi).formatted(locale = Locale.US))
        assertEquals("₿12.345", CurrencyAmount(12_345, WalletCurrencies.Satoshi).formatted(locale = Locale.GERMANY))
        assertEquals("$1,234.56", CurrencyAmount(123_456, WalletCurrencies.Usd).formatted(locale = Locale.US))
        assertEquals("1.234,56\u00A0$", CurrencyAmount(123_456, WalletCurrencies.Usd).formatted(locale = Locale.GERMANY))
        assertEquals("1.234,56", CurrencyAmount(123_456, WalletCurrencies.Usd).formatted(showSymbol = false, locale = Locale.GERMANY))
        assertEquals(
            "4,200 PTS",
            CurrencyAmount(4_200, CurrencyRegistry.currencyForMintUnit("pts")).formatted(locale = Locale.US),
        )
        // Re-check earlier cached entries after interleaved locales and fraction digits.
        assertEquals("$1,234.56", CurrencyAmount(123_456, WalletCurrencies.Usd).formatted(locale = Locale.US))
        assertEquals("₿12,345", CurrencyAmount(12_345, WalletCurrencies.Satoshi).formatted(locale = Locale.US))
    }
}
