import XCTest

/// Property-based exploration of the app: a seeded random walk and
/// deterministic sweeps that check the properties in `ExplorerProperties` on
/// every screen. Long and deliberately chaotic, so it only runs when asked:
///
///     TEST_RUNNER_CASHU_EXPLORER=1 TEST_RUNNER_CASHU_EXPLORER_SEEDS=101,202 \
///     TEST_RUNNER_CASHU_EXPLORER_STEPS=60 TEST_RUNNER_CDK_MINT_URL=http://127.0.0.1:3339 \
///     xcodebuild test ... -only-testing:CashuWalletUITests/ExplorerUITests
///
/// The regression tests it produced live in the always-on UI test classes.
final class ExplorerUITests: UITestBase {
    private let config = ExplorerConfig()
    override var launchesAppAutomatically: Bool { false }

    override func setUpWithError() throws {
        guard config.enabled else {
            throw XCTSkip("Set TEST_RUNNER_CASHU_EXPLORER=1 to run the explorer.")
        }
        executionTimeAllowance = 6 * 60 * 60
        try super.setUpWithError()
    }

    private var runID: String {
        let size = config.textSize.map { $0.replacingOccurrences(of: "UICTContentSizeCategory", with: "") } ?? "default"
        return "\(config.tag)-\(config.start)-\(size)"
    }

    private var commit: String { config.environment["CASHU_EXPLORER_COMMIT"] ?? "" }

    /// Second local mint for transfers; optional.
    private var secondMintURL: String? { config.environment["CASHU_EXPLORER_SECOND_MINT_URL"] }

    /// Starts from a seeded wallet. `mint` and `funded` add the local test
    /// mint through the real Mints screen (the seeded-mint hook skips CDK
    /// registration, so it cannot create invoices), and `funded` also receives
    /// 100 sat from the fake-wallet backend through the real Receive flow.
    private func launch(start: String, extra: [String: String] = [:]) {
        var environment = launchEnvironment(for: .seededWallet)
        environment["UITEST_LIVE_PAYMENTS"] = "1"
        for (key, value) in extra { environment[key] = value }
        app.launchEnvironment = environment
        let base = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        let sized = base + (config.textSize.map { ["-UIPreferredContentSizeCategoryName", $0] } ?? [])
        // Setup runs at the default text size, where its scripted taps are
        // known to land; the wallet is then relaunched at the size under test.
        let needsSetup = extra["SHOW_COMPONENT_CATALOG"] == nil && start != "empty"
        app.launchArguments = needsSetup ? base : sized
        app.launch()
        guard extra["SHOW_COMPONENT_CATALOG"] == nil else { return }
        _ = app.tabBars.firstMatch.waitForExistence(timeout: 30)
        guard needsSetup else { return }
        if !addMint(cdkMintURL) { print("EXPLORER could not add the test mint") }
        if let second = secondMintURL, !addMint(second) { print("EXPLORER could not add the second mint") }
        if start == "funded" && !fund() { print("EXPLORER funding failed") }
        app.terminate()
        for key in ["RESET_WALLET", "UITEST_SEED_WALLET", "UITEST_SEED_MINT"] { app.launchEnvironment.removeValue(forKey: key) }
        app.launchArguments = sized
        app.launch()
        _ = app.tabBars.firstMatch.waitForExistence(timeout: 30)
    }

    private func addMint(_ url: String) -> Bool {
        app.tabBars.firstMatch.buttons["Mints"].tap()
        let add = app.buttons["mints-add-button"]
        guard add.waitUntilEnabledAndHittable(timeout: 10) else { return false }
        add.tap()
        let field = app.textFields["mints-add-url-field"]
        guard field.waitUntilEnabledAndHittable(timeout: 10) else { return false }
        field.tap()
        field.typeText(url)
        let submit = app.buttons["mints-add-submit-button"]
        // At the largest text sizes the button sits below the keyboard; the
        // return key submits the same way.
        if submit.waitUntilEnabledAndHittable(timeout: 3) { submit.tap() } else { field.typeText("\n") }
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", url.replacingOccurrences(of: "http://", with: ""))).firstMatch
        return row.waitForExistence(timeout: 30)
    }

