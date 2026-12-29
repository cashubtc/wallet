package com.cashu.me.ui.send

import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.BitcoinAmountEntry
import com.cashu.me.Core.BitcoinAmountEntryContext
import com.cashu.me.Core.UnitAmountEntry

internal typealias UnifiedSendEntryContext = BitcoinAmountEntryContext

internal enum class UnifiedSendAmountValidation {
    Empty,
    InsufficientBalance,
    Valid,
}

/**
 * Conversion boundary for unified Send's sat-denominated payment rails.
 *
 * The keypad keeps a unit-native raw string (integer sats, or fiat in the
 * currency's own decimals), while
 * quotes and payments always receive the converted sat value.
 */
internal object UnifiedSendAmountEntry {
    fun context(
        preferredPrimary: String,
        btcPrice: Double,
        fiatCurrencyCode: String? = null,
    ): UnifiedSendEntryContext =
        BitcoinAmountEntry.context(preferredPrimary, btcPrice, fiatCurrencyCode)

    fun amountSats(raw: String, context: UnifiedSendEntryContext): Long =
        BitcoinAmountEntry.amountSats(raw, context)

    fun rawForSats(amountSats: Long, context: UnifiedSendEntryContext): String =
        BitcoinAmountEntry.rawForSats(amountSats, context)

    /**
     * Fiat minor units cannot represent every sat balance exactly. Pick the closest
     * keypad value that never exceeds the balance so Send Max remains valid.
     */
    fun maxRawForBalance(balanceSats: Long, context: UnifiedSendEntryContext): String {
        var raw = rawForSats(balanceSats, context)
        if (context.primary != AmountDisplayPrimary.Fiat) return raw
        var minorUnits = UnitAmountEntry.baseUnits(raw, context.fiatDecimals)
        while (minorUnits > 0L && amountSats(raw, context) > balanceSats) {
            minorUnits -= 1L
            raw = UnitAmountEntry.entryString(minorUnits, context.fiatDecimals)
        }
        return raw
    }

    fun convert(
        raw: String,
        from: UnifiedSendEntryContext,
        to: UnifiedSendEntryContext,
    ): String = BitcoinAmountEntry.convert(raw, from, to)

    fun validation(amountSats: Long, balanceSats: Long): UnifiedSendAmountValidation =
        when {
            amountSats <= 0L -> UnifiedSendAmountValidation.Empty
            amountSats > balanceSats -> UnifiedSendAmountValidation.InsufficientBalance
            else -> UnifiedSendAmountValidation.Valid
        }

    /**
     * Whether the amount step may go on to review. A shortfall blocks it only
     * when no other source could pay: starting from Savings with the route
     * row on review, the user can still reach it and pay from Spending
     * (docs/product/onchain-wallet.md §5; iOS parity).
     */
    fun canContinue(validation: UnifiedSendAmountValidation, anotherRailCanPay: Boolean): Boolean =
        validation == UnifiedSendAmountValidation.Valid ||
            (anotherRailCanPay && validation == UnifiedSendAmountValidation.InsufficientBalance)

}
