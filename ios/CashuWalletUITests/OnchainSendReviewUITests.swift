import XCTest

/// Send → Review and Receive for a Bitcoin address that can go either way
/// (Spending or Savings, picked through the route row's source list). The
/// on-chain rail runs on the app's in-memory fake wallet
/// (`UITEST_FAKE_ONCHAIN_SAT`), so no BDK, chain server or mint is needed.
final class OnchainSendReviewUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWalletWithMint }
    override var launchesAppAutomatically: Bool { false }

    /// A valid testnet/signet bech32 address (BIP173 test vector).
    private let address = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    /// `withMint`: the seeded placeholder mint (long name, empty), which
    /// also advertises on-chain, so both sources are listed. Without it
    /// Savings is the only way to pay. `mintDeposit`: the mint hands out a
    /// deposit address without a live mint (Receive).
    private func launch(withMint: Bool = true, mintDeposit: Bool = false) {
        if withMint {
            app.launchEnvironment["UITEST_SEED_MINT_ONCHAIN"] = "1"
            // A long name, as real mints have: the route row must truncate
            // it on one line, not stack it under the label (§8).
            app.launchEnvironment["UITEST_SEED_MINT_NAME"] = mintName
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

    private let mintName = "Mutinynet On-chain Test Mint"

    private var routeRow: XCUIElement { app.buttons["cashu.payment.route"] }
    private var spendingSource: XCUIElement { app.buttons["cashu.payment.source.spending"] }
    private var savingsSource: XCUIElement { app.buttons["cashu.payment.source.savings"] }

    /// Send → Review for a Bitcoin address keeps one anatomy for both
    /// sources (onchain-wallet.md §8): picking Savings in the "Pay from" list
    /// changes values, never the review's height or any row's position. The
    /// placeholder mint can't pay, so Spending stays selected with Send
    /// disabled and the note points to Savings; once Savings is picked,
    /// Spending stays listed but disabled, with its reason.
    func testPickingTheOtherSourceChangesValuesNotLayout() throws {
        launch()
        waitForMainTab()
        openReview(amountDigits: ["1", "0", "0", "0", "0"])

        XCTAssertTrue(routeRow.waitForExistence(timeout: 20), "The From route row should be on the review")
        XCTAssertEqual(routeRow.label, "Pay from, Spending, \(mintName)", "Spending is preferred by default")
        XCTAssertEqual(routeRow.value as? String ?? "", "")

        require(
            app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Pay from Savings instead")).firstMatch,
            "Spending is never switched to Savings automatically; the note points there",
            timeout: 20
        )
        let send = app.buttons["cashu.send.onchain.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        XCTAssertTrue(send.label.hasPrefix("Send") || send.label.hasPrefix("Try"), "One commit for both sources: \(send.label)")
        XCTAssertFalse(detailRow.exists, "From names the mint: no separate Mint row")

        let before = layout(send: send)
        attach("Review, Spending")

        let spendingList = openSourceList(title: "Pay from")
        XCTAssertTrue(spendingSource.isSelected, "Spending carries the checkmark")
        assertDisabledWithReason(spendingSource)
        XCTAssertTrue(savingsSource.isEnabled, "Savings can pay")
        XCTAssertTrue((savingsSource.value as? String)?.contains("available") == true,
                      String(describing: savingsSource.value))
        XCTAssertTrue(
            app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "public on the Bitcoin network")).firstMatch.exists,
            "The trade-off is said once, under the list"
        )
        attach("Pay from, Spending selected")
        tapWhenReady(savingsSource)
        XCTAssertTrue(app.navigationBars["Pay from"].waitForNonExistence(timeout: 5), "Picking a source closes the list")

        XCTAssertTrue(waitForLabel(of: routeRow, "Pay from, Savings"), "The route row names Savings")
        require(feeRow(containing: "846"), "Normal pays 6 sat/vB", timeout: 10)
        XCTAssertTrue(waitForLabel(of: speedRow, "Arrives, in about an hour"), "Normal is the default speed")
        XCTAssertTrue(send.waitUntilEnabled(true, timeout: 10), "The Savings payment can be sent")
        XCTAssertTrue(send.label.hasPrefix("Send"), send.label)
        XCTAssertFalse(app.buttons["Normal"].exists, "Speeds are one tap deeper, not on the review")

        let after = layout(send: send)
        attach("Review, Savings")
        assertSameLayout(before, after)

        let savingsList = openSourceList(title: "Pay from")
        XCTAssertTrue(savingsSource.isSelected, "Savings carries the checkmark")
        assertDisabledWithReason(spendingSource)
        assertSameList(spendingList, savingsList)
        attach("Pay from, Savings selected")
        closeSourceList(title: "Pay from")

        // Speed is one tap deeper: the Arrives row opens the Speed sheet.
        tapWhenReady(speedRow)
        XCTAssertTrue(app.navigationBars["Speed"].waitForExistence(timeout: 5), "Arrives should open Speed")
        XCTAssertTrue(app.buttons["cashu.send.speed.normal"].isSelected, "Normal carries the checkmark")
        attach("Speed, Savings")
        tapWhenReady(app.buttons["cashu.send.speed.fast"])
        XCTAssertTrue(app.navigationBars["Speed"].waitForNonExistence(timeout: 5), "Picking a speed closes the sheet")
        require(feeRow(containing: "1,692"), "Fast must price the fast tier (12 sat/vB)")
        XCTAssertTrue(waitForLabel(of: speedRow, "Arrives, in about 10 minutes"), "The row says when Fast arrives")
        assertSameLayout(before, layout(send: send))

        // Fee and total are on screen above the Send button, not under it.
        let total = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Total")).firstMatch
        XCTAssertTrue(total.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(total.frame.maxY, send.frame.minY, "Total must sit above Send")
        XCTAssertTrue(total.isHittable, "Total must be visible without scrolling")

        // Coin control sits under the speeds.
        tapWhenReady(speedRow)
        let coins = app.buttons["cashu.send.speed.coins"]
        XCTAssertTrue(coins.waitForExistence(timeout: 5), "Coins is listed under the speeds")
        XCTAssertEqual(coins.value as? String, "Automatic")
        tapWhenReady(coins)
        XCTAssertTrue(app.navigationBars["Coins"].waitForExistence(timeout: 5), "Coins should open coin control")
        tapWhenReady(app.navigationBars["Coins"].buttons["Cancel"])
        XCTAssertTrue(app.navigationBars["Coins"].waitForNonExistence(timeout: 5))
    }

    /// Receive → Bitcoin address is the same card whichever source it goes
    /// to: picking another in the "Receive to" list swaps the QR, address and
    /// route row in place; nothing moves.
    func testPickingTheOtherSourceOnReceiveKeepsTheSheet() throws {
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
        XCTAssertTrue(routeRow.waitForExistence(timeout: 10))
        XCTAssertTrue(waitForLabel(of: routeRow, "Receive to, Spending, \(mintName)"), "Spending: the mint's address")
        XCTAssertEqual(routeRow.value as? String ?? "", "")
        let primary = app.buttons["cashu.receive.onchain.primary"]
        XCTAssertTrue(primary.waitUntilEnabled(true, timeout: 10))
        XCTAssertEqual(primary.label, "Copy Address")

        let before = receiveLayout(card: card, primary: primary)
        attach("Receive, Spending")

        let spendingList = openSourceList(title: "Receive to")
        XCTAssertTrue(spendingSource.isSelected)
        XCTAssertTrue(savingsSource.isEnabled)
        XCTAssertTrue((spendingSource.value as? String)?.contains("Arrives at your mint") == true,
                      String(describing: spendingSource.value))
        tapWhenReady(savingsSource)
        XCTAssertTrue(app.navigationBars["Receive to"].waitForNonExistence(timeout: 5))

        XCTAssertTrue(waitForLabel(of: routeRow, "Receive to, Savings"), "To names Savings")
        XCTAssertTrue(primary.waitUntilEnabled(true, timeout: 10))
        XCTAssertEqual(primary.label, "Copy Address", "One button for both")
        attach("Receive, Savings")
        assertSameLayout(before, receiveLayout(card: card, primary: primary))

        let savingsList = openSourceList(title: "Receive to")
        XCTAssertTrue(savingsSource.isSelected)
        assertSameList(spendingList, savingsList)
        tapWhenReady(spendingSource)
        XCTAssertTrue(app.navigationBars["Receive to"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(waitForLabel(of: routeRow, "Receive to, Spending, \(mintName)"))
        assertSameLayout(before, receiveLayout(card: card, primary: primary))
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
        let route = app.descendants(matching: .any)["cashu.payment.route"]
        XCTAssertTrue(route.waitForExistence(timeout: 10), "The route row names the only source")
        XCTAssertEqual(route.label, "Pay from, Savings")
        XCTAssertFalse(routeRow.exists, "One source: no chevron, nothing to tap")
        XCTAssertTrue(send.waitUntilEnabled(true, timeout: 10), "The payment can be sent")
    }

    // MARK: - Helpers

    private typealias Layout = [(name: String, frame: CGRect)]

    private var detailRow: XCUIElement { app.descendants(matching: .any)["cashu.send.review.detail"] }
    private var speedRow: XCUIElement { app.descendants(matching: .any)["cashu.send.review.speed"] }

    /// The review's frame and each row's position.
    private func layout(send: XCUIElement) -> Layout {
        let review = app.descendants(matching: .any)["cashu.send.review"]
        let route = app.descendants(matching: .any)["cashu.payment.route"]
        let speed = app.descendants(matching: .any)["cashu.send.review.speed"]
        let fee = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Network fee")).firstMatch
        let total = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Total")).firstMatch
        let elements: [(String, XCUIElement)] = [
            ("review", review), ("From", route), ("Arrives", speed), ("Network fee", fee),
            ("Total", total), ("Send", send),
        ]
        return elements.map { name, element in
            XCTAssertTrue(element.waitForExistence(timeout: 10), "\(name) should be on the review")
            return (name, element.frame)
        }
    }

    private func receiveLayout(card: XCUIElement, primary: XCUIElement) -> Layout {
        let route = app.descendants(matching: .any)["cashu.payment.route"]
        let address = app.buttons.matching(NSPredicate(format: "label == %@", "Address")).firstMatch
        let amount = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Amount")).firstMatch
        let elements: [(String, XCUIElement)] = [
            ("card", card), ("To", route), ("Address", address), ("Amount", amount),
            ("Copy Address", primary),
        ]
        // Switching source cross-fades rows and resizes the sheet. Measure the
        // settled card, not a frame of that animation.
        waitForStableFrame(card)
        return elements.map { name, element in
            XCTAssertTrue(element.waitForExistence(timeout: 10), "\(name) should be on the card")
            return (name, element.frame)
        }
    }

    /// The source list as shown: its frame and each row's title.
    private struct SourceList {
        let frame: CGRect
        let rows: [String]
    }

    /// Taps the route row and waits for the list.
    private func openSourceList(title: String) -> SourceList {
        XCTAssertTrue(routeRow.waitUntilEnabledAndHittable(timeout: 10), "The route row should open the list")
        routeRow.tap()
        XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5), "\(title) should open")
        let list = app.descendants(matching: .any)["cashu.payment.sources"].firstMatch
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        XCTAssertTrue(spendingSource.waitForExistence(timeout: 5), "Spending is listed")
        XCTAssertTrue(savingsSource.waitForExistence(timeout: 5), "Savings is listed")
        // Let the sheet settle at its detent before measuring.
        let settled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: savingsSource)
        _ = XCTWaiter.wait(for: [settled], timeout: 3)
        return SourceList(frame: list.frame, rows: [spendingSource.label, savingsSource.label])
    }

    /// Closes the list by tapping the row that is already selected, which
    /// changes nothing.
    private func closeSourceList(title: String) {
        let selected = savingsSource.isSelected ? savingsSource : spendingSource
        tapWhenReady(selected)
        XCTAssertTrue(app.navigationBars[title].waitForNonExistence(timeout: 5), "\(title) should close")
    }

    /// The list has the same rows and the same height in both states.
    private func assertSameList(_ before: SourceList, _ after: SourceList, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(before.rows, after.rows, "Same rows whichever source is selected", file: file, line: line)
        XCTAssertEqual(before.frame.height, after.frame.height, accuracy: 1, "The list changed height", file: file, line: line)
        XCTAssertEqual(before.frame.minY, after.frame.minY, accuracy: 1, "The list moved", file: file, line: line)
    }

    /// A source that can't pay stays listed, disabled, with its reason in
    /// place of its supporting text.
    private func assertDisabledWithReason(_ row: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertFalse(row.isEnabled, "\(row.label) can't pay, so it's disabled", file: file, line: line)
        let reason = row.value as? String ?? ""
        XCTAssertFalse(reason.isEmpty, "\(row.label) says why", file: file, line: line)
        XCTAssertFalse(reason.hasSuffix("available") && !reason.hasPrefix("Not enough"),
                       "the reason replaces the balance line: \(reason)", file: file, line: line)
    }

    /// Waits until [element]'s frame has held still for half a second.
    private func waitForStableFrame(_ element: XCUIElement, timeout: TimeInterval = 10,
                                    file: StaticString = #filePath, line: UInt = #line) {
        var previous = CGRect.null
        var stableSince = Date()
        let settled = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            guard element.exists else {
                previous = .null
                stableSince = Date()
                return false
            }
            let frame = element.frame
            guard frame == previous else {
                previous = frame
                stableSince = Date()
                return false
            }
            return Date().timeIntervalSince(stableSince) >= 0.5
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [settled], timeout: timeout), .completed,
                       "The card should settle", file: file, line: line)
    }

    private func waitForLabel(of element: XCUIElement, _ label: String, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", label), object: element)
        let done = XCTWaiter.wait(for: [expectation], timeout: timeout) == .completed
        if !done { attachState() }
        return done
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
}
