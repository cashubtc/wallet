import XCTest

/// UI tests for the unified Receive sheet.
final class ReceiveUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWalletWithMint }

    // MARK: - Helpers

    private var receiveButton: XCUIElement {
        app.buttons["wallet-action-receive"]
    }

    private var receiveEcashOption: XCUIElement {
        app.buttons["wallet-flow-receiveEcash"]
    }

    private var receiveBitcoinOption: XCUIElement {
        app.buttons["wallet-flow-receiveLightning"]
    }

    private var receiveDestinationField: XCUIElement {
        app.textFields["Paste a Cashu token"]
    }

    private func openReceiveSheet() {
        tapWhenReady(
            receiveButton,
            timeout: 10,
            message: "Receive button should be visible on wallet tab"
        )

        XCTAssertTrue(
            receiveEcashOption.waitForExistence(timeout: 10),
            "Receive sheet should show the Ecash option"
        )
    }

    // MARK: - Tests

    func testReceiveSheetCanBeDismissed() throws {
        waitForMainTab()

        openReceiveSheet()
        XCTAssertTrue(
            receiveBitcoinOption.waitForExistence(timeout: 5),
            "Receive sheet should show the Bitcoin option"
        )

        // Drag the sheet chrome so the method list cannot consume the gesture.
        let grabber = app.buttons["Sheet Grabber"]
        XCTAssertTrue(
            grabber.waitUntilEnabledAndHittable(timeout: 10),
            "Receive sheet grabber should be ready for dismissal"
        )
        let dismissTarget = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95))
        grabber.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1, thenDragTo: dismissTarget)

        XCTAssertTrue(
            receiveEcashOption.waitForNonExistence(timeout: 10),
            "Dragging the sheet grabber should dismiss the Receive sheet"
        )
        XCTAssertFalse(receiveDestinationField.exists)
        XCTAssertTrue(receiveButton.waitUntilEnabledAndHittable(timeout: 5),
                      "Dismissing Receive should return control to the wallet")

        openReceiveSheet()
    }

    func testBitcoinOptionOpensLightningFlow() throws {
        waitForMainTab()

        openReceiveSheet()

        XCTAssertTrue(
            receiveBitcoinOption.waitForExistence(timeout: 10),
            "Receive sheet should show the Bitcoin option"
        )
        tapWhenReady(receiveBitcoinOption)

        XCTAssertTrue(
            screen("receive-lightning-screen").waitForExistence(timeout: 10),
            "Lightning receive view should open"
        )
    }

    /// At the largest text size on a small phone the amount column was taller
    /// than the sheet, and the squeezed stack drew the amount over the title
    /// and the mint row over the amount. It scrolls instead now.
    func testLargestTextKeepsTheAmountClearOfTitleAndMint() throws {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        waitForMainTab()
        openReceiveSheet()
        if !receiveBitcoinOption.isHittable { app.swipeUp() }
        tapWhenReady(receiveBitcoinOption, timeout: 10)

        let amount = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label BEGINSWITH %@", "Request amount")).firstMatch
        XCTAssertTrue(amount.waitForExistence(timeout: 10), "The request amount should show")
        let title = app.navigationBars["Receive"]
        let firstKey = app.buttons["1"]
        XCTAssertTrue(title.exists, "The sheet title should show")
        XCTAssertTrue(firstKey.exists, "The number pad should show")
        XCTAssertGreaterThanOrEqual(amount.frame.minY, title.frame.maxY - 1, "The amount must not sit under the title")
        XCTAssertLessThanOrEqual(amount.frame.maxY, firstKey.frame.minY + 1, "The amount must not sit over the pad")
        // The mint row, when shown, sits between the amount and the pad.
        let mint = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "To ")).firstMatch
        if mint.exists {
            XCTAssertGreaterThanOrEqual(mint.frame.minY, amount.frame.maxY - 1, "The mint row must not sit over the amount")
        }
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "receive-amount-largest-text"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}

