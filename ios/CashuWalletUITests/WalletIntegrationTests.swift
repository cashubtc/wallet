import XCTest

/// UI integration tests driving the real onboarding flow end-to-end.
///
/// Each test launches the app with `RESET_WALLET=1`, which makes `WalletManager`
/// wipe any persisted wallet on startup so onboarding always begins from a
/// known-empty state (see `IntegrationTestConfig` / `WalletManager.initialize`).
///
/// The mint-add smoke test connects to the live Nutshell mint started by CI.
/// Nutshell/CDK backend parity is covered by the faster mint integration suite.
final class WalletIntegrationTests: UITestBase {

    // MARK: - Tests

    /// Create a wallet and skip mint setup — should land on the main tab bar.
    func testOnboardingCreateWalletAndSkipMint() throws {
        createWalletThroughSeed()

        let skip = app.buttons["onboarding-skip-mint"]
        tapWhenReady(skip, timeout: 10, message: "First-mint step should appear")

        waitForMainTab()
    }

    /// Create a wallet and connect the live Nutshell mint via a custom URL.
    func testOnboardingAddNutshellMint() throws {
        assertCanAddMint(at: mintURL)
    }

    private func assertCanAddMint(at url: String) {
        createWalletWithMint(at: url)

        // The added mint should be listed on the Mints tab.
        tapTab("Mints")
        // The row shows the address without its scheme.
        let address = url
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
        let mintRow = app.staticTexts[address]
        XCTAssertTrue(mintRow.waitForExistence(timeout: 10), "Added mint should appear in the Mints list")
    }
}

/// Real UI receive/send flow. Fixture endpoints generate invoices, never balances.
class LivePaymentUITestBase: UITestBase {
    var fixtureURL: String!
    var fixtureSession: String!
    var backend: String { "cdk" }
    override var mintURL: String { fixtureURL + "/sessions/" + fixtureSession + "/mint/" + backend }

    override func setUpWithError() throws {
        // These journeys include onboarding, real receive/send requests and
        // relaunch. Each transport can consume its own bounded deadline.
        executionTimeAllowance = 360
        fixtureURL = ProcessInfo.processInfo.environment["PAYMENT_FIXTURE_URL"]
        try XCTSkipIf(fixtureURL == nil, "Local payment fixtures are required")
        fixtureSession = try fixtureCall("/sessions", method: "POST")["id"] as? String
        try super.setUpWithError()
    }

    override func tearDownWithError() throws {
        if fixtureSession != nil, testRun?.hasSucceeded == false {
            // Preserve transport outcomes before deleting the isolated session.
            // The fixture records methods/statuses, never invoices or proofs.
            if let state = try? fixtureCall("/sessions/" + fixtureSession),
               let requests = state["requests"],
               let data = try? JSONSerialization.data(withJSONObject: requests, options: [.prettyPrinted]),
               let text = String(data: data, encoding: .utf8) {
                let attachment = XCTAttachment(string: text)
                attachment.name = "Payment fixture request outcomes"
                attachment.lifetime = .keepAlways
                add(attachment)
            }
        }
        try super.tearDownWithError()
        if fixtureSession != nil { _ = try fixtureCall("/sessions/" + fixtureSession, method: "DELETE") }
    }

    override func launchEnvironment(for mode: LaunchMode) -> [String: String] {
        var environment = super.launchEnvironment(for: mode)
        environment["UITEST_LIVE_PAYMENTS"] = "1"
        environment["UITEST_PAYMENT_RELAY"] = fixtureURL.replacingOccurrences(of: "http://", with: "ws://") + "/sessions/" + fixtureSession + "/relay"
        return environment
    }

