package com.cashu.me.Core

import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.ui.receive.ReceiveAmountEntry
import com.cashu.me.ui.receive.ReceiveAmountEntryContext
import com.cashu.me.ui.send.SendEcashAmountEntry
import com.cashu.me.ui.send.SendEcashEntryContext
import com.cashu.me.ui.send.UnifiedSendAmountEntry
import com.cashu.me.ui.send.UnifiedSendEntryContext
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What each amount-entry screen does with what is typed, as literal values:
 * the number a payment, invoice or request is made for, never a formula. The
 * iOS twin is `AmountEntryPolicyTests`; the two hold the same values.
 */
class AmountEntryPolicyTest {
    private data class Setting(
        val primary: AmountDisplayPrimary,
        val price: Double?,
        val currency: String = "USD",
        val unit: String = "sat",
    )

    /** One screen's entry rules, whatever type they are written with. */
    private interface Screen {
        fun decimals(setting: Setting): Int
        fun baseUnits(raw: String, setting: Setting): Long
        fun filled(amount: Long, setting: Setting): String
        fun converted(raw: String, from: Setting, to: Setting): String
        fun max(balance: Long, setting: Setting): String
    }

    /** Send to a destination, Nearby, and Transfer: sats only, typed as sats or fiat. */
    private object Send : Screen {
        fun context(setting: Setting): UnifiedSendEntryContext = UnifiedSendAmountEntry.context(
            preferredPrimary = setting.primary.rawValue,
            btcPrice = setting.price ?: 0.0,
            fiatCurrencyCode = setting.currency,
        )

        override fun decimals(setting: Setting) = context(setting).keypadDecimals
        override fun baseUnits(raw: String, setting: Setting) = UnifiedSendAmountEntry.amountSats(raw, context(setting))
        override fun filled(amount: Long, setting: Setting) = UnifiedSendAmountEntry.rawForSats(amount, context(setting))
        override fun converted(raw: String, from: Setting, to: Setting) =
            UnifiedSendAmountEntry.convert(raw, context(from), context(to))
        override fun max(balance: Long, setting: Setting) =
            UnifiedSendAmountEntry.maxRawForBalance(balance, context(setting))
    }

    /** Send Ecash: any unit the mint offers. */
    private object SendEcash : Screen {
        fun context(setting: Setting): SendEcashEntryContext = SendEcashAmountEntry.context(
            unit = setting.unit,
            unitDecimals = CurrencyRegistry.currencyForMintUnit(setting.unit).decimals,
            preferredPrimary = setting.primary.rawValue,
            btcPrice = setting.price ?: 0.0,
            fiatCurrencyCode = setting.currency,
        )

        override fun decimals(setting: Setting) = context(setting).keypadDecimals
        override fun baseUnits(raw: String, setting: Setting) = context(setting).amountBaseUnits(raw)
        // Send Ecash is only ever filled by Max.
        override fun filled(amount: Long, setting: Setting) = Receive.filled(amount, setting)
        override fun converted(raw: String, from: Setting, to: Setting) =
            SendEcashAmountEntry.convert(raw, context(from), context(to))
        override fun max(balance: Long, setting: Setting) = context(setting).maxRawForBalance(balance)
    }

    /** Receive and the reusable invoice's amount editor. */
    private object Receive : Screen {
        fun context(setting: Setting): ReceiveAmountEntryContext = ReceiveAmountEntry.context(
            quoteUnit = setting.unit,
            mintUnitDecimals = CurrencyRegistry.currencyForMintUnit(setting.unit).decimals,
            preferredPrimary = setting.primary.rawValue,
            btcPrice = setting.price ?: 0.0,
            fiatCurrencyCode = setting.currency,
        )

        override fun decimals(setting: Setting) = context(setting).entryDecimals
        override fun baseUnits(raw: String, setting: Setting) = ReceiveAmountEntry.amountBaseUnits(raw, context(setting))
        override fun filled(amount: Long, setting: Setting) = ReceiveAmountEntry.rawForBaseUnits(amount, context(setting))
        override fun converted(raw: String, from: Setting, to: Setting) =
            ReceiveAmountEntry.convert(raw, context(from), context(to))
        // Receive has no Max.
        override fun max(balance: Long, setting: Setting) = SendEcash.max(balance, setting)
    }

    private val screens = listOf(Send, SendEcash, Receive)
    private val unitScreens = listOf(SendEcash, Receive)

    private val sats = Setting(AmountDisplayPrimary.Sats, price = 97_123.45)
    private val dollars = Setting(AmountDisplayPrimary.Fiat, price = 97_123.45)
    private val yen = Setting(AmountDisplayPrimary.Fiat, price = 14_876_543.21, currency = "JPY")
    private val fiatOff = Setting(AmountDisplayPrimary.Fiat, price = null)
    private val euroMint = Setting(AmountDisplayPrimary.Fiat, price = 97_123.45, unit = "eur")
    private val customMint = Setting(AmountDisplayPrimary.Fiat, price = 97_123.45, unit = "token")

    private fun type(keys: String, decimals: Int): String = keys.fold("") { raw, key ->
        when (key) {
            '.' -> UnitAmountEntry.appendSeparator(raw, decimals)
            '<' -> UnitAmountEntry.backspace(raw)
            else -> UnitAmountEntry.append(key.toString(), raw, decimals)
        }
    }

