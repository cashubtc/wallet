import Foundation

struct AmountDisplayText {
    let primary: String
    let secondary: String?
    let effectivePrimary: AmountDisplayPrimary
    /// [primary] decomposed, so a hero can subordinate the unit rather than
    /// setting it at the same size, weight and ink as the digits.
    let primaryParts: AmountParts

    /// - Parameter primaryParts: parsed from `primary` unless given.
    init(
        primary: String,
        secondary: String?,
        effectivePrimary: AmountDisplayPrimary,
        primaryParts: AmountParts? = nil
    ) {
        self.primary = primary
        self.secondary = secondary
        self.effectivePrimary = effectivePrimary
        self.primaryParts = primaryParts ?? AmountParts.parse(primary)
    }
}

/// A money value decomposed into its numerals and its unit.
///
/// The unit is deliberately *not* joined into the numeral string, because a
/// joined string cannot be typeset: the unit ends up at the same size, weight
/// and ink as the digits, occupying about a third of the lockup while carrying
/// none of the information. `AmountLockup` composes the two runs with the unit
/// subordinated; see DESIGN.md, The Lockup Rule.
///
/// [joined] reproduces exactly what the string API returns, which is what lets
/// the split be verified against the existing formatter tests rather than
/// trusted.
struct AmountParts: Equatable {

    /// Where the unit sits, and — because the two coincide throughout this app
    /// — what *kind* of unit it is. A prefix is always a symbol (`₿`, `$`) and a
    /// suffix is always a word (`sat`, `USD`), and the two want opposite
    /// typographic treatment: a symbol stays at full ink tucked tight to the
    /// digits, a word steps down in size, weight and ink.
    enum Affix: Equatable {
        case none
        case prefix(String)
        case suffix(String)
    }

    var value: String
    var affix: Affix

    var joined: String {
        switch affix {
        case .none: value
        case .prefix(let symbol): symbol + value
        case .suffix(let word): value + " " + word
        }
    }

    /// Recovers the split from an already-joined string.
    ///
    /// A compatibility shim, not the preferred path — producers that know the
    /// unit should say so structurally. It exists because some amount strings
    /// arrive already assembled (converted fiat from `PriceService`, mint-unit
    /// amounts from `CurrencyAmount`), and without it those would render with
    /// the unit at full size and ink while every other amount in the app
    /// subordinated it. A quiet inconsistency is worse than a conservative parse.
    ///
    /// Deliberately conservative: a trailing space-delimited run with no digits
    /// is a unit word, a leading run of non-digits that isn't merely a sign is a
    /// symbol, and anything else is left whole.
    static func parse(_ joined: String) -> AmountParts {
        if let space = joined.lastIndex(of: " "), space < joined.index(before: joined.endIndex) {
            let tail = String(joined[joined.index(after: space)...])
            if !tail.contains(where: \.isNumber) {
                return AmountParts(value: String(joined[..<space]), affix: .suffix(tail))
            }
        }
        let lead = String(joined.prefix { !$0.isNumber })
        if !lead.isEmpty, lead.contains(where: { $0 != "-" && $0 != "+" && $0 != " " }) {
            return AmountParts(value: String(joined.dropFirst(lead.count)), affix: .prefix(lead))
        }
        return AmountParts(value: joined, affix: .none)
    }

    /// VoiceOver form. Never reads a bare `₿`, which announces as nothing
    /// useful; the symbol is a visual shorthand for the word.
    var spoken: String {
        switch affix {
        case .none: value
        case .prefix("₿"): "\(value) sats"
        case .prefix(let symbol): "\(symbol)\(value)"
        case .suffix(let word): "\(value) \(word)"
        }
    }
}

enum AmountFormatter {
    private static let formatterCache = AmountNumberFormatterCache()

    /// Private mode's stand-in for numerals: always four asterisks, whatever the
    /// amount, so the length never hints at it.
    static let hiddenDigits = "****"

    /// Spoken in place of a row amount while balances are hidden.
    static let hiddenRowAmountAccessibility = "amount hidden"

    /// A hidden home balance on every page: the asterisks alone, with no ₿,
    /// sat or currency symbol. Built from structure, never parsed: with no
    /// digits to anchor on, `AmountParts.parse` would read it all as a prefix.
    static let hiddenBalanceParts = AmountParts(value: hiddenDigits, affix: .none)

    /// A whole number grouped the way the device's region writes it: "1,337"
    /// in the US, "1.337" in Germany and Spain, "1 337" in Sweden. Never a
    /// fixed separator, which reads as a decimal point on comma-decimal locales.
    static func grouped(_ value: UInt64, locale: Locale = .current) -> String {
        formatterCache.formatInteger(value, locale: locale)
    }