    func fixtureCall(_ path: String, method: String = "GET", body: [String: Any]? = nil) throws -> [String: Any] {
        var request = URLRequest(url: URL(string: fixtureURL + path)!)
        request.httpMethod = method
        request.timeoutInterval = 15
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let done = expectation(description: "Payment fixture response")
        var result: Result<[String: Any], Error>!
        URLSession.shared.dataTask(with: request) { data, response, error in
            defer { done.fulfill() }
            result = Result {
                if let error { throw error }
                guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode), let data else {
                    throw NSError(domain: "PaymentFixture", code: 1)
                }
                return try JSONSerialization.jsonObject(with: data) as! [String: Any]
            }
        }.resume()
        wait(for: [done], timeout: 20)
        return try XCTUnwrap(result, "Fixture returned no response").get()
    }

    func receiveThroughUI() {
        tapWhenReady(app.buttons["wallet-action-receive"])
        tapWhenReady(app.buttons["wallet-flow-receiveLightning"])
        XCTAssertTrue(screen("receive-lightning-screen").waitForExistence(timeout: 15))
        for digit in ["1", "0", "0"] { tapWhenReady(app.buttons[digit]) }
        tapWhenReady(app.buttons["receive-lightning-create-request"])
        // The fixture permits 30 seconds per upstream request. Quote creation,
        // status polling and issuance are separate operations, so a 30-second
        // end-to-end deadline can expire while a valid status check is running.
        let received = app.staticTexts["Payment Received"]
        XCTAssertTrue(received.waitForExistence(timeout: 90),
                      "The live invoice must settle and issue ecash before continuing")
        let done = app.buttons["Done"]
        tapWhenReady(done)
        // A tap made while the success screen is still animating in can be
        // dropped. The tab bar exists under that screen, so check the screen
        // itself closed, and tap once more only if it is still showing.
        if !received.waitForNonExistence(timeout: 5), done.exists, done.isHittable {
            done.tap()
        }
        XCTAssertTrue(received.waitForNonExistence(timeout: 10), "Done should close the receive screen")
        waitForMainTab()
    }

    func receiveThenPayAndReopenHistory() throws {
        createWalletWithMint()
        receiveThroughUI()
        let invoice = try fixtureCall("/sessions/" + fixtureSession + "/invoice", method: "POST", body: ["amount": 21])["invoice"] as! String
        tapWhenReady(app.buttons["wallet-action-send"])
        let field = app.descendants(matching: .any).matching(identifier: "Address, invoice, or Cashu Request").firstMatch
        focusTextField(field)
        field.typeText(invoice)
        let pay = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Pay 21")).firstMatch
        if backend == "nutshell" {
            // Nutshell 0.20.1 returns PENDING before its background melt task
            // persists that state. Match the native integration fixture's
            // pacing so the first status read cannot race that backend write.
            _ = try fixtureCall("/sessions/" + fixtureSession + "/faults", method: "POST", body: [
                "method": "GET", "path": "/v1/melt/quote/bolt11/",
                "action": "delay", "seconds": 1, "remaining": 1,
            ])
        }
        tapWhenReady(pay, timeout: 20)
        XCTAssertTrue(app.staticTexts["Payment Sent"].waitForExistence(timeout: 30))
        tapWhenReady(app.buttons["Done"])
        tapTab("History")
        XCTAssertTrue(app.staticTexts["Lightning paid"].firstMatch.waitForExistence(timeout: 10))
        app.terminate()
        app.launchEnvironment["RESET_WALLET"] = "0"
        app.launch()
        waitForMainTab(timeout: 30)
        tapTab("History")
        XCTAssertTrue(app.staticTexts["Lightning paid"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Lightning received"].firstMatch.exists)
    }
}

final class LiveCdkPaymentUITests: LivePaymentUITestBase {
    /// cashubtc/wallet#381: this CDK FakeWallet mint doesn't advertise NUT-05
    /// `amountless`, so an amountless invoice opens the payment sheet on its
    /// can't-pay face, never a keypad that can't quote. The hint Paste leaves
    /// for unrecognized text must survive the field's own change event.
    /// Android twin: `AmountlessInvoiceJourneyTest`.
    func testPastedHintsStayVisible() throws {
        createWalletWithMint()
        receiveThroughUI()
        // Send offers Paste only when the pasteboard already holds text as the
        // sheet opens. Start empty, as CI simulators do, then fill it first.
        UIPasteboard.general.items = []
        UIPasteboard.general.string = Self.amountlessInvoice
        tapWhenReady(app.buttons["wallet-action-send"])

        paste(Self.amountlessInvoice)
        // The face combines its headline and detail into one element.
        let blocked = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@",
            "None of your mints can pay invoices without an amount. Ask for one with the amount set."
        )).firstMatch
        XCTAssertTrue(blocked.waitForExistence(timeout: 10), "An amountless invoice no mint can pay must explain why")
        XCTAssertFalse(app.buttons["Continue"].exists, "No keypad for an invoice nothing can pay")
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "amountless-invoice-cant-pay"
        capture.lifetime = .keepAlways
        add(capture)

        let close = app.buttons["Close"]
        tapWhenReady(close)
        if !blocked.waitForNonExistence(timeout: 5) {
            // The routed sheet is still visible, so the close touch was not
            // delivered. Retry only while its original content is present.
            XCTAssertTrue(blocked.isHittable)
            tapWhenReady(close)
        }
        XCTAssertTrue(blocked.waitForNonExistence(timeout: 10), "The payment sheet should close")
        tapWhenReady(app.buttons["wallet-action-send"])
        paste("hello world")
        let unrecognized = app.staticTexts["Unrecognized — try a Lightning address, invoice, Bitcoin address, or Cashu Request"]
        XCTAssertTrue(unrecognized.waitForExistence(timeout: 10))
        assertStillShownAfterDebounce(unrecognized)
    }

    /// Paste through the field's own button, as a user would. Reading another
    /// app's pasteboard content raises the system paste prompt.
    private func paste(_ text: String) {
        UIPasteboard.general.string = text
        let pasteButton = app.buttons["Paste from clipboard"]
        XCTAssertTrue(pasteButton.waitUntilEnabledAndHittable(timeout: 5))
        let frame = pasteButton.frame
        let system = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        // The pasteboard read waits for system consent. An app-owned tap waits
        // for that blocked app to idle before we can dismiss the prompt. Tap
        // the real button through the system coordinate space, then handle
        // consent without querying the app while its read is suspended.
        system.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY))
            .tap()
        let allow = system.buttons["Allow Paste"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
    }

    /// Typing detection re-runs 400 ms after the field changes; a paste's hint
    /// must still be there afterwards.
    private func assertStillShownAfterDebounce(_ hint: XCUIElement) {
        Thread.sleep(forTimeInterval: 1.2)
        XCTAssertTrue(hint.exists, "The hint was cleared by the field's change event")
    }

    // BOLT #11 example: donation invoice with no amount in the HRP.
    private static let amountlessInvoice = "lnbc1pvjluezsp5zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zyg3zygspp5qqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqqqsyqcyq5rqwzqfqypqdpl2pkx2ctnv5sxxmmwwd5kgetjypeh2ursdae8g6twvus8g6rfwvs8qun0dfjkxaq9qrsgq357wnc5r2ueh7ck6q93dj32dlqnls087fxdwk8qakdyafkq3yap9us6v52vjjsrvywa6rt52cm9r9zqt8r2t7mlcwspyetp5h2tztugp9lfyql"

    func testQuoteAndPaymentUseSameProcessingLayout() throws {
        createWalletWithMint()
        receiveThroughUI()
        let invoice = try fixtureCall("/sessions/" + fixtureSession + "/invoice", method: "POST", body: ["amount": 21])["invoice"] as! String
        for path in ["/v1/melt/quote/bolt11", "/v1/melt/bolt11"] {
            _ = try fixtureCall("/sessions/" + fixtureSession + "/faults", method: "POST", body: [
                "method": "POST", "path": path, "action": "delay", "seconds": 15, "remaining": 1,
            ])
        }
        tapWhenReady(app.buttons["wallet-action-send"])
        let field = app.descendants(matching: .any).matching(identifier: "Address, invoice, or Cashu Request").firstMatch
        focusTextField(field)
        field.typeText(invoice)
        let processing = app.staticTexts["Processing…"]
        XCTAssertTrue(processing.waitForExistence(timeout: 10))
        let quoteTitleTop = processing.frame.minY
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'From '")).firstMatch.exists)
        let quoteCapture = XCTAttachment(screenshot: app.screenshot())
        quoteCapture.name = "quote-processing"
        quoteCapture.lifetime = .keepAlways
        add(quoteCapture)

        let pay = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Pay 21")).firstMatch
        // 15 seconds of intentional delay plus the fixture's 30-second
        // upstream deadline, with room for the UI to publish the response.
        tapWhenReady(pay, timeout: 60)
        XCTAssertTrue(processing.waitForExistence(timeout: 10))
        XCTAssertEqual(processing.frame.minY, quoteTitleTop, accuracy: 1)
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'From '")).firstMatch.exists)
        let paymentCapture = XCTAttachment(screenshot: app.screenshot())
        paymentCapture.name = "payment-processing"
        paymentCapture.lifetime = .keepAlways
        add(paymentCapture)
        XCTAssertTrue(app.staticTexts["Payment Sent"].waitForExistence(timeout: 60))
    }

    func testReceivePayAndRelaunch() throws { try receiveThenPayAndReopenHistory() }
}