    private fun Screen.typed(keys: String, setting: Setting): Pair<String, Long> {
        val raw = type(keys, decimals(setting))
        return raw to baseUnits(raw, setting)
    }

    @Test
    fun `sats take digits only and never lead with a zero`() = screens.forEach { screen ->
        assertEquals("" to 0L, screen.typed("", sats))
        assertEquals("0" to 0L, screen.typed("00", sats))
        assertEquals("5" to 5L, screen.typed("005", sats))
        assertEquals("215" to 215L, screen.typed("21.5", sats))
        assertEquals("21" to 21L, screen.typed("215<", sats))
        assertEquals("123456789012" to 123_456_789_012L, screen.typed("1234567890123", sats))
    }

    @Test
    fun `fiat entry pays the sats behind the typed amount`() = screens.forEach { screen ->
        assertEquals("" to 0L, screen.typed("", dollars))
        assertEquals("0." to 0L, screen.typed(".", dollars))
        assertEquals("0.01" to 10L, screen.typed(".01", dollars))
        assertEquals("1.5" to 1_544L, screen.typed("1.5", dollars))
        assertEquals("21" to 21_622L, screen.typed("21", dollars))
        assertEquals("21." to 21_622L, screen.typed("21.", dollars))
        assertEquals("21.55" to 22_188L, screen.typed("21.559", dollars))
        assertEquals("999999.99" to 1_029_617_451L, screen.typed("999999.99", dollars))
    }

    @Test
    fun `a currency without cents has no decimal key`() = screens.forEach { screen ->
        assertEquals(0, screen.decimals(yen))
        assertEquals("2155" to 14_486L, screen.typed("21.55", yen))
        assertEquals("1" to 7L, screen.typed("1", yen))
    }

    @Test
    fun `without a price a fiat preference types sats`() = screens.forEach { screen ->
        assertEquals("2155" to 2_155L, screen.typed("21.55", fiatOff))
        assertEquals("1234", screen.filled(1_234, fiatOff))
        assertEquals("1234", screen.max(1_234, fiatOff))
    }

    @Test
    fun `a mint's own unit is typed natively whatever the price`() = unitScreens.forEach { screen ->
        assertEquals("21.55" to 2_155L, screen.typed("21.559", euroMint))
        assertEquals("21." to 2_100L, screen.typed("21.", euroMint))
        assertEquals("2155" to 2_155L, screen.typed("21.55", customMint))
        assertEquals("6.10", screen.filled(610, euroMint))
        assertEquals("6", screen.max(600, euroMint))
        assertEquals("600", screen.max(600, customMint))
        assertEquals("21.5", screen.converted("21.5", euroMint, euroMint.copy(primary = AmountDisplayPrimary.Sats)))
    }

    @Test
    fun `filling an amount takes the closest one the keypad can type`() = screens.forEach { screen ->
        assertEquals("", screen.filled(0, dollars))
        assertEquals("", screen.filled(5, dollars))
        assertEquals("0.01", screen.filled(6, dollars))
        assertEquals("1.20", screen.filled(1_234, dollars))
        assertEquals("184", screen.filled(1_234, yen))
        assertEquals("1234", screen.filled(1_234, sats))
    }

    @Test
    fun `max never spends more than the balance`() = screens.forEach { screen ->
        assertEquals("1234", screen.max(1_234, sats))
        assertEquals("", screen.max(0, sats))
        // The closest cent is worth 1,236 sats, which the mint does not hold.
        assertEquals("1.19", screen.max(1_234, dollars))
        assertEquals(1_225L, screen.baseUnits("1.19", dollars))
        assertEquals("12.14", screen.max(12_500, dollars))
        assertEquals(12_500L, screen.baseUnits("12.14", dollars))
        assertEquals("183", screen.max(1_234, yen))
        assertEquals("", screen.max(5, dollars))
    }

    @Test
    fun `flipping the unit keeps the amount`() = screens.forEach { screen ->
        assertEquals("22137", screen.converted("21.50", dollars, sats))
        assertEquals("1.20", screen.converted("1234", sats, dollars))
        assertEquals("1.20", screen.converted("1234", fiatOff, dollars))
        assertEquals("", screen.converted("", sats, dollars))
        assertEquals("", screen.converted("5", sats, dollars))
    }

    @Test
    fun `a new price keeps the typed fiat and moves its sats`() = screens.forEach { screen ->
        val later = dollars.copy(price = 98_500.0)
        assertEquals("21.50", screen.converted("21.50", dollars, later))
        assertEquals(22_137L, screen.baseUnits("21.50", dollars))
        assertEquals(21_827L, screen.baseUnits("21.50", later))
        assertEquals("1234", screen.converted("1234", sats, sats.copy(price = 98_500.0)))
    }

    @Test
    fun `receive clears the amount when the mint's unit changes`() {
        assertEquals("", Receive.converted("21.50", euroMint, dollars))
        assertEquals("", Receive.converted("21", customMint, euroMint))
        assertEquals("21.50", Receive.converted("21.50", euroMint, euroMint.copy(unit = "EUR")))
    }

    @Test
    fun `send ecash keeps the digits when the mint's unit changes`() {
        assertEquals("21.50", SendEcash.converted("21.50", euroMint, dollars))
        assertEquals("21", SendEcash.converted("21", customMint, euroMint))
    }
}
