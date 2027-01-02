import XCTest
import UIKit

/// UI tests verifying tab-bar navigation after wallet creation.
final class MainTabUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWallet }

    // MARK: - Tests

    /// Without a fiat line the balance still taps: bitcoin → hidden → bitcoin.
    /// Hidden survives a relaunch, and nothing below the hero moves.
    func testBalanceTapHidesAndShowsWithoutMovingTheHome() {
        waitForMainTab()
        let balance = app.buttons["wallet-balance-sat"]
        XCTAssertTrue(balance.waitForExistence(timeout: 10), "The home balance should be a button")
        XCTAssertTrue(balance.label.hasPrefix("Balance: "), "Unexpected label: \(balance.label)")
        let receive = app.buttons["wallet-action-receive"]
        XCTAssertTrue(receive.waitForExistence(timeout: 5))
        let receiveY = receive.frame.minY
        let balanceHeight = balance.frame.height

        tapWhenReady(balance)
        assertLabel(of: balance, becomes: "Balance hidden")
        XCTAssertEqual(receive.frame.minY, receiveY, accuracy: 0.5, "Hiding must not move the actions")
        XCTAssertEqual(balance.frame.height, balanceHeight, accuracy: 0.5, "Hiding must not resize the hero")

        relaunchPreservingWallet()
        let relaunched = app.buttons["wallet-balance-sat"]
        XCTAssertTrue(relaunched.waitForExistence(timeout: 10))
        assertLabel(of: relaunched, becomes: "Balance hidden")

        tapWhenReady(relaunched)
        let shown = expectation(for: NSPredicate(format: "label BEGINSWITH %@", "Balance: "), evaluatedWith: relaunched)
        wait(for: [shown], timeout: 5)
    }

    /// Side by side at an accessibility size, each half-width button broke its
    /// word across lines ("Re-ceiv-e"). The pair stacks there instead.
    func testHomeActionsStackAtAccessibilitySizes() {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        waitForMainTab()
        let receive = app.buttons["wallet-action-receive"]
        let send = app.buttons["wallet-action-send"]
        XCTAssertTrue(receive.waitForExistence(timeout: 10))
        XCTAssertTrue(send.waitForExistence(timeout: 5))
        XCTAssertGreaterThanOrEqual(send.frame.minY, receive.frame.maxY - 1, "Send should sit below Receive")
        XCTAssertEqual(receive.frame.width, send.frame.width, accuracy: 1)
        XCTAssertGreaterThan(receive.frame.width, app.frame.width * 0.75, "Each action should take the row's full width")
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "home-actions-large-text"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testWalletNoMintEmptyStateOpensConnectMintPicker() throws {
        waitForMainTab()

        XCTAssertTrue(
            app.staticTexts["Add a mint to get started"].waitForExistence(timeout: 5),
            "A wallet without mints should explain that a mint is required"
        )

        let addMint = app.buttons["Add mint"]
        tapWhenReady(addMint)

        XCTAssertTrue(
            app.navigationBars["Add mint"].waitForExistence(timeout: 5),
            "The Wallet empty-state CTA should open mint setup directly"
        )
        XCTAssertTrue(
            app.staticTexts["KNOWN MINTS"].waitForExistence(timeout: 5),
            "Mint setup should lead with the curated shortlist, not a URL field"
        )
        // The CTA and the sheet title already say "Add mint"; a third restatement
        // is exactly the header stacking this surface removed.
        XCTAssertFalse(
            app.staticTexts["Add a mint first"].exists,
            "The headline is for the Send context, where the title says 'Send'"
        )

        tapWhenReady(app.buttons["Add by URL"])

        XCTAssertTrue(
            app.textFields["mints-add-url-field"].waitForExistence(timeout: 5),
            "Custom URL entry should push into the same sheet"
        )
    }

    func testSendWithoutMintOffersConnectMintAndUnwindsWithBack() throws {
        waitForMainTab()

        // Send is tappable with no mints: the sheet answers with the
        // connect-a-mint surface rather than the button sitting dead.
        tapWhenReady(app.buttons["Send"])

        XCTAssertTrue(
            app.navigationBars["Send"].waitForExistence(timeout: 5),
            "The Send sheet keeps its own title"
        )
        XCTAssertTrue(
            app.staticTexts["Add a mint first"].waitForExistence(timeout: 5),
            "The Send context explains why the flow stalled"
        )

        tapWhenReady(app.buttons["Add by URL"])

        XCTAssertTrue(
            app.navigationBars["Add by URL"].waitForExistence(timeout: 5),
            "Custom URL entry pushes inside the Send sheet"
        )
        XCTAssertTrue(app.textFields["mints-add-url-field"].waitForExistence(timeout: 5))

        // Tap back once the push has settled: a bare tap mid-transition can
        // land on nothing and leave the sheet on "Add by URL".
        tapWhenReady(app.navigationBars["Add by URL"].buttons.element(boundBy: 0))

        XCTAssertTrue(
            app.staticTexts["Add a mint first"].waitForExistence(timeout: 10),
            "Back should return to the picker, not dismiss the sheet"
        )
    }

    func testPrimaryNavigationAndEmptyMintsState() throws {
        waitForMainTab()

        let tabBar = mainTabBar()
        XCTAssertEqual(tabBar.buttons.count, 3)
        XCTAssertTrue(tabButton("History").exists)
        XCTAssertTrue(tabButton("Mints").exists)
        waitForSelectedTab("Wallet")

        tapTab("History")
        XCTAssertTrue(
            screen("history-screen").waitForExistence(timeout: 10),
            "History view should appear"
        )
        // The screen container exists even when its content fails to mount
        // (the identifier is on the NavigationStack), so also assert rendered
        // content: a fresh wallet must show the title and the empty state.
        XCTAssertTrue(
            app.navigationBars["History"].waitForExistence(timeout: 5),
            "History title should render on an empty wallet"
        )
        XCTAssertTrue(
            app.staticTexts["No Activity Yet"].waitForExistence(timeout: 5),
            "Fresh wallet should show the History empty state"
        )

        tapTab("Mints")
        XCTAssertTrue(
            screen("mints-screen").waitForExistence(timeout: 10),
            "Mints view should appear"
        )
        XCTAssertTrue(
            app.buttons["mints-add-button"].waitForExistence(timeout: 5),
            "Mints tab should show the Add mint button when no mint is configured"
        )

        tapTab("Wallet")
    }

    private func assertLabel(
        of element: XCUIElement,
        becomes label: String,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let changed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", label), object: element)
        if XCTWaiter.wait(for: [changed], timeout: 5) != .completed {
            XCTFail("Expected label \"\(label)\", got \"\(element.label)\"", file: file, line: line)
        }
    }
}