    /// Sats decomposed for typesetting. The canonical source; `sats(_:…)` is
    /// this joined back up.
    static func satsParts(
        _ sats: UInt64,
        useBitcoinSymbol: Bool,
        locale: Locale = .current
    ) -> AmountParts {
        AmountParts(
            value: grouped(sats, locale: locale),
            affix: useBitcoinSymbol ? .prefix("₿") : .suffix("sat")
        )
    }

    /// - Parameter includeUnit: suppresses the trailing `sat` **word** only.
    ///   The `₿` prefix is the unit in symbol mode and is kept either way, so a
    ///   caller appending its own suffix never renders a doubled unit. This is
    ///   a deliberate contract, pinned by `testNoUnitBitcoinSymbolMode`.
    static func sats(
        _ sats: UInt64,
        useBitcoinSymbol: Bool,
        includeUnit: Bool = true,
        locale: Locale = .current
    ) -> String {
        let parts = satsParts(sats, useBitcoinSymbol: useBitcoinSymbol, locale: locale)
        switch parts.affix {
        case .suffix where !includeUnit:
            return parts.value
        default:
            return parts.joined
        }
    }

    /// Fiat the way the device's region writes it: its separators, and where
    /// it puts the currency symbol. USD reads "$1,234.50" in the US,
    /// "1.234,50 $" in Germany and "US$1,234.50" in Britain. The currency
    /// decides the decimals ("¥1,235", "BHD 1,234.500"), so `fractionDigits`
    /// is only for callers that know better (a mint unit's own precision).
    static func fiat(
        _ amount: Double,
        currencyCode: String,
        locale: Locale = .current,
        fractionDigits: Int? = nil
    ) -> String {
        formatterCache.formatCurrency(
            amount,
            currencyCode: currencyCode,
            locale: locale,
            fractionDigits: fractionDigits ?? fiatDecimals(for: currencyCode)
        )
    }

    /// Fiat decomposed for typesetting.
    ///
    /// Kept alongside `fiat(_:currencyCode:)` rather than replacing it: the
    /// region decides the spacing between symbol and number ("1.234,50 €",
    /// "CHF 60.00"), which the lockup sets with its own gap, so the joined
    /// parts match the full string up to that space.
    /// `testFiatPartsMatchFiatForEveryCurrency` holds the two together.
    static func fiatParts(
        _ amount: Double,
        currencyCode: String,
        locale: Locale = .current
    ) -> AmountParts {
        formatterCache.formatCurrencyParts(
            amount,
            currencyCode: currencyCode,
            locale: locale,
            fractionDigits: fiatDecimals(for: currencyCode)
        )
    }

    /// Where this currency's symbol sits in the device's region, and what it is.
    static func currencyAffix(currencyCode: String, locale: Locale = .current) -> AmountParts.Affix {
        formatterCache.currencyAffix(
            currencyCode: currencyCode,
            locale: locale,
            fractionDigits: fiatDecimals(for: currencyCode)
        )
    }

    /// Converts sats at the supplied BTC price and formats the selected fiat
    /// currency. A missing/non-positive price produces no conversion, and
    /// neither does a result under the currency's smallest shown unit (a cent,
    /// or one yen) — dust would render as a misleading "$0.00", so it is
    /// hidden instead.
    static func fiat(sats: UInt64, btcPrice: Double?, currencyCode: String) -> String? {
        guard let btcPrice, btcPrice > 0 else { return nil }
        let value = Double(sats) / 100_000_000.0 * btcPrice
        guard value >= smallestFiatUnit(currencyCode) else { return nil }
        return fiat(value, currencyCode: currencyCode)
    }

    /// Fraction digits the platform writes for a currency: 2 for USD and EUR,
    /// 0 for JPY, KRW, VND, IDR and HUF, 3 for BHD. The region only decides
    /// the separators and where the symbol goes, never how many decimals.
    static func fiatDecimals(for currencyCode: String) -> Int {
        formatterCache.currencyFractionDigits(currencyCode)
    }

    /// The smallest amount a currency shows: 0.01 for USD, 1 for JPY.
    static func smallestFiatUnit(_ currencyCode: String) -> Double {
        pow(10, -Double(fiatDecimals(for: currencyCode)))
    }

