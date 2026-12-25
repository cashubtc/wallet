import XCTest
@testable import CashuWallet

// MARK: - CurrencyAmount

final class CurrencyAmountTests: XCTestCase {

    // MARK: - displayValue

    func testSatsDisplayValue() {
        XCTAssertEqual(CurrencyAmount(value: 1000, currency: SatoshiCurrency()).displayValue, 1000.0)
    }

    func testSatsZeroDisplayValue() {
        XCTAssertEqual(CurrencyAmount(value: 0, currency: SatoshiCurrency()).displayValue, 0.0)
    }

    func testUSDCentsDisplayValue() {
        XCTAssertEqual(CurrencyAmount(value: 100, currency: USDCurrency()).displayValue, 1.0, accuracy: 0.0001)
    }

    func testUSDCentsOddDisplayValue() {
        XCTAssertEqual(CurrencyAmount(value: 150, currency: USDCurrency()).displayValue, 1.5, accuracy: 0.0001)
    }

    func testEurCentsDisplayValue() {
        XCTAssertEqual(CurrencyAmount(value: 250, currency: EURCurrency()).displayValue, 2.5, accuracy: 0.0001)
    }

    // MARK: - formatted

    func testSatsFormattedContainsBitcoinSymbol() {
        XCTAssertTrue(CurrencyAmount(value: 1000, currency: SatoshiCurrency()).formatted().contains("₿"))
    }

    func testSatsFormattedContainsGroupedNumber() {
        XCTAssertTrue(CurrencyAmount(value: 1000, currency: SatoshiCurrency()).formatted().contains("1,000"))
    }

    func testUSDCentsFormattedContainsDollarSign() {
        XCTAssertTrue(CurrencyAmount(value: 150, currency: USDCurrency()).formatted().contains("$"))
    }

    func testUSDCentsFormattedTwoDecimalPlaces() {
        let result = CurrencyAmount(value: 150, currency: USDCurrency()).formatted()
        XCTAssertTrue(result.contains("1.50"), "USD should show 2 decimal places: \(result)")
    }

    func testEurCentsFormattedContainsEuroSign() {
        XCTAssertTrue(CurrencyAmount(value: 299, currency: EURCurrency()).formatted().contains("€"))
    }

    func testEurCentsFormattedTwoDecimalPlaces() {
        let result = CurrencyAmount(value: 299, currency: EURCurrency()).formatted()
        XCTAssertTrue(result.contains("2.99"), "EUR should show 2 decimal places: \(result)")
    }

    func testFormattedWithoutSymbolOmitsSymbol() {
        let result = CurrencyAmount(value: 500, currency: SatoshiCurrency()).formatted(showSymbol: false)
        XCTAssertFalse(result.contains("₿"), "Symbol should be omitted when showSymbol: false")
    }

    func testUSDFormattedWithoutSymbolOmitsDollarSign() {
        let result = CurrencyAmount(value: 200, currency: USDCurrency()).formatted(showSymbol: false)
        XCTAssertFalse(result.contains("$"))
        XCTAssertTrue(result.contains("2.00"))
    }

    // MARK: - Equality

    func testSameAmountSameCurrencyEqual() {
        XCTAssertEqual(CurrencyAmount(value: 100, currency: SatoshiCurrency()), CurrencyAmount(value: 100, currency: SatoshiCurrency()))
    }

    func testDifferentValueNotEqual() {
        XCTAssertNotEqual(CurrencyAmount(value: 100, currency: SatoshiCurrency()), CurrencyAmount(value: 200, currency: SatoshiCurrency()))
    }

    func testSameValueDifferentCurrencyNotEqual() {
        XCTAssertNotEqual(CurrencyAmount(value: 100, currency: SatoshiCurrency()), CurrencyAmount(value: 100, currency: USDCurrency()))
    }

    func testUSDEqualsSelf() {
        XCTAssertEqual(CurrencyAmount(value: 50, currency: USDCurrency()), CurrencyAmount(value: 50, currency: USDCurrency()))
    }

    func testUSDNotEqualsEUR() {
        XCTAssertNotEqual(CurrencyAmount(value: 100, currency: USDCurrency()), CurrencyAmount(value: 100, currency: EURCurrency()))
    }

    // MARK: - Currency properties

    func testSatoshiCurrencyHasZeroDecimals() {
        XCTAssertEqual(SatoshiCurrency().decimals, 0)
    }

    func testUSDHasTwoDecimals() {
        XCTAssertEqual(USDCurrency().decimals, 2)
    }

    func testEURHasTwoDecimals() {
        XCTAssertEqual(EURCurrency().decimals, 2)
    }

    func testSatoshiSymbolBeforeAmount() {
        XCTAssertEqual(SatoshiCurrency().symbolPosition, .before)
    }
}

// MARK: - CurrencyRegistry

final class CurrencyRegistryTests: XCTestCase {

    func testLookupSatByMintUnit() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "sat").code, "SAT")
    }

    func testLookupSatsByMintUnit() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "sats").code, "SAT")
    }

    func testLookupSatoshiByMintUnit() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "satoshi").code, "SAT")
    }

    func testLookupUSDByMintUnit() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "usd").code, "USD")
    }

    func testLookupEURByMintUnit() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "eur").code, "EUR")
    }

    // Unknown/custom units now fall back to a GenericCurrency (never nil) so
    // arbitrary mint units are supported, not just SAT/USD/EUR.
    func testLookupUnknownMintUnitFallsBackToGeneric() {
        let currency = CurrencyRegistry.currency(forMintUnit: "xyz")
        XCTAssertEqual(currency.code, "XYZ")
        XCTAssertEqual(currency.decimals, 0)
    }

    func testLookupEmptyMintUnitFallsBackToGeneric() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "").decimals, 0)
    }

    func testMintUnitLookupIsCaseInsensitive() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "SAT").code, "SAT")
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "Usd").code, "USD")
    }
}
