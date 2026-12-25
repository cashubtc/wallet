import Foundation

/// How the wallet writes an amount right now: which unit leads, how sats are
/// marked, and the price and currency behind the fiat side. Built from the
/// settings and the price, and handed over whole, so a screen never decides
/// for itself whether fiat is available. Android mirrors this type.
struct AmountDisplayContext: Equatable {
    /// The unit the user wants first. It leads only when `primary` agrees.
    let preferredPrimary: AmountDisplayPrimary
    let useBitcoinSymbol: Bool
    /// One bitcoin in `currencyCode`, or nil while no fiat may be shown.
    /// Never zero: that is `PriceService`'s way of saying there is no price.
    let btcPrice: Double?
    /// The currency `btcPrice` is quoted in.
    let currencyCode: String

    init(
        preferredPrimary: AmountDisplayPrimary = .sats,
        useBitcoinSymbol: Bool = false,
        btcPrice: Double? = nil,
        currencyCode: String = "USD"
    ) {
        self.preferredPrimary = preferredPrimary
        self.useBitcoinSymbol = useBitcoinSymbol
        self.btcPrice = btcPrice.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
        self.currencyCode = currencyCode
    }

    /// The unit that leads: fiat needs a price, so without one it is sats.
    var primary: AmountDisplayPrimary { btcPrice == nil ? .sats : preferredPrimary }

    /// What an amount of sats is worth in `currencyCode`, unrounded.
    func fiatValue(sats: UInt64) -> Double? {
        btcPrice.map { Double(sats) / 100_000_000.0 * $0 }
    }
}

extension AmountDisplayContext {
    /// The current settings and price. The currency is the price's own, never
    /// one whose price is still on its way.
    @MainActor
    init(
        settings: SettingsManager,
        price: PriceService,
        preferredPrimary: AmountDisplayPrimary? = nil
    ) {
        self.init(
            preferredPrimary: preferredPrimary ?? settings.amountDisplayPrimary,
            useBitcoinSymbol: settings.useBitcoinSymbol,
            btcPrice: settings.showFiatBalance ? price.btcPriceUSD : nil,
            currencyCode: price.currencyCode
        )
    }
}