    /// The single source of truth for primary/secondary wallet amount ordering.
    /// Fiat preference falls back to sats until a live/cached price is available.
    static func displayText(
        amountSats: UInt64,
        preferredPrimary: AmountDisplayPrimary,
        showFiat: Bool,
        btcPrice: Double?,
        currencyCode: String,
        useBitcoinSymbol: Bool
    ) -> AmountDisplayText {
        let fiatText = showFiat
            ? fiat(sats: amountSats, btcPrice: btcPrice, currencyCode: currencyCode)
            : nil
        let satsText = sats(amountSats, useBitcoinSymbol: useBitcoinSymbol)
        let effectivePrimary: AmountDisplayPrimary =
            preferredPrimary == .fiat && fiatText == nil ? .sats : preferredPrimary

        switch effectivePrimary {
        case .fiat:
            return AmountDisplayText(primary: fiatText ?? satsText, secondary: satsText, effectivePrimary: effectivePrimary)
        case .sats:
            return AmountDisplayText(primary: satsText, secondary: fiatText, effectivePrimary: effectivePrimary)
        }
    }

    /// Formats an amount in its native mint unit. Bitcoin-denominated aliases
    /// share the Home balance's sats/fiat ordering; fiat and custom mint units
    /// remain in their native denomination because a BTC spot price cannot
    /// convert them correctly. A positive sub-cent Bitcoin amount uses a
    /// "less than one cent" label so a fiat preference never silently flips
    /// an individual transaction back to sats.
    static func displayMintUnitAmount(
        amount: UInt64,
        unit: String,
        preferredPrimary: AmountDisplayPrimary,
        showFiat: Bool,
        btcPrice: Double?,
        currencyCode: String,
        useBitcoinSymbol: Bool
    ) -> AmountDisplayText {
        guard CurrencyRegistry.isSatoshiUnit(unit) else {
            return AmountDisplayText(
                primary: CurrencyAmount(
                    value: amount,
                    currency: CurrencyRegistry.currency(forMintUnit: unit)
                ).formatted(),
                secondary: nil,
                effectivePrimary: .sats
            )
        }

        let display = displayText(
            amountSats: amount,
            preferredPrimary: preferredPrimary,
            showFiat: showFiat,
            btcPrice: btcPrice,
            currencyCode: currencyCode,
            useBitcoinSymbol: useBitcoinSymbol
        )

        guard showFiat,
              amount > 0,
              let btcPrice,
              btcPrice.isFinite,
              btcPrice > 0,
              Double(amount) / 100_000_000.0 * btcPrice < smallestFiatUnit(currencyCode) else {
            return display
        }

        let fiatThreshold = "<\(fiat(smallestFiatUnit(currencyCode), currencyCode: currencyCode))"
        let satsText = sats(amount, useBitcoinSymbol: useBitcoinSymbol)
        switch preferredPrimary {
        case .fiat:
            return AmountDisplayText(
                primary: fiatThreshold,
                secondary: satsText,
                effectivePrimary: .fiat
            )
        case .sats:
            return AmountDisplayText(
                primary: satsText,
                secondary: fiatThreshold,
                effectivePrimary: .sats
            )
        }
    }

    /// One amount in its mint unit, on one line: "1,234 sat", "$1.23",
    /// "4,200 PTS". The one place that knows sats are written apart from the
    /// units a mint defines itself.
    static func mintUnitText(_ amount: UInt64, unit: String, useBitcoinSymbol: Bool) -> String {
        CurrencyRegistry.isSatoshiUnit(unit)
            ? sats(amount, useBitcoinSymbol: useBitcoinSymbol)
            : CurrencyAmount(value: amount, currency: CurrencyRegistry.currency(forMintUnit: unit)).formatted()
    }

    /// An amount with its conversion under it, in the order the user prefers.
    /// Only sats have a price: an amount in a mint's own unit stands alone.
    static func displayText(
        amount: UInt64,
        unit: String = "sat",
        display: AmountDisplayContext
    ) -> AmountDisplayText {
        displayText(amount: amount, unit: unit, display: display, belowOneStep: nil)
    }

    /// One payment's amount, as `displayText`. A positive one worth less than
    /// the currency's smallest step uses a "less than" label so a fiat
    /// preference never silently flips an individual transaction to sats.
    static func displayMintUnitAmount(
        amount: UInt64,
        unit: String,
        display: AmountDisplayContext
    ) -> AmountDisplayText {
        let threshold = fiat(smallestFiatUnit(display.currencyCode), currencyCode: display.currencyCode)
        return displayText(
            amount: amount,
            unit: unit,
            display: display,
            belowOneStep: amount > 0 ? "<\(threshold)" : nil
        )
    }

