import XCTest
@testable import CashuWallet

final class AppRuntimeTests: XCTestCase {
    func testDefaultRuntimeIsProduction() {
        assertProduction(AppRuntime())
    }

    #if DEBUG
    func testLaunchWithoutTestVariablesIsProduction() {
        let runtime = makeRuntime(["PATH": "/usr/bin"])

        assertProduction(runtime)
        XCTAssertFalse(runtime.test.shouldResetWallet)
        XCTAssertFalse(runtime.test.shouldSeedWallet)
        XCTAssertFalse(runtime.test.shouldSeedMint)
        XCTAssertFalse(runtime.test.shouldShowComponentCatalog)
        XCTAssertNil(runtime.test.localPaymentTestRelay)
        XCTAssertNil(runtime.test.authenticationOutcome)
        XCTAssertNil(runtime.test.seedMintURL)
        XCTAssertEqual(runtime.test.seedExtraMintURLs, [])
    }

    func testUITestLaunchStopsPaymentAndExternalServices() {
        let runtime = makeRuntime([
            "CI_INTEGRATION_TEST": "1",
            "RESET_WALLET": "1",
            "UITEST_DISABLE_ANIMATIONS": "1",
            "UITEST_AUTHENTICATION": "allow",
        ])

        XCTAssertFalse(runtime.animationsEnabled)
        XCTAssertFalse(runtime.runsPaymentServices)
        XCTAssertFalse(runtime.usesExternalServices)
        XCTAssertTrue(runtime.test.shouldResetWallet)
        XCTAssertEqual(runtime.test.authenticationOutcome, "allow")
    }

    func testLivePaymentLaunchKeepsOnlyPaymentServices() {
        let relay = "ws://127.0.0.1:3341/sessions/1/relay"
        let runtime = makeRuntime([
            "CI_INTEGRATION_TEST": "1",
            "UITEST_LIVE_PAYMENTS": "1",
            "UITEST_PAYMENT_RELAY": relay,
        ])

        XCTAssertTrue(runtime.runsPaymentServices)
        XCTAssertFalse(runtime.usesExternalServices)
        XCTAssertEqual(runtime.test.localPaymentTestRelay, relay)
    }

    func testAnimationsAreIndependentOfServices() {
        let runtime = makeRuntime(["UITEST_DISABLE_ANIMATIONS": "1"])

        XCTAssertFalse(runtime.animationsEnabled)
        XCTAssertTrue(runtime.runsPaymentServices)
        XCTAssertTrue(runtime.usesExternalServices)
    }

    func testIntegrationSwitchesNeedIntegrationMode() {
        let runtime = makeRuntime([
            "RESET_WALLET": "1",
            "UITEST_LIVE_PAYMENTS": "1",
            "UITEST_PAYMENT_RELAY": "ws://localhost:3341",
            "UITEST_AUTHENTICATION": "allow",
        ])

        assertProduction(runtime)
        XCTAssertFalse(runtime.test.shouldResetWallet)
        XCTAssertNil(runtime.test.localPaymentTestRelay)
        XCTAssertNil(runtime.test.authenticationOutcome)
    }

    func testPaymentRelayMustBeLocal() {
        for relay in ["ws://relay.example", "wss://localhost:3341", "localhost:3341"] {
            let runtime = makeRuntime([
                "CI_INTEGRATION_TEST": "1",
                "UITEST_LIVE_PAYMENTS": "1",
                "UITEST_PAYMENT_RELAY": relay,
            ])
            XCTAssertNil(runtime.test.localPaymentTestRelay, relay)
        }
    }

    func testSeedAndCaptureValues() {
        let runtime = makeRuntime([
            "UITEST_SEED_WALLET": "1",
            "UITEST_SEED_MINT": "1",
            "NUTSHELL_MINT_URL": "http://localhost:3338",
            "UITEST_SEED_EXTRA_MINT_URLS": "https://a.example,https://b.example",
            "ASCII_FIELD_STATIC_TIME": "2.5",
            "SHOW_COMPONENT_CATALOG": "matrix",
        ])

        XCTAssertTrue(runtime.test.shouldSeedWallet)
        XCTAssertTrue(runtime.test.shouldSeedMint)
        XCTAssertTrue(runtime.test.seedMnemonic.hasSuffix(" about"))
        XCTAssertEqual(makeRuntime(["UITEST_SEED_MNEMONIC": "words"]).test.seedMnemonic, "words")
        XCTAssertEqual(runtime.test.seedMintURL, "http://localhost:3338")
        XCTAssertEqual(runtime.test.seedExtraMintURLs, ["https://a.example", "https://b.example"])
        XCTAssertEqual(runtime.asciiFieldStaticTime, 2.5)
        XCTAssertEqual(runtime.test.componentCatalogPage, "matrix")
        XCTAssertEqual(
            makeRuntime(["NUTSHELL_MINT_URL": "a", "UITEST_SEED_MINT_URL": "b"]).test.seedMintURL, "b"
        )
        XCTAssertFalse(makeRuntime(["SHOW_COMPONENT_CATALOG": ""]).test.shouldShowComponentCatalog)
    }

    func testCatalogVariants() {
        let off = makeRuntime([:]).test
        XCTAssertFalse(off.showsDetailsUpdates || off.showsReceiveQuote || off.allowsRequestCurrencyEdits)
        XCTAssertTrue(makeRuntime(["UITEST_DETAILS_UPDATES": "1"]).test.showsDetailsUpdates)
        XCTAssertTrue(makeRuntime(["UITEST_RECEIVE_QUOTE": "1"]).test.showsReceiveQuote)
        XCTAssertTrue(makeRuntime(["UITEST_REQUEST_CURRENCY_EDITS": "1"]).test.allowsRequestCurrencyEdits)
    }

    private func makeRuntime(_ environment: [String: String]) -> AppRuntime {
        AppRuntime(testLaunch: IntegrationTestConfig(environment: environment))
    }
    #endif

    private func assertProduction(
        _ runtime: AppRuntime,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertTrue(runtime.animationsEnabled, file: file, line: line)
        XCTAssertTrue(runtime.runsPaymentServices, file: file, line: line)
        XCTAssertTrue(runtime.usesExternalServices, file: file, line: line)
        XCTAssertNil(runtime.asciiFieldStaticTime, file: file, line: line)
    }
}
