import UIKit
import XCTest

/// UI tests for wallet-header Settings navigation and basic interactions.
final class SettingsUITests: UITestBase {
    override var launchMode: LaunchMode { .seededWallet }
    override var launchesAppAutomatically: Bool { false }

    // MARK: - Helpers

    private func navigateToSettings() {
        // Custom mint/authentication/locale tests launch with their settings
        // already applied. Other tests start lazily on their first navigation.
        if app.state == .notRunning { app.launch() }
        waitForMainTab()
        let settings = app.buttons["wallet-settings-button"]
        tapWhenReady(settings)
    }

    // MARK: - Tests

    func testDepositRecoveryConfirmationHasContentOnFirstTapWithoutOpeningOptions() {
        navigateToSettings()
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup & Restore")).firstMatch)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Recover a deposit")).firstMatch)
        let mint = app.textFields["depositRecoveryMintURL"]
        tapWhenReady(mint)
        mint.typeText("https://mint.example")
        let quote = app.textFields["depositRecoveryQuoteID"]
        tapWhenReady(quote)
        quote.typeText("first-quote\n")
        tapWhenReady(app.buttons["recoverDepositButton"])
        let confirmation = app.staticTexts["Recover this deposit?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Claim this deposit at mint.example using this wallet's seed phrase."].exists)
        XCTAssertTrue(app.buttons["Recover"].exists)
        recoveryScreenshot("ios-first-tap-confirmation")
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(confirmation.waitForNonExistence(timeout: 5))

        // A new presentation must carry the newly validated request.
        tapWhenReady(mint)
        let value = mint.value as? String ?? ""
        mint.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count) + "https://other.mint.example\n")
        tapWhenReady(app.buttons["recoverDepositButton"])
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Claim this deposit at other.mint.example using this wallet's seed phrase."].exists)
        tapWhenReady(app.buttons["Cancel"])
    }

    /// Opt-in local Bitcoin regtest journey. The fixture pays a NUT-20 quote
    /// but never mints. The app starts with only the original seed, no mint or DB.
    func testPaidUnmintedOnchainQuoteRecoversThroughUIAndSurvivesRelaunch() throws {
        guard (try? regtestCall("/health")) != nil else {
            throw XCTSkip("Requires CI/quote-recovery-regtest.py")
        }
        let paid = try regtestCall("/new")
        let quoteID = try XCTUnwrap(paid["quote"] as? String)
        let mintURL = try XCTUnwrap(paid["mint_url"] as? String)
        XCTAssertEqual(paid["amount_paid"] as? Int, 21_000)
        XCTAssertEqual(paid["amount_issued"] as? Int, 0)
        XCTAssertGreaterThanOrEqual(try XCTUnwrap(paid["confirmations"] as? Int), 3)
        app.launchEnvironment["UITEST_SEED_MNEMONIC"] = try XCTUnwrap(paid["mnemonic"] as? String)
        navigateToSettings()
        openOnchainRecovery(mintURL: mintURL, quoteID: quoteID)
        let result = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Recovered ")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 60), "The paid deposit should recover on its first attempt")
        recoveryScreenshot("ios-regtest-recovered")
        let issued = try regtestCall("/quote/" + quoteID)
        XCTAssertEqual(issued["amount_issued"] as? Int, 21_000)
        XCTAssertEqual(issued["amount_paid"] as? Int, 21_000)

        relaunchPreservingWallet()
        navigateToSettings()
        openOnchainRecovery(mintURL: mintURL, quoteID: quoteID)
        XCTAssertTrue(app.staticTexts["Already claimed. Use Restore to recover the ecash."].waitForExistence(timeout: 60))
        let repeated = try regtestCall("/quote/" + quoteID)
        XCTAssertEqual(repeated["amount_issued"] as? Int, 21_000, "Retry must not issue a second time")
        recoveryScreenshot("ios-regtest-already-claimed")
    }

    private func openOnchainRecovery(mintURL: String, quoteID: String) {
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup & Restore")).firstMatch)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Recover a deposit")).firstMatch)
        let mint = app.textFields["depositRecoveryMintURL"]
        tapWhenReady(mint)
        mint.typeText(mintURL)
        let quote = app.textFields["depositRecoveryQuoteID"]
        tapWhenReady(quote)
        quote.typeText(quoteID + "\n")
        tapWhenReady(app.buttons["depositRecoveryOptions"])
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Payment method")).firstMatch)
        tapWhenReady(app.buttons["On-chain address"])
        tapWhenReady(app.buttons["depositRecoveryOptions"])
        let recover = app.buttons["recoverDepositButton"]
        if !recover.isHittable { app.swipeUp() }
        tapWhenReady(recover)
        XCTAssertTrue(app.staticTexts["Recover this deposit?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Claim this deposit at 127.0.0.1")).firstMatch.exists)
        recoveryScreenshot("ios-regtest-first-confirmation")
        tapWhenReady(app.buttons["Recover"])
    }

    private func regtestCall(_ path: String) throws -> [String: Any] {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:3340" + path)!)
        request.timeoutInterval = path == "/health" ? 2 : 115
        let done = expectation(description: "Local regtest fixture")
        var result: Result<[String: Any], Error>!
        URLSession.shared.dataTask(with: request) { data, response, error in
            defer { done.fulfill() }
            result = Result {
                if let error { throw error }
                guard let response = response as? HTTPURLResponse, response.statusCode == 200, let data else {
                    throw NSError(domain: "RegtestFixture", code: 1)
                }
                return try JSONSerialization.jsonObject(with: data) as! [String: Any]
            }
        }.resume()
        wait(for: [done], timeout: 120)
        return try XCTUnwrap(result).get()
    }

    func testDepositRecoveryCanChooseAnEmptyInactiveMint() {
        app.launchEnvironment["UITEST_SEED_MINT"] = "1"
        app.launchEnvironment["UITEST_SEED_MINT_URL"] = "https://mint.example"
        app.launchEnvironment["UITEST_SEED_EXTRA_MINT_URLS"] = "https://harbor.mint.example,https://north.mint.example"
        navigateToSettings()
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup & Restore")).firstMatch)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Recover a deposit")).firstMatch)
        tapWhenReady(app.buttons["depositRecoveryMintPicker"])
        let picker = app.navigationBars["Choose mint"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        for host in ["mint.example", "harbor.mint.example", "north.mint.example"] {
            XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", host)).firstMatch.exists)
        }
        recoveryScreenshot("ios-mint-picker")
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "harbor.mint.example")).firstMatch)
        XCTAssertTrue(picker.waitForNonExistence(timeout: 5))
        let mint = app.textFields["depositRecoveryMintURL"]
        XCTAssertEqual(mint.value as? String, "https://harbor.mint.example")
        let quote = app.textFields["depositRecoveryQuoteID"]
        tapWhenReady(quote)
        quote.typeText("deposit-2026-001\n")
        tapWhenReady(app.buttons["depositRecoveryOptions"])
        let search = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Search depth")).firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        recoveryScreenshot("ios-options")
        tapWhenReady(app.buttons["recoverDepositButton"])
        let confirmation = app.staticTexts["Recover this deposit?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Claim this deposit at harbor.mint.example")).firstMatch.exists)
        recoveryScreenshot("ios-confirmation")
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(confirmation.waitForNonExistence(timeout: 5))
        XCTAssertEqual(mint.value as? String, "https://harbor.mint.example")
        XCTAssertFalse(app.descendants(matching: .any)["depositRecoveryResult"].exists)
    }

    private func recoveryScreenshot(_ name: String) {
        // Let the native presentation and symbol transitions settle for capture.
        Thread.sleep(forTimeInterval: 0.4)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testDepositRecoveryHasSeparateEntryAndRequiresConfirmation() {
        navigateToSettings()
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup & Restore")).firstMatch)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Recover a deposit")).firstMatch)
        let mint = app.textFields["depositRecoveryMintURL"]
        tapWhenReady(mint)
        mint.typeText("https://mint.example")
        let quote = app.textFields["depositRecoveryQuoteID"]
        tapWhenReady(quote)
        quote.typeText("saved-quote-id\n")
        XCTAssertFalse(app.buttons["Search depth"].exists)
        tapWhenReady(app.buttons["depositRecoveryOptions"])
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Search depth")).firstMatch.exists)
        tapWhenReady(app.buttons["depositRecoveryOptions"])
        let recover = app.buttons["recoverDepositButton"]
        for _ in 0..<6 {
            if recover.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(recover.isEnabled)
        tapWhenReady(recover)
        let confirmation = app.staticTexts["Recover this deposit?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Deposit recovery confirmation"
        attachment.lifetime = .keepAlways
        add(attachment)
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(confirmation.waitForNonExistence(timeout: 5))
        XCTAssertEqual(quote.value as? String, "saved-quote-id")
        XCTAssertFalse(app.descendants(matching: .any)["depositRecoveryResult"].exists)
    }

    func testCurrencyNamesRemainAccessibleAtLargeTextSizes() {
        for (language, locale) in [("en", "en_US"), ("de", "de_DE")] {
            app.terminate()
            app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", locale,
                                    "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"]
            app.launch()
            navigateToSettings()
            tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch)
            let name = Locale(identifier: locale).localizedString(forCurrencyCode: "USD") ?? "USD"
            let row = app.buttons["USD, \(name)"]
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            XCTAssertTrue(row.isHittable)
            let attachment = XCTAttachment(screenshot: app.screenshot())
            attachment.name = "currency-names-\(locale)-large-text"
            attachment.lifetime = .keepAlways
            add(attachment)
            tapWhenReady(row)
            XCTAssertTrue(screen("settings-screen").waitForExistence(timeout: 5))
        }
    }

    /// At the largest text size the currency sheet's BTC price shared its row
    /// with "Updated …" and broke across three lines ("$10" / "0,00" / "0").
    func testBitcoinPriceStaysOnOneLineAtLargestText() {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        navigateToSettings()
        let currency = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch
        XCTAssertTrue(currency.waitForExistence(timeout: 5))
        // The currency outlives a wallet reset, so an earlier test may have
        // picked USD already. If not, pick it: at this size, and with a price
        // panel left by an earlier test, USD can start below the sheet's edge.
        if !currency.label.contains("USD") {
            tapWhenReady(currency)
            let usd = app.buttons["USD, US Dollar"]
            var swipes = 0
            while !usd.isHittable && swipes < 6 {
                app.swipeUp()
                swipes += 1
            }
            tapWhenReady(usd)
            XCTAssertTrue(screen("settings-screen").waitForExistence(timeout: 5))
        }
        tapWhenReady(currency)
        let caption = app.staticTexts["BTC Price"]
        // The test build prices bitcoin at a fixed $100,000 once asked.
        tapWhenReady(app.buttons["Refresh price"], timeout: 10)
        let price = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "$100,000")).firstMatch
        _ = price.waitForExistence(timeout: 10)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "btc-price-largest-text"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(price.exists, "The test price should show")
        XCTAssertTrue(caption.exists)
        let updated = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Updated")).firstMatch
        XCTAssertTrue(updated.exists)
        XCTAssertFalse(updated.label.hasPrefix("Updated in "), "A price just fetched is not in the future: \(updated.label)")
        // One line of this height holds the label: SF's line height is about
        // 1.19 times its point size, so the frame's height gives the size the
        // label was drawn at, and the label set at that size must fit the width.
        let pointSize = price.frame.height / 1.19
        let font = UIFont.monospacedDigitSystemFont(ofSize: pointSize, weight: .regular)
        let naturalWidth = (price.label as NSString).size(withAttributes: [.font: font]).width
        XCTAssertLessThanOrEqual(naturalWidth, price.frame.width * 1.14 + 2,
                                 "The price should sit whole on one line, frame \(price.frame)")
    }

    /// At the largest text size a Settings row's value had a sliver of width
    /// beside its title and broke mid-word ("US" / "D"). It sits under the
    /// title there now.
    func testSettingsValueMovesUnderItsTitleAtAccessibilitySizes() {
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        navigateToSettings()
        let title = app.staticTexts["Currency"].firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 10), "The Currency row should show")
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "settings-value-largest-text"
        attachment.lifetime = .keepAlways
        add(attachment)
        // "Off", or a currency code if an earlier test picked one (the choice
        // outlives a wallet reset).
        let value = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "^(Off|[A-Z]{3})$")).allElementsBoundByIndex
            .min { abs($0.frame.midY - title.frame.midY) < abs($1.frame.midY - title.frame.midY) }
        guard let value else { return XCTFail("The Currency row should show its value") }
        XCTAssertGreaterThanOrEqual(value.frame.minY, title.frame.maxY - 1, "The value (\(value.label)) should sit under its title")
    }

    func testSettingsRoundTrip() throws {
        navigateToSettings()

        XCTAssertTrue(
            screen("settings-screen").waitForExistence(timeout: 10),
            "Settings screen should appear"
        )
        XCTAssertTrue(
            app.buttons["Delete Wallet"].waitForExistence(timeout: 5),
            "Settings content should render (Delete Wallet row visible)"
        )
        let tabBar = mainTabBar(timeout: 5)
        XCTAssertEqual(tabBar.buttons.count, 3)
        XCTAssertFalse(tabBar.buttons["Settings"].exists)

        let back = app.navigationBars.buttons.element(boundBy: 0)
        tapWhenReady(back)
        XCTAssertTrue(app.buttons["wallet-settings-button"].waitForExistence(timeout: 5))
        waitForSelectedTab("Wallet")
    }

    func testDeleteWalletSheetCancelPreservesWallet() throws {
        navigateToSettings()
        let deleteRow = app.buttons["Delete Wallet"]
        for _ in 0..<6 {
            if deleteRow.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(deleteRow)
        XCTAssertTrue(app.staticTexts["Delete wallet?"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.alerts.count, 0)
        XCTAssertTrue(app.buttons["Delete"].exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Delete wallet confirmation"
        attachment.lifetime = .keepAlways
        add(attachment)
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertFalse(app.staticTexts["Delete wallet?"].exists)
        XCTAssertTrue(screen("settings-screen").exists)
        tapWhenReady(app.navigationBars.buttons.element(boundBy: 0))
        XCTAssertTrue(app.buttons["wallet-settings-button"].waitForExistence(timeout: 5))
    }

    func testMintRemovalUsesTheSameSheetFromListAndDetail() throws {
        app.terminate()
        app.launchEnvironment["UITEST_SEED_MINT"] = "1"
        app.launchEnvironment["UITEST_SEED_MINT_URL"] = "https://mint.example.invalid"
        app.launch()
        waitForMainTab()
        tapTab("Mints")
        let mintRow = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Cashu mint")).firstMatch
        tapWhenReady(mintRow)
        let removeRow = app.buttons["Remove mint"]
        scrollToButton(removeRow)
        tapWhenReady(removeRow)
        XCTAssertTrue(app.staticTexts["Remove mint?"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.alerts.count, 0)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Remove mint confirmation"
        attachment.lifetime = .keepAlways
        add(attachment)
        tapWhenReady(app.buttons["Cancel"])
        tapWhenReady(app.navigationBars.buttons.element(boundBy: 0))
        XCTAssertTrue(mintRow.waitForExistence(timeout: 5))
        mintRow.swipeLeft()
        tapWhenReady(app.buttons["Remove"])
        XCTAssertTrue(app.staticTexts["Remove mint?"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.alerts.count, 0)
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(mintRow.waitForExistence(timeout: 5))
    }

    /// Beside the name at the largest text size, a mint's balance had a
    /// sliver of width and broke mid-number ("₿1," / "50" / "8"). It sits
    /// under the address there now, like History's amounts.
    func testMintBalanceMovesUnderTheAddressAtAccessibilitySizes() throws {
        app.terminate()
        app.launchEnvironment["UITEST_SEED_MINT"] = "1"
        app.launchEnvironment["UITEST_SEED_MINT_URL"] = "https://mint.example.invalid"
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        waitForMainTab()
        tapTab("Mints")
        // The row shows the address without its scheme.
        let address = app.staticTexts.matching(NSPredicate(format: "label == %@", "mint.example.invalid")).firstMatch
        let balance = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "^(₿|[0-9]).*")).firstMatch
        XCTAssertTrue(address.waitForExistence(timeout: 10), "The mint's address should show")
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "mint-row-largest-text"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(balance.exists, "The mint's balance should show")
        XCTAssertGreaterThanOrEqual(balance.frame.minY, address.frame.maxY - 1,
                                    "The balance (\(balance.label)) should sit under the address (\(address.label))")
    }

    func testDisplayCurrencyPersistsAcrossRelaunchAndCanBeDisabled() {
        navigateToSettings()
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "EUR, ")).firstMatch)
        XCTAssertTrue(screen("settings-screen").waitForExistence(timeout: 5))
        relaunchPreservingWallet()
        navigateToSettings()
        let currency = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch
        XCTAssertTrue(currency.label.contains("EUR"), "Currency preference must survive a fresh process")
        tapWhenReady(currency)
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "USD, ")).firstMatch)
        tapWhenReady(currency)
        tapWhenReady(app.buttons["Off, sats only"])
        relaunchPreservingWallet()
        navigateToSettings()
        XCTAssertTrue(currency.label.contains("Off"))
    }

    func testCancellingCurrencyPickerPreservesSelection() {
        navigateToSettings()
        let currency = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch
        let original = currency.label
        tapWhenReady(currency)
        let picker = app.navigationBars["Currency"]
        XCTAssertTrue(picker.waitForExistence(timeout: 10))
        let grabber = app.buttons["Sheet Grabber"]
        XCTAssertTrue(grabber.waitUntilEnabledAndHittable(timeout: 10))
        grabber.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
        XCTAssertTrue(picker.waitForNonExistence(timeout: 10), "Dragging the sheet grabber should dismiss the picker")
        XCTAssertTrue(currency.waitUntilEnabledAndHittable(timeout: 5))
        XCTAssertEqual(currency.label, original)
    }

    func testPrivacyDependenciesAndPreferencesSurviveRelaunch() {
        navigateToSettings()
        scrollToSettingsRow("Privacy")
        tapWhenReady(app.buttons["Privacy"].firstMatch)
        let incoming = privacySwitch("Check incoming invoice")
        setSwitch(incoming, toOn: false)
        XCTAssertFalse(privacySwitch("Repeat checks on a timer").isEnabled)
        setSwitch(privacySwitch("Check sent ecash"), toOn: false)
        setSwitch(privacySwitch("Use WebSockets"), toOn: true)
        relaunchPreservingWallet()
        navigateToSettings()
        scrollToSettingsRow("Privacy")
        tapWhenReady(app.buttons["Privacy"].firstMatch)
        XCTAssertEqual(incoming.value as? String, "0")
        XCTAssertEqual(privacySwitch("Check sent ecash").value as? String, "0")
        XCTAssertEqual(privacySwitch("Use WebSockets").value as? String, "1")
        XCTAssertTrue(privacySwitch("Use WebSockets").isEnabled)
        setSwitch(incoming, toOn: true)
        XCTAssertTrue(privacySwitch("Repeat checks on a timer").isEnabled)
    }

    func testDeleteConfirmationRemovesWalletAcrossRelaunch() {
        navigateToSettings()
        scrollToSettingsRow("Delete Wallet")
        tapWhenReady(app.buttons["Delete Wallet"])
        tapWhenReady(app.buttons["Delete"])
        XCTAssertTrue(app.buttons["onboarding-create-wallet"].waitForExistence(timeout: 15))
        app.terminate()
        for key in ["RESET_WALLET", "UITEST_SEED_WALLET", "UITEST_SEED_MINT"] {
            app.launchEnvironment.removeValue(forKey: key)
        }
        app.launch()
        XCTAssertTrue(app.buttons["onboarding-create-wallet"].waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["wallet-settings-button"].exists)
    }

    func testSecurityAndBackupScreensReturnToSettings() {
        navigateToSettings()
        for title in ["App Lock", "Backup & Restore", "Locked Ecash", "Nostr"] {
            scrollToSettingsRow(title)
            tapWhenReady(app.buttons[title].firstMatch)
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            tapWhenReady(app.navigationBars.buttons.element(boundBy: 0))
            XCTAssertTrue(screen("settings-screen").waitForExistence(timeout: 5))
        }
    }

    func testUnavailableAuthenticationCannotEnableAppLock() {
        // Reproduce the persisted setting left by the successful-auth test.
        launchWithAuthentication("allow")
        navigateToSettings()
        tapWhenReady(app.buttons["App Lock"])
        setSwitch(app.switches.firstMatch, toOn: true)
        XCTAssertEqual(app.switches.firstMatch.value as? String, "1")

        launchWithAuthentication("unavailable")
        navigateToSettings()
        tapWhenReady(app.buttons["App Lock"])
        let toggle = app.switches.firstMatch
        XCTAssertEqual(toggle.value as? String, "0", "A fresh test wallet must reset App Lock")
        tapSwitchControl(toggle)
        XCTAssertTrue(app.staticTexts["Authentication failed. App Lock was not enabled. Try turning it on again."]
            .waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "0")
    }

    func testRejectedAuthenticationCannotEnableAppLock() {
        launchWithAuthentication("deny")
        navigateToSettings()
        tapWhenReady(app.buttons["App Lock"])
        let toggle = app.switches.firstMatch
        setSwitch(toggle, toOn: false)
        tapSwitchControl(toggle)
        XCTAssertTrue(app.staticTexts["Authentication failed. App Lock was not enabled. Try turning it on again."]
            .waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "0")
    }

    func testSuccessfulAppLockEnablementPersistsAfterRelaunch() {
        launchWithAuthentication("allow")
        navigateToSettings()
        tapWhenReady(app.buttons["App Lock"])
        let toggle = app.switches.firstMatch
        setSwitch(toggle, toOn: true)
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: toggle)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 5), .completed)
        relaunchPreservingWallet()
        navigateToSettings()
        tapWhenReady(app.buttons["App Lock"])
        XCTAssertEqual(toggle.value as? String, "1")
    }

    func testRejectedSeedRevealKeepsWordsHiddenWithAppLockOff() {
        launchWithAuthentication("deny")
        navigateToSettings()
        tapWhenReady(app.buttons["Backup & Restore"])
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup seed phrase")).firstMatch)
        tapWhenReady(app.buttons["Reveal Recovery Phrase"])
        XCTAssertTrue(app.buttons["Reveal Recovery Phrase"].exists)
        XCTAssertFalse(app.buttons["Copy Recovery Phrase"].exists)
    }

    func testSuccessfulSeedRevealCanBeDismissedWithoutPersistingReveal() {
        launchWithAuthentication("allow")
        navigateToSettings()
        tapWhenReady(app.buttons["Backup & Restore"])
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup seed phrase")).firstMatch)
        tapWhenReady(app.buttons["Reveal Recovery Phrase"])
        XCTAssertTrue(app.buttons["Copy Recovery Phrase"].waitForExistence(timeout: 5))
        relaunchPreservingWallet()
        navigateToSettings()
        tapWhenReady(app.buttons["Backup & Restore"])
        tapWhenReady(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Backup seed phrase")).firstMatch)
        XCTAssertTrue(app.buttons["Reveal Recovery Phrase"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Copy Recovery Phrase"].exists)
    }

    func testNostrRelayAdditionAndResetPersist() {
        navigateToSettings()
        scrollToSettingsRow("Nostr")
        tapWhenReady(app.buttons["Nostr"])
        let field = app.textFields["wss://relay.example.com"]
        for _ in 0..<6 {
            if field.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(field)
        field.typeText("wss://relay.test")
        tapWhenReady(app.buttons["Add relay"])
        XCTAssertTrue(app.staticTexts["wss://relay.test"].waitForExistence(timeout: 5))
        relaunchPreservingWallet()
        navigateToSettings()
        scrollToSettingsRow("Nostr")
        tapWhenReady(app.buttons["Nostr"])
        let reset = app.buttons["Reset to default relays"]
        for _ in 0..<8 {
            if reset.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(reset)
        XCTAssertTrue(app.staticTexts["Reset to default relays?"].waitForExistence(timeout: 5))
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(app.staticTexts["wss://relay.test"].exists)
        tapWhenReady(reset)
        tapWhenReady(app.buttons["Reset"])
        XCTAssertTrue(app.staticTexts["wss://relay.test"].waitForNonExistence(timeout: 5))
    }

    func testNostrIdentityReplacementCanBeCancelled() {
        navigateToSettings()
        scrollToSettingsRow("Nostr")
        tapWhenReady(app.buttons["Nostr"])
        let generate = app.buttons["Generate new key"]
        for _ in 0..<5 {
            if generate.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(generate)
        XCTAssertTrue(app.staticTexts["Generate new key?"].waitForExistence(timeout: 5))
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(generate.waitUntilEnabledAndHittable(timeout: 5))
        XCTAssertFalse(app.buttons["Reset to wallet seed"].exists)
    }

    func testLightningAddressEnableAutoClaimAndDisablePersist() {
        navigateToSettings()
        tapWhenReady(app.buttons["Lightning"])
        let enabled = app.switches["Enable Lightning Address"]
        setSwitch(enabled, toOn: true)
        let automatic = app.switches["Auto-claim payments"]
        XCTAssertTrue(automatic.waitForExistence(timeout: 10))
        setSwitch(automatic, toOn: false)
        relaunchPreservingWallet()
        navigateToSettings()
        tapWhenReady(app.buttons["Lightning"])
        XCTAssertEqual(enabled.value as? String, "1")
        XCTAssertEqual(automatic.value as? String, "0")
        setSwitch(enabled, toOn: false)
        XCTAssertTrue(automatic.waitForNonExistence(timeout: 5))
    }

    func testWalletConnectLimitAndResetPersist() {
        app.terminate()
        app.launchEnvironment["UITEST_SEED_MINT"] = "1"
        app.launchEnvironment["UITEST_SEED_MINT_URL"] = "https://mint.test"
        app.launch()
        navigateToSettings()
        scrollToSettingsRow("Nostr")
        tapWhenReady(app.buttons["Nostr"])
        let connect = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Wallet Connect")).firstMatch
        for _ in 0..<8 {
            if connect.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(connect)
        setSwitch(privacySwitch("Enable Wallet Connect"), toOn: true)
        let originalCode = walletConnectCode()
        let limit = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Payment limit")).firstMatch
        tapWhenReady(limit)
        let field = app.textFields["No limit"]
        tapWhenReady(field)
        field.typeText("250")
        tapWhenReady(app.buttons["Save"])
        XCTAssertTrue(limit.waitForExistence(timeout: 5))
        XCTAssertTrue(limit.label.contains("250"))
        relaunchPreservingWallet()
        navigateToSettings()
        scrollToSettingsRow("Nostr")
        tapWhenReady(app.buttons["Nostr"])
        for _ in 0..<8 {
            if connect.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        tapWhenReady(connect)
        XCTAssertEqual(privacySwitch("Enable Wallet Connect").value as? String, "1")
        XCTAssertTrue(limit.label.contains("250"))
        XCTAssertEqual(walletConnectCode(), originalCode)
        let reset = app.buttons["Reset connection"]
        tapWhenReady(reset)
        tapWhenReady(app.buttons["Cancel"])
        XCTAssertTrue(limit.label.contains("250"))
        XCTAssertEqual(walletConnectCode(), originalCode)
        tapWhenReady(reset)
        tapWhenReady(app.buttons["Reset"])
        XCTAssertTrue(limit.waitUntilEnabledAndHittable(timeout: 5))
        XCTAssertTrue(limit.label.contains("250"))
        XCTAssertNotEqual(walletConnectCode(), originalCode)
        setSwitch(privacySwitch("Enable Wallet Connect"), toOn: false)
        XCTAssertTrue(limit.waitForNonExistence(timeout: 5))
    }

    private func launchWithAuthentication(_ outcome: String) {
        app.terminate()
        app.launchEnvironment["UITEST_AUTHENTICATION"] = outcome
        app.launch()
        waitForMainTab()
    }

    private func walletConnectCode() -> String {
        let connection = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Connection code.")).firstMatch
        tapWhenReady(connection, timeout: 10)
        // The sheet shows the code cut to 8…6, which is the same before and
        // after a reset; its identifier carries a fingerprint of the whole code.
        let code = app.staticTexts.matching(NSPredicate(format: "identifier BEGINSWITH %@", "qr-sheet-content-")).firstMatch
        XCTAssertTrue(code.waitForExistence(timeout: 5))
        XCTAssertTrue(code.label.hasPrefix("nostr+wa"), "The sheet should show the connection code")
        let value = code.identifier
        // The connection row also contains this text behind the QR sheet.
        // The sheet-only Copy action is the unambiguous dismissal boundary.
        let copy = app.buttons["Copy"]
        app.buttons["Sheet Grabber"].coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
        XCTAssertTrue(copy.waitForNonExistence(timeout: 5))
        return value
    }

    private func scrollToSettingsRow(_ title: String) {
        let row = app.buttons[title].firstMatch
        for _ in 0..<8 {
            if row.isHittable { break }
            app.scrollViews.firstMatch.swipeUp()
        }
        XCTAssertTrue(row.isHittable, "Settings row must be reachable: \(title)")
    }

    private func privacySwitch(_ labelPrefix: String) -> XCUIElement {
        app.switches
            .matching(NSPredicate(format: "label BEGINSWITH %@", labelPrefix))
            .firstMatch
    }

    private func setSwitch(_ element: XCUIElement, toOn: Bool) {
        XCTAssertTrue(element.waitUntilEnabledAndHittable(timeout: 10))
        let isOn = (element.value as? String) == "1"
        let expectedValue = toOn ? "1" : "0"
        if isOn != toOn {
            tapSwitchControl(element)
            let changed = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "value == %@", expectedValue), object: element
            )
            if XCTWaiter.wait(for: [changed], timeout: 5) != .completed {
                // A touch can be swallowed while the scroll view settles. Retry
                // only after observing that the switch still has its old value.
                XCTAssertEqual(element.value as? String, toOn ? "0" : "1")
                tapSwitchControl(element)
            }
        }
        let finalState = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value == %@", expectedValue), object: element
        )
        XCTAssertEqual(XCTWaiter.wait(for: [finalState], timeout: 5), .completed,
                       "Switch must reach the requested state before continuing")
    }

    /// SwiftUI can replace the nested native switch while the settings page
    /// settles. Wait for its geometry to stabilize before delivering a touch.
    private func tapSwitchControl(_ element: XCUIElement) {
        XCTAssertTrue(element.waitUntilEnabledAndHittable(timeout: 10))
        let control = element.switches.firstMatch
        let target = control.exists ? control : element
        XCTAssertTrue(target.waitUntilEnabledAndHittable(timeout: 10))
        var previousFrame = CGRect.null
        var stableSince = Date()
        let settled = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            guard target.exists, target.isEnabled, target.isHittable else {
                previousFrame = .null
                stableSince = Date()
                return false
            }
            let frame = target.frame
            guard !frame.isEmpty, !frame.isInfinite, frame == previousFrame else {
                previousFrame = frame
                stableSince = Date()
                return false
            }
            return Date().timeIntervalSince(stableSince) >= 0.5
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [settled], timeout: 10), .completed,
                       "Switch must settle before interaction")
        // A short press gives the enclosing scroll view time to deliver the
        // touch to the switch. The caller observes the value before any retry.
        target.press(forDuration: 0.1)
    }

    func testWebSocketsToggleStaysEnabledWhenPollingDisabled() throws {
        navigateToSettings()

        let privacyRow = app.buttons["Privacy"].firstMatch
        tapWhenReady(privacyRow, timeout: 10)

        let incoming = privacySwitch("Check incoming invoice")
        XCTAssertTrue(incoming.waitForExistence(timeout: 10), "Privacy settings should appear")
        setSwitch(incoming, toOn: false)

        let sent = privacySwitch("Check sent ecash")
        XCTAssertTrue(sent.waitForExistence(timeout: 5))
        setSwitch(sent, toOn: false)

        let webSockets = privacySwitch("Use WebSockets")
        XCTAssertTrue(webSockets.waitForExistence(timeout: 5))
        XCTAssertTrue(
            webSockets.isEnabled,
            "WebSockets toggle must stay enabled when invoice/token polling is off"
        )

        let before = webSockets.value as? String
        tapSwitchControl(webSockets)
        XCTAssertNotEqual(
            webSockets.value as? String,
            before,
            "WebSockets toggle must remain settable independently of polling settings"
        )
    }

    func testContactlessSettingsDisplaysLimitFields() {
        navigateToSettings()

        let contactlessRow = app.buttons["Contactless"].firstMatch
        tapWhenReady(contactlessRow, timeout: 10)

        let perTap = app.textFields["Per-tap limit in sats"]
        XCTAssertTrue(perTap.waitForExistence(timeout: 10), "Per-tap limit field should appear")
        let daily = app.textFields["Daily limit in sats"]
        XCTAssertTrue(daily.waitForExistence(timeout: 5), "Daily limit field should appear")
        let saveButton = app.buttons["Save limits"]
        XCTAssertTrue(saveButton.waitForExistence(timeout: 5), "Save limits button should appear")
    }
}