    private static func displayText(
        amount: UInt64,
        unit: String,
        display: AmountDisplayContext,
        belowOneStep: String?
    ) -> AmountDisplayText {
        let ownText = mintUnitText(amount, unit: unit, useBitcoinSymbol: display.useBitcoinSymbol)
        guard CurrencyRegistry.isSatoshiUnit(unit), display.btcPrice != nil,
              let fiatText = fiatText(amount: amount, unit: unit, display: display) ?? belowOneStep else {
            return AmountDisplayText(primary: ownText, secondary: nil, effectivePrimary: .sats)
        }
        switch display.preferredPrimary {
        case .fiat: return AmountDisplayText(primary: fiatText, secondary: ownText, effectivePrimary: .fiat)
        case .sats: return AmountDisplayText(primary: ownText, secondary: fiatText, effectivePrimary: .sats)
        }
    }

    /// What an amount is worth in the user's currency, for a line of its own.
    /// Nil with no price, for a mint's own unit, and for less than the currency
    /// shows.
    static func fiatText(amount: UInt64, unit: String = "sat", display: AmountDisplayContext) -> String? {
        guard CurrencyRegistry.isSatoshiUnit(unit) else { return nil }
        return fiat(sats: amount, btcPrice: display.btcPrice, currencyCode: display.currencyCode)
    }

    /// An amount being typed, with its conversion under it. The typed side
    /// reads as typed; the other side is a settled amount, so it keeps its full
    /// fraction and shows "$0.00" rather than going away while small values are
    /// typed.
    ///
    /// - Parameter amount: the amount itself, where the text can only come
    ///   close to it (a Max quoted in sats while fiat is typed).
    static func displayEntry(_ entry: AmountEntry, amount: UInt64? = nil) -> AmountDisplayText {
        let display = entry.display
        let amount = amount ?? entry.baseUnits
        let secondary: String?
        if entry.isFiat {
            secondary = sats(amount, useBitcoinSymbol: display.useBitcoinSymbol)
        } else if entry.isSat, let value = display.fiatValue(sats: amount) {
            secondary = fiat(value, currencyCode: display.currencyCode)
        } else {
            secondary = nil
        }
        let parts = entryParts(entry)
        return AmountDisplayText(
            primary: parts.joined,
            secondary: secondary,
            effectivePrimary: entry.primary,
            primaryParts: parts
        )
    }

    /// An amount being typed, decomposed for the entry hero. Fiat reads exactly
    /// as typed, trailing separator and zeros included, so the hero doesn't
    /// jump while the user is still keying.
    static func entryParts(_ entry: AmountEntry) -> AmountParts {
        if entry.isFiat {
            return AmountParts(
                value: partialFiatNumber(entry.raw),
                affix: currencyAffix(currencyCode: entry.display.currencyCode)
            )
        }
        if entry.isSat {
            return satsParts(entry.baseUnits, useBitcoinSymbol: entry.display.useBitcoinSymbol)
        }
        return .parse(mintUnitText(entry.baseUnits, unit: entry.unit, useBitcoinSymbol: false))
    }

    // MARK: - Live amount entry (sats or fiat)
    //
    // The keypad writes a single `amountString` that types left-to-right like a
    // normal number: digits build the integer part ("2" -> "21") and the decimal
    // key arms the fraction ("21." -> "21.50"). "21" is therefore twenty-one
    // whole units, never twenty-one minor units. What the string *means* depends
    // on the active entry unit — sats in sats mode, the user's fiat in fiat mode
    // — and these helpers are the single source of truth for that pipeline so
    // every entry screen stays thin.
    //
    // Fiat is a unit with its currency's decimals (two for USD, none for
    // JPY), so it delegates to the `decimals:` helpers below rather than
    // carrying a second copy of the accumulator (mirrors Android
    // BitcoinAmountEntry -> UnitAmountEntry).

    /// The locale's decimal separator ("," or "."), shown on the keypad's
    /// decimal key and when rendering a partially typed amount.
    static var decimalSeparator: String {
        Locale.current.decimalSeparator ?? "."
    }

    /// The separator stored *inside* a raw entry string, on every locale, so a
    /// raw means the same thing on any device and matches Android byte for byte.
    /// Localization happens at display time.
    static let entrySeparator = "."

    /// Fraction digits the keypad offers for a display-flip entry unit. A
    /// currency without minor units (JPY, KRW) gets no decimal key.
    static func entryDecimals(for unit: AmountDisplayPrimary, currencyCode: String) -> Int {
        switch unit {
        case .sats: return 0
        case .fiat: return fiatDecimals(for: currencyCode)
        }
    }

    /// Fraction digits the keypad offers, in the user's fiat currency.
    @MainActor
    static func entryDecimals(for unit: AmountDisplayPrimary) -> Int {
        entryDecimals(for: unit, currencyCode: PriceService.shared.currencyCode)
    }