final class LiveNutshellPaymentUITests: LivePaymentUITestBase {
    override var backend: String { "nutshell" }
    func testReceivePayAndRelaunch() throws { try receiveThenPayAndReopenHistory() }
}

final class LiveCashuRequestRecoveryUITests: LivePaymentUITestBase {
    override var backend: String { "controlled" }

    func testFailedDeliveryReturnsBalanceWithoutManualRecovery() throws {
        createWalletWithMint()
        tapWhenReady(app.buttons["wallet-action-receive"])
        tapWhenReady(app.buttons["wallet-flow-receiveLightning"])
        for digit in ["1", "0", "0"] { tapWhenReady(app.buttons[digit]) }
        tapWhenReady(app.buttons["receive-lightning-create-request"])
        tapWhenReady(app.buttons["Copy Invoice"], timeout: 20)
        // Reading the app's pasteboard can prompt for permission. Keep the
        // test driver free to answer that system prompt while the read waits.
        let copied = expectation(description: "Read the displayed invoice")
        var copiedInvoice: String?
        DispatchQueue.global().async {
            copiedInvoice = UIPasteboard.general.string
            copied.fulfill()
        }
        let allowPaste = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow Paste"]
        if allowPaste.waitForExistence(timeout: 3) { allowPaste.tap() }
        wait(for: [copied], timeout: 10)
        let invoice = try XCTUnwrap(copiedInvoice)
        _ = try fixtureCall("/sessions/" + fixtureSession + "/pay/controlled", method: "POST", body: ["invoice": invoice])
        XCTAssertTrue(app.staticTexts["Payment Received"].waitForExistence(timeout: 30))
        tapWhenReady(app.buttons["Done"])
        waitForMainTab()

        let encoded = try fixtureCall("/sessions/" + fixtureSession + "/request", method: "POST", body: [
            "target": fixtureURL + "/sessions/" + fixtureSession + "/unavailable",
            "amount": 21, "mints": [mintURL]
        ])["request"] as! String
        tapWhenReady(app.buttons["wallet-action-send"])
        let field = app.descendants(matching: .any).matching(identifier: "Address, invoice, or Cashu Request").firstMatch
        focusTextField(field)
        field.typeText(encoded)
        tapWhenReady(app.buttons["Pay"], timeout: 20)
        let returned = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@", "Unclaimed ecash was returned to your wallet."
        )).firstMatch
        XCTAssertTrue(returned.waitForExistence(timeout: 30))
        XCTAssertFalse(app.buttons["cashu.send.reclaim"].exists)
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "failed-request-automatically-returned"
        capture.lifetime = .keepAlways
        add(capture)
        app.navigationBars["Send"].swipeDown()
        waitForMainTab()
        let balance = app.descendants(matching: .any).matching(NSPredicate(
            format: "label BEGINSWITH %@ AND label CONTAINS %@", "Balance", "100"
        )).firstMatch
        XCTAssertTrue(balance.waitForExistence(timeout: 10))
        relaunchPreservingWallet()
        XCTAssertTrue(balance.waitForExistence(timeout: 10))
        tapTab("History")
        let reclaimedReceipt = app.descendants(matching: .any).matching(NSPredicate(
            format: "label CONTAINS %@ AND label CONTAINS[c] %@", "Ecash reclaimed", "reclaimed"
        )).firstMatch
        XCTAssertTrue(reclaimedReceipt.waitForExistence(timeout: 10))
    }
}

