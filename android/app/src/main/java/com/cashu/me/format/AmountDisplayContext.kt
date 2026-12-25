package com.cashu.me.format

import com.cashu.me.settings.SettingsState

/**
 * How the wallet writes an amount right now: which unit leads, how sats are
 * marked, and the price and currency behind the fiat side. Built once per
 * screen from the settings and the price, and handed down whole, so a screen
 * never decides for itself whether fiat is available. iOS mirrors this type.
 */
data class AmountDisplayContext(
    /** The unit the user wants first. It leads only when [primary] agrees. */
    val preferredPrimary: AmountDisplayPrimary = AmountDisplayPrimary.Sats,
    val useBitcoinSymbol: Boolean = false,
    /** One bitcoin in [currencyCode], or null while no fiat may be shown. */
    val btcPrice: Double? = null,
    /** The currency [btcPrice] is quoted in. */
    val currencyCode: String = "USD",
) {
    init {
        require(btcPrice == null || (btcPrice.isFinite() && btcPrice > 0.0)) { "No price is null, never zero." }
    }

    /** The unit that leads: fiat needs a price, so without one it is sats. */
    val primary: AmountDisplayPrimary
        get() = if (btcPrice == null) AmountDisplayPrimary.Sats else preferredPrimary

    companion object {
        /**
         * The current settings and price. The currency is the price's own, never
         * the one just picked in Settings, whose price may still be on its way.
         */
        fun of(
            settings: SettingsState,
            price: PriceState,
            preferredPrimary: String = settings.amountDisplayPrimary,
        ): AmountDisplayContext = AmountDisplayContext(
            preferredPrimary = AmountDisplayPrimary.fromRaw(preferredPrimary),
            useBitcoinSymbol = settings.useBitcoinSymbol,
            btcPrice = price.btcPrice.takeIf { settings.showFiatBalance && it.isFinite() && it > 0.0 },
            currencyCode = price.currencyCode,
        )
    }
}