    /// Satoshis represented by a typed string in the given entry unit at `btcPrice`.
    static func entrySats(
        raw: String,
        unit: AmountDisplayPrimary,
        btcPrice: Double,
        currencyCode: String
    ) -> UInt64 {
        switch unit {
        case .sats:
            return entryBaseUnits(raw: raw, decimals: 0)
        case .fiat:
            let decimals = fiatDecimals(for: currencyCode)
            let minorUnits = entryBaseUnits(raw: raw, decimals: decimals)
            return fiatToSats(Double(minorUnits) / Double(pow10(decimals)), btcPrice: btcPrice)
        }
    }

    /// Satoshis represented by a typed string in the given entry unit.
    @MainActor
    static func entrySats(raw: String, unit: AmountDisplayPrimary) -> UInt64 {
        entrySats(
            raw: raw,
            unit: unit,
            btcPrice: PriceService.shared.btcPriceUSD,
            currencyCode: PriceService.shared.currencyCode
        )
    }

    /// Raw entry string for a maximum satoshis balance in `unit`, guaranteed
    /// never to convert back to more than `maxSats`. Fiat entry is coarser than
    /// sats, so the rounded conversion can land above the balance and leave a
    /// Send Max fill unsendable; trimming one minor unit (a cent, a yen) at a
    /// time keeps it within the limit (Android
    /// `UnifiedSendAmountEntry.maxRawForBalance` parity).
    static func maxEntryString(
        maxSats: UInt64,
        unit: AmountDisplayPrimary,
        btcPrice: Double,
        currencyCode: String
    ) -> String {
        guard maxSats > 0 else { return "" }
        switch unit {
        case .sats:
            return String(maxSats)
        case .fiat:
            guard btcPrice.isFinite, btcPrice > 0 else { return "" }
            let decimals = fiatDecimals(for: currencyCode)
            let fiatValue = Double(maxSats) / 100_000_000.0 * btcPrice
            var minorUnits = entryBaseUnits(
                raw: fiatEntryString(fiatValue, decimals: decimals),
                decimals: decimals
            )
            var raw = entryString(baseUnits: minorUnits, decimals: decimals)
            while minorUnits > 0,
                  entrySats(raw: raw, unit: .fiat, btcPrice: btcPrice, currencyCode: currencyCode) > maxSats {
                minorUnits -= 1
                raw = entryString(baseUnits: minorUnits, decimals: decimals)
            }
            return raw
        }
    }

    /// Raw entry string for a maximum satoshis balance using the active
    /// `PriceService` rate.
    @MainActor
    static func maxEntryString(maxSats: UInt64, unit: AmountDisplayPrimary) -> String {
        maxEntryString(
            maxSats: maxSats,
            unit: unit,
            btcPrice: PriceService.shared.btcPriceUSD,
            currencyCode: PriceService.shared.currencyCode
        )
    }

    private static func fiatToSats(_ fiat: Double, btcPrice: Double) -> UInt64 {
        guard btcPrice.isFinite, btcPrice > 0, fiat > 0 else { return 0 }
        let sats = (fiat / btcPrice * 100_000_000.0).rounded()
        guard sats.isFinite, sats >= 0, sats < Double(UInt64.max) else { return 0 }
        return UInt64(sats)
    }

    // MARK: - Live amount entry in an explicit mint unit
    //
    // A mint *account* unit (sat, eur, usd, or a custom string) is entered
    // directly in that unit — no BTC-price conversion. `decimals` comes from the
    // unit's `Currency` (0 for sat/custom, 2 for usd/eur), and is what decides
    // whether the keypad renders a decimal key at all.
    //
    // Raw grammar (the separator is always `entrySeparator`):
    //
    //     raw  := "" | INT | INT "." | INT "." FRAC
    //     INT  := "0" | [1-9][0-9]{0,11}
    //     FRAC := [0-9]{0,decimals}
    //
    // The trailing "." *is* the "fraction armed" state, so a screen needs no
    // extra flag beyond the raw String it already holds.

    /// The integer base-unit value of a typed string for a unit with `decimals`
    /// fraction digits ("21", 2 -> 2100; "21.5", 2 -> 2150; "500", 0 -> 500).
    static func entryBaseUnits(raw: String, decimals: Int) -> UInt64 {
        guard !raw.isEmpty else { return 0 }
        let places = clampDecimals(decimals)
        let ceiling = maxBaseUnits(decimals: places)
        let parts = raw.split(
            separator: Character(entrySeparator),
            omittingEmptySubsequences: false
        )
        let wholeDigits = String((parts.first ?? "").filter(\.isNumber)).drop { $0 == "0" }
        // An over-long raw can only arrive pre-seeded; clamp rather than letting
        // the parse fail into a silent zero.
        guard wholeDigits.count <= maxIntegerDigits else { return ceiling }
        let whole = UInt64(wholeDigits) ?? 0
        guard places > 0 else { return Swift.min(whole, ceiling) }

        let typed = parts.count > 1 ? String(parts[1].filter(\.isNumber)) : ""
        let padded = String((typed + String(repeating: "0", count: places)).prefix(places))
        let value = whole * pow10(places) + (UInt64(padded) ?? 0)
        return Swift.min(value, ceiling)
    }

