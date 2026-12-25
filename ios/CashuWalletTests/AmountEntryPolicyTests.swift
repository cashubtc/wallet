import XCTest
@testable import CashuWallet

/// What the amount keypad does with what is typed, as literal values: the
/// number a payment, invoice or request is made for, never a formula. The
/// Android twin is `AmountEntryPolicyTest`; the two hold the same values.
@MainActor
final class AmountEntryPolicyTests: XCTestCase {
    private struct Setting {
        var primary: AmountDisplayPrimary
        var price: Double?
        var currency = "USD"
        var unit = "sat"
    }

    private let sats = Setting(primary: .sats, price: 97_123.45)
    private let dollars = Setting(primary: .fiat, price: 97_123.45)
    private let yen = Setting(primary: .fiat, price: 14_876_543.21, currency: "JPY")
    private let fiatOff = Setting(primary: .fiat, price: nil)
    private let euroMint = Setting(primary: .fiat, price: 97_123.45, unit: "eur")
    private let customMint = Setting(primary: .fiat, price: 97_123.45, unit: "token")

    private var savedPrice = 0.0
    private var savedCurrency = "USD"

    override func setUp() async throws {
        savedCurrency = PriceService.shared.currencyCode
        savedPrice = PriceService.shared.btcPriceUSD
    }

    override func tearDown() async throws {
        PriceService.shared.currencyCode = savedCurrency
        PriceService.shared.btcPriceUSD = savedPrice
    }

    // The screens' own rules: fiat needs a price, only sats have one, and a
    // mint's own unit is typed in its own decimals.

    private func apply(_ setting: Setting) -> AmountDisplayPrimary {
        PriceService.shared.currencyCode = setting.currency
        PriceService.shared.btcPriceUSD = setting.price ?? 0
        return setting.primary == .fiat && setting.price != nil ? .fiat : .sats
    }

    private func isSat(_ setting: Setting) -> Bool { setting.unit.lowercased() == "sat" }

    private func decimals(_ setting: Setting) -> Int {
        let primary = apply(setting)
        return isSat(setting)
            ? AmountFormatter.entryDecimals(for: primary)
            : CurrencyRegistry.currency(forMintUnit: setting.unit).decimals
    }

    private func baseUnits(_ raw: String, _ setting: Setting) -> UInt64 {
        let primary = apply(setting)
        return isSat(setting)
            ? AmountFormatter.entrySats(raw: raw, unit: primary)
            : AmountFormatter.entryBaseUnits(raw: raw, decimals: decimals(setting))
    }

    private func filled(_ amount: UInt64, _ setting: Setting) -> String {
        let primary = apply(setting)
        return isSat(setting)
            ? AmountFormatter.entryConverted(raw: String(amount), from: .sats, to: primary)
            : AmountFormatter.entryString(baseUnits: amount, decimals: decimals(setting))
    }

    private func max(_ balance: UInt64, _ setting: Setting) -> String {
        let primary = apply(setting)
        return isSat(setting)
            ? AmountFormatter.maxEntryString(maxSats: balance, unit: primary)
            : AmountFormatter.entryString(baseUnits: balance, decimals: decimals(setting))
    }

    private func converted(_ raw: String, _ from: Setting, _ to: Setting) -> String {
        let old = apply(from)
        let new = apply(to)
        return AmountFormatter.entryConverted(raw: raw, from: old, to: new)
    }

    private func type(_ keys: String, decimals: Int) -> String {
        keys.reduce("") { raw, key in
            switch key {
            case ".": AmountFormatter.entryAppendSeparatorUnit(raw, decimals: decimals)
            case "<": AmountFormatter.entryBackspaceUnit(raw)
            default: AmountFormatter.entryAppendUnit(String(key), to: raw, decimals: decimals)
            }
        }
    }

    private func assertTyped(
        _ keys: String,
        _ setting: Setting,
        shows raw: String,
        pays amount: UInt64,
        line: UInt = #line
    ) {
        let typed = type(keys, decimals: decimals(setting))
        XCTAssertEqual(typed, raw, line: line)
        XCTAssertEqual(baseUnits(typed, setting), amount, line: line)
    }

