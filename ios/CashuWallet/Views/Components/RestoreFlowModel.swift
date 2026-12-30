import SwiftUI

/// The wallet calls a seed restore makes. `WalletManager` in the app, a fake in
/// tests.
@MainActor
protocol RestoreFlowWallet: AnyObject {
    func validateMnemonic(_ phrase: String) -> Bool
    func restoreReplacesWallet(mnemonic: String) throws -> Bool
    func initializeRestoredWallet(mnemonic: String) async throws
    func fetchMintPreviewInfo(url: String) async -> MintPreviewInfo?
    func restoreFromMint(url: String) async throws -> RestoreMintResult
    func completeRestore() async throws
}

extension WalletManager: RestoreFlowWallet {}

/// Where a restore looks up the seed's backed-up mint list.
@MainActor
protocol RestoreMintBackupSource: AnyObject {
    var isSearching: Bool { get }
    func fetchBackedUpMintURLs() async throws -> [String]
}

extension NostrMintBackupService: RestoreMintBackupSource {}

/// What the two hosts of a seed restore say differently. Settings names Nostr
/// because its lookup button does; onboarding names only the outcome.
struct RestoreFlowWording {
    let installFailed: String
    let noNewMints: String
    let addedSkippingInvalid: (_ added: Int, _ invalid: Int) -> String
    let addedFromBackup: (_ added: Int) -> String
    let backupAlreadyListed: String
    let noBackup: String
    /// False where an empty mint list already says that no backup was found.
    let reportsMissingBackupOverEmptyList: Bool

    static let onboarding = RestoreFlowWording(
        installFailed: "Couldn't restore the wallet.",
        noNewMints: "No new mints to add.",
        addedSkippingInvalid: { added, invalid in
            "Added \(added) mint\(added == 1 ? "" : "s"). Skipped \(invalid) that didn't look like a mint URL."
        },
        addedFromBackup: { "Added \($0) mint\($0 == 1 ? "" : "s") from your backup." },
        backupAlreadyListed: "Backup found. Its mints are already in the list.",
        noBackup: "No backup of your mint list found.",
        reportsMissingBackupOverEmptyList: false
    )

    static let settings = RestoreFlowWording(
        installFailed: "Couldn't open the wallet.",
        noNewMints: "No new mint URLs to add.",
        addedSkippingInvalid: { added, invalid in
            "Added \(added) mint URL\(added == 1 ? "" : "s"). Skipped \(invalid) invalid."
        },
        addedFromBackup: { "Added \($0) mint\($0 == 1 ? "" : "s") from your Nostr backup." },
        backupAlreadyListed: "Backup found — its mints are already in the list.",
        noBackup: "No Nostr mint backup found on your relays.",
        reportsMissingBackupOverEmptyList: true
    )
}

/// What the last change to the staged mint list did, or why it did nothing.
struct RestoreMintNotice: Equatable {
    let message: String
    var severity: ErrorSeverity = .info
}

/// A seed restore, from the first word to the finished wallet: install the
/// seed, stage mints, recover from each, finish. Onboarding and
/// Settings → Restore run the same one and keep only their layout, navigation
/// and wording.
///
/// Each host owns its own instance, so the seed words live no longer than the
/// host's screen, and they are dropped as soon as the restore is finished.
@MainActor
@Observable
final class RestoreFlowModel {
    // MARK: Seed

    var seedEntry = SeedPhraseEntry()
    var isSeedFieldFocused = false
    private(set) var seedNotice: SeedEntryNotice?
    private(set) var isInstalling = false
    /// The entered phrase belongs to another wallet than the one on this
    /// device; the host asks before it is installed.
    var isConfirmingReplacement = false

    // MARK: Mints

    var mintUrlInput = ""
    private(set) var mintNotice: RestoreMintNotice?
    private(set) var mintsToRestore: [String] = []
    private(set) var stagedMintIconUrls: [String: String] = [:]
    private(set) var stagedMintNames: [String: String] = [:]
    /// A backup lookup has come back since the user arrived at the mints.
    private(set) var mintBackupSearchCompleted = false
    /// Set on the tap; the service reports a lookup only once it has started.
    @ObservationIgnored private var isSearchingMintBackup = false

    // MARK: Progress

    private(set) var restoringMints: [String] = []
    private(set) var restorePhases: [String: MintRestorePhase] = [:]
    /// Set from the finish until it fails; a finished restore stays set.
    private(set) var isFinishing = false

    /// Why the seed was not installed, or the restore not finished.
    private(set) var errorMessage: String?

    private let wording: RestoreFlowWording
    private let mintBackup: any RestoreMintBackupSource

