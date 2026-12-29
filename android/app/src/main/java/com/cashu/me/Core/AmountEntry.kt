package com.cashu.me.Core

import com.cashu.me.Core.Protocols.CurrencyRegistry
import kotlin.math.roundToLong

/**
 * An amount being typed: the keypad's text and everything needed to read it.
 *
 * [raw] counts whatever is being typed: sats, fiat in the currency's own
 * decimals, or the mint's own [unit]. Holding the text together with its unit
 * and price is what keeps the number on screen and the number that is sent the
 * same: digits can never be read under a unit they were not typed in. Quotes
 * and payments always take [baseUnits].
 *
 * A plain value with no Compose in it, so a state holder can own one. iOS
 * mirrors this type.
 */
data class AmountEntry(
    /** The typed text, in the grammar of [UnitAmountEntry]. */
    val raw: String = "",
    /** The mint unit the amount is in ("sat", "eur"). */
    val unit: String = "sat",
    val display: AmountDisplayContext = AmountDisplayContext(),
) {
    /** Only sats have a price, so only they can be typed in fiat. */
    val isSat: Boolean
        get() = CurrencyRegistry.isSatoshiUnit(unit)

    /** What the digits count. A unit without a price is always typed as itself. */
    val primary: AmountDisplayPrimary
        get() = if (isSat) display.primary else AmountDisplayPrimary.Sats

    val isFiat: Boolean
        get() = primary == AmountDisplayPrimary.Fiat

    /** Decimals the keypad takes: the currency's for fiat, else the mint unit's. */
    val decimals: Int
        get() = if (isFiat) {
            FiatDecimals.of(display.currencyCode)
        } else {
            CurrencyRegistry.currencyForMintUnit(unit).decimals
        }

    /** The amount in the mint unit's smallest step: what is quoted and paid. */
    val baseUnits: Long
        get() {
            val typed = UnitAmountEntry.baseUnits(raw, decimals)
            return if (isFiat) satsForFiat(typed) else typed
        }

    /** Nothing payable is typed: "", "0", "0.00", or fiat worth less than a sat. */
    val isZero: Boolean
        get() = baseUnits == 0L

    fun exceeds(balance: Long): Boolean = baseUnits > balance

    /** The same entry with the keypad's new text. */
    fun withRaw(raw: String): AmountEntry = copy(raw = raw)

    /**
     * Seeded with an amount: the closest one the keypad can type. Fiat steps
     * are coarser than sats, so it can differ by a few. Empty when the amount
     * is worth less than one step or is too large to type.
     */
    fun filled(amount: Long): AmountEntry {
        val typed = if (isFiat) fiatForSats(amount) else amount
        if (typed !in 1..UnitAmountEntry.maxBaseUnits(decimals)) return withRaw("")
        return withRaw(UnitAmountEntry.entryString(typed, decimals))
    }

    /**
     * Seeded with all of [balance] that can be typed. The closest fiat step can
     * be worth more than the balance, which would make Max unpayable, so it
     * steps down until it fits.
     */
    fun filledMax(balance: Long): AmountEntry {
        val typeable = UnitAmountEntry.maxBaseUnits(decimals)
        if (!isFiat) return filled(balance.coerceAtMost(typeable))
        var typed = fiatForSats(balance).coerceAtMost(typeable)
        while (typed > 0L && satsForFiat(typed) > balance) typed -= 1L
        return withRaw(UnitAmountEntry.entryString(typed, decimals))
    }

    /**
     * The entry carried into the wallet's current [unit] and [display].
     *
     * Digits mean something else in another mint unit, so a new unit clears
     * them. When what they count changes (sats to fiat, or another currency)
     * they are rewritten to keep the amount. A new price alone keeps the text:
     * typed fiat stays as typed and its sats move.
     *
     * @param amount the amount itself, where the text can only come close to
     *   it (a Max quoted in sats while fiat is typed)
     */
    fun reexpressed(
        unit: String = this.unit,
        display: AmountDisplayContext,
        amount: Long = baseUnits,
    ): AmountEntry {
        val next = AmountEntry(raw, unit, display)
        if (raw.isEmpty() && amount == 0L) return next
        if (!unit.equals(this.unit, ignoreCase = true)) return next.withRaw("")
        val sameDigits = next.primary == primary &&
            (!isFiat || next.display.currencyCode == this.display.currencyCode)
        return if (sameDigits) next else next.filled(amount)
    }

    private fun satsForFiat(minorUnits: Long): Long {
        val price = display.btcPrice ?: return 0L
        val sats = minorUnits.toDouble() / minorUnitsPerWhole() / price * SATS_PER_BITCOIN
        if (!sats.isFinite() || sats <= 0.0 || sats > Long.MAX_VALUE.toDouble()) return 0L
        return sats.roundToLong()
    }

    private fun fiatForSats(sats: Long): Long {
        val price = display.btcPrice ?: return 0L
        return (sats.toDouble() / SATS_PER_BITCOIN * price * minorUnitsPerWhole()).roundToLong()
    }

    private fun minorUnitsPerWhole(): Double {
        var value = 1.0
        repeat(decimals) { value *= 10.0 }
        return value
    }

    private companion object {
        const val SATS_PER_BITCOIN = 100_000_000.0
    }
}

/**
 * The currency decides how many decimals a fiat amount has: two for dollars
 * and euros, none for yen, won or dong. The device's region decides only the
 * separators and where the symbol sits. Java's `Currency` follows ISO 4217,
 * which still lists a minor unit for some currencies that are written in whole
 * units (rupiah, forint). iOS reads the CLDR table through `NumberFormatter`,
 * so those currencies are listed here to keep both apps showing the same
 * amount.
 */
internal object FiatDecimals {
    const val DEFAULT = 2

    // Where CLDR (and so iOS) shows whole units but ISO 4217 lists decimals.
    private val wholeUnitCurrencies = setOf(
        "AFN", "ALL", "COP", "HUF", "IDR", "IQD", "IRR", "KPW", "LAK",
        "LBP", "MGA", "MMK", "PKR", "RSD", "SLL", "SOS", "SYP", "YER",
    )

    fun of(currencyCode: String?): Int {
        if (currencyCode.isNullOrBlank()) return DEFAULT
        val code = currencyCode.trim().uppercase(java.util.Locale.US)
        if (code in wholeUnitCurrencies) return 0
        val digits = runCatching {
            java.util.Currency.getInstance(code).defaultFractionDigits
        }.getOrNull() ?: return DEFAULT
        return if (digits < 0) DEFAULT else digits
    }
}