    /// Receives 100 sat from the local fake-wallet mint through the real UI.
    private func fund() -> Bool {
        app.tabBars.firstMatch.buttons["Wallet"].tap()
        let receive = app.buttons["wallet-action-receive"]
        guard receive.waitUntilEnabledAndHittable(timeout: 20) else { return false }
        receive.tap()
        let lightning = app.buttons["wallet-flow-receiveLightning"]
        guard lightning.waitUntilEnabledAndHittable(timeout: 10) else { return false }
        lightning.tap()
        for digit in ["1", "0", "0"] {
            guard app.buttons[digit].waitUntilEnabledAndHittable(timeout: 10) else { return false }
            app.buttons[digit].tap()
        }
        let create = app.buttons["receive-lightning-create-request"]
        guard create.waitUntilEnabledAndHittable(timeout: 10) else { return false }
        create.tap()
        guard app.staticTexts["Payment Received"].waitForExistence(timeout: 90) else { return false }
        let done = app.buttons["Done"]
        if done.waitUntilEnabledAndHittable(timeout: 10) { done.tap() }
        return app.tabBars.firstMatch.waitForExistence(timeout: 20)
    }

    func testRandomWalk() throws {
        let trace = ExplorerTrace(directory: config.outputDirectory, name: runID + "-walk")
        let runner = ExplorerRunner(app: app, trace: trace, runID: runID, commit: commit)
        var totalSteps = 0
        for seed in config.seeds {
            launch(start: config.start)
            totalSteps += runner.walk(seed: seed, steps: config.steps)
            app.terminate()
        }
        report(trace, steps: totalSteps)
    }

    static let catalogPages = [
        "matrix", "variants", "activity", "history", "transfer", "transfer-amount", "awaiting-mint",
        "send-recovery", "send-recovery-multiple", "send-recovery-no-token", "send-recovery-unconfirmed",
        "send-recovery-claimed", "send-recovery-returned", "send-recovery-sheet",
        "receive-ecash", "receive-ecash-worst", "receive-ecash-retry",
        "history-rows", "history-rows-worst", "tabs", "tabs-history", "tabs-worst",
        "facts-nearby-memo", "facts-nearby-worst", "facts-request", "facts-request-worst", "facts-transfer",
        "facts-transfer-worst", "facts-status", "facts-status-worst", "facts-receipt-paid", "facts-receipt-paid-worst",
        "facts-details", "facts-details-worst", "facts-receive-offer", "facts-receive-offer-worst",
        "mint-detail", "mint-detail-worst",
    ]

    /// Every debug-catalog page, top to bottom, checked with the same properties.
    func testCatalogSweep() throws {
        let trace = ExplorerTrace(directory: config.outputDirectory, name: runID + "-catalog")
        var steps = 0
        for page in config.pages ?? Self.catalogPages {
            launch(start: "empty", extra: ["SHOW_COMPONENT_CATALOG": page])
            settle(2.0)
            for scroll in 0..<4 {
                let snapshot = ExplorerExtractor.capture(app)
                let found = ExplorerProperties.always(snapshot)
                let shot = trace.screenshot("\(runID)-catalog-\(page)-\(scroll)")
                trace.dumpTree(snapshot, name: "\(runID)-catalog-\(page)-\(scroll)")
                let fresh = trace.record(["run": runID, "page": page, "scroll": scroll, "screenshot": shot],
                                         violations: found, signature: "catalog:\(page)|" + snapshot.signature)
                for violation in fresh {
                    print("EXPLORER violation page=\(page) scroll=\(scroll) \(violation.property) \(violation.severity.rawValue): \(violation.summary) \(violation.details) shot=\(shot)")
                }
                steps += 1
                let before = snapshot.nodes.filter(\.isText).map(\.label)
                app.swipeUp()
                settle(0.6)
                if ExplorerExtractor.capture(app).nodes.filter(\.isText).map(\.label) == before { break }
            }
            app.terminate()
        }
        report(trace, steps: steps)
    }

