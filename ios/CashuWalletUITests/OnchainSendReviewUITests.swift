import XCTest

/// Send → Review for a Bitcoin address that can go either way (Private
/// switch). The on-chain rail runs on the app's in-memory fake wallet
/// (`UITEST_FAKE_ONCHAIN_SAT`), so no BDK, chain server or mint is needed.
final class OnchainSendReviewUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWalletWithMint }
    override var launchesAppAutomatically: Bool { false }

    /// A valid testnet/signet bech32 address (BIP173 test vector).
    private let address = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    /// `withMint`: the seeded placeholder mint, which also advertises
    /// on-chain, so the Private switch shows. Without it the on-chain rail is
    /// the only way to pay.
    private func launch(withMint: Bool = true) {
        if withMint {
            app.launchEnvironment["UITEST_SEED_MINT_ONCHAIN"] = "1"
        } else {
            app.launchEnvironment.removeValue(forKey: "UITEST_SEED_MINT")
        }
        app.launchEnvironment["UITEST_FAKE_ONCHAIN_SAT"] = "500000"
        app.launchArguments += ["-onchainDebugForceNetwork", "signet"]
        app.launch()
    }

    /// The review's controls respond: the Private switch swaps between the
    /// mint review and the on-chain review, the fee speed picks a tier, and
    /// the fee and total sit above the Send button without scrolling.
    func testReviewControlsRespondAndFeeRowsAreOnScreen() throws {
        launch()
        waitForMainTab()
        openReview(amountDigits: ["1", "0", "0", "0", "0"])

        // Private on: the mint review. The placeholder mint can't quote, and
        // the switch stays so the payment can go on-chain instead.
        let privateSwitch = app.switches["cashu.payment.private-toggle"]
        XCTAssertTrue(privateSwitch.waitForExistence(timeout: 20), "The Private switch should be on the review")
        XCTAssertEqual(privateSwitch.value as? String, "1", "Private starts on")

        flip(privateSwitch)
        XCTAssertTrue(
            waitForValue(of: privateSwitch, "0"),
            "Tapping the switch must turn Private off"
        )

        // Private off: the on-chain review with its fee speed.
        let fast = app.buttons["Fast"]
        XCTAssertTrue(fast.waitForExistence(timeout: 10), "The fee speed picker should appear")
        let networkFee = app.staticTexts["Network fee"]
        XCTAssertTrue(networkFee.waitForExistence(timeout: 10), "The on-chain fee should be quoted")
        XCTAssertTrue(app.buttons["Normal"].isSelected, "Normal is the default speed")
        require(feeRow(containing: "846"), "Normal pays 6 sat/vB")

        tapWhenReady(fast)
        require(feeRow(containing: "1,692"), "Tapping Fast must price the fast tier (12 sat/vB)")
        XCTAssertTrue(fast.isSelected, "Fast should read as selected")

        // Fee and total are on screen above the Send button, not under it.
        let send = app.buttons["cashu.send.onchain.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        let total = app.staticTexts["Total"]
        XCTAssertTrue(total.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(networkFee.frame.maxY, send.frame.minY, "Network fee must sit above Send")
        XCTAssertLessThanOrEqual(total.frame.maxY, send.frame.minY, "Total must sit above Send")
        XCTAssertTrue(total.isHittable, "Total must be visible without scrolling")
        let review = XCTAttachment(screenshot: app.screenshot())
        review.name = "On-chain review"
        review.lifetime = .keepAlways
        add(review)

        // Coins opens coin control.
        let coins = app.buttons["Coins"]
        tapWhenReady(coins)
        XCTAssertTrue(app.navigationBars["Coins"].waitForExistence(timeout: 5), "Coins should open coin control")
        tapWhenReady(app.navigationBars["Coins"].buttons["Cancel"])
        XCTAssertTrue(app.navigationBars["Coins"].waitForNonExistence(timeout: 5))

        // And back to the mint.
        flip(privateSwitch)
        XCTAssertTrue(waitForValue(of: privateSwitch, "1"), "Tapping again must turn Private back on")
        XCTAssertTrue(fast.waitForNonExistence(timeout: 5), "The on-chain rows leave with Private on")
    }

    /// Pasting a BIP21 URI fills its amount on the keypad (editable).
    func testBIP21AmountPrefillsTheAmountStep() throws {
        launch()
        waitForMainTab()
        tapWhenReady(app.buttons["wallet-action-send"], timeout: 30)
        let field = app.textFields["Address, invoice, or Cashu Request"]
        focusTextField(field)
        field.typeText("bitcoin:\(address)?amount=0.002")

        let continueButton = app.buttons["Continue"]
        XCTAssertTrue(continueButton.waitForExistence(timeout: 15), "The amount step should open")
        let amount = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", "200,000")
        ).firstMatch
        XCTAssertTrue(amount.waitForExistence(timeout: 5), "The BIP21 amount should be on the keypad")
        XCTAssertTrue(continueButton.isEnabled, "A prefilled amount can continue")
    }

    /// With no mint at all, on-chain money can still be sent.
    func testOnchainFundsAreSpendableWithoutAMint() throws {
        launch(withMint: false)
        waitForMainTab()
        openReview(amountDigits: ["5", "0", "0", "0"])
        XCTAssertFalse(app.staticTexts["Add a mint first"].exists)
        let send = app.buttons["cashu.send.onchain.send"]
        require(send, "The on-chain review opens", timeout: 10)
        XCTAssertFalse(app.switches["cashu.payment.private-toggle"].exists, "Only one rail: no switch")
        XCTAssertTrue(send.waitUntilEnabled(true, timeout: 10), "The payment can be sent")
    }

    // MARK: - Helpers

    private func openReview(amountDigits: [String]) {
        tapWhenReady(app.buttons["wallet-action-send"], timeout: 30)
        let field = app.textFields["Address, invoice, or Cashu Request"]
        focusTextField(field)
        field.typeText(address)

        let continueButton = app.buttons["Continue"]
        XCTAssertTrue(continueButton.waitForExistence(timeout: 15), "The amount step should open")
        for digit in amountDigits {
            tapWhenReady(app.buttons[digit])
        }
        tapWhenReady(continueButton, timeout: 10)
    }

    /// Taps the switch itself, as a finger would.
    private func flip(_ toggle: XCUIElement) {
        XCTAssertTrue(toggle.waitUntilEnabledAndHittable(timeout: 10), "The Private switch should be tappable")
        let knob = toggle.switches.firstMatch
        if knob.exists, knob.isHittable {
            knob.tap()
        } else {
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        }
    }

    private func feeRow(containing amount: String) -> XCUIElement {
        app.staticTexts.matching(
            NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@", "Network fee", amount)
        ).firstMatch
    }

    private func require(
        _ element: XCUIElement,
        _ message: String,
        timeout: TimeInterval = 5,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        guard !element.waitForExistence(timeout: timeout) else { return }
        attachState()
        XCTFail(message, file: file, line: line)
    }

    private func attachState() {
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let hierarchy = XCTAttachment(string: app.debugDescription)
        hierarchy.lifetime = .keepAlways
        add(hierarchy)
    }

    private func waitForValue(of element: XCUIElement, _ value: String, timeout: TimeInterval = 5) -> Bool {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value == %@", value),
            object: element
        )
        let done = XCTWaiter.wait(for: [expectation], timeout: timeout) == .completed
        if !done { attachState() }
        return done
    }
}
