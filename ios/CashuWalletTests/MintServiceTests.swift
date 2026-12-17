import XCTest
@testable import CashuWallet

@MainActor
final class MintServiceTests: XCTestCase {
    private enum RepositoryFailure: Error {
        case unavailable
    }

    private actor NativeRemovalGate {
        private var started = false
        private var releaseContinuation: CheckedContinuation<Void, Never>?

        func suspendUntilReleased() async {
            started = true
            await withCheckedContinuation { continuation in
                releaseContinuation = continuation
            }
        }

        func hasStarted() -> Bool {
            started
        }

        func release() {
            releaseContinuation?.resume()
            releaseContinuation = nil
        }
    }

    private var service: MintService!

    override func setUp() {
        super.setUp()
        service = MintService(
            walletRepository: { nil },
            walletStore: WalletStore(storage: InMemoryStorage())
        )
    }

    // MARK: - validateMintUrl

    func testValidHttpsUrlAccepted() {
        XCTAssertNil(service.validateMintUrl("https://mint.example.com"))
    }

    func testValidHttpLocalhostAccepted() {
        XCTAssertNil(service.validateMintUrl("http://localhost:3338"))
    }

    func testTrailingSlashNormalizationBeforeValidation() {
        XCTAssertNil(service.validateMintUrl("https://mint.example.com/"))
    }

    func testMissingHostReturnsError() {
        XCTAssertNotNil(service.validateMintUrl("not-a-url-at-all"))
    }

    func testFtpSchemeReturnsError() {
        XCTAssertNotNil(service.validateMintUrl("ftp://mint.example.com"))
    }

    func testCustomSchemeReturnsError() {
        // A syntactically valid but non-http(s) scheme must be rejected.
        XCTAssertNotNil(service.validateMintUrl("cashu://mint.example.com"))
    }

    // MARK: - validateMintUrl — host validation (isValidMintHost)

    func testSingleLabelHostRejected() {
        // No dot, not localhost, not an IP — not a usable mint host.
        XCTAssertNotNil(service.validateMintUrl("https://localmint"))
    }

    func testLocalhostWithoutPortAccepted() {
        XCTAssertNil(service.validateMintUrl("http://localhost"))
    }

    func testIPv4HostAccepted() {
        XCTAssertNil(service.validateMintUrl("http://192.168.1.50"))
    }

    func testIPv4HostWithPortAccepted() {
        XCTAssertNil(service.validateMintUrl("http://127.0.0.1:3338"))
    }

    func testDottedHostWithPortAccepted() {
        XCTAssertNil(service.validateMintUrl("https://mint.example.com:443"))
    }

    // MARK: - isMintTracked

    func testIsMintTrackedFalseWhenEmpty() {
        XCTAssertFalse(service.isMintTracked(url: "https://mint.example.com"))
    }

    func testIsMintTrackedTrueAfterLoad() {
        let storage = InMemoryStorage()
        let ws = WalletStore(storage: storage)
        ws.saveMints([mint("https://mint.example.com", name: "Test")])

        let s = MintService(walletRepository: { nil }, walletStore: ws)
        s.loadCachedMints()
        XCTAssertTrue(s.isMintTracked(url: "https://mint.example.com"))
    }

    func testIsMintTrackedNormalizesTrailingSlash() {
        let storage = InMemoryStorage()
        let ws = WalletStore(storage: storage)
        ws.saveMints([mint("https://mint.example.com", name: "Test")])

        let s = MintService(walletRepository: { nil }, walletStore: ws)
        s.loadCachedMints()
        XCTAssertTrue(s.isMintTracked(url: "https://mint.example.com/"))
    }

    // MARK: - loadCachedMints / activeMint

    func testLoadCachedMintsSetsFirstAsActive() {
        let storage = InMemoryStorage()
        let ws = WalletStore(storage: storage)
        let m = mint("https://mint.example.com", name: "First")
        ws.saveMints([m])
        ws.activeMintURL = m.url

        let s = MintService(walletRepository: { nil }, walletStore: ws)
        s.loadCachedMints()
        XCTAssertEqual(s.activeMint?.url, "https://mint.example.com")
    }

    func testLoadCachedMintsFallsBackToFirstWhenNoActiveSaved() {
        let storage = InMemoryStorage()
        let ws = WalletStore(storage: storage)
        ws.saveMints([
            mint("https://mint1.example.com", name: "Mint 1"),
            mint("https://mint2.example.com", name: "Mint 2"),
        ])

        let s = MintService(walletRepository: { nil }, walletStore: ws)
        s.loadCachedMints()
        XCTAssertEqual(s.activeMint?.url, "https://mint1.example.com")
    }

    // MARK: - Safe mint removal

    func testRegisteredRemovalUnitsNormalizeAndDeduplicate() {
        XCTAssertEqual(
            MintRemovalPolicy.normalizedUnits([" EUR ", "eur", "EuR", " "]),
            ["eur"]
        )
        XCTAssertTrue(MintRemovalPolicy.normalizedUnits([]).isEmpty)
    }

    func testMintIdentityFoldsHostButPreservesCaseSensitivePath() {
        XCTAssertTrue(MintRemovalPolicy.matches(
            "https://MINT.example.com/Mint/",
            "HTTPS://mint.example.com/Mint"
        ))
        XCTAssertFalse(MintRemovalPolicy.matches(
            "https://mint.example.com/Mint",
            "https://mint.example.com/mint"
        ))
        XCTAssertFalse(MintRemovalPolicy.matches(
            "https://mint.example.com/foo%2F",
            "https://mint.example.com/foo/"
        ))

        let upperPath = mint("https://mint.example.com/Mint", name: "Upper")
        let lowerPath = mint("https://mint.example.com/mint", name: "Lower")
        XCTAssertEqual(
            MintRemovalPolicy.removingMint(withURL: upperPath.url, from: [upperPath, lowerPath]),
            [lowerPath]
        )
    }

    /// Android parity: `MintRemovalPolicyTest.confirmationMessageNamesAnUnfinishedTransfer`.
    func testConfirmationMessageNamesAnUnfinishedTransfer() {
        XCTAssertEqual(
            MintRemovalPolicy.confirmationMessage(mintName: "Testnut mint", hasUnfinishedTransfer: false),
            "Remove Testnut mint from your wallet? Any unspent ecash on this mint will need to be restored from your seed phrase."
        )
        XCTAssertEqual(
            MintRemovalPolicy.confirmationMessage(mintName: "Testnut mint", hasUnfinishedTransfer: true),
            "Remove Testnut mint from your wallet? Any unspent ecash on this mint will need to be restored from your seed phrase."
                + "\n\nA transfer with this mint hasn't finished. Add the mint again on this device to finish it."
        )
    }

