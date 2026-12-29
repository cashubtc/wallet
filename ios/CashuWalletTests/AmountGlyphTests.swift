import XCTest
@testable import CashuWallet

/// A typed amount animates glyph by glyph (`AmountLockup`), so what a keystroke
/// looks like is decided by which glyphs keep their names: a name in both
/// strings slides, a name only in the new one comes into focus, and a name only
/// in the old one goes out of it.
final class AmountGlyphTests: XCTestCase {

    private typealias ID = AmountGlyph.ID

    private func ids(_ value: String) -> [ID] {
        AmountGlyph.glyphs(of: value).map(\.id)
    }

    private func change(_ old: String, _ new: String) -> (arriving: Set<ID>, leaving: Set<ID>) {
        let before = Set(ids(old)), after = Set(ids(new))
        return (after.subtracting(before), before.subtracting(after))
    }

    /// The keystroke `.numericText` got wrong: it rolled a 0 in after the 1
    /// and held the trailing 0 still.
    func testTypedDigitArrivesAtTheEndWhenGroupingAppears() {
        let (arriving, leaving) = change("210", "2,100")

        XCTAssertEqual(arriving, [ID(digitsBefore: 1, character: ","), ID(digitsBefore: 3, character: "0")])
        XCTAssertEqual(leaving, [])
        XCTAssertEqual(ids("2,100").last, ID(digitsBefore: 3, character: "0"))
    }

    func testMovingSeparatorLeavesAndArrives() {
        let (arriving, leaving) = change("2,100", "21,000")

        XCTAssertEqual(arriving, [ID(digitsBefore: 2, character: ","), ID(digitsBefore: 4, character: "0")])
        XCTAssertEqual(leaving, [ID(digitsBefore: 1, character: ",")])
    }

    func testBackspaceTakesOnlyTheLastDigit() {
        let (arriving, leaving) = change("2,100", "210")

        XCTAssertEqual(arriving, [])
        XCTAssertEqual(leaving, [ID(digitsBefore: 1, character: ","), ID(digitsBefore: 3, character: "0")])
    }

    func testFirstDigitReplacesTheZeroInPlace() {
        let (arriving, leaving) = change("0", "2")

        XCTAssertEqual(arriving, [ID(digitsBefore: 0, character: "2")])
        XCTAssertEqual(leaving, [ID(digitsBefore: 0, character: "0")])
    }

    func testFractionDigitsAndTheDecimalSeparatorKeepTheirNames() {
        XCTAssertEqual(change("1,234.", "1,234.5").arriving, [ID(digitsBefore: 4, character: "5")])
        // A comma-decimal locale groups with the period instead.
        XCTAssertEqual(change("1.234,5", "1.234,56").arriving, [ID(digitsBefore: 5, character: "6")])
    }

    func testNamesAreUnique() {
        let names = ids("12,345,678.90")

        XCTAssertEqual(Set(names).count, names.count)
    }
}

final class AmountFormatterCachingTests: XCTestCase {
    func testCachedFiatFormattersStayAccurateAcrossInterleavedCurrencies() {
        let currencies = ["USD", "EUR", "GBP", "JPY", "CAD", "CHF"]
        var expectedFull: [String: String] = [:]

        for code in currencies {
            let formatted = AmountFormatter.fiat(1_234.56, currencyCode: code)
            expectedFull[code] = formatted
            // The currency decides the decimals: yen has none.
            XCTAssertTrue(formatted.hasSuffix(code == "JPY" ? "1,235" : "1,234.56"), formatted)
            _ = AmountFormatter.currencyAffix(currencyCode: code)
            XCTAssertEqual(
                AmountFormatter.fiat(1_234.56, currencyCode: code),
                formatted,
                "currencyAffix must not mutate the cached currency formatter for \(code)"
            )
        }

        // Second pass verifies cached entries do not bleed across currencies.
        for code in currencies.reversed() {
            XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: code), expectedFull[code])
        }
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "USD"), "$1,234.56")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "EUR"), "€1,234.56")
    }

    func testCachedFiatFormattersRespectLocaleAndFractionDigits() {
        let posix = Locale(identifier: "en_US_POSIX")
        let german = Locale(identifier: "de_DE")

        let posixEur = AmountFormatter.fiat(1_234.5, currencyCode: "EUR", locale: posix, fractionDigits: 2)
        let germanEur = AmountFormatter.fiat(1_234.5, currencyCode: "EUR", locale: german, fractionDigits: 2)
        let zeroFraction = AmountFormatter.fiat(1_234.5, currencyCode: "JPY", locale: posix, fractionDigits: 0)
        let twoFraction = AmountFormatter.fiat(1_234.5, currencyCode: "JPY", locale: posix, fractionDigits: 2)

        XCTAssertEqual(posixEur.filter { !$0.isWhitespace }, "€1234.50")
        XCTAssertTrue(germanEur.contains("1.234,50"), "German locale should group with '.' and decimal ',' (got \(germanEur))")
        XCTAssertFalse(zeroFraction.contains("."), "0 fraction digits must omit decimal separator (got \(zeroFraction))")
        XCTAssertTrue(twoFraction.contains(".50"), "2 fraction digits must retain decimals (got \(twoFraction))")
        XCTAssertEqual(AmountFormatter.fiat(1_234.5, currencyCode: "USD"), "$1,234.50")
    }

    func testCurrencyAmountCachedFormattersStayAccurateAcrossUnits() {
        XCTAssertEqual(CurrencyAmount(value: 12_345, currency: SatoshiCurrency()).formatted(), "₿12,345")
        XCTAssertEqual(CurrencyAmount(value: 12_345, currency: SatoshiCurrency()).formatted(showSymbol: false), "12,345")
        XCTAssertEqual(CurrencyAmount(value: 123_456, currency: USDCurrency()).formatted(), "$1,234.56")
        XCTAssertEqual(CurrencyAmount(value: 123_456, currency: USDCurrency()).formatted(showSymbol: false), "1,234.56")
        XCTAssertEqual(CurrencyAmount(value: 50, currency: EURCurrency()).formatted(), "€0.50")
        XCTAssertEqual(
            CurrencyAmount(value: 4_200, currency: GenericCurrency(unit: "pts")).formatted(),
            "4,200 PTS"
        )
        // Re-verify interleaved cached formatter entries preserve their fraction digits.
        XCTAssertEqual(CurrencyAmount(value: 999_999, currency: SatoshiCurrency()).formatted(), "₿999,999")
        XCTAssertEqual(CurrencyAmount(value: 100, currency: USDCurrency()).formatted(), "$1.00")
    }
}