/// A transfer between two held mints through the real UI and real CDK: the
/// source melts, the destination issues, and History keeps one row for it.
final class LiveMintTransferUITests: LivePaymentUITestBase {
    // Funded through Receive, so it has to settle its own invoices.
    override var backend: String { "nutshell" }
    private var destinationURL: String { fixtureURL + "/sessions/" + fixtureSession + "/mint/cdk" }

    private func row(titled title: String) -> XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", title))
    }

    func testTransferBetweenMintsLeavesOneHistoryRowAfterRelaunch() throws {
        createWalletWithMint()
        receiveThroughUI()

        tapTab("Mints")
        XCTAssertFalse(app.buttons["mints-transfer-button"].exists, "A transfer needs two mints")
        tapWhenReady(app.buttons["mints-add-button"])
        let field = app.textFields["mints-add-url-field"]
        focusTextField(field)
        field.typeText(destinationURL)
        submitForm(app.buttons["mints-add-submit-button"], field: field)
        // The Mints row shows a mint's address without its scheme.
        let destinationAddress = destinationURL.replacingOccurrences(of: "http://", with: "")
        let destination = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", destinationAddress)).firstMatch
        XCTAssertTrue(destination.waitForExistence(timeout: 30))

        tapWhenReady(app.buttons["mints-transfer-button"], timeout: 10)
        XCTAssertTrue(app.buttons["Swap mints"].waitForExistence(timeout: 10))
        for digit in ["4", "0"] { tapWhenReady(app.buttons[digit]) }
        let entry = XCTAttachment(screenshot: app.screenshot())
        entry.name = "transfer-entry"
        entry.lifetime = .keepAlways
        add(entry)
        tapWhenReady(app.buttons["mints-transfer-continue"])

        let commit = app.buttons["mints-transfer-commit"]
        XCTAssertTrue(commit.waitForExistence(timeout: 30), "Both mints must quote before the transfer can be reviewed")
        XCTAssertTrue(app.staticTexts["Network fee"].exists)
        XCTAssertTrue(app.staticTexts["Total"].exists)
        let review = XCTAttachment(screenshot: app.screenshot())
        review.name = "transfer-review"
        review.lifetime = .keepAlways
        add(review)
        // Nutshell 0.20.1 returns PENDING before its background melt task
        // persists that state; pace the first status read past that race.
        _ = try fixtureCall("/sessions/" + fixtureSession + "/faults", method: "POST", body: [
            "method": "GET", "path": "/v1/melt/quote/bolt11/",
            "action": "delay", "seconds": 1, "remaining": 1,
        ])
        tapWhenReady(commit)
        XCTAssertTrue(app.staticTexts["Transfer Complete"].waitForExistence(timeout: 90),
                      "The source must pay and the destination must issue before the transfer completes")
        // The title is in the tree a frame before the face has drawn.
        XCTAssertTrue(app.buttons["Done"].waitUntilEnabledAndHittable(timeout: 10))
        let complete = XCTAttachment(screenshot: app.screenshot())
        complete.name = "transfer-complete"
        complete.lifetime = .keepAlways
        add(complete)
        tapWhenReady(app.buttons["Done"])

        tapTab("History")
        XCTAssertTrue(row(titled: "Transfer").firstMatch.waitForExistence(timeout: 10))
        // One row for the transfer: neither leg shows as a Lightning payment,
        // and the destination's invoice never shows as awaiting payment.
        XCTAssertFalse(row(titled: "Lightning paid").firstMatch.exists)
        XCTAssertFalse(row(titled: "Lightning invoice").firstMatch.exists)
        let history = XCTAttachment(screenshot: app.screenshot())
        history.name = "transfer-history"
        history.lifetime = .keepAlways
        add(history)

        app.terminate()
        app.launchEnvironment["RESET_WALLET"] = "0"
        app.launch()
        waitForMainTab(timeout: 30)
        tapTab("History")
        XCTAssertTrue(row(titled: "Transfer").firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(row(titled: "Lightning paid").firstMatch.exists)
    }
}

