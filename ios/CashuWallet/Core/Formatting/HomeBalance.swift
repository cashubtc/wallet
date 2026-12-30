import Foundation

// MARK: - Home Balance Ordering

/// Ordering for the multi-unit home balance pager. Sat is always first (the
/// wallet's base unit and identity); every other unit the user actually holds a
/// positive balance in follows, sorted. A wallet with only sat — or no non-sat
/// balance — yields just `["sat"]`, so the home shows its single hero unchanged.
enum HomeBalance {
    /// The Home balance's spoken split between the two sources, once
    /// Savings exists (onchain-wallet.md §2). Always "sats", never a bare ₿.
    static func spokenSplit(spendingSat: UInt64, savingsSat: UInt64, locale: Locale = .current) -> String {
        "Spending \(AmountFormatter.grouped(spendingSat, locale: locale)) sats, "
            + "Savings \(AmountFormatter.grouped(savingsSat, locale: locale)) sats"
    }

    static func homeBalanceUnits(_ balancesByUnit: [String: UInt64]) -> [String] {
        let nonSat = balancesByUnit
            .filter { $0.key.lowercased() != "sat" && $0.value > 0 }
            .keys
            .sorted()
        return ["sat"] + nonSat
    }

    /// Resolves a stored/last-viewed unit against the currently available units,
    /// falling back to "sat" when that unit no longer carries a balance.
    static func resolvedUnit(_ unit: String, in units: [String]) -> String {
        units.contains(unit) ? unit : "sat"
    }

    /// Held funds stay visible when the active mint's payment options change.
    static func showsUnitPager(balancesByUnit: [String: UInt64]) -> Bool {
        homeBalanceUnits(balancesByUnit).count > 1
    }
}

// MARK: - Home Balance Cycle

/// What the home balance shows. Tapping it steps the sat page through
/// bitcoin → fiat → hidden (skipping fiat when there's no fiat line) and every
/// other unit page through unit → hidden. Hidden is one switch for all pages.
enum HomeBalanceStep: Equatable {
    /// Bitcoin on the sat page, the page's own unit elsewhere.
    case unit
    case fiat
    case hidden
}

enum HomeBalanceCycle {
    static let hiddenLabel = "Balance hidden"

    /// The step on screen. Fiat comes from the effective primary, not the
    /// stored preference, so a price that drops out reads as the unit step and
    /// the next tap hides rather than landing on a fiat line that isn't there.
    static func current(
        isHidden: Bool,
        effectivePrimary: AmountDisplayPrimary,
        isSatPage: Bool
    ) -> HomeBalanceStep {
        if isHidden { return .hidden }
        return isSatPage && effectivePrimary == .fiat ? .fiat : .unit
    }

    static func next(after step: HomeBalanceStep, hasFiat: Bool, isSatPage: Bool) -> HomeBalanceStep {
        switch step {
        case .unit: isSatPage && hasFiat ? .fiat : .hidden
        case .fiat: .hidden
        case .hidden: .unit
        }
    }

    /// The settings a step writes. Hiding keeps the stored primary; showing
    /// again always lands on bitcoin, from any page.
    static func settings(
        for step: HomeBalanceStep,
        keeping primary: AmountDisplayPrimary
    ) -> (primary: AmountDisplayPrimary, hidden: Bool) {
        switch step {
        case .unit: (.sats, false)
        case .fiat: (.fiat, false)
        case .hidden: (primary, true)
        }
    }

    /// What the next tap does, phrased for "Double tap to …" and the named
    /// accessibility action. `unitName` is "sats" or the page's currency code.
    static func actionPhrase(for next: HomeBalanceStep, fiatText: String?, unitName: String) -> String {
        switch next {
        case .hidden: "hide balance"
        case .fiat: "make \(fiatText ?? "fiat") primary"
        case .unit: "show balance in \(unitName)"
        }
    }
}