/// Actual receipt pages with deterministic catalog records, without a live mint.
final class ActivityDetailUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        // Include cold simulator launch and termination in the budget for
        // receipt journeys. Individual UI waits stay short and bounded.
        executionTimeAllowance = 180
    }

    private func dismissReceipt(in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        // Receipts are pushed pages: Back pops them, as the edge swipe would.
        let back = app.navigationBars.buttons["BackButton"]
        XCTAssertTrue(back.waitUntilEnabledAndHittable(timeout: 5), file: file, line: line)
        back.tap()
        XCTAssertTrue(back.waitForNonExistence(timeout: 5), "Receipt should pop", file: file, line: line)
    }

    /// A receipt pushed from History or Home keeps the tab bar where it was,
    /// and Back and the edge swipe leave it there.
    func testReceiptPageKeepsTabBarInPlace() {
        continueAfterFailure = false
        for page in ["tabs-history", "tabs"] {
            let app = XCUIApplication()
            app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": page, "CI_INTEGRATION_TEST": "1",
                                     "UITEST_DISABLE_ANIMATIONS": "1"]
            app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
            app.launch()
            let tabBar = app.tabBars.firstMatch
            XCTAssertTrue(tabBar.waitUntilEnabledAndHittable(timeout: 10), page)
            let home = tabBar.frame
            let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Lightning'")).firstMatch

            for leave in ["Back", "edge swipe"] {
                XCTAssertTrue(row.waitUntilEnabledAndHittable(timeout: 10), page)
                row.tap()
                XCTAssertTrue(app.staticTexts["Status"].waitForExistence(timeout: 5), page)
                XCTAssertTrue(tabBar.waitUntilEnabledAndHittable(timeout: 5), "\(page): the receipt keeps the tab bar")
                XCTAssertEqual(tabBar.frame, home, "\(page): the tab bar must not move on the receipt")
                if leave == "Back" {
                    app.navigationBars.buttons["BackButton"].tap()
                } else {
                    app.coordinate(withNormalizedOffset: CGVector(dx: 0.005, dy: 0.5))
                        .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)))
                }
                XCTAssertTrue(app.staticTexts["Status"].waitForNonExistence(timeout: 5), "\(page): \(leave) should pop")
                XCTAssertTrue(tabBar.waitUntilEnabledAndHittable(timeout: 5), "\(page): the tab bar stays after \(leave)")
                XCTAssertEqual(tabBar.frame, home, "\(page): the tab bar must stay where it was after \(leave)")
            }
            app.terminate()
        }
    }

    func testFailedHistoryRowIsVisibleAndMatchesReceiptStatus() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "history", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }
        let failed = app.buttons["failed-lightning"]
        let completed = app.buttons["sent-lightning"]
        XCTAssertTrue(failed.waitForExistence(timeout: 10))
        XCTAssertTrue(failed.label.contains("failed"))
        // A failed payment is titled as one, never "Lightning paid".
        XCTAssertTrue(failed.label.hasPrefix("Payment failed"))
        XCTAssertFalse(failed.label.contains("Lightning paid"))
        XCTAssertTrue(completed.label.contains("completed"))
        // The leading X carries failure styling; there is no third visible status line.
        XCTAssertFalse(app.staticTexts["Failed"].exists)
        XCTAssertEqual(failed.frame.height, completed.frame.height, accuracy: 1)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "failed-and-completed-history-rows"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        failed.tap()
        XCTAssertTrue(app.staticTexts["Status"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.images["Failed"].exists)
        dismissReceipt(in: app)
        XCTAssertTrue(completed.waitForExistence(timeout: 5))
        completed.tap()
        XCTAssertTrue(app.staticTexts["Status"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.images["Completed"].exists)
        XCTAssertTrue(app.staticTexts["Paid"].exists)
    }

    func testCurrencyAndMintEditsShowNewRequestWithoutRelabelingOldPayments() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_REQUEST_CURRENCY_EDITS": "1", "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }
        let row = app.buttons["cashu-request-received"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        let total = app.descendants(matching: .any).matching(identifier: "Total received").firstMatch
        XCTAssertEqual(total.value as? String, "₿1,234")
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "payments received")).firstMatch.exists)
        let beforeEditing = XCTAttachment(screenshot: app.screenshot())
        beforeEditing.name = "cashu-request-received-clean-details"
        beforeEditing.lifetime = .keepAlways
        add(beforeEditing)
        app.buttons["Unit"].tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "USD")).firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "cashu.history.payment-code").firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["Unit"].value as? String, "USD")
        XCTAssertFalse(total.exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "request-after-currency-change"
        attachment.lifetime = .keepAlways
        add(attachment)
        app.buttons["Mint"].tap()
        app.staticTexts["Sat mint"].tap()
        XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "cashu.history.payment-code").firstMatch.waitForExistence(timeout: 5))
        XCTAssertFalse(total.exists)
        // Back in sats at a mint with nothing else to offer, the row has gone.
        XCTAssertFalse(app.descendants(matching: .any).matching(identifier: "Unit").firstMatch.exists)
    }

    /// The line under the QR that shows your Nearby name also edits it, until a
    /// payer connects: then the name holds still.
    func testNearbyNameIsEditedFromItsLine() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "cashu-request-any-nearby", "CI_INTEGRATION_TEST": "1"]
        app.launch()
        defer { app.terminate() }
        let line = app.buttons["bitchatEditName"]
        XCTAssertTrue(line.waitForExistence(timeout: 10))
        XCTAssertEqual(line.label, "Visible nearby as Bright Falcon")
        line.tap()
        XCTAssertTrue(app.navigationBars["Nearby name"].waitForExistence(timeout: 5))

        app.terminate()
        app.launchEnvironment["SHOW_COMPONENT_CATALOG"] = "cashu-request-amount-connected"
        app.launch()
        let connected = app.descendants(matching: .any)["bitchatReceiveIndicator"].firstMatch
        XCTAssertTrue(connected.waitForExistence(timeout: 10))
        XCTAssertEqual(connected.label, "Quiet Otter connected")
        XCTAssertFalse(line.exists)
    }

    func testLargeTextRequestActionsRemainReadable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        app.launch()
        defer { app.terminate() }
        let request = app.buttons["cashu-request-received"]
        XCTAssertTrue(request.waitForExistence(timeout: 10))
        request.tap()
        let copy = app.buttons["Copy"]
        let newRequest = app.buttons["New Request"]
        XCTAssertTrue(newRequest.waitForExistence(timeout: 5))
        XCTAssertTrue(copy.isHittable)
        XCTAssertTrue(newRequest.isHittable)
        XCTAssertGreaterThanOrEqual(newRequest.frame.minY, copy.frame.maxY)
        XCTAssertEqual(copy.frame.width, newRequest.frame.width, accuracy: 1)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "cashu-request-large-text"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testLargeTextKeepsReceiveCopyPinnedAndDetailsCompact() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_RECEIVE_QUOTE": "1", "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
        app.launch()
        defer { app.terminate() }
        let address = app.buttons["unfunded-bitcoin"]
        XCTAssertTrue(address.waitForExistence(timeout: 10))
        address.tap()
        let copy = app.buttons["Copy Address"]
        XCTAssertTrue(copy.waitForExistence(timeout: 5))
        XCTAssertTrue(copy.isHittable, "Copy must be visible without scrolling")
        let copyFrame = copy.frame
        app.scrollViews.firstMatch.swipeUp()
        XCTAssertTrue(copy.isHittable)
        XCTAssertEqual(copy.frame.minY, copyFrame.minY, accuracy: 1, "Copy must stay pinned while metadata scrolls")
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "receive-large-text-pinned-copy"; capture.lifetime = .keepAlways; add(capture)
        dismissReceipt(in: app)

        app.buttons["sent-lightning"].tap()
        let details = app.buttons["cashu.history.details"]
        XCTAssertTrue(details.waitForExistence(timeout: 5))
        XCTAssertEqual(details.staticTexts["Details"].frame.midY, details.images["chevron.right"].frame.midY,
                       accuracy: 1, "The disclosure icon must stay beside the label at accessibility sizes")
        let receipt = XCTAttachment(screenshot: app.screenshot())
        receipt.name = "receipt-large-text-inline-disclosure"; receipt.lifetime = .keepAlways; add(receipt)
        details.tap()
        XCTAssertTrue(app.navigationBars["Details"].waitForExistence(timeout: 5))
    }

    func testOnchainStatusRowKeepsItsSizeAcrossEveryStage() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "onchain-status", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        let row = app.descendants(matching: .any).matching(identifier: "cashu.receive.onchain-status").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        let next = app.buttons["next-onchain-status"]
        let height = row.frame.height
        for expected in [
            "Waiting for deposit",
            "2,317 sats, in mempool",
            "2,317 sats, 1 confirmation",
            "300,000 sats, 45 confirmations",
            "Adding 300,000 sats to wallet",
            "300,000 sats, retrying",
            "300,000 sats, not added to your wallet yet. It's safe and we'll keep trying.",
            "Expired",
        ] {
            // A completed tap does not guarantee SwiftUI has published the
            // next stage to accessibility yet. Wait for that exact value.
            let stage = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "value == %@", expected), object: row
            )
            XCTAssertEqual(XCTWaiter.wait(for: [stage], timeout: 5), .completed,
                           "Expected onchain status: \(expected)")
            XCTAssertEqual(row.value as? String, expected)
            XCTAssertEqual(row.frame.height, height, accuracy: 0.5, "The Status row must not change size")
            if expected.contains("not added") {
                // Only now is the row the retry button.
                XCTAssertEqual(row.elementType, .button)
                row.tap()
                XCTAssertEqual(app.staticTexts["onchain-status-retries"].label, "Retries: 1")
            } else {
                XCTAssertNotEqual(row.elementType, .button)
            }
            next.tap()
        }
    }

    func testUnconfirmedPaymentShowsWaitingFaceNotFailure() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "awaiting-mint", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        // Held, not failed: the face names what it waits on and says the funds are held.
        XCTAssertTrue(app.staticTexts["Waiting for Mint"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Payment Failed"].exists)
        XCTAssertTrue(app.staticTexts[
            "The mint hasn't confirmed this payment yet. Your funds are held until it's paid or refunded."
        ].exists)
        // Nothing to retry; History is where the payment resolves.
        XCTAssertFalse(app.buttons["Try Again"].exists)
        let viewHistory = app.buttons["View in History"]
        XCTAssertTrue(viewHistory.exists)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "payment-awaiting-mint"
        attachment.lifetime = .keepAlways
        add(attachment)

        viewHistory.tap()
        XCTAssertTrue(app.staticTexts["awaiting-mint-viewed-history"].waitForExistence(timeout: 5))
    }

    func testReturnedFundsPaymentShowsFailedFaceWithRetryAndDone() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "payment-failed", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        // A failure, not a wait: the funds are back, and the face says so.
        XCTAssertTrue(app.staticTexts["Payment Failed"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["Waiting for Mint"].exists)
        XCTAssertTrue(app.staticTexts[
            "The payment didn't go through, and your funds are back in your wallet."
        ].exists)
        // Retrying and leaving are both offered.
        let tryAgain = app.buttons["Try Again"]
        let done = app.buttons["Done"]
        XCTAssertTrue(tryAgain.exists)
        XCTAssertTrue(done.exists)
        XCTAssertFalse(app.buttons["View in History"].exists)
        XCTAssertLessThan(tryAgain.frame.minY, done.frame.minY)

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "payment-failed-funds-returned"
        attachment.lifetime = .keepAlways
        add(attachment)

        done.tap()
        XCTAssertTrue(app.staticTexts["Tapped Done"].waitForExistence(timeout: 5))
        tryAgain.tap()
        XCTAssertTrue(app.staticTexts["Tapped Try Again"].waitForExistence(timeout: 5))
    }

    func testTheMintCanBeChangedOnAPaymentReview() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "pay-review", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        let mint = app.buttons["From Alpine Mint"]
        XCTAssertTrue(mint.waitForExistence(timeout: 10))
        mint.tap()
        XCTAssertTrue(app.buttons["From Harbor Mint"].waitForExistence(timeout: 5),
                      "A tap on the mint must reach its button")
    }

    func testOpeningQRSheets() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_RECEIVE_QUOTE": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        for id in ["pending-ecash", "unfunded-bitcoin"] {
            let row = app.buttons[id]
            XCTAssertTrue(row.waitUntilEnabledAndHittable(timeout: 10))
            row.tap()
            let copy = app.buttons[id == "pending-ecash" ? "Copy token" : "Copy Address"]
            XCTAssertTrue(copy.waitUntilEnabledAndHittable(timeout: 5))
            if id == "pending-ecash" {
                XCTAssertTrue(app.buttons["cashu.history.manage-pending-send"].exists)
                XCTAssertTrue(app.buttons["Share"].isHittable)
                XCTAssertTrue(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists)
            } else {
                XCTAssertTrue(app.buttons["Address"].isHittable)
            }
            dismissReceipt(in: app)
        }
    }

    func testDepositReceiptKeepsItsQROnlyUntilMoneyIsSeen() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        let unfunded = app.buttons["unfunded-bitcoin"]
        XCTAssertTrue(unfunded.waitForExistence(timeout: 10))
        unfunded.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        func statusRow(_ value: String) -> XCUIElement {
            app.descendants(matching: .any)
                .matching(NSPredicate(format: "label == 'Status' AND value == %@", value)).firstMatch
        }
        XCTAssertTrue(statusRow("Waiting for deposit").waitForExistence(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists)
        dismissReceipt(in: app)

        let mempool = app.buttons["mempool-bitcoin"]
        XCTAssertTrue(mempool.waitForExistence(timeout: 10))
        mempool.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let progress = app.descendants(matching: .any)["cashu.history.onchain-deposit"].firstMatch
        XCTAssertTrue(progress.waitForExistence(timeout: 5))
        XCTAssertEqual(progress.label, "Pending")
        XCTAssertEqual(app.navigationBars.staticTexts["Receiving Bitcoin"].exists, true)
        XCTAssertFalse(app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == 'Status'")).firstMatch.exists,
                       "A seen deposit's stage sits under its amount, not in a Status row")
        XCTAssertFalse(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists,
                       "A funded address is not handed out again")
        XCTAssertFalse(app.buttons["Share"].exists)
        XCTAssertTrue(app.buttons["Address"].exists)
    }

    func testReceiptLayoutAndVisiblePaymentCode() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        for id in ["pending-lightning", "paid-lightning", "sent-lightning", "received-ecash", "received-bitcoin", "failed-lightning", "reusable-invoice", "cashu-request", "cashu-request-received", "cashu-request-usd"] {
            let row = app.buttons[id]
            XCTAssertTrue(row.waitForExistence(timeout: 10))
            // Catalogue rows still exist behind a dismissing sheet. Wait for
            // the previous presentation to release touches before opening the next.
            XCTAssertTrue(row.waitUntilEnabledAndHittable(timeout: 5))
            row.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            let isRequest = id == "reusable-invoice" || id.hasPrefix("cashu-request")
            if isRequest {
                // Requests list their facts as detail rows and end with Details.
                XCTAssertTrue(app.buttons["cashu.history.details"].waitForExistence(timeout: 5))
                XCTAssertFalse(app.staticTexts["Created"].exists)
            } else {
                XCTAssertTrue(app.staticTexts["Status"].waitForExistence(timeout: 5))
            }
            if !isRequest { XCTAssertTrue(app.staticTexts["Date"].exists) }
            if id.hasPrefix("cashu-request") {
                XCTAssertTrue(app.buttons["New Request"].isHittable)
                // The fixtures ask for any amount, so a badge offers to add one.
                XCTAssertTrue(app.buttons["Set an amount"].isHittable)
                XCTAssertFalse(app.staticTexts["Any amount"].exists)
            }
            if id == "reusable-invoice" || id == "cashu-request-received" || id == "cashu-request-usd" {
                let total = app.descendants(matching: .any).matching(identifier: "Total received").firstMatch
                XCTAssertTrue(total.exists)
                let expected = id == "cashu-request-usd" ? "$12.34" : id == "reusable-invoice" ? "₿2,100" : "₿1,234"
                XCTAssertEqual(total.value as? String, expected)
            } else if id == "cashu-request" {
                XCTAssertFalse(app.descendants(matching: .any).matching(identifier: "Total received").firstMatch.exists)
            }
            if id == "failed-lightning" { XCTAssertTrue(app.images["Failed"].exists) }
            if ["paid-lightning", "sent-lightning", "received-ecash", "received-bitcoin"].contains(id) {
                XCTAssertTrue(app.images["Completed"].exists)
            }
            XCTAssertTrue(app.descendants(matching: .any)["Mint"].firstMatch.exists)
            XCTAssertFalse(app.buttons["Close"].exists)
            let attachment = XCTAttachment(screenshot: app.screenshot())
            attachment.name = id
            attachment.lifetime = .keepAlways
            add(attachment)

            if id == "pending-lightning" || isRequest {
                XCTAssertTrue(app.buttons["Share"].isHittable)
                XCTAssertTrue(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists)
            } else {
                XCTAssertFalse(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists)
            }
            XCTAssertFalse(app.buttons["Show QR code"].exists)
            XCTAssertFalse(app.buttons["Hide QR code"].exists)
            dismissReceipt(in: app)
        }
    }

    func testReceiptDetailsRowOpensTechnicalDetails() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        let row = app.buttons["sent-lightning"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let details = app.buttons["cashu.history.details"]
        XCTAssertTrue(details.waitForExistence(timeout: 5))
        let receipt = XCTAttachment(screenshot: app.screenshot())
        receipt.name = "receipt-with-details-row"
        receipt.lifetime = .keepAlways
        add(receipt)

        details.tap()
        XCTAssertTrue(app.navigationBars["Details"].waitForExistence(timeout: 5))
        for label in ["Method", "Quote ID", "Request", "Payment Proof"] {
            XCTAssertTrue(app.descendants(matching: .any)[label].firstMatch.exists, label)
        }
        XCTAssertTrue(app.buttons["cashu.history.details.copy-all"].exists)
        let sheet = XCTAttachment(screenshot: app.screenshot())
        sheet.name = "transaction-details-sheet"
        sheet.lifetime = .keepAlways
        add(sheet)

        // Details is pushed after the receipt: Back returns to it.
        app.navigationBars["Details"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Details"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(details.exists)
    }
    func testDetailsRefreshesWhenSamePaymentCompletes() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1",
                                 "UITEST_DETAILS_UPDATES": "1", "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launch()
        defer { app.terminate() }
        XCTAssertTrue(app.buttons["updating-payment"].waitForExistence(timeout: 10))
        app.buttons["updating-payment"].tap()
        let status = app.descendants(matching: .any).matching(identifier: "Status").firstMatch
        XCTAssertTrue(status.waitForExistence(timeout: 5))
        XCTAssertEqual(status.value as? String, "Pending")
        app.buttons["Complete payment"].tap()
        let completed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == 'Completed'"), object: status)
        XCTAssertEqual(XCTWaiter.wait(for: [completed], timeout: 5), .completed)
        let fee = app.descendants(matching: .any).matching(identifier: "Fee").firstMatch
        // The sheet follows the ₿ setting, on by default.
        XCTAssertEqual(fee.value as? String, "₿2")
        XCTAssertTrue(app.buttons["Payment Proof"].exists)
        let capture = XCTAttachment(screenshot: app.screenshot())
        capture.name = "same-id-completed-details"; capture.lifetime = .keepAlways; add(capture)
    }

    func testReusableInvoiceDetailsExposeQuoteAndLinkedPayment() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1", "UITEST_DISABLE_ANIMATIONS": "1"]
        app.launch()
        defer { app.terminate() }
        XCTAssertTrue(app.buttons["reusable-invoice"].waitForExistence(timeout: 10))
        app.buttons["reusable-invoice"].tap()
        let details = app.buttons["cashu.history.details"]
        XCTAssertTrue(details.waitForExistence(timeout: 5))
        let receiptCapture = XCTAttachment(screenshot: app.screenshot())
        receiptCapture.name = "reusable-receipt-details-entry"; receiptCapture.lifetime = .keepAlways; add(receiptCapture)
        details.tap()
        let detailsCapture = XCTAttachment(screenshot: app.screenshot())
        detailsCapture.name = "reusable-details-open"; detailsCapture.lifetime = .keepAlways; add(detailsCapture)
        XCTAssertTrue(app.navigationBars["Details"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Quote ID"].exists)
        let payment = app.buttons["cashu.history.details.payment.fixture-payment"]
        // Swipe the inspector, not the receipt page underneath it.
        let scroll = app.scrollViews.containing(.button, identifier: "cashu.history.details.payment.fixture-payment").firstMatch
        for _ in 0..<8 {
            if payment.exists && scroll.frame.contains(payment.frame) { break }
            scroll.swipeUp()
        }
        XCTAssertTrue(payment.isHittable)
        payment.tap()
        let id = app.buttons.matching(NSPredicate(format: "label == %@ AND value == %@", "ID", "fixture-payment")).firstMatch
        XCTAssertTrue(id.waitForExistence(timeout: 5))
        XCTAssertTrue(id.isHittable)
        let method = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@ AND value == %@", "Method", "Lightning (BOLT12)")).firstMatch
        XCTAssertTrue(method.exists)
        // The payment's details push after the request's; Back returns to them.
        app.navigationBars.buttons["BackButton"].tap()
        XCTAssertTrue(payment.waitForExistence(timeout: 5))
    }

    /// A transfer is one receipt naming both mints, not a Lightning payment
    /// with a proof to copy.
    func testTransferReceiptNamesBothMints() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "activity", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        defer { app.terminate() }

        for (id, status) in [("transfer", "Completed"), ("arriving-transfer", "Arriving at other.example")] {
            let row = app.buttons[id]
            XCTAssertTrue(row.waitForExistence(timeout: 10))
            row.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            XCTAssertTrue(app.staticTexts["From"].waitForExistence(timeout: 5))
            XCTAssertTrue(app.staticTexts["To"].exists)
            XCTAssertTrue(app.staticTexts[status].exists)
            XCTAssertFalse(app.staticTexts["Mint"].exists)
            XCTAssertFalse(app.staticTexts["Payment Proof"].exists)
            XCTAssertFalse(app.descendants(matching: .any)["cashu.history.payment-code"].firstMatch.exists)
            let attachment = XCTAttachment(screenshot: app.screenshot())
            attachment.name = id
            attachment.lifetime = .keepAlways
            add(attachment)
            dismissReceipt(in: app)
        }
    }
}

