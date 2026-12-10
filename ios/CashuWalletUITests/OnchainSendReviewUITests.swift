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
    /// the only way to pay. `mintDeposit`: the mint hands out a deposit
    /// address without a live mint (Receive).
    private func launch(withMint: Bool = true, mintDeposit: Bool = false) {
        if withMint {
            app.launchEnvironment["UITEST_SEED_MINT_ONCHAIN"] = "1"
        } else {
            app.launchEnvironment.removeValue(forKey: "UITEST_SEED_MINT")
        }
        if mintDeposit {
            app.launchEnvironment["UITEST_FAKE_MINT_DEPOSIT_ADDRESS"] = "tb1qkyzz3792u7a8daa6lrfaggthpmyezxdwglfscy"
        }
        app.launchEnvironment["UITEST_FAKE_ONCHAIN_SAT"] = "500000"
        app.launchArguments += ["-onchainDebugForceNetwork", "signet"]
        app.launch()
    }

    /// Send → Review for a Bitcoin address keeps one anatomy for both rails
    /// (onchain-wallet.md §8): flipping Private changes values, never the
    /// review's height or any row's position. The placeholder mint can't
    /// quote, so Private on keeps privacy with Send disabled and says how to
    /// pay on-chain; Private off pays on-chain and the switch is disabled
    /// (shown, with the reason) because the mint can't pay.
    func testFlippingPrivateChangesValuesNotLayout() throws {
        launch()
        waitForMainTab()
        openReview(amountDigits: ["1", "0", "0", "0", "0"])

        let privateSwitch = app.switches["cashu.payment.private-toggle"]
        XCTAssertTrue(privateSwitch.waitForExistence(timeout: 20), "The Private switch should be on the review")
        XCTAssertEqual(privateSwitch.value as? String, "1", "Private starts on")

        require(
            app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Turn off Private to pay on-chain")).firstMatch,
            "Private stays on when the mint can't pay, and says how to pay on-chain",
            timeout: 20
        )
        let send = app.buttons["cashu.send.onchain.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        XCTAssertTrue(send.label.hasPrefix("Send") || send.label.hasPrefix("Try"), "One commit for both rails: \(send.label)")

        let before = layout(send: send, privateSwitch: privateSwitch)
        attach("Review, Private on")

        flip(privateSwitch)
        XCTAssertTrue(waitForValue(of: privateSwitch, "0"), "Tapping the switch must turn Private off")
        require(feeRow(containing: "846"), "Normal pays 6 sat/vB", timeout: 10)
        XCTAssertTrue(app.buttons["Normal"].isSelected, "Normal is the default speed")
        XCTAssertTrue(send.waitUntilEnabled(true, timeout: 10), "The on-chain payment can be sent")
        XCTAssertTrue(send.label.hasPrefix("Send"), send.label)

        let after = layout(send: send, privateSwitch: privateSwitch)
        attach("Review, Private off")
        assertSameLayout(before, after)

        // The mint can't pay this amount: the switch is shown, not hidden,
        // and can't go back until it can.
        XCTAssertFalse(privateSwitch.isEnabled, "Disabled while the other side can't pay")

        let fast = app.buttons["Fast"]
        tapWhenReady(fast)
        require(feeRow(containing: "1,692"), "Tapping Fast must price the fast tier (12 sat/vB)")
        XCTAssertTrue(fast.isSelected, "Fast should read as selected")
        assertSameLayout(before, layout(send: send, privateSwitch: privateSwitch))

        // Fee and total are on screen above the Send button, not under it.
        let total = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Total")).firstMatch
        XCTAssertTrue(total.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(total.frame.maxY, send.frame.minY, "Total must sit above Send")
        XCTAssertTrue(total.isHittable, "Total must be visible without scrolling")

        // From opens coin control on-chain.
        let from = app.buttons["cashu.send.review.from"]
        XCTAssertTrue(from.label.contains("From"))
        XCTAssertTrue((from.value as? String)?.hasPrefix("Your Bitcoin") == true, "\(String(describing: from.value))")
        tapWhenReady(from)
        XCTAssertTrue(app.navigationBars["Coins"].waitForExistence(timeout: 5), "From should open coin control")
        tapWhenReady(app.navigationBars["Coins"].buttons["Cancel"])
        XCTAssertTrue(app.navigationBars["Coins"].waitForNonExistence(timeout: 5))
    }

    /// Receive → Bitcoin address is the same card whichever way Private is
    /// set: the QR, address and To swap in place; nothing moves.
    func testFlippingPrivateOnReceiveKeepsTheSheet() throws {
        launch(mintDeposit: true)
        waitForMainTab()
        tapWhenReady(app.buttons["wallet-action-receive"], timeout: 30)
        tapWhenReady(app.buttons["wallet-flow-receiveLightning"], timeout: 10)
        tapWhenReady(
            app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Receive method")).firstMatch,
            timeout: 10
        )
        tapWhenReady(
            app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "On-chain address")).firstMatch,
            timeout: 10
        )

        let card = app.descendants(matching: .any)["cashu.receive.onchain-card"]
        require(card, "The Bitcoin address card should open", timeout: 15)
        let privateSwitch = app.switches["cashu.payment.private-toggle"]
        XCTAssertTrue(privateSwitch.waitForExistence(timeout: 10))
        XCTAssertEqual(privateSwitch.value as? String, "1", "Private starts on: the mint's address")
        let to = app.descendants(matching: .any)["cashu.receive.onchain.to"]
        XCTAssertTrue(waitForValue(of: to, containing: "Ecash"), "To names the mint")
        let primary = app.buttons["cashu.receive.onchain.primary"]
        XCTAssertTrue(primary.waitUntilEnabled(true, timeout: 10))
        XCTAssertEqual(primary.label, "Copy Address")

        let before = receiveLayout(card: card, to: to, primary: primary, privateSwitch: privateSwitch)
        attach("Receive, Private on")

        flip(privateSwitch)
        XCTAssertTrue(waitForValue(of: privateSwitch, "0"))
        XCTAssertTrue(waitForValue(of: to, containing: "Your Bitcoin"), "To names the wallet")
        XCTAssertTrue(primary.waitUntilEnabled(true, timeout: 10))
        XCTAssertEqual(primary.label, "Copy Address", "One button for both")
        attach("Receive, Private off")
        assertSameLayout(before, receiveLayout(card: card, to: to, primary: primary, privateSwitch: privateSwitch))

        flip(privateSwitch)
        XCTAssertTrue(waitForValue(of: privateSwitch, "1"))
        XCTAssertTrue(waitForValue(of: to, containing: "Ecash"))
        assertSameLayout(before, receiveLayout(card: card, to: to, primary: primary, privateSwitch: privateSwitch))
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

    private typealias Layout = [(name: String, frame: CGRect)]

    /// The review's frame and each row's position.
    private func layout(send: XCUIElement, privateSwitch: XCUIElement) -> Layout {
        let review = app.descendants(matching: .any)["cashu.send.review"]
        let speed = app.descendants(matching: .any)["cashu.send.review.speed"]
        let fee = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Network fee")).firstMatch
        let total = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Total")).firstMatch
        let from = app.descendants(matching: .any)["cashu.send.review.from"]
        let elements: [(String, XCUIElement)] = [
            ("review", review), ("Private", privateSwitch), ("Speed", speed), ("Network fee", fee),
            ("Total", total), ("From", from), ("Send", send),
        ]
        return elements.map { name, element in
            XCTAssertTrue(element.waitForExistence(timeout: 10), "\(name) should be on the review")
            return (name, element.frame)
        }
    }

    private func receiveLayout(card: XCUIElement, to: XCUIElement, primary: XCUIElement, privateSwitch: XCUIElement) -> Layout {
        let address = app.buttons.matching(NSPredicate(format: "label == %@", "Address")).firstMatch
        let amount = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Amount")).firstMatch
        let elements: [(String, XCUIElement)] = [
            ("card", card), ("Private", privateSwitch), ("Address", address), ("Amount", amount),
            ("To", to), ("Copy Address", primary),
        ]
        return elements.map { name, element in
            XCTAssertTrue(element.waitForExistence(timeout: 10), "\(name) should be on the card")
            return (name, element.frame)
        }
    }

    /// The review (first entry) keeps its frame and every row its y, within
    /// a point (§8). A row's own accessibility frame hugs its visible text,
    /// so only the container's height is compared.
    private func assertSameLayout(_ before: Layout, _ after: Layout, file: StaticString = #filePath, line: UInt = #line) {
        guard let first = before.first, let last = after.first else { return }
        XCTAssertEqual(first.frame.height, last.frame.height, accuracy: 1, "\(first.name) changed height", file: file, line: line)
        for (old, new) in zip(before, after) {
            XCTAssertEqual(old.frame.minY, new.frame.minY, accuracy: 1, "\(old.name) moved", file: file, line: line)
        }
    }

    private func attach(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func waitForValue(of element: XCUIElement, containing text: String, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value CONTAINS %@", text),
            object: element
        )
        let done = XCTWaiter.wait(for: [expectation], timeout: timeout) == .completed
        if !done { attachState() }
        return done
    }

    private func openReview(amountDigits: [String]) {
        tapWhenReady(app.buttons["wallet-action-send"], timeout: 30)
        let field = app.textFields["Address, invoice, or Cashu Request"]
        focusTextField(field)
        field.typeText(address)

        let continueButton = app.buttons["Continue"]
        XCTAssertTrue(continueButton.waitForExistence(timeout: 15), "The amount step should open")
        XCTAssertTrue(
            app.descendants(matching: .any)["cashu.send.amount.available"].waitForExistence(timeout: 5),
            "One \"N available · Max\" line for the rail the payment would take"
        )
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
