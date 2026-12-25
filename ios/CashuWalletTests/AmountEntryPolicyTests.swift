import SwiftUI
import XCTest
@testable import CashuWallet

/// What the amount keypad does with what is typed, as literal values: the
/// number a payment, invoice or request is made for, never a formula. Every
/// amount screen holds an `AmountEntry`, so this is the policy of all of them.
/// The Android twin is `AmountEntryPolicyTest`; the two hold the same values.
final class AmountEntryPolicyTests: XCTestCase {
    private struct Setting {
        var primary: AmountDisplayPrimary
        var price: Double?
        var currency = "USD"
        var unit = "sat"

        var display: AmountDisplayContext {
            AmountDisplayContext(preferredPrimary: primary, btcPrice: price, currencyCode: currency)
        }
        var entry: AmountEntry { AmountEntry(unit: unit, display: display) }
    }

    private let sats = Setting(primary: .sats, price: 97_123.45)
    private let dollars = Setting(primary: .fiat, price: 97_123.45)
    private let yen = Setting(primary: .fiat, price: 14_876_543.21, currency: "JPY")
    private let fiatOff = Setting(primary: .fiat, price: nil)
    private let euroMint = Setting(primary: .fiat, price: 97_123.45, unit: "eur")
    private let customMint = Setting(primary: .fiat, price: 97_123.45, unit: "token")

    private func baseUnits(_ raw: String, _ setting: Setting) -> UInt64 {
        setting.entry.withRaw(raw).baseUnits
    }

    private func filled(_ amount: UInt64, _ setting: Setting) -> String {
        setting.entry.filled(amount).raw
    }

    private func max(_ balance: UInt64, _ setting: Setting) -> String {
        setting.entry.filledMax(balance).raw
    }

    private func converted(_ raw: String, _ from: Setting, _ to: Setting) -> String {
        from.entry.withRaw(raw).reexpressed(unit: to.unit, display: to.display).raw
    }

    private func with(_ setting: Setting, _ change: (inout Setting) -> Void) -> Setting {
        var setting = setting
        change(&setting)
        return setting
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
        let typed = type(keys, decimals: setting.entry.decimals)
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
        XCTAssertEqual(yen.entry.decimals, 0)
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
        XCTAssertEqual(converted("21.5", euroMint, with(euroMint) { $0.primary = .sats }), "21.5")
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
        let later = with(dollars) { $0.price = 98_500 }
        XCTAssertEqual(converted("21.50", dollars, later), "21.50")
        XCTAssertEqual(baseUnits("21.50", dollars), 22_137)
        XCTAssertEqual(baseUnits("21.50", later), 21_827)
        XCTAssertEqual(converted("1234", sats, with(sats) { $0.price = 98_500 }), "1234")
    }

    func testAnotherCurrencyRewritesTheTypedFiatAndKeepsTheAmount() {
        XCTAssertEqual(converted("21.50", dollars, yen), "3293")
        XCTAssertEqual(converted("3293", yen, dollars), "21.50")
    }

    func testAQuotedMaxIsKeptExactlyWhateverTheTextSays() {
        // Max quoted 1,234 sats, which in cents only comes close: 1,236.
        let max = dollars.entry.filled(1_234)
        XCTAssertEqual(max.raw, "1.20")
        XCTAssertEqual(max.baseUnits, 1_236)
        XCTAssertEqual(max.reexpressed(display: sats.display, amount: 1_234).raw, "1234")
        // Worth less than a cent, it leaves no text to flip.
        XCTAssertEqual(dollars.entry.filled(5).reexpressed(display: sats.display, amount: 5).raw, "5")
    }

    func testAnotherMintUnitClearsTheAmount() {
        XCTAssertEqual(converted("21.50", euroMint, dollars), "")
        XCTAssertEqual(converted("21.50", dollars, euroMint), "")
        XCTAssertEqual(converted("21", customMint, euroMint), "")
        XCTAssertEqual(converted("21.50", euroMint, with(euroMint) { $0.unit = "EUR" }), "21.50")
    }

    func testAnAmountPastTheBalanceIsOverItByOneStep() {
        let typed = dollars.entry.withRaw("21.50")
        XCTAssertFalse(typed.exceeds(22_137))
        XCTAssertTrue(typed.exceeds(22_136))
    }