/// Normal sent ecash tokens remain spend-independent so users can send again
/// while earlier tokens wait to be claimed, and manage or reclaim any pending
/// token from History.
final class LivePendingEcashUITests: LivePaymentUITestBase {
    func testConcurrentEcashSendsAndHistoryReclaim() throws {
        createWalletWithMint()
        receiveThroughUI()

        createEcash(digits: ["1", "6"])
        XCTAssertTrue(app.staticTexts["Pending Ecash"].waitForExistence(timeout: 30))
        tapWhenReady(app.buttons["Close"])
        waitForMainTab()

        // The second send must succeed without redirecting to the earlier unclaimed token.
        createEcash(digits: ["2", "1"])
        XCTAssertTrue(app.staticTexts["Pending Ecash"].waitForExistence(timeout: 30))
        XCTAssertFalse(app.buttons["cashu.send.reclaim"].exists, "A completed send must not block the next send")
        tapWhenReady(app.buttons["Close"])
        waitForMainTab()

        let afterTwoSends = app.descendants(matching: .any).matching(NSPredicate(
            format: "label BEGINSWITH %@ AND label CONTAINS %@", "Balance", "63"
        )).firstMatch
        XCTAssertTrue(afterTwoSends.waitForExistence(timeout: 10), "Both sends must debit spendable balance")

        // Manage the latest pending token (21 sats) from History: check status, then reclaim.
        tapTab("History")
        let pendingRow = app.staticTexts["Ecash sent"].firstMatch
        XCTAssertTrue(pendingRow.waitForExistence(timeout: 10))
        pendingRow.tap()

        let manage = app.buttons["cashu.history.manage-pending-send"]
        XCTAssertTrue(manage.waitForExistence(timeout: 10))
        tapWhenReady(manage)

        let reclaim = app.buttons["cashu.send.reclaim"]
        XCTAssertTrue(reclaim.waitForExistence(timeout: 30))
        XCTAssertTrue(app.staticTexts["Pending Ecash"].exists)
        capture("pending-ecash")

        tapWhenReady(app.buttons["cashu.send.check-recovery"])
        XCTAssertTrue(app.staticTexts["Not claimed yet"].waitForExistence(timeout: 30))
        capture("pending-ecash-checked")

        tapWhenReady(reclaim)
        let confirm = app.buttons.matching(
            NSPredicate(format: "label == %@ AND identifier != %@", "Reclaim", "cashu.send.reclaim")
        ).firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
        capture("reclaim-confirmation")
        tapWhenReady(confirm)
        XCTAssertTrue(app.staticTexts["Ecash Reclaimed"].waitForExistence(timeout: 30))
        capture("ecash-reclaimed")

        tapWhenReady(app.buttons["Done"])
        // Done returns to the receipt page, which hides the tab bar; Back
        // leaves it for History.
        let back = app.navigationBars.buttons["BackButton"]
        if back.waitForExistence(timeout: 5) { tapWhenReady(back) }
        tapTab("Wallet")
        waitForMainTab()
        let balance = app.descendants(matching: .any).matching(NSPredicate(
            format: "label BEGINSWITH %@ AND label CONTAINS %@", "Balance", "84"
        )).firstMatch
        XCTAssertTrue(balance.waitForExistence(timeout: 10), "Reclaiming the 21-sat token must leave 84 sats available")
    }

    private func createEcash(digits: [String]) {
        tapWhenReady(app.buttons["wallet-action-send"])
        tapWhenReady(app.buttons["Ecash. Create ecash"])
        XCTAssertTrue(app.buttons["cashu.send.ecash.submit"].waitForExistence(timeout: 10))
        for digit in digits { tapWhenReady(app.buttons[digit]) }
        tapWhenReady(app.buttons["cashu.send.ecash.submit"])
    }

    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