    /// Append a keypad digit. Digits build the integer part left-to-right; once
    /// the fraction is armed they fill it, up to the unit's precision. Returns
    /// the unchanged string when the key is rejected (so the caller can skip the
    /// haptic).
    static func entryAppendUnit(_ key: String, to raw: String, decimals: Int) -> String {
        guard key.count == 1, let ch = key.first, ch.isNumber else { return raw }
        if let separator = raw.firstIndex(of: Character(entrySeparator)) {
            // Fraction armed: fill it to `decimals` digits, then stop.
            let typed = raw.distance(from: raw.index(after: separator), to: raw.endIndex)
            guard typed < clampDecimals(decimals) else { return raw }
            return raw + key
        }
        // Integer part — a lone leading zero is replaced, never extended.
        guard raw != "0", !raw.isEmpty else { return key }
        guard raw.count < maxIntegerDigits else { return raw }
        return raw + key
    }

    /// Arm the fraction. Inert for a 0-decimal unit (which renders no decimal
    /// key) and for a raw that already carries a separator; on an empty pad it
    /// opens with a leading zero, so "." "5" reads as "0.5".
    static func entryAppendSeparatorUnit(_ raw: String, decimals: Int) -> String {
        guard clampDecimals(decimals) > 0 else { return raw }
        guard !raw.contains(entrySeparator) else { return raw }
        guard !raw.isEmpty else { return "0" + entrySeparator }
        return raw + entrySeparator
    }

    /// Remove the last keypad input. A plain character drop, so the separator
    /// falls off in its turn: "21.5" -> "21." -> "21" -> "2" -> "".
    static func entryBackspaceUnit(_ raw: String) -> String {
        String(raw.dropLast())
    }

    /// The typed-entry string for a base-unit amount — the inverse of
    /// `entryBaseUnits`, in minimal form so a seeded whole amount looks like
    /// something the user could have typed (600, 2 -> "6"; 610, 2 -> "6.10").
    /// Empty for a zero amount so the keypad shows its placeholder.
    static func entryString(baseUnits: UInt64, decimals: Int) -> String {
        guard baseUnits > 0 else { return "" }
        let places = clampDecimals(decimals)
        guard places > 0 else { return String(baseUnits) }
        let scale = pow10(places)
        let whole = baseUnits / scale
        let fraction = baseUnits % scale
        guard fraction > 0 else { return String(whole) }
        let padded = String(format: "%0\(places)d", Int(fraction))
        return "\(whole)\(entrySeparator)\(padded)"
    }

    /// The largest amount the entry grammar can express for a unit.
    static func maxBaseUnits(decimals: Int) -> UInt64 {
        pow10(maxIntegerDigits + clampDecimals(decimals)) - 1
    }

    /// Ceiling on the integer part, so a held key can't run past sane bounds.
    private static let maxIntegerDigits = 12

    /// Keeps `10^(maxIntegerDigits + decimals)` inside `UInt64` for any unit.
    private static let maxDecimals = 6

    private static func clampDecimals(_ decimals: Int) -> Int {
        Swift.min(Swift.max(decimals, 0), maxDecimals)
    }

    private static func pow10(_ exponent: Int) -> UInt64 {
        var value: UInt64 = 1
        for _ in 0..<exponent { value *= 10 }
        return value
    }

    /// Re-express a typed string when the entry unit flips, preserving the
    /// amount through sats so the displayed value stays economically equal.
    @MainActor
    static func entryConverted(raw: String, from: AmountDisplayPrimary, to: AmountDisplayPrimary) -> String {
        guard from != to, !raw.isEmpty else { return raw }
        let sats = entrySats(raw: raw, unit: from)
        guard sats > 0 else { return "" }
        switch to {
        case .sats:
            return String(sats)
        case .fiat:
            return fiatEntryString(
                PriceService.shared.satsToFiat(sats),
                decimals: fiatDecimals(for: PriceService.shared.currencyCode)
            )
        }
    }