    func testMultiUnitRemovalRemovesEveryUnitBeforeMetadataCommit() async throws {
        var multiUnitMint = mint("https://mint.example.com", name: "Test")
        multiUnitMint.units = ["sat", "eur"]
        var events: [String] = []

        try await MintRemovalPolicy.removeBeforeCommit(
            mint: multiUnitMint,
            registeredUnits: ["sat", " EUR ", "eur"],
            removeWallet: { _, unit in events.append("remove:\(unit)") },
            commitMetadata: { events.append("commit") }
        )

        XCTAssertEqual(events, ["remove:sat", "remove:eur", "commit"])
    }

    func testMultiUnitRemovalFailurePartWayPreservesMetadata() async {
        var multiUnitMint = mint("https://mint.example.com", name: "Test")
        multiUnitMint.units = ["sat", "usd"]
        var nativeCalls: [String] = []
        var metadataCommitted = false

        do {
            try await MintRemovalPolicy.removeBeforeCommit(
                mint: multiUnitMint,
                registeredUnits: ["sat", "usd"],
                removeWallet: { _, unit in
                    nativeCalls.append(unit)
                    if unit == "usd" { throw RepositoryFailure.unavailable }
                },
                commitMetadata: { metadataCommitted = true }
            )
            XCTFail("Expected repository failure")
        } catch RepositoryFailure.unavailable {
            // Expected: the mint stays listed so a retry can finish.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }

        XCTAssertEqual(nativeCalls, ["sat", "usd"])
        XCTAssertFalse(metadataCommitted)
    }

    func testSingleNonSatUnitIsRemovedBeforeMetadataCommit() async throws {
        var euroMint = mint("https://mint.example.com", name: "Test")
        // Advertised metadata can differ from wallets actually registered in CDK.
        euroMint.units = ["sat"]
        var events: [String] = []

        try await MintRemovalPolicy.removeBeforeCommit(
            mint: euroMint,
            registeredUnits: [" EUR ", "eur"],
            removeWallet: { _, unit in events.append("remove:\(unit)") },
            commitMetadata: { events.append("commit") }
        )

        XCTAssertEqual(events, ["remove:eur", "commit"])
    }

    func testMissingNativeWalletCommitsMetadataWithoutInventingSatWallet() async throws {
        let advertisedSatMint = mint("https://mint.example.com", name: "Test")
        var events: [String] = []

        try await MintRemovalPolicy.removeBeforeCommit(
            mint: advertisedSatMint,
            registeredUnits: [],
            removeWallet: { _, unit in events.append("remove:\(unit)") },
            commitMetadata: { events.append("commit") }
        )

        XCTAssertEqual(events, ["commit"])
    }

    func testNativeRemovalFailurePreservesMetadata() async {
        var dollarMint = mint("https://mint.example.com", name: "Test")
        dollarMint.units = ["usd"]
        var metadataCommitted = false

        do {
            try await MintRemovalPolicy.removeBeforeCommit(
                mint: dollarMint,
                registeredUnits: ["usd"],
                removeWallet: { _, _ in throw RepositoryFailure.unavailable },
                commitMetadata: { metadataCommitted = true }
            )
            XCTFail("Expected repository failure")
        } catch RepositoryFailure.unavailable {
            // Expected.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }

        XCTAssertFalse(metadataCommitted)
    }

    func testRemovalPreservesCancellationWithoutMetadataCommit() async {
        let satMint = mint("https://mint.example.com", name: "Test")
        var metadataCommitted = false

        do {
            try await MintRemovalPolicy.removeBeforeCommit(
                mint: satMint,
                registeredUnits: ["sat"],
                removeWallet: { _, _ in throw CancellationError() },
                commitMetadata: { metadataCommitted = true }
            )
            XCTFail("Expected cancellation")
        } catch is CancellationError {
            // Expected.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }

        XCTAssertFalse(metadataCommitted)
    }

    func testCancellationAfterNativeSuccessStillCommitsMetadata() async {
        let satMint = mint("https://mint.example.com", name: "Test")
        let gate = NativeRemovalGate()
        var metadataCommitted = false

        let request = Task { @MainActor in
            try await MintRemovalPolicy.removeBeforeCommit(
                mint: satMint,
                registeredUnits: ["sat"],
                removeWallet: { _, _ in
                    await gate.suspendUntilReleased()
                },
                commitMetadata: { metadataCommitted = true }
            )
        }

        for _ in 0..<100 {
            if await gate.hasStarted() { break }
            await Task.yield()
        }
        let nativeRemovalStarted = await gate.hasStarted()
        XCTAssertTrue(nativeRemovalStarted)
        request.cancel()
        await gate.release()

        do {
            try await request.value
            XCTFail("Expected cancellation after the commit boundary")
        } catch is CancellationError {
            // Expected after the local metadata follows the native commit.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }

        XCTAssertTrue(metadataCommitted)
    }

    func testStableMintIdentityDoesNotShiftAfterEarlierRemoval() {
        let first = mint("https://first.example.com", name: "First")
        let second = mint("https://second.example.com", name: "Second")
        let third = mint("https://third.example.com", name: "Third")

        let afterFirst = MintRemovalPolicy.removingMint(
            withURL: first.url,
            from: [first, second, third]
        )
        let afterSecond = MintRemovalPolicy.removingMint(
            withURL: second.url,
            from: afterFirst
        )

        XCTAssertEqual(afterSecond.map(\.url), [third.url])
    }

    // MARK: - updateMintBalances

    func testUpdateMintBalanceUpdatesMatchingURL() {
        service.mints = [mint("https://mint.example.com", name: "X")]
        service.updateMintBalance(url: "https://mint.example.com", balance: 100)
        XCTAssertEqual(service.mints[0].balance, 100)
    }

    func testUpdateMintBalanceIgnoresUnknownURL() {
        service.mints = [mint("https://mint.example.com", name: "X")]
        service.updateMintBalance(url: "https://other.example.com", balance: 999)
        XCTAssertEqual(service.mints[0].balance, 0)
    }

    func testUpdateMintBalanceNormalizesTrailingSlash() {
        service.mints = [mint("https://mint.example.com", name: "X")]
        service.updateMintBalance(url: "https://mint.example.com/", balance: 42)
        XCTAssertEqual(service.mints[0].balance, 42)
    }

    func testUpdateMintBalancesUpdatesActiveMintBalance() {
        let m = mint("https://mint.example.com", name: "Active")
        service.mints = [m]
        service.activeMint = m
        service.updateMintBalance(url: "https://mint.example.com", balance: 77)
        XCTAssertEqual(service.activeMint?.balance, 77)
    }

    func testUpdateMintBalancesNoOpWhenUnchanged() {
        var m = mint("https://mint.example.com", name: "X")
        m.balance = 50
        service.mints = [m]
        let before = service.mints[0].balance
        service.updateMintBalance(url: "https://mint.example.com", balance: 50)
        XCTAssertEqual(service.mints[0].balance, before)
    }

    func testUpdateMultipleBalancesInOneCall() {
        service.mints = [
            mint("https://mint1.example.com", name: "A"),
            mint("https://mint2.example.com", name: "B"),
        ]
        service.updateMintBalances([
            "https://mint1.example.com": 10,
            "https://mint2.example.com": 20,
        ])
        XCTAssertEqual(service.mints[0].balance, 10)
        XCTAssertEqual(service.mints[1].balance, 20)
    }

    // MARK: - saveMints / persistence

    func testSaveMintsPersistsToStore() {
        let storage = InMemoryStorage()
        let ws = WalletStore(storage: storage)
        let s = MintService(walletRepository: { nil }, walletStore: ws)
        s.mints = [mint("https://mint.example.com", name: "Saved")]
        s.saveMints()

        let s2 = MintService(walletRepository: { nil }, walletStore: ws)
        s2.loadCachedMints()
        XCTAssertEqual(s2.mints.count, 1)
        XCTAssertEqual(s2.mints[0].name, "Saved")
    }

    // MARK: - MintInfo semantic equality & 5-minute refresh TTL

    func testHasSameMetadataIgnoresLastUpdatedAndDetectsSemanticChanges() {
        let base = MintInfo(
            url: "https://mint.example.com",
            name: "Example Mint",
            description: "Desc",
            isActive: true,
            balance: 100,
            iconUrl: "https://mint.example.com/icon.png",
            units: ["sat", "usd"],
            mintUnits: ["sat"],
            supportedMintMethods: [.bolt11],
            supportedMeltMethods: [.bolt11],
            supportsBolt12MintDescription: false,
            supportsAmountlessBolt11Melt: true,
            bolt11Sat: Bolt11SatCapability(canMint: true, canMelt: true, mintMin: 1, mintMax: 1000, meltMin: 1, meltMax: 1000),
            lastUpdated: Date(timeIntervalSince1970: 1_000)
        )

        var timestampOnlyChange = base
        timestampOnlyChange.lastUpdated = Date(timeIntervalSince1970: 9_999)
        XCTAssertNotEqual(base, timestampOnlyChange)
        XCTAssertTrue(base.hasSameMetadata(as: timestampOnlyChange))

        var nameChanged = base
        nameChanged.name = "Renamed Mint"
        XCTAssertFalse(base.hasSameMetadata(as: nameChanged))

        var unitsChanged = base
        unitsChanged.units = ["sat", "eur"]
        XCTAssertFalse(base.hasSameMetadata(as: unitsChanged))

        var capabilityChanged = base
        capabilityChanged.bolt11Sat?.canMelt = false
        XCTAssertFalse(base.hasSameMetadata(as: capabilityChanged))
    }

    func testRefreshMintInfoSkipsUnchangedPersistenceAndRespectsFiveMinuteTTL() async {
        let storage = CountingStorage()
        let ws = WalletStore(storage: storage)
        var currentNow = Date(timeIntervalSince1970: 10_000)
        let staleDate = currentNow.addingTimeInterval(-600)
        var fetchCount = 0

        let s = MintService(
            walletRepository: { nil },
            walletStore: ws,
            now: { currentNow },
            refreshMintFetcher: { existing, fetchedAt in
                fetchCount += 1
                var unchanged = existing
                unchanged.lastUpdated = fetchedAt
                return unchanged
            }
        )
        let initialMint = MintInfo(
            url: "https://mint.example.com",
            name: "Stable Mint",
            description: "Unchanged",
            isActive: true,
            balance: 42,
            lastUpdated: staleDate
        )
        s.mints = [initialMint]
        s.activeMint = initialMint
        let writesBeforeRefresh = storage.writeCount

        // First passive refresh: mint is stale so it fetches, but semantic
        // fields did not change so storage is NOT rewritten and lastUpdated stays intact.
        XCTAssertTrue(s.hasStaleMintInfo(force: false))
        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 1)
        XCTAssertEqual(storage.writeCount, writesBeforeRefresh)
        XCTAssertEqual(s.mints[0].lastUpdated, staleDate)

        // Within 5 minutes: in-memory freshness cache skips redundant fetches.
        currentNow = currentNow.addingTimeInterval(299)
        XCTAssertFalse(s.hasStaleMintInfo(force: false))
        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 1)
        XCTAssertEqual(storage.writeCount, writesBeforeRefresh)

        // Explicit pull-to-refresh (`force: true`) bypasses the TTL.
        XCTAssertTrue(s.hasStaleMintInfo(force: true))
        await s.refreshMintInfo(force: true)
        XCTAssertEqual(fetchCount, 2)
        XCTAssertEqual(storage.writeCount, writesBeforeRefresh)

        // Once 5 minutes elapse since the last check, passive refresh runs again.
        currentNow = currentNow.addingTimeInterval(300)
        XCTAssertTrue(s.hasStaleMintInfo(force: false))
        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 3)
        XCTAssertEqual(storage.writeCount, writesBeforeRefresh)
    }

    func testRefreshMintInfoPersistsWhenSemanticFieldChanges() async {
        let storage = CountingStorage()
        let ws = WalletStore(storage: storage)
        var currentNow = Date(timeIntervalSince1970: 20_000)
        let staleDate = currentNow.addingTimeInterval(-600)
        var fetchCount = 0

        let s = MintService(
            walletRepository: { nil },
            walletStore: ws,
            now: { currentNow },
            refreshMintFetcher: { existing, fetchedAt in
                fetchCount += 1
                var updated = existing
                updated.name = "Updated Mint"
                updated.supportedMeltMethods = [.bolt11, .bolt12]
                updated.lastUpdated = fetchedAt
                return updated
            }
        )
        let initialMint = MintInfo(
            url: "https://mint.example.com",
            name: "Old Name",
            description: nil,
            isActive: true,
            balance: 100,
            lastUpdated: staleDate
        )
        s.mints = [initialMint]
        s.activeMint = initialMint
        let writesBeforeRefresh = storage.writeCount

        await s.refreshMintInfo(force: false)

        XCTAssertEqual(fetchCount, 1)
        XCTAssertGreaterThan(storage.writeCount, writesBeforeRefresh)
        XCTAssertEqual(s.mints[0].name, "Updated Mint")
        XCTAssertEqual(s.mints[0].supportedMeltMethods, [.bolt11, .bolt12])
        XCTAssertEqual(s.activeMint?.name, "Updated Mint")
        XCTAssertEqual(s.mints[0].lastUpdated, currentNow)

        // Next passive check within TTL does not refetch.
        currentNow = currentNow.addingTimeInterval(60)
        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 1)
    }