    func testLessThanASatIsNothingToPay() {
        let pricey = with(dollars) { $0.price = 9_000_000_000 }
        XCTAssertTrue(pricey.entry.withRaw("0.01").isZero)
        XCTAssertFalse(dollars.entry.withRaw("0.01").isZero)
        XCTAssertTrue(dollars.entry.withRaw("0.00").isZero)
    }

    func testTheKeypadsTwelveDigitsBoundEveryAmount() {
        // A fill that does not fit is left to the user; Max takes what fits.
        XCTAssertEqual(filled(1_000_000_000_000, sats), "")
        XCTAssertEqual(max(1_000_000_000_000, sats), "999999999999")
        XCTAssertEqual(max(UInt64.max, with(dollars) { $0.price = 100_000_000 }), "999999999999.99")
        // Text too long to have been typed reads as the largest that can be.
        XCTAssertEqual(
            baseUnits(String(repeating: "9", count: 24) + ".99", dollars),
            baseUnits("999999999999.99", dollars)
        )
    }

    func testSatsGoByAnyOfTheirNames() {
        for unit in ["sat", "SAT", "sats", "satoshi"] {
            assertTyped("21.5", with(dollars) { $0.unit = unit }, shows: "21.5", pays: 22_137)
        }
        XCTAssertFalse(with(customMint) { $0.unit = "msat" }.entry.isFiat)
    }

    // MARK: - What is shown while typing

    private func shown(_ raw: String, _ setting: Setting, amount: UInt64? = nil) -> AmountDisplayText {
        AmountFormatter.displayEntry(setting.entry.withRaw(raw), amount: amount)
    }

    func testTheTypedSideReadsAsTypedOverASettledConversion() {
        XCTAssertEqual(shown("21.5", dollars).primary, "$21.5")
        XCTAssertEqual(shown("21.", dollars).primary, "$21.")
        XCTAssertEqual(shown("21.5", dollars).secondary, "22,137 sat")
        XCTAssertEqual(shown("1234", sats).primary, "1,234 sat")
        XCTAssertEqual(shown("1234", sats).secondary, "$1.20")
        // The conversion stays while small values are typed.
        XCTAssertEqual(shown("", sats).secondary, "$0.00")
        XCTAssertEqual(shown("", dollars).primary, "$0")
    }

    func testAnAmountWithoutAPriceStandsAlone() {
        XCTAssertNil(shown("1234", fiatOff).secondary)
        XCTAssertEqual(shown("21.5", euroMint).primary, "€21.50")
        XCTAssertNil(shown("21.5", euroMint).secondary)
        XCTAssertEqual(shown("4200", customMint).primary, "4,200 TOKEN")
    }

    func testAnExactAmountIsShownWhereTheTextOnlyComesCloseToIt() {
        XCTAssertEqual(shown("1.20", dollars, amount: 1_234).secondary, "1,234 sat")
    }

    /// A screen can open with an amount already in it. Storing the entry under
    /// the current unit and price must not put the untouched one back.
    @MainActor
    func testAScreenKeepsTheAmountItOpensWith() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let model = AmountEntryHarnessModel(display: dollars.display)
        let window = UIWindow(windowScene: scene)
        let previous = scene.windows.first(where: \.isKeyWindow)
        window.rootViewController = UIHostingController(rootView: AmountEntryHarness(model: model))
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
        }

        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(model.stored, dollars.entry.withRaw("21.50"))

        model.display = sats.display
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(model.stored, sats.entry.withRaw("22137"))
    }
}

@MainActor
private final class AmountEntryHarnessModel: ObservableObject {
    @Published var display: AmountDisplayContext
    var stored: AmountEntry?

    init(display: AmountDisplayContext) {
        self.display = display
    }
}

/// Holds an amount the way every amount screen does.
private struct AmountEntryHarness: View {
    @ObservedObject var model: AmountEntryHarnessModel
    @State private var typedAmount = AmountEntry()

    private var amount: AmountEntry { typedAmount.reexpressed(display: model.display) }

    var body: some View {
        // The stack draws its page after the screen has appeared.
        NavigationStack {
            Color.clear.keepsAmountEntry($typedAmount, as: amount)
        }
        .onAppear { typedAmount = amount.withRaw("21.50") }
        .onChange(of: typedAmount, initial: true) { _, stored in model.stored = stored }
    }
}