    func testSatsTakeDigitsOnlyAndNeverLeadWithAZero() {
        assertTyped("", sats, shows: "", pays: 0)
        assertTyped("00", sats, shows: "0", pays: 0)
        assertTyped("005", sats, shows: "5", pays: 5)
        assertTyped("21.5", sats, shows: "215", pays: 215)
        assertTyped("215<", sats, shows: "21", pays: 21)
        assertTyped("1234567890123", sats, shows: "123456789012", pays: 123_456_789_012)
    }

    func testFiatEntryPaysTheSatsBehindTheTypedAmount() {
        assertTyped("", dollars, shows: "", pays: 0)
        assertTyped(".", dollars, shows: "0.", pays: 0)
        assertTyped(".01", dollars, shows: "0.01", pays: 10)
        assertTyped("1.5", dollars, shows: "1.5", pays: 1_544)
        assertTyped("21", dollars, shows: "21", pays: 21_622)
        assertTyped("21.", dollars, shows: "21.", pays: 21_622)
        assertTyped("21.559", dollars, shows: "21.55", pays: 22_188)
        assertTyped("999999.99", dollars, shows: "999999.99", pays: 1_029_617_451)
    }

    func testACurrencyWithoutCentsHasNoDecimalKey() {
        XCTAssertEqual(decimals(yen), 0)
        assertTyped("21.55", yen, shows: "2155", pays: 14_486)
        assertTyped("1", yen, shows: "1", pays: 7)
    }

    func testWithoutAPriceAFiatPreferenceTypesSats() {
        assertTyped("21.55", fiatOff, shows: "2155", pays: 2_155)
        XCTAssertEqual(filled(1_234, fiatOff), "1234")
        XCTAssertEqual(max(1_234, fiatOff), "1234")
    }

    func testAMintsOwnUnitIsTypedNativelyWhateverThePrice() {
        assertTyped("21.559", euroMint, shows: "21.55", pays: 2_155)
        assertTyped("21.", euroMint, shows: "21.", pays: 2_100)
        assertTyped("21.55", customMint, shows: "2155", pays: 2_155)
        XCTAssertEqual(filled(610, euroMint), "6.10")
        XCTAssertEqual(max(600, euroMint), "6")
        XCTAssertEqual(max(600, customMint), "600")
    }

    func testFillingAnAmountTakesTheClosestOneTheKeypadCanType() {
        XCTAssertEqual(filled(0, dollars), "")
        XCTAssertEqual(filled(5, dollars), "")
        XCTAssertEqual(filled(6, dollars), "0.01")
        XCTAssertEqual(filled(1_234, dollars), "1.20")
        XCTAssertEqual(filled(1_234, yen), "184")
        XCTAssertEqual(filled(1_234, sats), "1234")
    }

    func testMaxNeverSpendsMoreThanTheBalance() {
        XCTAssertEqual(max(1_234, sats), "1234")
        XCTAssertEqual(max(0, sats), "")
        // The closest cent is worth 1,236 sats, which the mint does not hold.
        XCTAssertEqual(max(1_234, dollars), "1.19")
        XCTAssertEqual(baseUnits("1.19", dollars), 1_225)
        XCTAssertEqual(max(12_500, dollars), "12.14")
        XCTAssertEqual(baseUnits("12.14", dollars), 12_500)
        XCTAssertEqual(max(1_234, yen), "183")
        XCTAssertEqual(max(5, dollars), "")
    }

    func testFlippingTheUnitKeepsTheAmount() {
        XCTAssertEqual(converted("21.50", dollars, sats), "22137")
        XCTAssertEqual(converted("1234", sats, dollars), "1.20")
        XCTAssertEqual(converted("1234", fiatOff, dollars), "1.20")
        XCTAssertEqual(converted("", sats, dollars), "")
        XCTAssertEqual(converted("5", sats, dollars), "")
    }

    func testANewPriceKeepsTheTypedFiatAndMovesItsSats() {
        var later = dollars
        later.price = 98_500
        XCTAssertEqual(converted("21.50", dollars, later), "21.50")
        XCTAssertEqual(baseUnits("21.50", dollars), 22_137)
        XCTAssertEqual(baseUnits("21.50", later), 21_827)
        var latestSats = sats
        latestSats.price = 98_500
        XCTAssertEqual(converted("1234", sats, latestSats), "1234")
    }
}