    func testRefreshMintInfoFailedFetchDoesNotMarkMintFresh() async {
        let storage = CountingStorage()
        let ws = WalletStore(storage: storage)
        let currentNow = Date(timeIntervalSince1970: 30_000)
        let staleDate = currentNow.addingTimeInterval(-600)
        var fetchCount = 0

        let s = MintService(
            walletRepository: { nil },
            walletStore: ws,
            now: { currentNow },
            refreshMintFetcher: { existing, fetchedAt in
                fetchCount += 1
                if fetchCount == 1 {
                    throw RepositoryFailure.unavailable
                }
                var updated = existing
                updated.name = "Recovered Name"
                updated.lastUpdated = fetchedAt
                return updated
            }
        )
        s.mints = [
            MintInfo(
                url: "https://mint.example.com",
                name: "Initial",
                description: nil,
                isActive: true,
                balance: 0,
                lastUpdated: staleDate
            )
        ]

        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 1)
        XCTAssertEqual(s.mints[0].name, "Initial")

        // Failure must not populate freshness cache; immediate retry fetches.
        await s.refreshMintInfo(force: false)
        XCTAssertEqual(fetchCount, 2)
        XCTAssertEqual(s.mints[0].name, "Recovered Name")
    }

    func testRefreshMintInfoStopsIteratingWhenTaskIsCancelled() async {
        let gate = NativeRemovalGate()
        let currentNow = Date(timeIntervalSince1970: 40_000)
        let staleDate = currentNow.addingTimeInterval(-600)
        var fetchedURLs: [String] = []

        let s = MintService(
            walletRepository: { nil },
            walletStore: WalletStore(storage: InMemoryStorage()),
            now: { currentNow },
            refreshMintFetcher: { existing, fetchedAt in
                fetchedURLs.append(existing.url)
                if existing.url == "https://first.example.com" {
                    await gate.suspendUntilReleased()
                }
                var updated = existing
                updated.lastUpdated = fetchedAt
                return updated
            }
        )
        s.mints = [
            MintInfo(url: "https://first.example.com", name: "First", isActive: true, balance: 0, lastUpdated: staleDate),
            MintInfo(url: "https://second.example.com", name: "Second", isActive: true, balance: 0, lastUpdated: staleDate),
        ]

        let refreshTask = Task { @MainActor in
            await s.refreshMintInfo(force: false)
        }
        for _ in 0..<100 {
            if await gate.hasStarted() { break }
            await Task.yield()
        }
        refreshTask.cancel()
        await gate.release()
        await refreshTask.value

        XCTAssertEqual(fetchedURLs, ["https://first.example.com"])
    }

    // MARK: - Helpers

    private final class CountingStorage: StorageProtocol {
        private let inner = InMemoryStorage()
        private(set) var writeCount = 0

        func set<T: Codable>(_ value: T, forKey key: String) throws {
            writeCount += 1
            try inner.set(value, forKey: key)
        }

        func get<T: Codable>(forKey key: String) throws -> T? {
            try inner.get(forKey: key)
        }

        func remove(forKey key: String) throws {
            try inner.remove(forKey: key)
        }

        func exists(forKey key: String) -> Bool {
            inner.exists(forKey: key)
        }

        func keys(withPrefix prefix: String) -> [String] {
            inner.keys(withPrefix: prefix)
        }
    }

    private func mint(_ url: String, name: String) -> MintInfo {
        MintInfo(url: url, name: name, description: nil, isActive: true, balance: 0)
    }
}

