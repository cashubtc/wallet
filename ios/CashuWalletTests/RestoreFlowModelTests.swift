import SwiftUI
import XCTest
@testable import CashuWallet

/// The restore actions onboarding and Settings share: what reaches the wallet,
/// in which order, and what the user is told.
@MainActor
final class RestoreFlowModelTests: XCTestCase {
    private let phrase = (Array(repeating: "abandon", count: 11) + ["about"]).joined(separator: " ")
    private let mint = "https://mint.example"

    private var wallet: FakeRestoreWallet!
    private var backup: FakeMintBackup!

    override func setUp() async throws {
        wallet = FakeRestoreWallet()
        backup = FakeMintBackup()
    }

    private func makeModel(_ wording: RestoreFlowWording = .onboarding) -> RestoreFlowModel {
        RestoreFlowModel(wording: wording, mintBackup: backup)
    }

    private func modelWithMints(_ urls: [String]) -> RestoreFlowModel {
        let model = makeModel()
        model.pasteMints(urls.joined(separator: "\n"), using: wallet)
        return model
    }

    // MARK: - Seed field

    /// No view body reads the focus flag, only the text field's own update
    /// does. The keyboard must still follow the model in both directions.
    func testTheKeyboardFollowsTheModel() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let previous = scene.windows.first(where: \.isKeyWindow)
        let model = makeModel()
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(
            rootView: OnboardingRestoreInputStage(restore: model, onBack: {}).wallet(WalletManager())
        )
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
            previous?.makeKeyAndVisible()
        }
        func waitForFocus(_ expected: Bool) async throws -> Bool {
            for _ in 0..<60 {
                if let field = Self.textField(in: window), field.isFirstResponder == expected { return true }
                try await Task.sleep(for: .milliseconds(50))
            }
            return false
        }

        let raised = try await waitForFocus(true)
        XCTAssertTrue(raised, "The step opens with the keyboard up")

        model.isSeedFieldFocused = false
        let dropped = try await waitForFocus(false)
        XCTAssertTrue(dropped, "Back drops the keyboard while the field is still on screen")

        model.isSeedFieldFocused = true
        let raisedAgain = try await waitForFocus(true)
        XCTAssertTrue(raisedAgain)
    }

    private static func textField(in view: UIView) -> UITextField? {
        (view as? UITextField) ?? view.subviews.lazy.compactMap { textField(in: $0) }.first
    }

    // MARK: - Installing the seed

    func testInstallHandsTheEnteredPhraseToTheWalletThenMovesOn() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)

        var wasInstallingWhenMovingOn: Bool?
        let install = model.install(using: wallet) { wasInstallingWhenMovingOn = model.isInstalling }
        XCTAssertTrue(model.isInstalling, "The button must be busy from the tap, not from the first await")
        await install?.value

        XCTAssertEqual(wallet.calls, [.initialize(phrase)])
        XCTAssertEqual(wasInstallingWhenMovingOn, true, "The host moves on before the busy flag clears")
        XCTAssertFalse(model.isInstalling)
        XCTAssertNil(model.errorMessage)
        XCTAssertEqual(model.seedEntry.phrase, phrase, "Back from the mints returns to the entered words")
    }

    func testAnotherWalletsSeedIsNotInstalledBeforeTheUserAgrees() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        wallet.replacesWallet = true
        var movedOn = false

        await model.installUnlessReplacing(using: wallet) { movedOn = true }?.value
        XCTAssertEqual(wallet.calls, [], "Nothing may be replaced before the user has agreed")
        XCTAssertTrue(model.isConfirmingReplacement)
        XCTAssertFalse(movedOn)

        await model.install(using: wallet) { movedOn = true }?.value
        XCTAssertEqual(wallet.calls, [.initialize(phrase)])
        XCTAssertTrue(movedOn)
    }

    func testTheSameSeedIsInstalledWithoutAsking() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)

        await model.installUnlessReplacing(using: wallet) {}?.value
        XCTAssertEqual(wallet.calls, [.initialize(phrase)])
        XCTAssertFalse(model.isConfirmingReplacement)
    }

    func testFailedInstallStaysOnTheSeedInTheHostsWords() async {
        for (wording, expected) in [
            (RestoreFlowWording.onboarding, "Couldn't restore the wallet. "),
            (.settings, "Couldn't open the wallet. "),
        ] {
            let model = makeModel(wording)
            model.pasteSeed(phrase, using: wallet)
            wallet.initializeError = WalletError.notInitialized

            await model.install(using: wallet) { XCTFail("A failed install must not move on") }?.value

            XCTAssertEqual(model.errorMessage, expected + WalletError.notInitialized.userFacingWalletMessage)
            XCTAssertFalse(model.isInstalling)

            wallet.initializeError = nil
            let retry = model.install(using: wallet) {}
            XCTAssertNil(model.errorMessage, "Trying again clears the last failure")
            await retry?.value
        }
    }

    func testInstallWithABadChecksumGoesToReviewWithoutTouchingTheWallet() {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        XCTAssertTrue(model.isSeedFieldFocused)
        wallet.validate = { _ in false }

        XCTAssertNil(model.install(using: wallet) { XCTFail("Nothing was installed") })

        XCTAssertEqual(wallet.calls, [])
        XCTAssertTrue(model.seedEntry.isReviewing)
        XCTAssertEqual(model.seedNotice?.title, SeedEntryCopy.checksumTitle)
        XCTAssertFalse(model.isSeedFieldFocused)
        XCTAssertNil(model.errorMessage)
    }

    func testSecondInstallWhileOneIsRunningIsRefused() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)

        let first = model.install(using: wallet) {}
        XCTAssertNil(model.install(using: wallet) {})
        await first?.value

        XCTAssertEqual(wallet.calls, [.initialize(phrase)])
    }

    func testPastingANewPhraseClearsTheLastInstallFailure() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        wallet.initializeError = WalletError.notInitialized
        await model.install(using: wallet) {}?.value

        model.pasteSeed(nil, using: wallet)
        XCTAssertNotNil(model.errorMessage, "An empty clipboard changes nothing about the failed phrase")
        XCTAssertEqual(model.seedNotice?.message, SeedEntryCopy.pasteUnusable)

        model.pasteSeed(phrase, using: wallet)
        XCTAssertNil(model.errorMessage)
    }

    func testCommittingTheLastWordRunsTheChecksum() {
        let model = makeModel()
        model.pasteSeed("https://mint.example", using: wallet)
        XCTAssertNotNil(model.seedNotice)

        model.handleSeedOutcome(.ignored, using: wallet)
        XCTAssertNotNil(model.seedNotice, "An empty commit says nothing new")
        model.handleSeedOutcome(.advanced, using: wallet)
        XCTAssertNil(model.seedNotice)

        wallet.validate = { _ in false }
        model.seedEntry.fill(from: phrase)
        model.isSeedFieldFocused = true
        model.handleSeedOutcome(.completed, using: wallet)
        XCTAssertTrue(model.seedEntry.isReviewing)
        XCTAssertFalse(model.isSeedFieldFocused)
        XCTAssertEqual(model.seedNotice?.message, SeedEntryCopy.checksumBody)
    }

    // MARK: - Staging mints

    func testTypedMintIsStagedOnceAndRefusalsSayWhy() {
        let model = makeModel()
        model.mintUrlInput = "mint.example/"
        XCTAssertTrue(model.addTypedMint(using: wallet))
        XCTAssertEqual(model.mintsToRestore, [mint])
        XCTAssertEqual(model.mintUrlInput, "")
        XCTAssertNil(model.mintNotice)

        model.mintUrlInput = mint
        XCTAssertFalse(model.addTypedMint(using: wallet))
        XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: "This mint is already in the list.", severity: .caution))
        XCTAssertEqual(model.mintUrlInput, mint, "A refused URL stays in the field to be fixed")

        model.mintUrlInput = "ftp://nope"
        XCTAssertFalse(model.addTypedMint(using: wallet))
        XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: "That doesn't look like a mint URL.", severity: .caution))
        XCTAssertEqual(model.mintsToRestore, [mint])
    }

    func testPastedMintsReportWhatLanded() {
        for (wording, skipped, nothingNew) in [
            (
                RestoreFlowWording.onboarding,
                "Added 2 mints. Skipped 1 that didn't look like a mint URL.",
                "No new mints to add."
            ),
            (.settings, "Added 2 mint URLs. Skipped 1 invalid.", "No new mint URLs to add."),
        ] {
            let model = makeModel(wording)
            model.pasteMints(nil, using: wallet)
            XCTAssertEqual(model.mintNotice?.message, "Clipboard is empty.")

            model.pasteMints("ftp://nope", using: wallet)
            XCTAssertEqual(model.mintNotice?.message, "Nothing in the clipboard looked like a mint URL.")

            model.pasteMints("mint.example, https://other.example;ftp://nope", using: wallet)
            XCTAssertEqual(model.mintsToRestore, [mint, "https://other.example"])
            XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: skipped))

            model.pasteMints("mint.example", using: wallet)
            XCTAssertEqual(model.mintNotice?.message, nothingNew)

            model.pasteMints("third.example", using: wallet)
            XCTAssertNil(model.mintNotice)
        }
    }

    func testStagedMintInfoIsFetchedOncePerMint() async {
        let model = makeModel()
        wallet.previews[mint] = MintPreviewInfo(name: "Example", iconUrl: "https://mint.example/icon.png", methods: [])
        XCTAssertEqual(model.stagedMintName(for: mint), "mint.example")

        await model.fetchStagedMintInfo(mint, using: wallet)?.value

        XCTAssertEqual(model.stagedMintName(for: mint), "Example")
        XCTAssertEqual(model.stagedMintIconUrls[mint], "https://mint.example/icon.png")
        XCTAssertNil(model.fetchStagedMintInfo(mint, using: wallet))
    }

    // MARK: - Finding a backup

    func testBackedUpMintsAreStagedInTheHostsWords() async {
        for (wording, added, listed) in [
            (
                RestoreFlowWording.onboarding,
                "Added 2 mints from your backup.",
                "Backup found. Its mints are already in the list."
            ),
            (
                .settings,
                "Added 2 mints from your Nostr backup.",
                "Backup found — its mints are already in the list."
            ),
        ] {
            let model = makeModel(wording)
            backup.result = .success([mint, "https://other.example"])

            await model.searchMintBackup(using: wallet)?.value
            XCTAssertEqual(model.mintsToRestore, [mint, "https://other.example"])
            XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: added))
            XCTAssertTrue(model.mintBackupSearchCompleted)

            await model.searchMintBackup(using: wallet)?.value
            XCTAssertEqual(model.mintsToRestore.count, 2)
            XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: listed))
        }
    }

    /// Onboarding's empty list says that nothing was found, so a notice would
    /// say it twice. Settings has no such line.
    func testMissingBackupIsReportedOnceByEachHost() async {
        let onboarding = makeModel()
        await onboarding.searchMintBackup(using: wallet)?.value
        XCTAssertNil(onboarding.mintNotice)
        XCTAssertTrue(onboarding.mintBackupSearchCompleted)

        onboarding.pasteMints(mint, using: wallet)
        await onboarding.searchMintBackup(using: wallet)?.value
        XCTAssertEqual(
            onboarding.mintNotice,
            RestoreMintNotice(message: "No backup of your mint list found.", severity: .caution)
        )

        let settings = makeModel(.settings)
        await settings.searchMintBackup(using: wallet)?.value
        XCTAssertEqual(
            settings.mintNotice,
            RestoreMintNotice(message: "No Nostr mint backup found on your relays.", severity: .caution)
        )
    }

    func testFailedBackupLookupIsAnErrorAndCountsAsSearched() async {
        let model = makeModel()
        backup.result = .failure(WalletError.notInitialized)

        await model.searchMintBackup(using: wallet)?.value

        XCTAssertEqual(
            model.mintNotice,
            RestoreMintNotice(message: WalletError.notInitialized.userFacingWalletMessage, severity: .error)
        )
        XCTAssertTrue(model.mintBackupSearchCompleted)
    }

    func testLookupIsRefusedWhileOneIsRunning() async {
        let model = makeModel()
        backup.result = .success([mint])

        let first = model.searchMintBackup(using: wallet)
        XCTAssertNil(model.searchMintBackup(using: wallet), "Refused from the tap on, not once the service reports it")
        await first?.value
        XCTAssertEqual(backup.fetchCount, 1)
        XCTAssertEqual(model.mintNotice, RestoreMintNotice(message: "Added 1 mint from your backup."))

        await model.searchMintBackup(using: wallet)?.value
        XCTAssertEqual(backup.fetchCount, 2, "The next lookup may run once the first is done")

        // Another screen's lookup, which only the service knows about.
        backup.isSearching = true
        XCTAssertNil(model.searchMintBackup(using: wallet))
        XCTAssertEqual(backup.fetchCount, 2)
    }

    func testLeavingTheMintsForgetsThemButKeepsTheSeed() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        model.pasteMints("\(mint) ftp://nope", using: wallet)
        await model.searchMintBackup(using: wallet)?.value

        model.leaveMints()

        XCTAssertTrue(model.mintsToRestore.isEmpty)
        XCTAssertNil(model.mintNotice)
        XCTAssertFalse(model.mintBackupSearchCompleted)
        XCTAssertEqual(model.seedEntry.phrase, phrase)
    }

    // MARK: - Recovering

    func testRestoreRunsTheSnapshotInOrderAndOneFailureDoesNotStopIt() async {
        let mints = ["https://a.example", "https://b.example", "https://c.example"]
        let model = modelWithMints(mints)
        wallet.unspent = ["https://a.example": 21, "https://c.example": 2]
        wallet.failingMints = ["https://b.example"]

        let restore = model.startRestore(using: wallet)
        XCTAssertEqual(model.restoringMints, mints)
        XCTAssertFalse(model.allSettled, "Every mint is pending before the first one starts")
        model.removeStagedMint("https://c.example")
        await restore.value

        XCTAssertEqual(wallet.calls, mints.map { .restore($0) })
        XCTAssertTrue(model.allSettled)
        XCTAssertNil(model.currentlyRestoring)
        XCTAssertEqual(model.totalRecovered, 23)
        guard case .failed(let message) = model.restorePhases["https://b.example"] else {
            return XCTFail("The failing mint must offer Retry")
        }
        XCTAssertEqual(message, WalletError.notInitialized.userFacingWalletMessage)
    }

    func testRetryRunsOncePerTapAndOnlyForAFailedMint() async {
        let model = modelWithMints([mint])
        wallet.failingMints = [mint]
        await model.startRestore(using: wallet).value

        wallet.failingMints = []
        wallet.unspent = [mint: 8]
        let retry = model.retry(mint, using: wallet)
        XCTAssertEqual(model.currentlyRestoring, mint)
        XCTAssertNil(model.retry(mint, using: wallet), "The leaving Retry must not start a second restore")
        await retry?.value

        XCTAssertEqual(wallet.calls, [.restore(mint), .restore(mint)])
        XCTAssertEqual(model.totalRecovered, 8)
        XCTAssertNil(model.retry(mint, using: wallet), "A recovered mint has nothing to retry")
    }

    // MARK: - Finishing

    func testFinishSwitchesTheWalletOnceAndDropsTheSeedWords() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        wallet.holdsCompletion = true

        async let first = model.finish(using: wallet)
        while wallet.heldCompletion == nil { await Task.yield() }
        let second = await model.finish(using: wallet)
        XCTAssertFalse(second, "A second Continue must not switch the wallet or close the page again")
        XCTAssertEqual(model.seedEntry.phrase, phrase)
        wallet.heldCompletion?.resume()
        let finished = await first

        XCTAssertTrue(finished)
        XCTAssertEqual(wallet.calls, [.complete])
        XCTAssertEqual(model.seedEntry, SeedPhraseEntry())
        let afterwards = await model.finish(using: wallet)
        XCTAssertFalse(afterwards)
        XCTAssertEqual(wallet.calls, [.complete])
    }

    func testFailedFinishSaysWhyAndCanBeTriedAgain() async {
        let model = makeModel()
        model.pasteSeed(phrase, using: wallet)
        wallet.completeError = WalletError.restoreNotFinished
        let failed = await model.finish(using: wallet)
        XCTAssertFalse(failed)
        XCTAssertEqual(model.seedEntry.phrase, phrase, "The words go only once the restore is finished")
        XCTAssertEqual(model.errorMessage, WalletError.restoreNotFinished.userFacingWalletMessage)

        wallet.completeError = nil
        let finished = await model.finish(using: wallet)
        XCTAssertTrue(finished)
        XCTAssertNil(model.errorMessage)
        XCTAssertEqual(wallet.calls, [.complete, .complete])
    }

    /// The model holds the seed words, so nothing but its host may keep it.
    func testModelGoesAwayWithItsHost() async {
        weak var released: RestoreFlowModel?
        do {
            let model = modelWithMints([mint])
            released = model
            model.pasteSeed(phrase, using: wallet)
            await model.install(using: wallet) {}?.value
            await model.startRestore(using: wallet).value
        }
        // The best-effort mint preview may still be finishing.
        for _ in 0..<100 where released != nil { await Task.yield() }
        XCTAssertNil(released)
    }
}