    /// The real screens a seeded wallet reaches in one or two taps.
    func testScreenSweep() throws {
        let trace = ExplorerTrace(directory: config.outputDirectory, name: runID + "-screens")
        launch(start: config.start)
        var steps = 0

        func check(_ name: String) {
            settle(0.8)
            for scroll in 0..<3 {
                let snapshot = ExplorerExtractor.capture(app)
                let found = ExplorerProperties.always(snapshot)
                let shot = trace.screenshot("\(runID)-screen-\(name)-\(scroll)")
                trace.dumpTree(snapshot, name: "\(runID)-screen-\(name)-\(scroll)")
                let fresh = trace.record(["run": runID, "screen": name, "scroll": scroll, "screenshot": shot],
                                         violations: found, signature: "screen:\(name)|" + snapshot.signature)
                for violation in fresh {
                    print("EXPLORER violation screen=\(name) scroll=\(scroll) \(violation.property) \(violation.severity.rawValue): \(violation.summary) \(violation.details) shot=\(shot)")
                }
                steps += 1
                guard scroll < 2 else { break }
                let before = snapshot.nodes.filter(\.isText).map(\.label)
                app.swipeUp()
                settle(0.5)
                if ExplorerExtractor.capture(app).nodes.filter(\.isText).map(\.label) == before { break }
            }
        }
        func tapIf(_ element: XCUIElement) -> Bool {
            guard element.waitUntilEnabledAndHittable(timeout: 6) else { return false }
            element.tap()
            return true
        }
        func closeSheet() {
            for label in ["Close", "Done", "Cancel"] where app.buttons[label].firstMatch.exists && app.buttons[label].firstMatch.isHittable {
                app.buttons[label].firstMatch.tap(); settle(0.6); return
            }
            // A pushed page (a receipt hides the tab bar) leaves by Back.
            let back = app.navigationBars.buttons["BackButton"]
            if back.exists && back.isHittable { back.tap(); settle(0.6); return }
            app.swipeDown(velocity: .fast); settle(0.6)
        }

        check("home")
        if tapIf(app.buttons["wallet-action-receive"]) {
            check("receive")
            if tapIf(app.buttons["wallet-flow-receiveLightning"]) { check("receive-lightning") }
            closeSheet()
        }
        if tapIf(app.buttons["wallet-action-receive"]) {
            if tapIf(app.buttons["wallet-flow-receiveEcash"]) { check("receive-ecash") }
            closeSheet()
        }
        if tapIf(app.buttons["wallet-action-send"]) {
            check("send")
            let ecash = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Ecash'")).firstMatch
            if tapIf(ecash) { check("send-ecash") }
            closeSheet()
        }
        app.tabBars.firstMatch.buttons["History"].tap(); check("history")
        app.tabBars.firstMatch.buttons["Mints"].tap(); check("mints")
        app.tabBars.firstMatch.buttons["Wallet"].tap(); settle(0.5)
        let settings = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'settings' OR identifier CONTAINS[c] 'settings'")).firstMatch
        if tapIf(settings) { check("settings") }
        report(trace, steps: steps)
    }

    /// Performance: what the app costs while nobody touches it, and while a
    /// list scrolls, with animations on. A screen at rest should cost close
    /// to nothing; steady CPU at rest means something redraws every frame.
    /// Simulator numbers are for before and after on one setup only.
    private func launchWithAnimations(on tab: String) {
        launch(start: config.start)
        app.terminate()
        app.launchEnvironment.removeValue(forKey: "UITEST_DISABLE_ANIMATIONS")
        for key in ["RESET_WALLET", "UITEST_SEED_WALLET", "UITEST_SEED_MINT"] { app.launchEnvironment.removeValue(forKey: key) }
        app.launch()
        _ = app.tabBars.firstMatch.waitForExistence(timeout: 30)
        app.tabBars.firstMatch.buttons[tab].tap()
        settle(3)
    }

    private func measureIdle(on tab: String) {
        launchWithAnimations(on: tab)
        let options = XCTMeasureOptions()
        options.iterationCount = 3
        measure(metrics: [XCTCPUMetric(application: app), XCTMemoryMetric(application: app)], options: options) {
            settle(5)
        }
    }

    func testIdleCostOnWallet() { measureIdle(on: "Wallet") }
    func testIdleCostOnHistory() { measureIdle(on: "History") }
    func testIdleCostOnMints() { measureIdle(on: "Mints") }

    func testScrollCostOnHistory() {
        launchWithAnimations(on: "History")
        let options = XCTMeasureOptions()
        options.iterationCount = 3
        measure(metrics: [XCTCPUMetric(application: app), XCTMemoryMetric(application: app), XCTClockMetric()], options: options) {
            for _ in 0..<3 { app.swipeUp(velocity: .fast) }
            for _ in 0..<3 { app.swipeDown(velocity: .fast) }
        }
    }

    private func report(_ trace: ExplorerTrace, steps: Int) {
        let counts = Dictionary(grouping: trace.violations, by: \.severity).mapValues(\.count)
        let summary = "EXPLORER summary run=\(runID) steps=\(steps) screens=\(trace.screens.count) unique-violations=\(trace.violations.count) "
            + ExplorerSeverity.allCasesDescending.map { "\($0.rawValue)=\(counts[$0, default: 0])" }.joined(separator: " ")
        print(summary)
        let attachment = XCTAttachment(string: summary + "\n" + trace.violations.map {
            "\($0.property) \($0.severity.rawValue) \($0.summary) \($0.details) screen=\($0.screenSignature)"
        }.joined(separator: "\n"))
        attachment.name = "Explorer summary"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func settle(_ seconds: TimeInterval) {
        RunLoop.current.run(until: Date(timeIntervalSinceNow: seconds))
    }
}

extension ExplorerSeverity {
    static let allCasesDescending: [ExplorerSeverity] = [.critical, .high, .medium, .info]
}