/// The transfer sheet over deterministic catalog mints, without a live mint.
final class MintTransferUITests: XCTestCase {
    private func launch(contentSize: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment = ["SHOW_COMPONENT_CATALOG": "transfer", "CI_INTEGRATION_TEST": "1"]
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if let contentSize {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", contentSize]
        }
        app.launch()
        return app
    }

    private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// A row of the shared mint picker, whose label is the mint's name and
    /// then its balance. The route's own buttons start with From or To.
    private func pickerRow(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
    }

    func testAmountSurvivesASwapAndIsCheckedAgainstTheNewSource() {
        continueAfterFailure = false
        let app = launch()
        defer { app.terminate() }

        let proceed = app.buttons["mints-transfer-continue"]
        XCTAssertTrue(proceed.waitForExistence(timeout: 10))
        XCTAssertFalse(proceed.isEnabled)
        // The largest balance leaves first; the arrow is one tap from the other way.
        XCTAssertTrue(app.buttons["From Alpine Mint"].exists)
        XCTAssertTrue(app.buttons["To Harbor Mint"].exists)
        XCTAssertTrue(app.buttons["mints-transfer-max"].exists)
        capture(app, "transfer-empty")

        for key in ["5", "0", "0", "0"] { app.buttons[key].tap() }
        XCTAssertTrue(proceed.isEnabled)
        capture(app, "transfer-amount")

        app.buttons["Swap mints"].tap()
        XCTAssertTrue(app.buttons["From Harbor Mint"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["To Alpine Mint"].exists)
        // 5,000 typed, 2,100 held: the amount is kept and now exceeds the source.
        XCTAssertTrue(app.staticTexts["Insufficient balance"].waitForExistence(timeout: 5))
        XCTAssertFalse(proceed.isEnabled)
        capture(app, "transfer-swapped-over-balance")

        app.buttons["Swap mints"].tap()
        XCTAssertTrue(app.buttons["From Alpine Mint"].waitForExistence(timeout: 5))
        XCTAssertTrue(proceed.isEnabled)
    }

    func testChoosingTheOtherEndsMintSwapsAndAnEmptyMintOffersNoMaximum() {
        continueAfterFailure = false
        let app = launch()
        defer { app.terminate() }

        let source = app.buttons["From Alpine Mint"]
        XCTAssertTrue(source.waitForExistence(timeout: 10))
        source.tap()
        XCTAssertTrue(app.navigationBars["Transfer from"].waitForExistence(timeout: 5))
        capture(app, "transfer-source-picker")
        pickerRow(app, "Harbor Mint").tap()
        XCTAssertTrue(app.buttons["From Harbor Mint"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["To Alpine Mint"].exists)

        app.buttons["From Harbor Mint"].tap()
        XCTAssertTrue(app.navigationBars["Transfer from"].waitForExistence(timeout: 5))
        pickerRow(app, "Meadow Mint").tap()
        XCTAssertTrue(app.buttons["From Meadow Mint"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["mints-transfer-max"].exists)
        capture(app, "transfer-empty-source")
    }

    func testLargeTextKeepsTheRouteAndThePadReachable() {
        continueAfterFailure = false
        let app = launch(contentSize: "UICTContentSizeCategoryAccessibilityL")
        defer { app.terminate() }

        let proceed = app.buttons["mints-transfer-continue"]
        XCTAssertTrue(proceed.waitForExistence(timeout: 10))
        // The pad takes most of the screen at this size, so the mints scroll
        // above it. Nothing may overlap, and the pad stays put.
        let source = app.buttons["From Alpine Mint"]
        let swap = app.buttons["Swap mints"]
        let destination = app.buttons["To Harbor Mint"]
        XCTAssertTrue(source.isHittable)
        XCTAssertTrue(app.buttons["mints-transfer-max"].exists)
        XCTAssertGreaterThanOrEqual(swap.frame.minY, source.frame.maxY)
        XCTAssertGreaterThanOrEqual(destination.frame.minY, swap.frame.maxY - 1)
        XCTAssertTrue(app.buttons["5"].isHittable)
        XCTAssertTrue(proceed.isHittable)
        capture(app, "transfer-large-text")
    }

    /// At the largest text size the pad once grew to fill a 4.7-inch screen,
    /// leaving the amount being typed no room between the title and the keys.
    func testLargestTextKeepsTheTypedAmountInView() {
        continueAfterFailure = false
        let app = launch(contentSize: "UICTContentSizeCategoryAccessibilityXXXL")
        defer { app.terminate() }

        let one = app.buttons["1"]
        XCTAssertTrue(one.waitForExistence(timeout: 10))
        one.tap()
        let amount = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "1 sat")).firstMatch
        XCTAssertTrue(amount.waitForExistence(timeout: 5), "The typed amount should be on screen")
        let title = app.navigationBars["Transfer"]
        XCTAssertGreaterThanOrEqual(amount.frame.minY, title.frame.maxY - 1, "The amount must not sit under the title")
        // A few points of the line's leading may tuck under the pad's edge.
        XCTAssertLessThanOrEqual(amount.frame.maxY, one.frame.minY + 8, "The amount must not sit under the keys")
        capture(app, "transfer-largest-text")
    }
}


final class ReceivePasteUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWalletWithMint }

    /// Paste stays in its place with an empty clipboard, and a tap on it
    /// pastes nothing.
    func testPasteRemainsAvailableWithEmptyClipboard() {
        waitForMainTab()
        UIPasteboard.general.items = []
        tapWhenReady(app.buttons["wallet-action-receive"])
        let paste = app.buttons["Paste from clipboard"]
        XCTAssertTrue(paste.waitForExistence(timeout: 5))
        XCTAssertTrue(paste.isHittable)
        paste.tap()
        XCTAssertTrue(paste.exists)
        XCTAssertFalse(app.buttons["Clear"].exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "receive-empty-clipboard"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