@MainActor
final class FakeRestoreWallet: RestoreFlowWallet {
    enum Call: Equatable {
        case initialize(String)
        case restore(String)
        case complete
    }

    private(set) var calls: [Call] = []
    var validate: (String) -> Bool = { _ in true }
    var replacesWallet = false
    var initializeError: Error?
    var completeError: Error?
    var previews: [String: MintPreviewInfo] = [:]
    var unspent: [String: UInt64] = [:]
    var failingMints: Set<String> = []
    var holdsCompletion = false
    private(set) var heldCompletion: CheckedContinuation<Void, Never>?

    func validateMnemonic(_ phrase: String) -> Bool { validate(phrase) }

    func restoreReplacesWallet(mnemonic: String) throws -> Bool { replacesWallet }

    func initializeRestoredWallet(mnemonic: String) async throws {
        calls.append(.initialize(mnemonic))
        await Task.yield()
        if let initializeError { throw initializeError }
    }

    func fetchMintPreviewInfo(url: String) async -> MintPreviewInfo? { previews[url] }

    func restoreFromMint(url: String) async throws -> RestoreMintResult {
        calls.append(.restore(url))
        await Task.yield()
        if failingMints.contains(url) { throw WalletError.notInitialized }
        return RestoreMintResult(mintUrl: url, mintName: "Mint", spent: 0, unspent: unspent[url] ?? 0, pending: 0)
    }

    func completeRestore() async throws {
        calls.append(.complete)
        if holdsCompletion { await withCheckedContinuation { heldCompletion = $0 } }
        if let completeError { throw completeError }
    }
}

@MainActor
private final class FakeMintBackup: RestoreMintBackupSource {
    var isSearching = false
    var result: Result<[String], Error> = .success([])
    private(set) var fetchCount = 0

    func fetchBackedUpMintURLs() async throws -> [String] {
        fetchCount += 1
        return try result.get()
    }
}