    /// The big primary line for a typed string, formatted live in the entry
    /// unit and partial-aware (a trailing separator and trailing zeros render
    /// exactly as typed). Fiat reuses the locale's symbol position + separators.
    @MainActor
    static func entryPrimary(raw: String, unit: AmountDisplayPrimary, useBitcoinSymbol: Bool) -> String {
        switch unit {
        case .sats:
            return sats(entryBaseUnits(raw: raw, decimals: 0), useBitcoinSymbol: useBitcoinSymbol)
        case .fiat:
            return wrapWithCurrencySymbol(partialFiatNumber(raw))
        }
    }

    /// The live entry hero, decomposed for typesetting.
    @MainActor
    static func entryPrimaryParts(
        raw: String,
        unit: AmountDisplayPrimary,
        useBitcoinSymbol: Bool
    ) -> AmountParts {
        switch unit {
        case .sats:
            return satsParts(entryBaseUnits(raw: raw, decimals: 0), useBitcoinSymbol: useBitcoinSymbol)
        case .fiat:
            return AmountParts(
                value: partialFiatNumber(raw),
                affix: currencyAffix(currencyCode: PriceService.shared.currencyCode)
            )
        }
    }

    /// The numerals of a partially typed fiat amount, grouped but unwrapped.
    /// Partial-aware: a trailing separator and trailing zeros render exactly as
    /// typed, so the hero doesn't jump while the user is still keying.
    /// Raw always carries the canonical `entrySeparator`; the locale's separator
    /// is applied here, at display time. Reading and writing the same character
    /// would collide on comma-decimal locales, where the integer grouping of
    /// 1234 is itself "1.234".
    private static func partialFiatNumber(_ raw: String) -> String {
        let parts = raw.split(
            separator: Character(entrySeparator),
            omittingEmptySubsequences: false
        )
        let intRaw = parts.first.map(String.init) ?? ""
        let intValue = entryBaseUnits(raw: intRaw, decimals: 0)
        let groupedInt = grouped(intValue)

        guard raw.contains(entrySeparator) else { return groupedInt }
        let fracRaw = parts.count > 1 ? String(parts[1]) : ""
        return groupedInt + decimalSeparator + fracRaw
    }

    // MARK: - Fiat parsing / formatting helpers

    /// A raw entry string for a fiat value — used when converting sats -> fiat
    /// on a flip. Minimal form, so a round figure seeds as "16", not "16.00".
    private static func fiatEntryString(_ fiat: Double, decimals: Int) -> String {
        let minorUnits = (fiat * Double(pow10(decimals))).rounded()
        guard minorUnits.isFinite, minorUnits > 0, minorUnits < Double(UInt64.max) else { return "" }
        return entryString(baseUnits: UInt64(minorUnits), decimals: decimals)
    }

    /// Wrap a partial numeric entry with the region's currency prefix/suffix.
    @MainActor
    private static func wrapWithCurrencySymbol(_ number: String) -> String {
        formatterCache.wrapCurrency(
            number,
            currencyCode: PriceService.shared.currencyCode,
            locale: .current,
            fractionDigits: fiatDecimals(for: PriceService.shared.currencyCode)
        )
    }
}

/// Thread-safe cache of `NumberFormatter` instances keyed by currency code,
/// locale identifier, and fraction digits. Formatting runs inside `NSLock.withLock`
/// so mutable `NumberFormatter` instances are never exposed or shared unsafely.
private final class AmountNumberFormatterCache: @unchecked Sendable {

    private struct CurrencyKey: Hashable {
        let currencyCode: String
        let localeIdentifier: String
        let fractionDigits: Int
    }

    private struct CurrencyEntry {
        let fullFormatter: NumberFormatter
        let bareFormatter: NumberFormatter
        let positivePrefix: String
        let positiveSuffix: String
        let affix: AmountParts.Affix
    }

    private let lock = NSLock()
    private var integerFormatters: [String: NumberFormatter] = [:]
    private var fractionDigitsByCurrency: [String: Int] = [:]

    /// The platform's own minor-unit count for a currency. Setting only the
    /// currency code on a currency-style formatter takes its digits from the
    /// system's currency data, which no locale changes.
    func currencyFractionDigits(_ currencyCode: String) -> Int {
        let code = currencyCode.uppercased()
        return lock.withLock {
            if let cached = fractionDigitsByCurrency[code] { return cached }
            let formatter = NumberFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.numberStyle = .currency
            formatter.currencyCode = code
            let digits = max(0, formatter.maximumFractionDigits)
            fractionDigitsByCurrency[code] = digits
            return digits
        }
    }
    private var currencyEntries: [CurrencyKey: CurrencyEntry] = [:]

