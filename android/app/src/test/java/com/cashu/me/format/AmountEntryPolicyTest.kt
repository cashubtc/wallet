package com.cashu.me.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the amount keypad does with what is typed, as literal values: the
 * number a payment, invoice or request is made for, never a formula. Every
 * amount screen holds an [AmountEntry], so this is the policy of all of them.
 * The iOS twin is `AmountEntryPolicyTests`; the two hold the same values.
 */
class AmountEntryPolicyTest {
    private data class Setting(
        val primary: AmountDisplayPrimary,
        val price: Double?,
        val currency: String = "USD",
        val unit: String = "sat",
    ) {
        val display get() = AmountDisplayContext(primary, btcPrice = price, currencyCode = currency)
        val entry get() = AmountEntry(unit = unit, display = display)
    }

    private fun baseUnits(raw: String, setting: Setting) = setting.entry.withRaw(raw).baseUnits
    private fun filled(amount: Long, setting: Setting) = setting.entry.filled(amount).raw
    private fun max(balance: Long, setting: Setting) = setting.entry.filledMax(balance).raw
    private fun converted(raw: String, from: Setting, to: Setting) =
        from.entry.withRaw(raw).reexpressed(to.unit, to.display).raw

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

    private fun typed(keys: String, setting: Setting): Pair<String, Long> {
        val raw = type(keys, setting.entry.decimals)
        return raw to baseUnits(raw, setting)
    }

    @Test
    fun `sats take digits only and never lead with a zero`() {
        assertEquals("" to 0L, typed("", sats))
        assertEquals("0" to 0L, typed("00", sats))
        assertEquals("5" to 5L, typed("005", sats))
        assertEquals("215" to 215L, typed("21.5", sats))
        assertEquals("21" to 21L, typed("215<", sats))
        assertEquals("123456789012" to 123_456_789_012L, typed("1234567890123", sats))
    }

    @Test
    fun `fiat entry pays the sats behind the typed amount`() {
        assertEquals("" to 0L, typed("", dollars))
        assertEquals("0." to 0L, typed(".", dollars))
        assertEquals("0.01" to 10L, typed(".01", dollars))
        assertEquals("1.5" to 1_544L, typed("1.5", dollars))
        assertEquals("21" to 21_622L, typed("21", dollars))
        assertEquals("21." to 21_622L, typed("21.", dollars))
        assertEquals("21.55" to 22_188L, typed("21.559", dollars))
        assertEquals("999999.99" to 1_029_617_451L, typed("999999.99", dollars))
    }

    @Test
    fun `a currency without cents has no decimal key`() {
        assertEquals(0, yen.entry.decimals)
        assertEquals("2155" to 14_486L, typed("21.55", yen))
        assertEquals("1" to 7L, typed("1", yen))
    }

    @Test
    fun `without a price a fiat preference types sats`() {
        assertEquals("2155" to 2_155L, typed("21.55", fiatOff))
        assertEquals("1234", filled(1_234, fiatOff))
        assertEquals("1234", max(1_234, fiatOff))
    }

    @Test
    fun `a mint's own unit is typed natively whatever the price`() {
        assertEquals("21.55" to 2_155L, typed("21.559", euroMint))
        assertEquals("21." to 2_100L, typed("21.", euroMint))
        assertEquals("2155" to 2_155L, typed("21.55", customMint))
        assertEquals("6.10", filled(610, euroMint))
        assertEquals("6", max(600, euroMint))
        assertEquals("600", max(600, customMint))
        assertEquals("21.5", converted("21.5", euroMint, euroMint.copy(primary = AmountDisplayPrimary.Sats)))
    }

    @Test
    fun `filling an amount takes the closest one the keypad can type`() {
        assertEquals("", filled(0, dollars))
        assertEquals("", filled(5, dollars))
        assertEquals("0.01", filled(6, dollars))
        assertEquals("1.20", filled(1_234, dollars))
        assertEquals("184", filled(1_234, yen))
        assertEquals("1234", filled(1_234, sats))
    }

