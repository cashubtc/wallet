import XCTest

/// Settings → Savings → Move (onchain-wallet.md §10). Savings runs on the
/// app's in-memory fake wallet (`UITEST_FAKE_ONCHAIN_SAT`) and the seeded
/// placeholder mint advertises on-chain minting and melting and hands out a
/// deposit address without a live mint (`UITEST_FAKE_MINT_DEPOSIT_ADDRESS`),
/// so no BDK, chain server or mint is needed.
final class SavingsMoveUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWalletWithMint }
    override var launchesAppAutomatically: Bool { false }

    private func launch() {
        app.launchEnvironment["UITEST_SEED_MINT_ONCHAIN"] = "1"
        app.launchEnvironment["UITEST_SEED_MINT_NAME"] = "Mutinynet Test Mint"
        app.launchEnvironment["UITEST_FAKE_MINT_DEPOSIT_ADDRESS"] = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
        app.launchEnvironment["UITEST_FAKE_ONCHAIN_SAT"] = "500000"
        app.launchArguments += ["-onchainDebugForceNetwork", "signet"]
        app.launch()
    }

    /// The Move group sits right under the balance; Move to Spending opens
    /// Send's amount step and then its review rows: From, To, Arrives,
    /// Network fee, Total, and Move. Moving shows the pending face.
    func testMoveToSpendingReachesTheReviewAndMoves() throws {
        launch()
        waitForMainTab()

        tapWhenReady(app.buttons["wallet-settings-button"], timeout: 20)
        let savingsRow = app.buttons["settings-savings-row"]
        scrollToButton(savingsRow)
        tapWhenReady(savingsRow)

        let toSpending = app.buttons["settings-savings-move-to-spending"]
        XCTAssertTrue(toSpending.waitForExistence(timeout: 20), "Move to Spending is offered with an on-chain mint")
        XCTAssertTrue(toSpending.isEnabled, "Savings holds 500,000 sat")
        let toSavings = app.buttons["settings-savings-move-to-savings"]
        XCTAssertTrue(toSavings.exists, "the mint can pay out on-chain")
        XCTAssertFalse(toSavings.isEnabled, "the mint holds no ecash: nothing to move to Savings")
        XCTAssertTrue(app.staticTexts["Move"].exists, "one group, titled Move")
        attach("move-savings")

        tapWhenReady(toSpending)
        XCTAssertTrue(app.navigationBars["Move to Spending"].waitForExistence(timeout: 10))
        XCTAssertTrue(
            app.descendants(matching: .any)["cashu.send.amount.available"].waitForExistence(timeout: 5),
            "Send's \"N available · Max\" line"
        )
        for digit in ["2", "5", "0", "0", "0"] {
            tapWhenReady(app.buttons[digit])
        }
        tapWhenReady(app.buttons["savings-move-continue"], timeout: 10)

        let from = app.descendants(matching: .any)["savings-move-from"]
        let to = app.descendants(matching: .any)["savings-move-to"]
        XCTAssertTrue(from.waitForExistence(timeout: 20), "From row")
        XCTAssertTrue(to.exists, "To row")
        XCTAssertEqual(from.label, "From")
        XCTAssertEqual(from.value as? String, "Savings")
        XCTAssertTrue((to.label + " " + (to.value as? String ?? "")).contains("Mutinynet Test Mint"), to.label)
        XCTAssertTrue(app.descendants(matching: .any)["cashu.send.review.speed"].exists, "Arrives row")
        let fee = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@", "Network fee", "846")).firstMatch
        XCTAssertTrue(fee.waitForExistence(timeout: 10), "Normal pays 6 sat/vB")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Total")).firstMatch.exists)
        let move = app.buttons["savings-move-commit"]
        XCTAssertTrue(move.waitUntilEnabled(true, timeout: 10), "the move can go")
        XCTAssertEqual(move.label.hasPrefix("Move"), true, move.label)
        attach("move-review")

        tapWhenReady(move)
        XCTAssertTrue(app.staticTexts["Moving to Spending"].waitForExistence(timeout: 15), "the pending face")
        XCTAssertTrue(app.buttons["Done"].exists)
        attach("move-status")
    }

    private func attach(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