    /// Whole numbers in the locale's own grouping: its separator, its group
    /// sizes (Indian lakhs), and its minimum grouping digits.
    func formatInteger(_ value: UInt64, locale: Locale) -> String {
        lock.withLock {
            let formatter: NumberFormatter
            if let cached = integerFormatters[locale.identifier] {
                formatter = cached
            } else {
                let created = NumberFormatter()
                created.locale = locale
                created.numberStyle = .decimal
                created.maximumFractionDigits = 0
                integerFormatters[locale.identifier] = created
                formatter = created
            }
            return formatter.string(from: NSNumber(value: value)) ?? "\(value)"
        }
    }

    func formatCurrency(
        _ amount: Double,
        currencyCode: String,
        locale: Locale,
        fractionDigits: Int
    ) -> String {
        let key = CurrencyKey(
            currencyCode: currencyCode.uppercased(),
            localeIdentifier: locale.identifier,
            fractionDigits: fractionDigits
        )
        return lock.withLock {
            let entry = currencyEntry(for: key, locale: locale)
            return entry.fullFormatter.string(from: NSNumber(value: amount))
                ?? String(format: "%.\(fractionDigits)f", amount)
        }
    }

    func formatCurrencyParts(
        _ amount: Double,
        currencyCode: String,
        locale: Locale,
        fractionDigits: Int
    ) -> AmountParts {
        let key = CurrencyKey(
            currencyCode: currencyCode.uppercased(),
            localeIdentifier: locale.identifier,
            fractionDigits: fractionDigits
        )
        return lock.withLock {
            let entry = currencyEntry(for: key, locale: locale)
            let number = entry.bareFormatter.string(from: NSNumber(value: amount))
                ?? String(format: "%.\(fractionDigits)f", amount)
            return AmountParts(value: number, affix: entry.affix)
        }
    }

    func currencyAffix(
        currencyCode: String,
        locale: Locale,
        fractionDigits: Int
    ) -> AmountParts.Affix {
        let key = CurrencyKey(
            currencyCode: currencyCode.uppercased(),
            localeIdentifier: locale.identifier,
            fractionDigits: fractionDigits
        )
        return lock.withLock {
            currencyEntry(for: key, locale: locale).affix
        }
    }

    func wrapCurrency(
        _ number: String,
        currencyCode: String,
        locale: Locale,
        fractionDigits: Int
    ) -> String {
        let key = CurrencyKey(
            currencyCode: currencyCode.uppercased(),
            localeIdentifier: locale.identifier,
            fractionDigits: fractionDigits
        )
        return lock.withLock {
            let entry = currencyEntry(for: key, locale: locale)
            return entry.positivePrefix + number + entry.positiveSuffix
        }
    }

    private func currencyEntry(for key: CurrencyKey, locale: Locale) -> CurrencyEntry {
        if let cached = currencyEntries[key] {
            return cached
        }

        let fullFormatter = makeCurrencyFormatter(
            currencyCode: key.currencyCode,
            locale: locale,
            fractionDigits: key.fractionDigits
        )
        let positivePrefix = fullFormatter.positivePrefix ?? ""
        let positiveSuffix = fullFormatter.positiveSuffix ?? ""
        // The affix is the bare symbol; the lockup sets its own gap.
        let prefixSymbol = positivePrefix.trimmingCharacters(in: .whitespacesAndNewlines)
        let suffixSymbol = positiveSuffix.trimmingCharacters(in: .whitespacesAndNewlines)
        let affix: AmountParts.Affix
        if !prefixSymbol.isEmpty {
            affix = .prefix(prefixSymbol)
        } else if !suffixSymbol.isEmpty {
            affix = .suffix(suffixSymbol)
        } else {
            affix = .none
        }

        let bareFormatter = makeCurrencyFormatter(
            currencyCode: key.currencyCode,
            locale: locale,
            fractionDigits: key.fractionDigits
        )
        bareFormatter.positivePrefix = ""
        bareFormatter.positiveSuffix = ""

        let entry = CurrencyEntry(
            fullFormatter: fullFormatter,
            bareFormatter: bareFormatter,
            positivePrefix: positivePrefix,
            positiveSuffix: positiveSuffix,
            affix: affix
        )
        currencyEntries[key] = entry
        return entry
    }

    private func makeCurrencyFormatter(
        currencyCode: String,
        locale: Locale,
        fractionDigits: Int
    ) -> NumberFormatter {
        let formatter = NumberFormatter()
        formatter.locale = locale
        formatter.numberStyle = .currency
        formatter.currencyCode = currencyCode
        formatter.minimumFractionDigits = fractionDigits
        formatter.maximumFractionDigits = fractionDigits
        return formatter
    }
}
