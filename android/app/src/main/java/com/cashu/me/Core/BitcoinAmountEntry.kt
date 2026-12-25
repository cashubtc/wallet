package com.cashu.me.Core

import kotlin.math.roundToLong

internal data class BitcoinAmountEntryContext(
    val primary: AmountDisplayPrimary,
    val btcPrice: Double,
    /** How many decimals the fiat currency has: 2 for dollars, none for yen or won. */
    val fiatDecimals: Int = FiatDecimals.DEFAULT,
) {
    /** Decimals the keypad takes for this entry: none for sats, the currency's own for fiat. */
    val keypadDecimals: Int
        get() = if (primary == AmountDisplayPrimary.Fiat) fiatDecimals else 0
}

/**
 * Shared conversion boundary for sat-denominated amount-entry surfaces.
 *
 * The keypad keeps a unit-native raw string (integer sats, or fiat in the
 * currency's own decimals), while
 * quote and payment APIs always receive the represented sat value.
 */
internal object BitcoinAmountEntry {
    fun context(
        preferredPrimary: String,
        btcPrice: Double,
        fiatCurrencyCode: String? = null,
    ): BitcoinAmountEntryContext {
        val preferred = AmountDisplayPrimary.fromRaw(preferredPrimary)
        val effective = if (
            preferred == AmountDisplayPrimary.Fiat &&
            btcPrice.isFinite() &&
            btcPrice > 0.0
        ) {
            AmountDisplayPrimary.Fiat
        } else {
            AmountDisplayPrimary.Sats
        }
        return BitcoinAmountEntryContext(effective, btcPrice, FiatDecimals.of(fiatCurrencyCode))
    }

    fun amountSats(raw: String, context: BitcoinAmountEntryContext): Long =
        when (context.primary) {
            AmountDisplayPrimary.Sats -> UnitAmountEntry.baseUnits(raw, 0)
            AmountDisplayPrimary.Fiat -> fiatMinorUnitsToSats(
                minorUnits = UnitAmountEntry.baseUnits(raw, context.fiatDecimals),
                decimals = context.fiatDecimals,
                btcPrice = context.btcPrice,
            )
        }

    fun rawForSats(amountSats: Long, context: BitcoinAmountEntryContext): String {
        if (amountSats <= 0L) return ""
        return when (context.primary) {
            AmountDisplayPrimary.Sats -> amountSats.toString()
            AmountDisplayPrimary.Fiat -> {
                if (!context.btcPrice.isFinite() || context.btcPrice <= 0.0) return ""
                val minorUnits = (
                    amountSats.toDouble() /
                        SATS_PER_BITCOIN *
                        context.btcPrice *
                        minorUnitsPerWhole(context.fiatDecimals)
                    ).roundToLong()
                if (minorUnits !in 1..UnitAmountEntry.maxBaseUnits(context.fiatDecimals)) {
                    ""
                } else {
                    UnitAmountEntry.entryString(minorUnits, context.fiatDecimals)
                }
            }
        }
    }

    fun convert(
        raw: String,
        from: BitcoinAmountEntryContext,
        to: BitcoinAmountEntryContext,
    ): String {
        if (raw.isEmpty() || from.primary == to.primary) return raw
        return rawForSats(amountSats(raw, from), to)
    }

    private fun fiatMinorUnitsToSats(minorUnits: Long, decimals: Int, btcPrice: Double): Long {
        if (minorUnits <= 0L || !btcPrice.isFinite() || btcPrice <= 0.0) return 0L
        val sats = minorUnits.toDouble() /
            minorUnitsPerWhole(decimals) /
            btcPrice *
            SATS_PER_BITCOIN
        if (!sats.isFinite() || sats <= 0.0 || sats > Long.MAX_VALUE.toDouble()) return 0L
        return sats.roundToLong()
    }

    private fun minorUnitsPerWhole(decimals: Int): Double {
        var value = 1.0
        repeat(decimals.coerceAtLeast(0)) { value *= 10.0 }
        return value
    }

    private const val SATS_PER_BITCOIN = 100_000_000.0
}