    init(wording: RestoreFlowWording, mintBackup: (any RestoreMintBackupSource)? = nil) {
        self.wording = wording
        self.mintBackup = mintBackup ?? NostrMintBackupService.shared
    }

    // MARK: - Seed actions

    /// Every commit reports back so stale copy can be cleared and the checksum
    /// run at the only moment it can be run.
    func handleSeedOutcome(_ outcome: SeedCommitOutcome, using wallet: any RestoreFlowWallet) {
        if outcome != .ignored { seedNotice = nil }
        guard outcome == .completed else { return }
        runSeedChecksum(using: wallet)
    }

    /// Leaving the review grid means the user is fixing a word; the checksum
    /// message that sent them there is no longer true.
    func seedReviewEnded() {
        seedNotice = nil
    }

    /// Fills the phrase from the clipboard and keeps the keyboard up, unless
    /// the checksum hands the words back for review.
    func pasteSeed(_ content: String?, using wallet: any RestoreFlowWallet) {
        guard let content else {
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteUnusable, severity: .caution)
            return
        }
        errorMessage = nil
        isSeedFieldFocused = true
        switch seedEntry.fill(from: content) {
        case .filled:
            HapticFeedback.notification(.success)
            seedNotice = nil
            runSeedChecksum(using: wallet)
        case .partial(let count):
            HapticFeedback.selection()
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pastePartial(count), severity: .caution)
        case .invalid(let index):
            HapticFeedback.notification(.warning)
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteInvalid(at: index), severity: .caution)
        case .unusable:
            HapticFeedback.notification(.error)
            seedNotice = SeedEntryNotice(message: SeedEntryCopy.pasteUnusable, severity: .caution)
        }
    }

    /// The wordlist check is local and per-word; the BIP-39 checksum needs all
    /// twelve and can only say "one of these is wrong", never which one. So the
    /// failure hands the user the whole phrase to look at.
    private func runSeedChecksum(using wallet: any RestoreFlowWallet) {
        guard seedEntry.isComplete else { return }
        guard !wallet.validateMnemonic(seedEntry.phrase) else {
            seedNotice = nil
            return
        }
        seedEntry.markReviewing()
        seedNotice = SeedEntryNotice(message: SeedEntryCopy.checksumBody, title: SeedEntryCopy.checksumTitle, severity: .error)
        HapticFeedback.notification(.error)
        isSeedFieldFocused = false
    }

    /// Installs the entered seed, unless that would replace the wallet on this
    /// device. Then the host asks first, and calls `install` on a yes.
    @discardableResult
    func installUnlessReplacing(
        using wallet: any RestoreFlowWallet,
        onInstalled: @escaping @MainActor () -> Void
    ) -> Task<Void, Never>? {
        guard !isInstalling else { return nil }
        let mnemonic = seedEntry.phrase
        guard wallet.validateMnemonic(mnemonic) else {
            runSeedChecksum(using: wallet)
            return nil
        }
        do {
            if try wallet.restoreReplacesWallet(mnemonic: mnemonic) {
                isSeedFieldFocused = false
                isConfirmingReplacement = true
                return nil
            }
        } catch {
            errorMessage = "\(wording.installFailed) \(error.userFacingWalletMessage)"
            return nil
        }
        return install(using: wallet, onInstalled: onInstalled)
    }

    /// Installs the entered seed, one install at a time. The words stay in the
    /// entry, because Back from the mints returns to them.
    ///
    /// `onInstalled` moves the host to the mints. It runs before the busy flag
    /// clears, so a button that shows a spinner goes straight to its next label.
    @discardableResult
    func install(
        using wallet: any RestoreFlowWallet,
        onInstalled: @escaping @MainActor () -> Void
    ) -> Task<Void, Never>? {
        guard !isInstalling else { return nil }
        // Already normalised: every word was committed from the wordlist.
        let mnemonic = seedEntry.phrase

        guard wallet.validateMnemonic(mnemonic) else {
            // Not a banner — a checksum failure is fixable, and the review grid
            // is where it gets fixed.
            runSeedChecksum(using: wallet)
            return nil
        }

        isInstalling = true
        errorMessage = nil

        return Task { @MainActor in
            do {
                try await wallet.initializeRestoredWallet(mnemonic: mnemonic)
                onInstalled()
            } catch {
                errorMessage = "\(wording.installFailed) \(error.userFacingWalletMessage)"
            }
            isInstalling = false
        }
    }

    // MARK: - Mint staging actions

    /// Stages the typed URL. Returns whether it was added, so the host can drop
    /// its keyboard.
    func addTypedMint(using wallet: any RestoreFlowWallet) -> Bool {
        guard stageMint(mintUrlInput, announcesRefusal: true, using: wallet) else { return false }
        mintUrlInput = ""
        HapticFeedback.selection()
        return true
    }

    func pasteMints(_ content: String?, using wallet: any RestoreFlowWallet) {
        guard let content else {
            mintNotice = RestoreMintNotice(message: "Clipboard is empty.")
            return
        }

        let separators = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ",;"))
        let candidates = content
            .components(separatedBy: separators)
            .filter { !$0.isEmpty }

        var addedCount = 0
        var invalidCount = 0
        for candidate in candidates {
            guard let normalized = Self.normalizedMintURL(from: candidate) else {
                invalidCount += 1
                continue
            }
            if stageMint(normalized, announcesRefusal: false, using: wallet) {
                addedCount += 1
            }
        }

        if addedCount == 0 {
            mintNotice = RestoreMintNotice(
                message: invalidCount > 0 ? "Nothing in the clipboard looked like a mint URL." : wording.noNewMints
            )
        } else if invalidCount > 0 {
            mintNotice = RestoreMintNotice(message: wording.addedSkippingInvalid(addedCount, invalidCount))
        } else {
            mintNotice = nil
        }
    }

    /// Look up the encrypted mint-list backup for this seed on the user's
    /// relays (NUT-27, fetched by cdk) and stage every mint it contains.
    ///
    /// Only ever runs from an explicit tap. It used to fire on arrival, on the
    /// grounds that publishing is on by default so most people have a list
    /// waiting — but the step opens by telling the user their seed phrase
    /// doesn't record which mints they used, and then a dozen of their mints
    /// appeared anyway. The user has no way to see the lookup happen, so the
    /// screen read as contradicting itself, or as the wallet knowing more about
    /// them than they agreed to. The lookup is still one tap away; the tap is
    /// now theirs, which is what makes the result explicable.
    @discardableResult
    func searchMintBackup(using wallet: any RestoreFlowWallet) -> Task<Void, Never>? {
        // The button stops taking taps while a lookup is in flight, but that is
        // a view-layer courtesy; refuse re-entry here so a second call can never
        // double-stage the same backup.
        guard !isSearchingMintBackup, !mintBackup.isSearching else { return nil }
        isSearchingMintBackup = true
        HapticFeedback.selection()

        return Task { @MainActor in
            defer { isSearchingMintBackup = false }
            do {
                let urls = try await mintBackup.fetchBackedUpMintURLs()
                var addedCount = 0
                for url in urls where stageMint(url, announcesRefusal: false, using: wallet) {
                    addedCount += 1
                }
                if addedCount > 0 {
                    mintNotice = RestoreMintNotice(message: wording.addedFromBackup(addedCount))
                } else if urls.isEmpty {
                    if wording.reportsMissingBackupOverEmptyList || !mintsToRestore.isEmpty {
                        mintNotice = RestoreMintNotice(message: wording.noBackup, severity: .caution)
                    }
                } else {
                    mintNotice = RestoreMintNotice(message: wording.backupAlreadyListed)
                }
            } catch {
                AppLogger.wallet.error("Mint backup lookup failed: \(error)")
                // Through the shared mapper, never `localizedDescription` —
                // a relay failure here surfaced as a raw CDK FFI dump.
                mintNotice = RestoreMintNotice(message: error.userFacingWalletMessage, severity: .error)
            }
            mintBackupSearchCompleted = true
        }
    }

    func removeStagedMint(_ url: String) {
        mintsToRestore.removeAll { $0 == url }
    }

    /// The user went back to the seed, which may become another wallet's.
    func leaveMints() {
        mintsToRestore.removeAll()
        mintNotice = nil
        // Clear the searched flag too, or returning to the mints lands on "No
        // backup found" instead of the line that names the button — a dead
        // screen with no way forward.
        mintBackupSearchCompleted = false
    }

    private func stageMint(_ rawUrl: String, announcesRefusal: Bool, using wallet: any RestoreFlowWallet) -> Bool {
        guard let url = Self.normalizedMintURL(from: rawUrl) else {
            if announcesRefusal {
                mintNotice = RestoreMintNotice(message: "That doesn't look like a mint URL.", severity: .caution)
            }
            return false
        }

        guard !mintsToRestore.contains(url) else {
            if announcesRefusal {
                mintNotice = RestoreMintNotice(message: "This mint is already in the list.", severity: .caution)
            }
            return false
        }

        mintsToRestore.append(url)
        mintNotice = nil
        fetchStagedMintInfo(url, using: wallet)
        return true
    }

    /// Pull the mint's name + logo through CDK so the staged row shows the
    /// mint's own profile pic. Best-effort failures leave the monogram fallback
    /// in place.
    @discardableResult
    func fetchStagedMintInfo(_ url: String, using wallet: any RestoreFlowWallet) -> Task<Void, Never>? {
        guard stagedMintIconUrls[url] == nil, stagedMintNames[url] == nil else { return nil }
        return Task { @MainActor in
            guard let info = await wallet.fetchMintPreviewInfo(url: url) else { return }
            if let icon = info.iconUrl, !icon.isEmpty { stagedMintIconUrls[url] = icon }
            if let name = info.name, !name.isEmpty { stagedMintNames[url] = name }
        }
    }

    // MARK: - Recovery actions

    /// Snapshot the staged mints and recover from each in turn. The host shows
    /// per-mint progress and results.
    @discardableResult
    func startRestore(using wallet: any RestoreFlowWallet) -> Task<Void, Never> {
        restoringMints = mintsToRestore
        restorePhases = Dictionary(uniqueKeysWithValues: mintsToRestore.map { ($0, .pending) })
        return Task { @MainActor in
            for url in restoringMints {
                if case .recovered = restorePhases[url] { continue }   // keep successes on retry-all
                withAnimation(CashuMotion.settle) { restorePhases[url] = .restoring }
                await recover(url, using: wallet)
            }
        }
    }

    @discardableResult
    func retry(_ url: String, using wallet: any RestoreFlowWallet) -> Task<Void, Never>? {
        // One restore per tap: a second tap on the leaving Retry finds the
        // mint already restoring.
        guard case .failed = restorePhases[url] else { return nil }
        withAnimation(CashuMotion.settle) { restorePhases[url] = .restoring }
        return Task { @MainActor in await recover(url, using: wallet) }
    }

    private func recover(_ url: String, using wallet: any RestoreFlowWallet) async {
        do {
            let result = try await wallet.restoreFromMint(url: url)
            withAnimation(CashuMotion.settle) { restorePhases[url] = .recovered(result) }
        } catch {
            withAnimation(CashuMotion.settle) { restorePhases[url] = .failed(error.userFacingWalletMessage) }
            AppLogger.wallet.error("Restore error for \(url): \(error)")
        }
    }

    /// Switches to the restored wallet. Returns whether this call finished it,
    /// so a host closes its screen once.
    @discardableResult
    func finish(using wallet: any RestoreFlowWallet) async -> Bool {
        // One finish per tap: a second Continue while the first is still
        // finishing would run the wallet switch again and close the page twice.
        guard !isFinishing else { return false }
        isFinishing = true
        errorMessage = nil
        do {
            try await wallet.completeRestore()
            seedEntry.reset()
            return true
        } catch {
            errorMessage = error.userFacingWalletMessage
            isFinishing = false
            return false
        }
    }

    // MARK: - Results

    var totalRecovered: UInt64 {
        restorePhases.values.reduce(UInt64(0)) { acc, phase in
            if case .recovered(let result) = phase { return acc + result.unspent }
            return acc
        }
    }

    var allSettled: Bool {
        restorePhases.values.allSatisfy { phase in
            switch phase {
            case .recovered, .failed: return true
            case .pending, .restoring: return false
            }
        }
    }

    /// First mint currently restoring — used to keep it scrolled into view.
    var currentlyRestoring: String? {
        restoringMints.first { url in
            if case .restoring = restorePhases[url] { return true }
            return false
        }
    }

    // MARK: - Mint input and display

    func stagedMintName(for url: String) -> String {
        stagedMintNames[url] ?? Self.shortenedURL(url)
    }

    nonisolated static func shortenedURL(_ url: String) -> String {
        var shortened = url
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
        if shortened.hasSuffix("/") {
            shortened = String(shortened.dropLast())
        }
        return shortened
    }

    nonisolated static func normalizedMintURL(from rawUrl: String) -> String? {
        var url = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !url.isEmpty else { return nil }

        url = url.trimmingCharacters(in: CharacterSet(charactersIn: "\"'"))

        // Only a bare host gets https. A URL that names another scheme is
        // rejected rather than read as a host ("ftp://nope" must not become
        // https://ftp://nope, whose host is "ftp").
        if let scheme = explicitScheme(in: url) {
            guard scheme == "http" || scheme == "https" else { return nil }
        } else {
            url = "https://" + url
        }

        if url.hasSuffix("/") {
            url = String(url.dropLast())
        }

        guard let parsed = URL(string: url),
              let host = parsed.host,
              !MintURLIdentity.isMistypedSchemeHost(host) else { return nil }
        return url
    }

    /// The lowercased scheme when the text starts with one (`scheme://`), else nil.
    nonisolated static func explicitScheme(in text: String) -> String? {
        guard let match = text.range(of: #"^[A-Za-z][A-Za-z0-9+.-]*://"#, options: .regularExpression) else {
            return nil
        }
        return String(text[match].dropLast(3)).lowercased()
    }
}