    @Test
    fun `max never spends more than the balance`() {
        assertEquals("1234", max(1_234, sats))
        assertEquals("", max(0, sats))
        // The closest cent is worth 1,236 sats, which the mint does not hold.
        assertEquals("1.19", max(1_234, dollars))
        assertEquals(1_225L, baseUnits("1.19", dollars))
        assertEquals("12.14", max(12_500, dollars))
        assertEquals(12_500L, baseUnits("12.14", dollars))
        assertEquals("183", max(1_234, yen))
        assertEquals("", max(5, dollars))
    }

    @Test
    fun `flipping the unit keeps the amount`() {
        assertEquals("22137", converted("21.50", dollars, sats))
        assertEquals("1.20", converted("1234", sats, dollars))
        assertEquals("1.20", converted("1234", fiatOff, dollars))
        assertEquals("", converted("", sats, dollars))
        assertEquals("", converted("5", sats, dollars))
    }

    @Test
    fun `a new price keeps the typed fiat and moves its sats`() {
        val later = dollars.copy(price = 98_500.0)
        assertEquals("21.50", converted("21.50", dollars, later))
        assertEquals(22_137L, baseUnits("21.50", dollars))
        assertEquals(21_827L, baseUnits("21.50", later))
        assertEquals("1234", converted("1234", sats, sats.copy(price = 98_500.0)))
    }

    @Test
    fun `another currency rewrites the typed fiat and keeps the amount`() {
        assertEquals("3293", converted("21.50", dollars, yen))
        assertEquals("21.50", converted("3293", yen, dollars))
    }

    @Test
    fun `a quoted max is kept exactly whatever the text says`() {
        // Max quoted 1,234 sats, which in cents only comes close: 1,236.
        val max = dollars.entry.filled(1_234)
        assertEquals("1.20", max.raw)
        assertEquals(1_236L, max.baseUnits)
        assertEquals("1234", max.reexpressed(display = sats.display, amount = 1_234).raw)
        // Worth less than a cent, it leaves no text to flip.
        assertEquals("5", dollars.entry.filled(5).reexpressed(display = sats.display, amount = 5).raw)
    }

    @Test
    fun `another mint unit clears the amount`() {
        assertEquals("", converted("21.50", euroMint, dollars))
        assertEquals("", converted("21.50", dollars, euroMint))
        assertEquals("", converted("21", customMint, euroMint))
        assertEquals("21.50", converted("21.50", euroMint, euroMint.copy(unit = "EUR")))
    }

    @Test
    fun `an amount past the balance is over it by one step`() {
        val typed = dollars.entry.withRaw("21.50")
        assertFalse(typed.exceeds(22_137))
        assertTrue(typed.exceeds(22_136))
    }

    @Test
    fun `less than a sat is nothing to pay`() {
        val pricey = dollars.copy(price = 9_000_000_000.0)
        assertTrue(pricey.entry.withRaw("0.01").isZero)
        assertFalse(dollars.entry.withRaw("0.01").isZero)
        assertTrue(dollars.entry.withRaw("0.00").isZero)
    }

    @Test
    fun `the keypad's twelve digits bound every amount`() {
        // A fill that does not fit is left to the user; Max takes what fits.
        assertEquals("", filled(1_000_000_000_000, sats))
        assertEquals("999999999999", max(1_000_000_000_000, sats))
        assertEquals("999999999999.99", max(Long.MAX_VALUE, dollars.copy(price = 100_000_000.0)))
        // Text too long to have been typed reads as the largest that can be.
        assertEquals(baseUnits("999999999999.99", dollars), baseUnits("9".repeat(24) + ".99", dollars))
    }

    @Test
    fun `sats go by any of their names`() {
        listOf("sat", "SAT", "sats", "satoshi").forEach { unit ->
            assertEquals("21.5" to 22_137L, typed("21.5", dollars.copy(unit = unit)))
        }
        assertEquals("msat", customMint.copy(unit = "msat").entry.unit)
        assertFalse(customMint.copy(unit = "msat").entry.isFiat)
    }
}