/// Sat amounts group the way the device's region writes numbers, never with a
/// fixed comma. Android's `AmountFormatterLocaleInstrumentedTest` pins the same
/// cases, so the two platforms render one locale identically.
final class AmountLocaleGroupingTests: XCTestCase {
    private func grouped(_ value: UInt64, _ identifier: String) -> String {
        AmountFormatter.grouped(value, locale: Locale(identifier: identifier))
    }

    func testGroupsWithTheLocaleSeparator() {
        XCTAssertEqual(grouped(1_337, "en_US"), "1,337")
        XCTAssertEqual(grouped(1_234_567, "en_US"), "1,234,567")
        XCTAssertEqual(grouped(1_337, "de_DE"), "1.337")
        XCTAssertEqual(grouped(1_234_567, "de_DE"), "1.234.567")
        XCTAssertEqual(grouped(1_337, "sv_SE"), "1\u{00A0}337")
    }

    func testHonoursTheLocaleGroupSizes() {
        XCTAssertEqual(grouped(1_234_567, "en_IN"), "12,34,567")
    }

    func testSatsCarryTheLocaleGroupingInBothUnitModes() {
        let german = Locale(identifier: "de_DE")
        XCTAssertEqual(AmountFormatter.sats(1_337, useBitcoinSymbol: true, locale: german), "₿1.337")
        XCTAssertEqual(AmountFormatter.sats(1_337, useBitcoinSymbol: false, locale: german), "1.337 sat")
        XCTAssertEqual(
            AmountFormatter.satsParts(1_337, useBitcoinSymbol: false, locale: german),
            AmountParts(value: "1.337", affix: .suffix("sat"))
        )
    }
}

/// Fiat follows the device's region like sats do: its separators and where it
/// puts the currency symbol. Android's `AmountFormatterTest` pins the same
/// strings.
final class FiatLocaleTests: XCTestCase {
    private let german = Locale(identifier: "de_DE")
    private let british = Locale(identifier: "en_GB")

    func testFiatTakesTheRegionsSeparatorsAndSymbolPlacement() {
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "EUR", locale: german), "1.234,56\u{00A0}€")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "USD", locale: german), "1.234,56\u{00A0}$")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "USD", locale: british), "US$1,234.56")
    }

    func testCurrencyAffixIsTheBareSymbolOnTheRegionsSide() {
        XCTAssertEqual(AmountFormatter.currencyAffix(currencyCode: "EUR", locale: german), .suffix("€"))
    }

    @MainActor func testCurrencyAffixMatchesFiatForEveryCurrency() {
        for locale in [Locale(identifier: "en_US"), german, british] {
            for code in SettingsManager.supportedFiatCurrencies {
                let full = AmountFormatter.fiat(60, currencyCode: code, locale: locale)
                let matches = switch AmountFormatter.currencyAffix(currencyCode: code, locale: locale) {
                case .prefix(let symbol): full.hasPrefix(symbol)
                case .suffix(let symbol): full.hasSuffix(symbol)
                case .none: false
                }
                XCTAssertTrue(matches, "\(code) in \(locale.identifier): \(full)")
            }
        }
    }

    func testFiatMintUnitsFollowTheRegion() {
        XCTAssertEqual(CurrencyAmount(value: 123_456, currency: EURCurrency()).formatted(locale: german), "1.234,56\u{00A0}€")
        XCTAssertEqual(CurrencyAmount(value: 123_456, currency: USDCurrency()).formatted(showSymbol: false, locale: german), "1.234,56")
        XCTAssertEqual(CurrencyAmount(value: 12_345, currency: SatoshiCurrency()).formatted(locale: german), "₿12.345")
    }
}