/// Multi-unit support: mint unit discovery/selection, unit string ↔ CurrencyUnit
/// mapping, and unit-native amount entry.
final class MultiUnitSupportTests: XCTestCase {
    private func mint(units: [String], mintUnits: [String] = ["sat"]) -> MintInfo {
        MintInfo(url: "https://mint.example", name: "Mint", description: nil,
                 isActive: true, balance: 0, iconUrl: nil, units: units, mintUnits: mintUnits)
    }

    // MARK: - MintInfo unit helpers

    func testSingleUnitMintHidesSelector() {
        XCTAssertFalse(mint(units: ["sat"]).supportsMultipleUnits)
    }

    func testMultiUnitMintShowsSelector() {
        XCTAssertTrue(mint(units: ["sat", "eur"]).supportsMultipleUnits)
    }

    func testDefaultUnitPrefersSat() {
        XCTAssertEqual(mint(units: ["eur", "sat", "usd"]).defaultUnit, "sat")
    }

    func testDefaultUnitFallsBackToFirstSorted() {
        XCTAssertEqual(mint(units: ["usd", "eur"]).defaultUnit, "eur")
    }

    func testDefaultUnitEmptyIsSat() {
        XCTAssertEqual(mint(units: []).defaultUnit, "sat")
    }

    func testResolvedUnitKeepsSupported() {
        XCTAssertEqual(mint(units: ["sat", "eur"]).resolvedUnit("eur"), "eur")
    }

    func testResolvedUnitResetsUnsupported() {
        // usd isn't supported → falls back to the mint's default (sat).
        XCTAssertEqual(mint(units: ["sat", "eur"]).resolvedUnit("usd"), "sat")
    }