/// Explicitly enabled live-mint UI coverage. Creates no payments and uses a fresh wallet.
final class LiveBolt12DescriptionUITests: UITestBase {
    override func setUpWithError() throws {
        try XCTSkipIf(ProcessInfo.processInfo.environment["BOLT12_DESCRIPTION_MINT_URL"] == nil,
                      "Opt-in live mint quote test")
        try super.setUpWithError()
    }

    func testEditClearAndReopenLiveOffer() throws {
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["BOLT12_DESCRIPTION_MINT_URL"])
        createWalletWithMint(at: url)
        openOffer()
        editDescription("Coffee tips\nThank you")
        assertDescription("Coffee tips Thank you")
        dismissOffer()
        openOffer()
        assertDescription("Coffee tips Thank you")
        editDescription("Updated coffee note")
        assertDescription("Updated coffee note")
        editDescription("   ")
        assertNoDescription()
        dismissOffer()
        openOffer()
        assertNoDescription()
        // An offer for any amount shows none; setting one puts it under the code.
        tapWhenReady(app.buttons["Set an amount"])
        tapWhenReady(app.buttons["2"])
        tapWhenReady(app.buttons["1"])
        tapWhenReady(app.buttons["Done"])
        assertAmount()
        editDescription("Fixed amount coffee")
        assertDescription("Fixed amount coffee")
        assertAmount()
        editDescription("   ")
        assertNoDescription()
        assertAmount()
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Live BOLT12 offer after clearing and reopening"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func dismissOffer() {
        let header = app.navigationBars["Reusable Invoice"]
        header.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
        XCTAssertTrue(screen("receive-lightning-screen").waitForNonExistence(timeout: 10))
    }

    /// The chip that writes a description, or edits the one there is.
    private var descriptionChip: XCUIElement {
        app.buttons.matching(NSPredicate(
            format: "label == %@ OR label == %@", "Edit description", "Add a description"
        )).firstMatch
    }

    /// The description itself, in quotes under the code.
    private var quotedDescription: XCUIElement { app.staticTexts["payment-description-preview"] }

    private func openOffer() {
        tapWhenReady(app.buttons["wallet-action-receive"])
        tapWhenReady(app.buttons["wallet-flow-receiveLightning"])
        tapWhenReady(app.buttons["Receive method: Lightning invoice, One-time, instant"])
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Reusable invoice")).firstMatch)
        XCTAssertTrue(descriptionChip.waitForExistence(timeout: 30), "Live mint must allow a description")
    }

    private func editDescription(_ draft: String) {
        if !descriptionChip.isHittable { app.swipeUp() }
        tapWhenReady(descriptionChip)
        let field = screen("reusable-description-field")
        tapWhenReady(field)
        // A fresh simulator can show the system keyboard's first-use introduction.
        let keyboardIntroduction = app.buttons["Continue"]
        if keyboardIntroduction.waitForExistence(timeout: 2) { keyboardIntroduction.tap() }
        let existing = field.value as? String ?? ""
        if existing != "e.g. Coffee tips" {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: existing.count))
        }
        field.typeText(draft)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Live BOLT12 description editor"
        attachment.lifetime = .keepAlways
        add(attachment)
        tapWhenReady(app.buttons["reusable-description-save"])
        XCTAssertTrue(field.waitForNonExistence(timeout: 10))
    }

    private func assertDescription(_ text: String) {
        let updated = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label CONTAINS %@", text), object: quotedDescription)
        XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: 30), .completed)
    }

    /// With no description only the way to add one is left.
    private func assertNoDescription() {
        XCTAssertTrue(app.buttons["Add a description"].waitForExistence(timeout: 30))
        XCTAssertFalse(quotedDescription.exists)
    }

    /// The amount shows large under the code, and its chip changes it.
    private func assertAmount() {
        XCTAssertTrue(app.buttons["Change amount"].waitForExistence(timeout: 30))
        XCTAssertTrue(app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", "21 sats")).firstMatch.exists)
    }
}
