import Foundation

/// An amount being typed: the keypad's text and everything needed to read it.
///
/// `raw` counts whatever is being typed: sats, fiat in the currency's own
/// decimals, or the mint's own `unit`. Holding the text together with its unit
/// and price is what keeps the number on screen and the number that is sent the
/// same: digits can never be read under a unit they were not typed in. Quotes
/// and payments always take `baseUnits`.
///
/// A plain value with no SwiftUI in it, so a model can own one. Android mirrors
/// this type.
struct AmountEntry: Equatable {
    /// The typed text, in the grammar of `AmountFormatter`'s entry helpers.
    var raw = ""
    /// The mint unit the amount is in ("sat", "eur").
    var unit = "sat"
    var display = AmountDisplayContext()

    /// Only sats have a price, so only they can be typed in fiat.
    var isSat: Bool { CurrencyRegistry.isSatoshiUnit(unit) }

    /// What the digits count. A unit without a price is always typed as itself.
    var primary: AmountDisplayPrimary { isSat ? display.primary : .sats }

    var isFiat: Bool { primary == .fiat }

    /// Decimals the keypad takes: the currency's for fiat, else the mint unit's.
    var decimals: Int {
        isFiat
            ? AmountFormatter.fiatDecimals(for: display.currencyCode)
            : CurrencyRegistry.currency(forMintUnit: unit).decimals
    }

    /// The amount in the mint unit's smallest step: what is quoted and paid.
    var baseUnits: UInt64 {
        let typed = AmountFormatter.entryBaseUnits(raw: raw, decimals: decimals)
        return isFiat ? satsForFiat(typed) : typed
    }

    /// Nothing payable is typed: "", "0", "0.00", or fiat worth less than a sat.
    var isZero: Bool { baseUnits == 0 }

    func exceeds(_ balance: UInt64) -> Bool { baseUnits > balance }

    /// The same entry with other text.
    func withRaw(_ raw: String) -> AmountEntry {
        AmountEntry(raw: raw, unit: unit, display: display)
    }

    /// Seeded with an amount: the closest one the keypad can type. Fiat steps
    /// are coarser than sats, so it can differ by a few. Empty when the amount
    /// is worth less than one step or is too large to type.
    func filled(_ amount: UInt64) -> AmountEntry {
        let typed = isFiat ? fiatForSats(amount) : amount
        guard typed <= AmountFormatter.maxBaseUnits(decimals: decimals) else { return withRaw("") }
        return withRaw(AmountFormatter.entryString(baseUnits: typed, decimals: decimals))
    }

    /// Seeded with all of `balance` that can be typed. The closest fiat step
    /// can be worth more than the balance, which would make Max unpayable, so
    /// it steps down until it fits.
    func filledMax(_ balance: UInt64) -> AmountEntry {
        let typeable = AmountFormatter.maxBaseUnits(decimals: decimals)
        guard isFiat else { return filled(min(balance, typeable)) }
        var typed = min(fiatForSats(balance), typeable)
        while typed > 0, satsForFiat(typed) > balance { typed -= 1 }
        return withRaw(AmountFormatter.entryString(baseUnits: typed, decimals: decimals))
    }

    /// The entry carried into the wallet's current `unit` and `display`.
    ///
    /// Digits mean something else in another mint unit, so a new unit clears
    /// them. When what they count changes (sats to fiat, or another currency)
    /// they are rewritten to keep the amount. A new price alone keeps the text:
    /// typed fiat stays as typed and its sats move.
    ///
    /// - Parameter amount: the amount itself, where the text can only come
    ///   close to it (a Max quoted in sats while fiat is typed).
    func reexpressed(
        unit newUnit: String? = nil,
        display newDisplay: AmountDisplayContext,
        amount: UInt64? = nil
    ) -> AmountEntry {
        let next = AmountEntry(raw: raw, unit: newUnit ?? unit, display: newDisplay)
        let amount = amount ?? baseUnits
        guard !raw.isEmpty || amount > 0 else { return next }
        guard next.unit.lowercased() == unit.lowercased() else { return next.withRaw("") }
        let sameDigits = next.primary == primary
            && (!isFiat || next.display.currencyCode == display.currencyCode)
        return sameDigits ? next : next.filled(amount)
    }

    private func satsForFiat(_ minorUnits: UInt64) -> UInt64 {
        guard let price = display.btcPrice else { return 0 }
        let sats = (Double(minorUnits) / minorUnitsPerWhole / price * 100_000_000.0).rounded()
        guard sats.isFinite, sats < Double(UInt64.max) else { return 0 }
        return UInt64(sats)
    }

    private func fiatForSats(_ sats: UInt64) -> UInt64 {
        guard let fiat = display.fiatValue(sats: sats) else { return 0 }
        let minorUnits = (fiat * minorUnitsPerWhole).rounded()
        guard minorUnits.isFinite, minorUnits < Double(UInt64.max) else { return .max }
        return UInt64(minorUnits)
    }

    private var minorUnitsPerWhole: Double {
        (0..<decimals).reduce(1.0) { value, _ in value * 10 }
    }
}