    // MARK: - MintInfo mintable-unit helpers (Receive/mint selector)

    func testSingleMintUnitHidesReceiveSelector() {
        // A mint that MELTS eur but only MINTS sat must not offer eur for minting.
        XCTAssertFalse(mint(units: ["sat", "eur"], mintUnits: ["sat"]).supportsMultipleMintUnits)
    }

    func testMultiMintUnitShowsReceiveSelector() {
        XCTAssertTrue(mint(units: ["sat", "eur"], mintUnits: ["sat", "eur"]).supportsMultipleMintUnits)
    }

    func testDefaultMintUnitPrefersSat() {
        XCTAssertEqual(mint(units: ["sat", "eur"], mintUnits: ["eur", "sat"]).defaultMintUnit, "sat")
    }

    func testDefaultMintUnitFallsBackToFirstSorted() {
        XCTAssertEqual(mint(units: ["usd", "eur"], mintUnits: ["usd", "eur"]).defaultMintUnit, "eur")
    }

    func testResolvedMintUnitKeepsMintable() {
        XCTAssertEqual(mint(units: ["sat", "eur"], mintUnits: ["sat", "eur"]).resolvedMintUnit("eur"), "eur")
    }

    func testResolvedMintUnitResetsNonMintable() {
        // eur is meltable but not mintable → falls back to the default mint unit.
        XCTAssertEqual(mint(units: ["sat", "eur"], mintUnits: ["sat"]).resolvedMintUnit("eur"), "sat")
    }

    // MARK: - Home balance pager ordering

    func testHomeBalanceSatOnly() {
        XCTAssertEqual(HomeBalance.homeBalanceUnits(["sat": 1000]), ["sat"])
    }

    func testHomeBalanceEmptyIsSat() {
        XCTAssertEqual(HomeBalance.homeBalanceUnits([:]), ["sat"])
    }

    func testHomeBalanceIncludesHeldNonSatSorted() {
        XCTAssertEqual(
            HomeBalance.homeBalanceUnits(["sat": 1000, "usd": 500, "eur": 200]),
            ["sat", "eur", "usd"]
        )
    }

    func testHomeBalanceExcludesZeroNonSat() {
        // A unit the mint lists but the user doesn't hold gets no page.
        XCTAssertEqual(
            HomeBalance.homeBalanceUnits(["sat": 1000, "eur": 0, "usd": 300]),
            ["sat", "usd"]
        )
    }

    func testHomeBalanceAllZeroNonSatIsSat() {
        XCTAssertEqual(HomeBalance.homeBalanceUnits(["sat": 0, "eur": 0]), ["sat"])
    }

    func testResolvedHomeUnitKeepsAvailable() {
        XCTAssertEqual(HomeBalance.resolvedUnit("eur", in: ["sat", "eur"]), "eur")
    }

    func testResolvedHomeUnitFallsBackToSat() {
        // Stored unit dropped to zero balance and left the pager → back to sat.
        XCTAssertEqual(HomeBalance.resolvedUnit("eur", in: ["sat"]), "sat")
    }

    // MARK: - Pager visibility (held funds)

    func testShowsPagerWhenNonSatHeld() {
        XCTAssertTrue(HomeBalance.showsUnitPager(
            balancesByUnit: ["sat": 100, "eur": 5]
        ))
    }

    func testShowsPagerWithDiscontinuedCurrencyBalance() {
        // USD remains visible after its mint stops advertising that unit.
        XCTAssertTrue(HomeBalance.showsUnitPager(
            balancesByUnit: ["sat": 100, "usd": 5]
        ))
    }

    func testNoPagerWhenNoNonSatBalance() {
        XCTAssertFalse(HomeBalance.showsUnitPager(
            balancesByUnit: ["sat": 100]
        ))
    }

    func testNoPagerWhenNonSatBalanceIsZero() {
        XCTAssertFalse(HomeBalance.showsUnitPager(
            balancesByUnit: ["sat": 100, "eur": 0]
        ))
    }

    func testResolvedUnitNilUsesDefault() {
        XCTAssertEqual(mint(units: ["eur", "usd"]).resolvedUnit(nil), "eur")
    }

    // MARK: - Unit string ↔ CurrencyUnit round-trip

    func testCurrencyUnitRoundTripsKnownUnits() {
        for unit in ["sat", "msat", "usd", "eur", "auth"] {
            let roundTripped = PaymentRequestDecoder.unitDescription(
                PaymentRequestDecoder.currencyUnit(from: unit)
            )
            XCTAssertEqual(roundTripped, unit)
        }
    }

    func testCurrencyUnitPreservesCustomUnit() {
        let roundTripped = PaymentRequestDecoder.unitDescription(
            PaymentRequestDecoder.currencyUnit(from: "hour")
        )
        XCTAssertEqual(roundTripped, "hour")
    }

    // MARK: - Currency lookup is never nil (arbitrary units supported)

    func testCurrencyForKnownUnits() {
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "sat").decimals, 0)
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "eur").decimals, 2)
        XCTAssertEqual(CurrencyRegistry.currency(forMintUnit: "usd").decimals, 2)
    }

    func testCurrencyForCustomUnitFallsBack() {
        let currency = CurrencyRegistry.currency(forMintUnit: "hour")
        XCTAssertEqual(currency.decimals, 0)
        XCTAssertEqual(currency.code, "HOUR")
    }

    // MARK: - Unit-native amount entry
    //
    // Whole-number-first. These vectors are mirrored verbatim in the Android
    // suite (UnitAmountEntryTest) — the raw string is the contract between the
    // two platforms, so they must agree.

    func testEntryBaseUnitsTwoDecimals() {
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: "5.00", decimals: 2), 500)
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: "14.54", decimals: 2), 1454)
    }

    func testEntryBaseUnitsInteger() {
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: "500", decimals: 0), 500)
    }

    /// The regression this whole change exists for: "21" is $21, not $0.21.
    func testDigitsBuildTheIntegerPartLeftToRight() {
        var raw = ""
        raw = AmountFormatter.entryAppendUnit("2", to: raw, decimals: 2)
        XCTAssertEqual(raw, "2")
        raw = AmountFormatter.entryAppendUnit("1", to: raw, decimals: 2)
        XCTAssertEqual(raw, "21")
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: raw, decimals: 2), 2100)
    }

    func testSeparatorArmsTheFraction() {
        var raw = AmountFormatter.entryAppendUnit("2", to: "", decimals: 2)
        raw = AmountFormatter.entryAppendUnit("1", to: raw, decimals: 2)
        raw = AmountFormatter.entryAppendSeparatorUnit(raw, decimals: 2)
        XCTAssertEqual(raw, "21.")
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: raw, decimals: 2), 2100)
        raw = AmountFormatter.entryAppendUnit("5", to: raw, decimals: 2)
        XCTAssertEqual(raw, "21.5")
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: raw, decimals: 2), 2150)
        raw = AmountFormatter.entryAppendUnit("0", to: raw, decimals: 2)
        XCTAssertEqual(raw, "21.50")
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: raw, decimals: 2), 2150)
    }

    func testSeparatorOnAnEmptyPadOpensWithALeadingZero() {
        let raw = AmountFormatter.entryAppendSeparatorUnit("", decimals: 2)
        XCTAssertEqual(raw, "0.")
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: raw, decimals: 2), 0)
        XCTAssertEqual(
            AmountFormatter.entryBaseUnits(
                raw: AmountFormatter.entryAppendUnit("5", to: raw, decimals: 2),
                decimals: 2
            ),
            50
        )
    }

    func testSeparatorIsInertWhenItCannotApply() {
        // Already armed.
        XCTAssertEqual(AmountFormatter.entryAppendSeparatorUnit("21.5", decimals: 2), "21.5")
        // No fraction exists for a 0-decimal unit, and no key is rendered for it.
        XCTAssertEqual(AmountFormatter.entryAppendSeparatorUnit("21", decimals: 0), "21")
    }

    func testFractionStopsAtTheUnitsPrecision() {
        XCTAssertEqual(AmountFormatter.entryAppendUnit("7", to: "21.50", decimals: 2), "21.50")
    }

    func testIntegerAppendCollapsesLeadingZero() {
        XCTAssertEqual(AmountFormatter.entryAppendUnit("5", to: "0", decimals: 0), "5")
        XCTAssertEqual(AmountFormatter.entryAppendUnit("5", to: "", decimals: 2), "5")
    }

    func testBackspaceDropsCharactersIncludingTheSeparator() {
        XCTAssertEqual(AmountFormatter.entryBackspaceUnit("21.50"), "21.5")
        XCTAssertEqual(AmountFormatter.entryBackspaceUnit("21.5"), "21.")
        XCTAssertEqual(AmountFormatter.entryBackspaceUnit("21."), "21")
        XCTAssertEqual(AmountFormatter.entryBackspaceUnit("21"), "2")
        XCTAssertEqual(AmountFormatter.entryBackspaceUnit("2"), "")
    }

    func testEntryStringSeedsInMinimalForm() {
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 0, decimals: 2), "")
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 600, decimals: 2), "6")
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 610, decimals: 2), "6.10")
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 617, decimals: 2), "6.17")
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 9, decimals: 2), "0.09")
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 1234, decimals: 0), "1234")
    }

    func testEntryStringRoundTrips() {
        for value: UInt64 in [1, 9, 600, 610, 617, 2150, 99_999_999_999] {
            XCTAssertEqual(
                AmountFormatter.entryBaseUnits(
                    raw: AmountFormatter.entryString(baseUnits: value, decimals: 2),
                    decimals: 2
                ),
                value
            )
        }
        // A seeded whole and its padded twin are the same amount.
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: "6", decimals: 2), 600)
        XCTAssertEqual(AmountFormatter.entryBaseUnits(raw: "6.00", decimals: 2), 600)
        XCTAssertEqual(AmountFormatter.entryString(baseUnits: 500, decimals: 0), "500")
    }

    func testIntegerPartStopsAtTwelveDigits() {
        let maxed = "999999999999"
        XCTAssertEqual(AmountFormatter.entryAppendUnit("9", to: maxed, decimals: 2), maxed)
        XCTAssertEqual(AmountFormatter.entryAppendUnit("9", to: maxed, decimals: 0), maxed)
        // Still extendable into the fraction.
        XCTAssertEqual(
            AmountFormatter.entryAppendUnit("9", to: "999999999999.", decimals: 2),
            "999999999999.9"
        )
    }

    /// An over-long raw can only arrive pre-seeded; it must clamp rather than
    /// parse-fail into a silent zero. Sat entry had no cap at all before this.
    func testOversizedRawClampsInsteadOfCollapsingToZero() {
        XCTAssertEqual(
            AmountFormatter.entryBaseUnits(raw: "99999999999999999999", decimals: 2),
            99_999_999_999_999
        )
        XCTAssertEqual(
            AmountFormatter.entryBaseUnits(raw: "99999999999999999999", decimals: 0),
            999_999_999_999
        )
    }

    func testNonDigitKeysAreIgnored() {
        XCTAssertEqual(AmountFormatter.entryAppendUnit("x", to: "5.00", decimals: 2), "5.00")
        XCTAssertEqual(AmountFormatter.entryAppendUnit("x", to: "500", decimals: 0), "500")
        // The separator has its own entry point; it is not a digit.
        XCTAssertEqual(AmountFormatter.entryAppendUnit(".", to: "500", decimals: 2), "500")
    }

    /// Mirrors Android's `UnifiedSendAmountEntryTest.sendMaxUsesFiatEntryWithoutExceedingTheSatBalance`.
    func testMaxEntryStringTrimsFiatCentsSoItNeverExceedsMaxSats() {
        let btcPrice = 50_000.0
        let balance: UInt64 = 12_350
        let raw = AmountFormatter.maxEntryString(maxSats: balance, unit: .fiat, btcPrice: btcPrice, currencyCode: "USD")
        let convertedSats = AmountFormatter.entrySats(raw: raw, unit: .fiat, btcPrice: btcPrice, currencyCode: "USD")

        XCTAssertEqual(raw, "6.17")
        XCTAssertEqual(convertedSats, 12_340)
        XCTAssertLessThanOrEqual(convertedSats, balance)
        XCTAssertGreaterThan(AmountFormatter.entrySats(raw: "6.18", unit: .fiat, btcPrice: btcPrice, currencyCode: "USD"), balance)
    }

    func testMaxEntryStringNeverExceedsMaxSatsAcrossFiatRoundingBoundaries() {
        let prices: [Double] = [20_000, 50_000, 67_891.23, 97_123.45, 100_000, 1_000_000]
        let balances: [UInt64] = [
            0, 1, 2, 9, 10, 11, 19, 20, 21, 99, 100, 101,
            498, 499, 500, 1_300, 1_301, 12_349, 12_350, 12_351,
            99_999, 100_000, 100_001, 1_234_567, 21_000_000,
        ]

        for btcPrice in prices {
            for balance in balances {
                let raw = AmountFormatter.maxEntryString(maxSats: balance, unit: .fiat, btcPrice: btcPrice, currencyCode: "USD")
                let convertedSats = AmountFormatter.entrySats(raw: raw, unit: .fiat, btcPrice: btcPrice, currencyCode: "USD")
                XCTAssertLessThanOrEqual(
                    convertedSats,
                    balance,
                    "Fiat max '\(raw)' converted to \(convertedSats) sats > \(balance) at BTC=\(btcPrice)"
                )
                // Adding one more cent must strictly exceed the balance (maximal fit).
                let nextCents = AmountFormatter.entryBaseUnits(raw: raw, decimals: 2) + 1
                let nextRaw = AmountFormatter.entryString(baseUnits: nextCents, decimals: 2)
                XCTAssertGreaterThan(
                    AmountFormatter.entrySats(raw: nextRaw, unit: .fiat, btcPrice: btcPrice, currencyCode: "USD"),
                    balance,
                    "Fiat max '\(raw)' left room for '\(nextRaw)' under \(balance) at BTC=\(btcPrice)"
                )
            }
        }

        // Sats mode stays exact, and unusable fiat prices return empty instead of overflowing.
        XCTAssertEqual(AmountFormatter.maxEntryString(maxSats: 12_350, unit: .sats, btcPrice: 50_000, currencyCode: "USD"), "12350")
        XCTAssertEqual(AmountFormatter.maxEntryString(maxSats: 0, unit: .sats, btcPrice: 50_000, currencyCode: "USD"), "")
        XCTAssertEqual(AmountFormatter.maxEntryString(maxSats: 12_350, unit: .fiat, btcPrice: 0, currencyCode: "USD"), "")
        XCTAssertEqual(AmountFormatter.maxEntryString(maxSats: 12_350, unit: .fiat, btcPrice: .nan, currencyCode: "USD"), "")
    }

    /// The currency decides the decimals: yen has no minor unit, so a yen
    /// entry takes whole numbers only and Max fills whole yen.
    func testZeroDecimalCurrencyEntryUsesWholeUnits() {
        XCTAssertEqual(AmountFormatter.entryDecimals(for: .fiat, currencyCode: "JPY"), 0)
        XCTAssertEqual(AmountFormatter.entryDecimals(for: .fiat, currencyCode: "USD"), 2)
        XCTAssertEqual(AmountFormatter.entryDecimals(for: .sats, currencyCode: "JPY"), 0)
        // 1,000 yen at 10,000,000 yen per bitcoin is 10,000 sats.
        XCTAssertEqual(
            AmountFormatter.entrySats(raw: "1000", unit: .fiat, btcPrice: 10_000_000, currencyCode: "JPY"),
            10_000
        )
        let raw = AmountFormatter.maxEntryString(
            maxSats: 12_345, unit: .fiat, btcPrice: 10_000_000, currencyCode: "JPY"
        )
        XCTAssertEqual(raw, "1234")
    }

    func testFiatShowsTheCurrencysOwnDecimals() {
        let us = Locale(identifier: "en_US")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "JPY", locale: us), "¥1,235")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "KRW", locale: us), "₩1,235")
        XCTAssertEqual(AmountFormatter.fiat(1_234.56, currencyCode: "USD", locale: us), "$1,234.56")
        // Under one yen is dust, the same way under one cent is.
        XCTAssertNil(AmountFormatter.fiat(sats: 5, btcPrice: 10_000_000, currencyCode: "JPY"))
        XCTAssertEqual(AmountFormatter.fiat(sats: 20, btcPrice: 10_000_000, currencyCode: "JPY"), "¥2")
    }

    func testUSDDisplayUsesLeadingBareDollarSymbol() {
        XCTAssertEqual(AmountFormatter.fiat(60, currencyCode: "USD"), "$60.00")
        XCTAssertEqual(
            AmountFormatter.fiat(sats: 122_300, btcPrice: 10_000, currencyCode: "USD"),
            "$12.23"
        )
    }

    func testFiatPrimaryDisplayOrdersFiatBeforeSats() {
        let display = AmountFormatter.displayText(
            amountSats: 300_000,
            preferredPrimary: .fiat,
            showFiat: true,
            btcPrice: 20_000,
            currencyCode: "USD",
            useBitcoinSymbol: false
        )

        XCTAssertEqual(display.primary, "$60.00")
        XCTAssertEqual(display.secondary, "300,000 sat")
        XCTAssertEqual(display.effectivePrimary, .fiat)
    }

    func testSatsPrimaryDisplayOrdersSatsBeforeFiat() {
        let display = AmountFormatter.displayText(
            amountSats: 300_000,
            preferredPrimary: .sats,
            showFiat: true,
            btcPrice: 20_000,
            currencyCode: "USD",
            useBitcoinSymbol: false
        )

        XCTAssertEqual(display.primary, "300,000 sat")
        XCTAssertEqual(display.secondary, "$60.00")
        XCTAssertEqual(display.effectivePrimary, .sats)
    }

    func testSatsPrimaryDisplayHidesFiatWhenDisplayIsDisabled() {
        let display = AmountFormatter.displayText(
            amountSats: 300_000,
            preferredPrimary: .sats,
            showFiat: false,
            btcPrice: 20_000,
            currencyCode: "USD",
            useBitcoinSymbol: false
        )

        XCTAssertEqual(display.primary, "300,000 sat")
        XCTAssertNil(display.secondary)
        XCTAssertEqual(display.effectivePrimary, .sats)
    }

    func testHistoryAmountConvertsEverySatoshiUnitAlias() {
        for unit in ["sat", "SAT", " sats ", "satoshi", "satoshis"] {
            let display = AmountFormatter.displayMintUnitAmount(
                amount: 300_000,
                unit: unit,
                preferredPrimary: .fiat,
                showFiat: true,
                btcPrice: 20_000,
                currencyCode: "USD",
                useBitcoinSymbol: false
            )

            XCTAssertEqual(display.primary, "$60.00", "Failed for unit: \(unit)")
            XCTAssertEqual(display.secondary, "300,000 sat", "Failed for unit: \(unit)")
            XCTAssertEqual(display.effectivePrimary, .fiat, "Failed for unit: \(unit)")
        }
    }

    func testHistoryAmountKeepsNonBitcoinMintUnitNative() {
        let display = AmountFormatter.displayMintUnitAmount(
            amount: 500,
            unit: "usd",
            preferredPrimary: .fiat,
            showFiat: true,
            btcPrice: 20_000,
            currencyCode: "EUR",
            useBitcoinSymbol: false
        )

        XCTAssertEqual(display.primary, "$5.00")
        XCTAssertNil(display.secondary)
    }

    func testLightningReceiptUsesHomeFiatPreference() {
        let transaction = WalletTransaction(
            id: "lightning-receive",
            amount: 1,
            type: .incoming,
            kind: .lightning,
            date: Date(),
            memo: nil,
            status: .completed
        )

        let display = TransactionReceiptAmountPair.display(
            transaction: transaction,
            preferredPrimary: .fiat,
            showFiat: true,
            btcPrice: 20_000,
            currencyCode: "USD",
            useBitcoinSymbol: false
        )

        XCTAssertEqual(display.primary, "<$0.01")
        XCTAssertEqual(display.secondary, "1 sat")
        XCTAssertEqual(display.effectivePrimary, .fiat)
    }

    func testHomeBalancePrimaryDefaultsToSatsAndPersistsIndependently() {
        let store = SettingsStore(storage: InMemoryStorage())

        XCTAssertEqual(store.homeBalancePrimary, "sats")
        XCTAssertEqual(store.amountDisplayPrimary, "fiat")

        store.homeBalancePrimary = "fiat"

        XCTAssertEqual(store.homeBalancePrimary, "fiat")
        XCTAssertEqual(store.amountDisplayPrimary, "fiat")
    }

    // MARK: - Private balance cycle

    func testSatPageCyclesBitcoinFiatHiddenBitcoin() {
        XCTAssertEqual(HomeBalanceCycle.next(after: .unit, hasFiat: true, isSatPage: true), .fiat)
        XCTAssertEqual(HomeBalanceCycle.next(after: .fiat, hasFiat: true, isSatPage: true), .hidden)
        XCTAssertEqual(HomeBalanceCycle.next(after: .hidden, hasFiat: true, isSatPage: true), .unit)
    }

    func testCycleSkipsFiatWithoutAFiatLine() {
        XCTAssertEqual(HomeBalanceCycle.next(after: .unit, hasFiat: false, isSatPage: true), .hidden)
        XCTAssertEqual(HomeBalanceCycle.next(after: .hidden, hasFiat: false, isSatPage: true), .unit)
    }

    func testOtherUnitPagesNeverOfferFiat() {
        XCTAssertEqual(HomeBalanceCycle.next(after: .unit, hasFiat: true, isSatPage: false), .hidden)
        XCTAssertEqual(HomeBalanceCycle.next(after: .hidden, hasFiat: true, isSatPage: false), .unit)
    }

    func testCurrentStepFollowsTheEffectivePrimaryAndHiddenWins() {
        // A stored fiat preference whose price dropped out renders bitcoin.
        XCTAssertEqual(HomeBalanceCycle.current(isHidden: false, effectivePrimary: .sats, isSatPage: true), .unit)
        XCTAssertEqual(HomeBalanceCycle.current(isHidden: false, effectivePrimary: .fiat, isSatPage: true), .fiat)
        XCTAssertEqual(HomeBalanceCycle.current(isHidden: true, effectivePrimary: .fiat, isSatPage: true), .hidden)
        XCTAssertEqual(HomeBalanceCycle.current(isHidden: false, effectivePrimary: .fiat, isSatPage: false), .unit)
    }

    func testHidingKeepsThePrimaryAndShowingLandsOnBitcoin() {
        XCTAssertTrue(HomeBalanceCycle.settings(for: .hidden, keeping: .fiat) == (.fiat, true))
        XCTAssertTrue(HomeBalanceCycle.settings(for: .unit, keeping: .fiat) == (.sats, false))
        XCTAssertTrue(HomeBalanceCycle.settings(for: .fiat, keeping: .sats) == (.fiat, false))
    }

    func testCycleActionPhrasesNameTheNextStep() {
        XCTAssertEqual(HomeBalanceCycle.actionPhrase(for: .hidden, fiatText: "$0.50", unitName: "sats"), "hide balance")
        XCTAssertEqual(HomeBalanceCycle.actionPhrase(for: .fiat, fiatText: "$0.50", unitName: "sats"), "make $0.50 primary")
        XCTAssertEqual(HomeBalanceCycle.actionPhrase(for: .unit, fiatText: nil, unitName: "sats"), "show balance in sats")
        XCTAssertEqual(HomeBalanceCycle.actionPhrase(for: .unit, fiatText: nil, unitName: "USD"), "show balance in USD")
    }

    func testHiddenBalanceIsTheAsterisksAloneWithNoUnit() {
        XCTAssertEqual(AmountFormatter.hiddenBalanceParts, AmountParts(value: "****", affix: .none))
        XCTAssertEqual(AmountFormatter.hiddenBalanceParts.joined, "****")
    }

    func testHiddenAsterisksDropOntoTheDigitCentreLine() {
        // SF draws "*" near the cap line; the drop brings its centre down to
        // half the cap height, about a fifth of an em at hero size.
        let fonts = CashuFonts.system
        let drop = fonts.asteriskDrop(.sans, size: 52, weight: .semibold)
        XCTAssertEqual(drop / 52, 0.18, accuracy: 0.03)
        XCTAssertGreaterThan(fonts.asteriskDrop(.sans, size: 17, weight: .regular), 0)
    }

    func testHideBalancesDefaultsOffPersistsAndSurvivesWalletReset() {
        let storage = InMemoryStorage()
        let store = SettingsStore(storage: storage)
        XCTAssertFalse(store.hideBalances)

        store.hideBalances = true
        store.clearWalletScopedData()

        XCTAssertTrue(SettingsStore(storage: storage).hideBalances)
        XCTAssertFalse(StorageKeys.walletBoundaryKeys.contains(StorageKeys.hideBalances))
        XCTAssertEqual(store.homeBalancePrimary, "sats")
        XCTAssertEqual(store.amountDisplayPrimary, "fiat")
    }
}
