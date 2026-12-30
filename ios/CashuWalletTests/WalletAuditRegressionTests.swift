import Cdk
import SwiftUI
import XCTest
import SQLite3
@testable import CashuWallet

@MainActor
final class WalletAuditRegressionTests: XCTestCase {
    func testRestoreIgnoresOtherMintsButPreservesSameMintReservations() {
        let mint = "https://mint.example"
        func saga(_ kind: String, mint: String) -> String {
            #"{"id":"\#(kind)","kind":"\#(kind)","mint_url":"\#(mint)","unit":"sat"}"#
        }
        let issue = saga("mint", mint: mint)
        let otherSend = saga("send", mint: "https://other.example")
        XCTAssertNil(MintRestoreSafety.blocker(sagas: [otherSend, issue], proofs: [], mintURL: mint))
        for kind in ["send", "melt", "swap", "receive", "unknown"] {
            let own = saga(kind, mint: "https://MINT.example/")
            XCTAssertNotNil(MintRestoreSafety.blocker(sagas: [own], proofs: [], mintURL: mint), kind)
        }
        let reserved = MintRestoreSafety.ProofSnapshot(mintURL: mint, state: .reserved, usedByOperation: nil)
        XCTAssertNotNil(MintRestoreSafety.blocker(sagas: [issue], proofs: [reserved], mintURL: mint))
        XCTAssertNotNil(MintRestoreSafety.blocker(sagas: ["invalid"], proofs: [], mintURL: mint))
    }

    private enum Failure: Error { case offline }

    func testSharedBech32FramingAcceptsBothChecksumsAndRejectsCorruption() throws {
        let classic = try Bech32.decodeWords("A12UEL5L")
        XCTAssertEqual(classic.hrp, "a")
        XCTAssertEqual(classic.checksum, 1)
        XCTAssertTrue(classic.words.isEmpty)
        let modern = try Bech32.decodeWords("A1LQFN3A")
        XCTAssertEqual(modern.checksum, 0x2bc830a3)
        for invalid in ["a12UEL5L", "A12UEL5Q", "1UEL5L", " a12uel5l", "a1!uel5l"] {
            XCTAssertThrowsError(try Bech32.decodeWords(invalid), invalid)
        }
        let bytes = Data((0..<32).map(UInt8.init))
        let npub = try Bech32.encode(hrp: "npub", data: bytes)
        XCTAssertEqual(try Bech32.decode(hrp: "npub", bech32: npub), Array(bytes))
        XCTAssertEqual(try Bech32.decode(hrp: "npub", bech32: npub.uppercased()), Array(bytes))
        XCTAssertThrowsError(try Bech32.decode(hrp: "nsec", bech32: npub))
        XCTAssertThrowsError(try Bech32.decode(hrp: "a", bech32: "A1LQFN3A"))
    }


    func testSharedHexCodecRoundTripsAllBytesAndRejectsMalformedInput() {
        let bytes = Data((0...255).map(UInt8.init))
        XCTAssertEqual(Data(hexString: bytes.hexEncodedString), bytes)
        XCTAssertEqual(Data(hexString: bytes.hexEncodedString.uppercased()), bytes)
        XCTAssertEqual(Data(hexString: ""), Data())
        for malformed in ["0", "001", "gg", " 00", "00\n", "é0", "０0"] {
            XCTAssertNil(Data(hexString: malformed), malformed)
        }
    }

    func testP2PKComparisonSharesCompressedAndBareKeyIdentity() {
        let xOnly = String(repeating: "ab", count: 32)
        XCTAssertEqual(P2PKPublicKey.normalizedForComparison(" 02" + xOnly.uppercased() + "\n"), xOnly)
        XCTAssertEqual(P2PKPublicKey.normalizedForComparison("03" + xOnly), xOnly)
        XCTAssertEqual(P2PKPublicKey.normalizedForComparison(xOnly), xOnly)
        // Only full compressed keys lose their prefix.
        XCTAssertEqual(P2PKPublicKey.normalizedForComparison("02ab"), "02ab")
    }


    /// Run in a fresh test simulator: never replace an existing wallet fixture.
    func testSameSeedRestoreKeepsNativeQuoteKeyCounterAndRepository() async throws {
        let manager = WalletManager()
        guard try manager.keychainService.loadMnemonic() == nil else {
            throw XCTSkip("This integration regression requires an empty test wallet container.")
        }
        let phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        try await manager.initializeRestoredWallet(mnemonic: phrase)
        let database = try XCTUnwrap(manager.db)
        let signingKey = SecretKey(hex: String(repeating: "0", count: 63) + "1")
        let quote = MintQuote(
            id: "same-seed-quote", amount: nil, unit: .sat, request: "test-offer",
            state: .paid, expiry: 0, mintUrl: MintUrl(url: "https://mint.example"),
            amountIssued: Amount(value: 0), amountPaid: Amount(value: 12), updatedAt: 0,
            estimatedBlocks: nil, paymentMethod: .bolt12, secretKey: signingKey.hex,
            usedByOperation: nil, version: 0
        )
        try await database.addMintQuote(quote: quote)
        let beforeCounter = try await database.incrementDerivationCounter(namespace: "nut20_quote", count: 17)
        try await manager.initializeRestoredWallet(mnemonic: phrase.uppercased())
        XCTAssertTrue(manager.db === database)
        let retained = try await database.getMintQuote(quoteId: quote.id)
        XCTAssertEqual(retained?.secretKey, signingKey.hex)
        XCTAssertEqual(retained?.amountPaid.value, 12)
        let afterCounter = try await database.incrementDerivationCounter(namespace: "nut20_quote", count: 0)
        XCTAssertEqual(afterCounter, beforeCounter)
        // Finish the isolated fixture explicitly so no staged journal leaks into
        // the other tests; there was no previous wallet to discard.
        try await manager.completeRestore()
        try await manager.deleteWallet()
    }

    /// Onboarding is the only place a failed launch can be explained, so the
    /// reason must reach it and must go away once a retry succeeds.
    func testStartupFailureIsPublishedUntilARetrySucceeds() async throws {
        let manager = WalletManager()
        try plantUnreadableReplacementJournal(manager.keychainService)
        defer { try? manager.keychainService.deleteSecret(forKey: DurableWalletReplacement.key) }

        await manager.initialize()

        XCTAssertFalse(try XCTUnwrap(manager.startupFailureMessage).isEmpty)
        XCTAssertTrue(manager.isInitialized)
        XCTAssertFalse(manager.isRuntimeReady)
        XCTAssertTrue(manager.needsOnboarding)

        try manager.keychainService.deleteSecret(forKey: DurableWalletReplacement.key)
        // There is no seed, so address setup itself still fails after the
        // wallet has started.
        try? await manager.retryLightningAddressSetup()

        XCTAssertTrue(manager.isRuntimeReady)
        XCTAssertNil(manager.startupFailureMessage)
    }

    func testUnfinishedRestoreThrowsAndStaysInOnboarding() async throws {
        let manager = WalletManager()
        try plantUnreadableReplacementJournal(manager.keychainService)
        defer { try? manager.keychainService.deleteSecret(forKey: DurableWalletReplacement.key) }
        manager.needsOnboarding = true
        manager.startupFailureMessage = "Earlier startup failure"

        do {
            try await manager.completeRestore()
            XCTFail("A journal that cannot be read must not finish the restore")
        } catch {
            XCTAssertEqual(
                error.userFacingWalletMessage,
                "Couldn't finish restore. Your recovered wallet is still available. Try again."
            )
        }

        XCTAssertTrue(manager.needsOnboarding)
        XCTAssertNil(manager.startupFailureMessage)
    }

    /// Like the same-seed test, never touch a wallet that is already there.
    private func plantUnreadableReplacementJournal(_ keychain: KeychainService) throws {
        guard try keychain.loadMnemonic() == nil,
              try keychain.loadSecret(forKey: DurableWalletReplacement.key) == nil else {
            throw XCTSkip("This integration regression requires an empty test wallet container.")
        }
        try keychain.saveSecret("not a journal", forKey: DurableWalletReplacement.key)
    }

    func testRestoreIdentityPreservesSameSeedAndIsolatesDifferentSeed() throws {
        let phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        let other = "legal winner thank year wave sausage worth useful legal winner thank yellow"
        let entropy = Data(try Cdk.mnemonicToEntropy(mnemonic: phrase))
        XCTAssertTrue(WalletRestorePolicy.reusesExistingWallet(previousEntropy: entropy, restoredEntropy: entropy))
        XCTAssertFalse(WalletRestorePolicy.reusesExistingWallet(previousEntropy: nil, restoredEntropy: entropy))
        XCTAssertFalse(WalletRestorePolicy.reusesExistingWallet(previousEntropy: entropy, restoredEntropy: Data(try Cdk.mnemonicToEntropy(mnemonic: other))))
        XCTAssertFalse(WalletRestorePolicy.replacesAnotherWallet(previousEntropy: entropy, restoredEntropy: entropy))
        XCTAssertFalse(WalletRestorePolicy.replacesAnotherWallet(previousEntropy: nil, restoredEntropy: entropy))
        XCTAssertTrue(WalletRestorePolicy.replacesAnotherWallet(previousEntropy: entropy, restoredEntropy: Data(try Cdk.mnemonicToEntropy(mnemonic: other))))
    }

    func testStagedRestoreRetainsQuoteKeysAndRecoveredFundsAcrossRelaunch() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old quote keys and counters".utf8).write(to: db)
        let storage = ReplacementJournalStorage()
        let journal = DurableWalletReplacement(storage: storage, urls: [db])
        try journal.begin(state: Data("old state".utf8))
        try Data("newly recovered funds".utf8).write(to: db)
        try journal.stageRestore()
        for _ in 0..<3 {
            try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in XCTFail("Do not roll back staged funds") }
        }
        XCTAssertEqual(try Data(contentsOf: db), Data("newly recovered funds".utf8))
        let backup = URL(fileURLWithPath: db.path + ".replacement-backup-v1")
        XCTAssertEqual(try Data(contentsOf: backup), Data("old quote keys and counters".utf8))
        XCTAssertThrowsError(try journal.requireNoStagedRestore())
        try journal.finishRestore()
        try journal.finishRestore()
        try journal.recover { _ in XCTFail("Finished restore must not roll back") }
        try journal.finishRestore()
        XCTAssertEqual(try Data(contentsOf: db), Data("newly recovered funds".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: backup.path))
        XCTAssertFalse(storage.hasSecret(forKey: DurableWalletReplacement.key))
    }

    func testFailedRestoreCompletionRetainsBackupsAndRetries() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        let storage = ReplacementJournalStorage()
        let journal = DurableWalletReplacement(storage: storage, urls: [db])
        try journal.begin(state: Data())
        try Data("recovered".utf8).write(to: db)
        try journal.stageRestore()
        storage.failWrite = 4 // preparing, installing, staging, then failed commit
        XCTAssertThrowsError(try journal.finishRestore())
        try journal.recover { _ in XCTFail("Staged wallet must remain active") }
        XCTAssertEqual(try Data(contentsOf: URL(fileURLWithPath: db.path + ".replacement-backup-v1")), Data("old".utf8))
        try journal.finishRestore()
        try journal.recover { _ in XCTFail("Committed restore must not roll back") }
        XCTAssertEqual(try Data(contentsOf: db), Data("recovered".utf8))
    }

    func testMissingStagedBackupDoesNotDiscardRecoveredWallet() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        let storage = ReplacementJournalStorage()
        let journal = DurableWalletReplacement(storage: storage, urls: [db])
        try journal.begin(state: Data())
        try Data("recovered".utf8).write(to: db)
        try journal.stageRestore()
        try FileManager.default.removeItem(at: URL(fileURLWithPath: db.path + ".replacement-backup-v1"))
        XCTAssertThrowsError(try journal.finishRestore())
        XCTAssertThrowsError(try journal.recover { _ in XCTFail("Do not roll back recovered funds") })
        XCTAssertEqual(try Data(contentsOf: db), Data("recovered".utf8))
        XCTAssertTrue(storage.hasSecret(forKey: DurableWalletReplacement.key))
    }

    func testReplacementCheckpointPreservesSqliteWalContents() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let database = directory.appendingPathComponent("wallet.db")
        var connection: OpaquePointer?
        XCTAssertEqual(sqlite3_open(database.path, &connection), SQLITE_OK)
        defer { sqlite3_close(connection) }
        XCTAssertEqual(sqlite3_exec(connection, "PRAGMA journal_mode=WAL; CREATE TABLE recovery_test(value TEXT); INSERT INTO recovery_test VALUES ('proofs before replacement');", nil, nil, nil), SQLITE_OK)
        try await WalletReplacementCheckpoint.flushDatabases(in: [directory])
        let copy = directory.appendingPathComponent("snapshot.db")
        try FileManager.default.copyItem(at: database, to: copy)
        var reopened: OpaquePointer?
        XCTAssertEqual(sqlite3_open(copy.path, &reopened), SQLITE_OK)
        defer { sqlite3_close(reopened) }
        var statement: OpaquePointer?
        XCTAssertEqual(sqlite3_prepare_v2(reopened, "SELECT value FROM recovery_test", -1, &statement, nil), SQLITE_OK)
        defer { sqlite3_finalize(statement) }
        XCTAssertEqual(sqlite3_step(statement), SQLITE_ROW)
        XCTAssertEqual(String(cString: sqlite3_column_text(statement, 0)), "proofs before replacement")
    }

    func testReplacementCheckpointWaitsForTransientWriterAndSchemaLocks() async throws {
        // WAL blocks the checkpoint; DELETE's exclusive lock blocks statement
        // preparation. Both can occur while the native database is closing.
        for journalMode in ["WAL", "DELETE"] {
            let (directory, writer) = try makeCheckpointDatabase(journalMode: journalMode)
            defer {
                sqlite3_close(writer)
                try? FileManager.default.removeItem(at: directory)
            }
            XCTAssertEqual(sqlite3_exec(writer, "BEGIN EXCLUSIVE; INSERT INTO recovery_test VALUES(2)", nil, nil, nil), SQLITE_OK)
            let started = expectation(description: "Checkpoint started for \(journalMode)")
            let checkpoint = Task.detached(priority: .userInitiated) {
                started.fulfill()
                try await WalletReplacementCheckpoint.flushDatabases(in: [directory])
            }
            await fulfillment(of: [started], timeout: 5)
            try await Task.sleep(for: .milliseconds(100))
            XCTAssertEqual(sqlite3_exec(writer, "COMMIT", nil, nil, nil), SQLITE_OK)
            try await checkpoint.value

            // The replacement copies the main file, so the committed value
            // must survive without depending on the original WAL sidecar.
            let snapshot = directory.appendingPathComponent("snapshot.db")
            try FileManager.default.copyItem(at: directory.appendingPathComponent("wallet.db"), to: snapshot)
            XCTAssertEqual(try checkpointValues(at: snapshot), [1, 2])
        }
    }

    func testReplacementCheckpointRejectsPersistentLockWithoutLosingData() async throws {
        let (directory, writer) = try makeCheckpointDatabase(journalMode: "WAL")
        defer {
            sqlite3_close(writer)
            try? FileManager.default.removeItem(at: directory)
        }
        XCTAssertEqual(sqlite3_exec(writer, "BEGIN IMMEDIATE; INSERT INTO recovery_test VALUES(2)", nil, nil, nil), SQLITE_OK)
        let clock = ContinuousClock()
        let started = clock.now
        do {
            try await WalletReplacementCheckpoint.flushDatabases(in: [directory], retryTimeout: .milliseconds(80))
            XCTFail("A writer that stays active must prevent replacement")
        } catch {
            XCTAssertEqual(error as? WalletCheckpointError, .busy)
        }
        XCTAssertGreaterThanOrEqual(started.duration(to: clock.now), .milliseconds(80))
        XCTAssertLessThan(started.duration(to: clock.now), .seconds(5))

        XCTAssertEqual(sqlite3_exec(writer, "ROLLBACK", nil, nil, nil), SQLITE_OK)
        try await WalletReplacementCheckpoint.flushDatabases(in: [directory])
        XCTAssertEqual(try checkpointValues(at: directory.appendingPathComponent("wallet.db")), [1])
    }

    func testReplacementCheckpointWaitsForNativeDatabaseTeardown() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        for index in 0..<10 {
            let databaseURL = directory.appendingPathComponent("wallet-\(index).db")
            try autoreleasepool {
                let database = try WalletSqliteDatabase(filePath: databaseURL.path)
                let repository = try WalletRepository(mnemonic: generateMnemonic(), store: customWalletStore(db: database))
                withExtendedLifetime(repository) {}
            }
            try await WalletReplacementCheckpoint.flushDatabases(in: [databaseURL])
        }
    }

    private func makeCheckpointDatabase(journalMode: String) throws -> (URL, OpaquePointer) {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var connection: OpaquePointer?
        let url = directory.appendingPathComponent("wallet.db")
        XCTAssertEqual(sqlite3_open(url.path, &connection), SQLITE_OK)
        let database = try XCTUnwrap(connection)
        XCTAssertEqual(sqlite3_exec(database, "PRAGMA journal_mode=\(journalMode); CREATE TABLE recovery_test(value INTEGER); INSERT INTO recovery_test VALUES(1)", nil, nil, nil), SQLITE_OK)
        return (directory, database)
    }

    private func checkpointValues(at url: URL) throws -> [Int32] {
        var connection: OpaquePointer?
        XCTAssertEqual(sqlite3_open(url.path, &connection), SQLITE_OK)
        defer { sqlite3_close(connection) }
        var statement: OpaquePointer?
        XCTAssertEqual(sqlite3_prepare_v2(connection, "SELECT value FROM recovery_test ORDER BY value", -1, &statement, nil), SQLITE_OK)
        defer { sqlite3_finalize(statement) }
        var values: [Int32] = []
        var result = sqlite3_step(statement)
        while result == SQLITE_ROW {
            values.append(sqlite3_column_int(statement, 0))
            result = sqlite3_step(statement)
        }
        XCTAssertEqual(result, SQLITE_DONE)
        return values
    }

    func testReplacementRelaunchRestoresSeedDefaultsAndDatabase() throws {
        let storage = ReplacementJournalStorage()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old proofs".utf8).write(to: db)
        let state = Data("old seed and preferences".utf8)
        try DurableWalletReplacement(storage: storage, urls: [db]).begin(state: state)
        try Data("new proofs".utf8).write(to: db)
        var restored: Data?
        try DurableWalletReplacement(storage: storage, urls: [db]).recover { restored = $0 }
        XCTAssertEqual(restored, state)
        XCTAssertEqual(try Data(contentsOf: db), Data("old proofs".utf8))
        XCTAssertFalse(storage.hasSecret(forKey: DurableWalletReplacement.key))
    }

    func testReplacementRollbackCanBeInterruptedAndReplayed() throws {
        let storage = ReplacementJournalStorage()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        try DurableWalletReplacement(storage: storage, urls: [db]).begin(state: Data())
        XCTAssertThrowsError(try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in throw Failure.offline })
        try Data("interrupted rollback".utf8).write(to: db)
        try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in }
        XCTAssertEqual(try Data(contentsOf: db), Data("old".utf8))
    }

    func testCommittedReplacementNeverRestoresPreviousSeed() throws {
        let storage = ReplacementJournalStorage()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        let journal = DurableWalletReplacement(storage: storage, urls: [db])
        try journal.begin(state: Data())
        try Data("new".utf8).write(to: db)
        try journal.commit()
        try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in XCTFail("Committed replacement must not roll back") }
        XCTAssertEqual(try Data(contentsOf: db), Data("new".utf8))
    }

    func testPreparingReplacementNeverTouchesOriginalFiles() throws {
        let storage = ReplacementJournalStorage()
        storage.failWrite = 2
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        XCTAssertThrowsError(try DurableWalletReplacement(storage: storage, urls: [db]).begin(state: Data()))
        try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in XCTFail("Preferences are still untouched") }
        XCTAssertEqual(try Data(contentsOf: db), Data("old".utf8))
    }

    func testMissingReplacementBackupBlocksRecoveryBeforeSeedChanges() throws {
        let storage = ReplacementJournalStorage()
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("wallet.db")
        try Data("old".utf8).write(to: db)
        try DurableWalletReplacement(storage: storage, urls: [db]).begin(state: Data())
        try FileManager.default.removeItem(atPath: db.path + ".replacement-backup-v1")
        try Data("new".utf8).write(to: db)
        XCTAssertThrowsError(try DurableWalletReplacement(storage: storage, urls: [db]).recover { _ in XCTFail("Must not mismatch the seed") })
        XCTAssertEqual(try Data(contentsOf: db), Data("new".utf8))
        XCTAssertTrue(storage.hasSecret(forKey: DurableWalletReplacement.key))
    }

    func testManualRestoreBackupBarrierSurvivesDefaultsReload() throws {
        let suite = "WalletRestoreBarrierTests-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        ICloudRestoreState.setIncomplete(true, defaults: defaults)
        XCTAssertTrue(defaults.synchronize())
        let reopened = try XCTUnwrap(UserDefaults(suiteName: suite))
        XCTAssertFalse(ICloudRestorePolicy.shouldPerformBackup(restoreIncomplete: ICloudRestoreState.isIncomplete(defaults: reopened)))
        XCTAssertTrue(StorageKeys.walletBoundaryKeys.contains(ICloudRestoreState.incompleteKey))
        ICloudRestoreState.setIncomplete(false, defaults: reopened)
        XCTAssertTrue(ICloudRestorePolicy.shouldPerformBackup(restoreIncomplete: ICloudRestoreState.isIncomplete(defaults: reopened)))
    }

    func testMeltAmountRejectsOverflowingFee() throws {
        XCTAssertEqual(try LightningService.requiredMeltAmount(amount: 10, feeReserve: 2), 12)
        XCTAssertThrowsError(try LightningService.requiredMeltAmount(amount: .max, feeReserve: 1))
        let quote = MeltQuoteInfo(id: "quote", mintUrl: "https://mint.example", amount: .max, feeReserve: 1, paymentMethod: .bolt11, state: .pending, expiry: nil)
        XCTAssertEqual(quote.totalAmount, .max)
    }

    func testSeedOnlyAccountScansHistoricalOutputsBeforeNewIssuance() async throws {
        let mintURL = ProcessInfo.processInfo.environment["NUTSHELL_MINT_URL"] ?? "http://localhost:3338"
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let seed = try generateMnemonic()
        let originalDB = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("original.sqlite").path)
        let original = try WalletRepository(mnemonic: seed, store: customWalletStore(db: originalDB))
        let url = MintUrl(url: mintURL)
        let active = MintInfo(url: mintURL, name: "Test mint", isActive: true, balance: 0)
        try await original.createWallet(mintUrl: url, unit: .sat, targetProofCount: nil)
        let firstService = LightningService(walletRepository: { original }, walletDatabase: { originalDB }, getActiveMint: { active })
        var first = try await firstService.createMintQuote(amount: 16, targetMintURL: mintURL)
        for _ in 0..<50 where first.state == .pending {
            try await Task.sleep(for: .milliseconds(100))
            first = try await firstService.checkMintQuote(quoteId: first.id)
        }
        _ = try await firstService.mintTokens(quoteId: first.id)

        // Same seed, fresh ledger: counters and proofs have not been restored.
        let restoredDB = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("restored.sqlite").path)
        let restored = try WalletRepository(mnemonic: seed, store: customWalletStore(db: restoredDB))
        try await restored.createWallet(mintUrl: url, unit: .sat, targetProofCount: nil)
        let service = LightningService(walletRepository: { restored }, walletDatabase: { restoredDB }, getActiveMint: { active })
        var next = try await service.createMintQuote(amount: 100, targetMintURL: mintURL)
        for _ in 0..<50 where next.state == .pending {
            try await Task.sleep(for: .milliseconds(100))
            next = try await service.checkMintQuote(quoteId: next.id)
        }
        let received = try await service.mintTokens(quoteId: next.id)
        XCTAssertEqual(received, 100)
        let wallet = try await restored.getWallet(mintUrl: url, unit: .sat)
        let balance = try await wallet.totalBalance().value
        XCTAssertEqual(balance, 116, "Historical proofs and the new payment must both survive")
    }

    func testLightningServiceMintsIntoTheQuotesWalletAfterActiveMintChanges() async throws {
        let mintURL = ProcessInfo.processInfo.environment["NUTSHELL_MINT_URL"] ?? "http://localhost:3338"
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        weak var releasedDatabase: WalletSqliteDatabase?
        do {
            let database = try WalletSqliteDatabase(filePath: directory.appendingPathComponent("wallet.sqlite").path)
            releasedDatabase = database
            let repository = try WalletRepository(mnemonic: generateMnemonic(), store: customWalletStore(db: database))
            try await repository.createWallet(mintUrl: MintUrl(url: mintURL), unit: .sat, targetProofCount: nil)
            var active = MintInfo(url: mintURL, name: "Test mint", isActive: true, balance: 0)
            let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { active })
            var quote = try await service.createMintQuote(amount: 16)
            active = MintInfo(url: "https://other.example", name: "Other mint", isActive: true, balance: 0)
            for _ in 0..<50 where quote.state == .pending {
                try await Task.sleep(for: .milliseconds(100))
                quote = try await service.checkMintQuote(quoteId: quote.id)
            }
            XCTAssertEqual(quote.state, .paid)
            let received = try await service.mintTokens(quoteId: quote.id)
            XCTAssertEqual(received, 16)
            let wallet = try await repository.getWallet(mintUrl: MintUrl(url: mintURL), unit: .sat)
            let balance = try await wallet.totalBalance().value
            XCTAssertEqual(balance, 16)
        }
        // The native writer may be the last owner. Give teardown time to run
        // inside this test so a regression is attributed to the wallet lifecycle.
        let deadline = Date().addingTimeInterval(3)
        while releasedDatabase != nil, Date() < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertNil(releasedDatabase)
    }

    func testPaymentSurfacesDistinguishPayloadsWithIdenticalPrefixes() {
        let prefix = String(repeating: "a", count: 80)
        XCTAssertNotEqual(FlowCover.receiveToken(prefix + "1").id, FlowCover.receiveToken(prefix + "2").id)
        let sheet = { (invoice: String) in
            WalletSheet.sendAmount(.melt(request: invoice, mode: .lightning, decoded: .bolt11(amountSats: 21, description: nil)))
        }
        XCTAssertNotEqual(sheet(prefix + "1").id, sheet(prefix + "2").id)
    }

    func testMintIdentitiesPreserveSchemePathAndHostBoundaries() {
        XCTAssertNotEqual(MintURLIdentity.normalized("https://mint.example/a"), MintURLIdentity.normalized("https://mint.examplea"))
        XCTAssertNotEqual(MintURLIdentity.normalized("https://mint.example/A"), MintURLIdentity.normalized("https://mint.example/a"))
        XCTAssertNotEqual(MintURLIdentity.normalized("http://mint.example"), MintURLIdentity.normalized("https://mint.example"))
        XCTAssertEqual(MintURLIdentity.normalized(" HTTPS://MINT.EXAMPLE:443/a/ "), "https://mint.example/a")
    }

    func testUnresolvedMintRecoveryBlocksAnotherMintAttempt() async {
        let original = quote(reservation: "operation")
        var didRecover = false
        do {
            _ = try await MintQuoteRecovery.reconcile(
                quote: original,
                recover: { didRecover = true },
                reload: { original }
            )
            XCTFail("A reserved quote must remain blocked")
        } catch { }
        XCTAssertTrue(didRecover)
    }

    func testRecoveredMintReturnsOnlyNewlyIssuedAmount() async throws {
        let recovered = try await MintQuoteRecovery.reconcile(
            quote: quote(reservation: "operation", issued: 5),
            recover: {},
            reload: { self.quote(reservation: nil, issued: 12) }
        )
        XCTAssertEqual(recovered, 7)
    }

    func testRecoveryReadFailureDoesNotPermitRetry() async {
        do {
            _ = try await MintQuoteRecovery.reconcile(
                quote: quote(reservation: "operation"), recover: {},
                reload: { throw Failure.offline }
            )
            XCTFail("Failure to inspect the reservation must fail closed")
        } catch { XCTAssertTrue(error is Failure) }
    }

    func testStaleQuoteUpdatePreservesStoredReservation() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let original = quote(reservation: nil)
        try await database.addMintQuote(quote: original)
        let operationID = UUID().uuidString
        try await database.reserveMintQuote(quoteId: original.id, operationId: operationID)
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })
        // The stale version must never be installed by deleting the newer row.
        do { try await service.replaceStoredMintQuote(original, in: database) } catch { }
        let stored = try await database.getMintQuote(quoteId: original.id)
        XCTAssertEqual(stored?.usedByOperation, operationID.lowercased())
        XCTAssertEqual(stored?.request, original.request)
    }

    func testCheckedQuoteMetadataWritePreservesCurrentReservation() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let original = onchainQuote()
        try await database.addMintQuote(quote: original)
        let operation = UUID().uuidString.lowercased()
        try await database.reserveMintQuote(quoteId: original.id, operationId: operation)
        let checked = try await database.getMintQuote(quoteId: original.id)!
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })
        let written = try await service.persistCheckedMintQuoteMetadata(
            checked, paymentMethod: .onchain, fallbackAmount: nil
        )
        XCTAssertEqual(written.version, checked.version + 1)
        XCTAssertEqual(written.usedByOperation, operation)
        XCTAssertEqual(written.amountPaid.value, 1_000)
        XCTAssertEqual(written.amountIssued.value, 0)
        XCTAssertEqual(written.amount?.value, 1_000)
    }

    // MARK: Melt preparation hardening

    /// A preparation interrupted before it returned (the app killed between
    /// prepare and confirm, or a lost response) leaves its owner on the quote.
    /// Reviewing hands that reservation to recovery instead of leaving the
    /// proofs stuck, and still reports the failure.
    func testInterruptedReviewPreparationRetainsOwnerForRecovery() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let wallet = try OnchainStatusWallet(database: database)
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let mint = onchainMeltMint(balance: 10_100)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { mint })
        let owner = UUID().uuidString.lowercased()
        try await database.addMeltQuote(quote: onchainMeltQuote(usedByOperation: owner))
        do {
            _ = try await service.reviewMeltPreparation(quoteId: "onchain-melt", mintUrl: mint.url)
            XCTFail("Expected interrupted preparation")
        } catch URLError.networkConnectionLost {}
        XCTAssertTrue(service.abandonedReservationOwners.contains(owner))
    }

    func testUnreservedReviewPreparationFailureIsRethrownWithoutRecovery() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let wallet = try OnchainStatusWallet(database: database)
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let mint = onchainMeltMint(balance: 10_100)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { mint })
        try await database.addMeltQuote(quote: onchainMeltQuote(usedByOperation: nil))
        do {
            _ = try await service.reviewMeltPreparation(quoteId: "onchain-melt", mintUrl: mint.url)
            XCTFail("Expected the preparation failure")
        } catch URLError.networkConnectionLost {}
        XCTAssertTrue(service.abandonedReservationOwners.isEmpty)
    }

    func testUnreadableReservationAfterFailedPreparationIsUnresolved() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let wallet = try OnchainStatusWallet(database: database)
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let mint = onchainMeltMint(balance: 10_100)
        // The quote's owner can't be read, so nothing shows the quote is free.
        let service = LightningService(walletRepository: { repository }, walletDatabase: { nil }, getActiveMint: { mint })
        do {
            _ = try await service.reviewMeltPreparation(quoteId: "onchain-melt", mintUrl: mint.url)
            XCTFail("Expected an unresolved preparation")
        } catch MeltPaymentRecoveryError.unresolved(let quoteID, let mintURL, _) {
            XCTAssertEqual(quoteID, "onchain-melt")
            XCTAssertEqual(mintURL, mint.url)
        }
    }

    func testOnchainMeltQuoteMustMatchTheRequestedPayout() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let wallet = try OnchainStatusWallet(database: database)
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let mint = onchainMeltMint(balance: 10_100)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { mint })
        let address = "tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl"

        let quote = try await service.createOnchainMeltQuote(address: address, amount: 1_000, preferredMintURL: mint.url)
        XCTAssertEqual(quote.amount, 1_000)
        XCTAssertEqual(wallet.selectedMeltFeeIndex, 0)

        for tamper in [
            OnchainStatusWallet.QuoteTamper.request("tb1qattacker00000000000000000000000000000000"),
            .amount(1_001),
            .selectedRequest("tb1qattacker00000000000000000000000000000000"),
        ] {
            wallet.quoteTamper = tamper
            do {
                _ = try await service.createOnchainMeltQuote(address: address, amount: 1_000, preferredMintURL: mint.url)
                XCTFail("Expected a mismatch for \(tamper)")
            } catch {
                XCTAssertEqual(error.userFacingWalletMessage, "The mint quote doesn't match the requested Bitcoin payout.")
            }
        }
    }

    func testOnchainQuoteMatchingIgnoresOnlyBech32Case() {
        let address = "tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl"
        XCTAssertTrue(onchainQuoteMatches(request: address, amount: 1_000, address: address, amount: 1_000))
        XCTAssertTrue(onchainQuoteMatches(request: address.uppercased(), amount: 1_000, address: address, amount: 1_000))
        XCTAssertFalse(onchainQuoteMatches(request: address, amount: 999, address: address, amount: 1_000))
        XCTAssertFalse(onchainQuoteMatches(request: nil, amount: 1_000, address: address, amount: 1_000))
        let legacy = "mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn"
        XCTAssertTrue(onchainQuoteMatches(request: legacy, amount: 1_000, address: legacy, amount: 1_000))
        XCTAssertFalse(onchainQuoteMatches(request: legacy.lowercased(), amount: 1_000, address: legacy, amount: 1_000))
    }

    func testOnlyAPreparationThatChargesOtherFeesThanReviewedIsAChange() {
        let reviewed = MeltPreparationFees(input: 2, swap: 1)
        XCTAssertNil(MeltInputFeeChanged.reviewed(reviewed, actual: MeltPreparationFees(input: 2, swap: 1)))
        XCTAssertEqual(
            MeltInputFeeChanged.reviewed(reviewed, actual: MeltPreparationFees(input: 3, swap: 1)),
            MeltInputFeeChanged(expected: 3, actual: 4)
        )
        // A different split is a different preparation, even at the same total.
        XCTAssertNotNil(MeltInputFeeChanged.reviewed(reviewed, actual: MeltPreparationFees(input: 3, swap: 0)))
        XCTAssertEqual(MeltProofSelection.reviewed(reviewed), .reviewed(MeltPreparationFees(input: 2, swap: 1)))
    }

    func testReviewedPreparationFeesRaiseTheMaximumFee() {
        var quote = MeltQuoteInfo(id: "q", mintUrl: "https://mint.example", amount: 1_000, feeReserve: 500,
                                  paymentMethod: .onchain, state: .unpaid, expiry: nil)
        XCTAssertEqual(quote.maximumFee, 500)
        quote.preparationFees = MeltPreparationFees(input: 3, swap: 2)
        XCTAssertEqual(quote.maximumFee, 505)
        XCTAssertEqual(quote.totalAmount, 1_500)
        quote.preparationFees = MeltPreparationFees(input: .max, swap: 1)
        XCTAssertEqual(quote.maximumFee, .max)
    }

    func testAChangedFeeAsksForTheReviewAgainInPlainWords() {
        XCTAssertEqual(CashuPaymentRail.feeChangedMessage, "The mint's fee changed. Check it and send again.")
    }

    private func onchainMeltMint(balance: UInt64) -> CashuWallet.MintInfo {
        CashuWallet.MintInfo(url: "https://mint.example", name: "Test mint", isActive: true, balance: balance,
                 supportedMeltMethods: [.onchain])
    }

    private func onchainMeltQuote(usedByOperation: String?) -> MeltQuote {
        MeltQuote(id: "onchain-melt", mintUrl: MintUrl(url: "https://mint.example"), amount: Amount(value: 1_000),
                  unit: .sat, request: "tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl", feeReserve: Amount(value: 500),
                  state: .unpaid, expiry: 0, paymentProof: nil, estimatedBlocks: nil, feeIndex: 0,
                  paymentMethod: .onchain, usedByOperation: usedByOperation, version: 0)
    }

    func testEmptyRestoredAccountCannotIssueIfCounterScanFails() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let original = onchainQuote()
        try await database.addMintQuote(quote: original)
        let wallet = try OnchainStatusWallet(database: database)
        wallet.failRestore = true
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { nil })
        do {
            _ = try await service.mintTokens(quoteId: original.id)
            XCTFail("Must scan before allocating outputs")
        } catch { }
        XCTAssertEqual(wallet.restoreCalls, 1)
        XCTAssertEqual(wallet.mintCalls, 0)
        let retained = try await database.getMintQuote(quoteId: original.id)
        XCTAssertEqual(retained?.amountPaid.value, 1_000)
        XCTAssertEqual(retained?.amountIssued.value, 0)
    }

    func testConfirmedOnchainReceiveReachesMintingAndIssuedState() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let original = onchainQuote()
        try await database.addMintQuote(quote: original)
        let wallet = try OnchainStatusWallet(database: database)
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { nil })

        for _ in 0..<3 {
            let checked = try await service.checkMintQuote(quoteId: original.id)
            XCTAssertEqual(checked.state, .paid)
            XCTAssertEqual(checked.mintableAmount, 1_000)
        }
        let received = try await service.mintTokens(quoteId: original.id)
        XCTAssertEqual(received, 1_000)
        XCTAssertEqual(wallet.mintCalls, 1)
        XCTAssertEqual(wallet.restoreCalls, 1)
        let settled = try await service.checkMintQuote(quoteId: original.id)
        XCTAssertEqual(settled.state, .issued)
        XCTAssertEqual(settled.mintableAmount, 0)
    }

    func testOnchainStatusCheckPropagatesFailure() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let original = onchainQuote()
        try await database.addMintQuote(quote: original)
        let wallet = try OnchainStatusWallet(database: database)
        wallet.failStatus = true
        let repository = try OnchainStatusRepository(wallet: wallet, database: database)
        let service = LightningService(walletRepository: { repository }, walletDatabase: { database }, getActiveMint: { nil })
        do {
            _ = try await service.checkMintQuote(quoteId: original.id)
            XCTFail("Status failures must propagate")
        } catch { XCTAssertTrue(error is URLError) }
    }

    private func onchainQuote() -> MintQuote {
        MintQuote(
            id: "onchain-quote", amount: nil, unit: .sat, request: "bc1qexample", state: .paid,
            expiry: 0, mintUrl: MintUrl(url: "https://mint.example"),
            amountIssued: Amount(value: 0), amountPaid: Amount(value: 1_000), updatedAt: 1,
            estimatedBlocks: nil, paymentMethod: .onchain, secretKey: nil,
            usedByOperation: nil, version: 0
        )
    }

    func testOnchainStatusCheckAdoptsCdkStoredQuote() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let address = "bc1qexampledepositaddress"
        try await database.addMintQuote(quote: onchainQuote(request: address, paid: 0, version: 0))
        let beforeCheckRow = try await database.getMintQuote(quoteId: "onchain-quote")
        let beforeCheck = try XCTUnwrap(beforeCheckRow)
        let checked = onchainQuote(request: address, paid: 300_000, version: beforeCheck.version)
        try await database.addMintQuote(quote: checked)
        let returned = try await database.getMintQuote(quoteId: checked.id)!
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })
        let refreshed = try await service.persistCheckedMintQuoteMetadata(
            returned, paymentMethod: .onchain, fallbackAmount: nil
        )
        XCTAssertEqual(refreshed.amountPaid.value, 300_000)
        XCTAssertEqual(refreshed.amountIssued.value, 0)
        XCTAssertEqual(refreshed.amount?.value, 300_000)
        XCTAssertEqual(refreshed.request, address)
        XCTAssertEqual(refreshed.version, returned.version + 1)
        let stored = try await database.getMintQuote(quoteId: checked.id)!
        XCTAssertEqual(stored.version, refreshed.version)
    }

    func testStatusCheckWithoutLocalNormalizationLeavesCdkRowUntouched() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        try await database.addMintQuote(quote: onchainQuote(request: "bc1qexample", paid: 0, version: 0))
        let beforeCheckRow = try await database.getMintQuote(quoteId: "onchain-quote")
        let beforeCheck = try XCTUnwrap(beforeCheckRow)
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })

        let refreshed = try await service.persistCheckedMintQuoteMetadata(
            beforeCheck, paymentMethod: .onchain, fallbackAmount: nil
        )
        XCTAssertNil(refreshed.amount)
        let storedRow = try await database.getMintQuote(quoteId: "onchain-quote")
        let stored = try XCTUnwrap(storedRow)
        XCTAssertEqual(stored.version, beforeCheck.version)
    }

    func testLightningStatusCheckDoesNotRewriteCurrentBolt11Quote() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let checked = MintQuote(
            id: "bolt11-status", amount: Amount(value: 21), unit: .sat, request: "invoice",
            state: .paid, expiry: 1_900_000_000, mintUrl: MintUrl(url: "https://mint.example"),
            amountIssued: Amount(value: 0), amountPaid: Amount(value: 21), updatedAt: 1,
            estimatedBlocks: nil, paymentMethod: .bolt11, secretKey: nil,
            usedByOperation: nil, version: 0
        )
        try await database.addMintQuote(quote: checked)
        try await database.addMintQuote(quote: checked)
        let before = try await database.getMintQuote(quoteId: checked.id)!
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })
        let refreshed = try await service.persistCheckedMintQuoteMetadata(
            before, paymentMethod: .bolt11, fallbackAmount: 21
        )
        let after = try await database.getMintQuote(quoteId: checked.id)!
        XCTAssertEqual(refreshed.version, before.version)
        XCTAssertEqual(after.version, before.version)
        XCTAssertEqual(refreshed.amountPaid.value, 21)
    }

    func testLightningStatusCheckNormalizesBolt12ExpiryOnlyOnce() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        let checked = quote(reservation: nil)
        try await database.addMintQuote(quote: checked)
        try await database.addMintQuote(quote: checked)
        let before = try await database.getMintQuote(quoteId: checked.id)!
        let service = LightningService(walletRepository: { nil }, walletDatabase: { database }, getActiveMint: { nil })
        let refreshed = try await service.persistCheckedMintQuoteMetadata(
            before, paymentMethod: .bolt12, fallbackAmount: nil
        )
        XCTAssertEqual(refreshed.expiry, 253_402_300_799)
        XCTAssertEqual(refreshed.version, before.version + 1)
        let repeated = try await service.persistCheckedMintQuoteMetadata(
            refreshed, paymentMethod: .bolt12, fallbackAmount: nil
        )
        XCTAssertEqual(repeated.version, refreshed.version)
        XCTAssertEqual(repeated.amountPaid, refreshed.amountPaid)
        XCTAssertEqual(repeated.usedByOperation, refreshed.usedByOperation)
    }

    func testNWCRejectsLimitThatWouldOverflowMillisatoshis() throws {
        XCTAssertNil(try NWCManager.paymentLimitMsat(nil))
        XCTAssertEqual(try NWCManager.paymentLimitMsat(100), 100_000)
        XCTAssertThrowsError(try NWCManager.paymentLimitMsat(UInt64.max))
    }

    func testDisablingNWCDuringStartupDiscardsLateFailure() async {
        let settings = SettingsStore(storage: InMemoryStorage())
        settings.nwcEnabled = true
        settings.nwcSelectedMint = "https://mint.example"
        let manager = NWCManager(settingsStore: settings)
        let started = expectation(description: "Wallet lookup started")
        var continuation: CheckedContinuation<Wallet, Error>?
        manager.configure(walletProvider: { _ in
            try await withCheckedThrowingContinuation {
                continuation = $0
                started.fulfill()
            }
        }, seedProvider: { Data(repeating: 1, count: 64) })
        let startup = Task { await manager.start() }
        await fulfillment(of: [started], timeout: 3)
        manager.isEnabled = false
        continuation?.resume(throwing: Failure.offline)
        await startup.value
        await manager.stop()
        XCTAssertFalse(manager.isRunning)
        XCTAssertFalse(manager.isBusy)
        XCTAssertNil(manager.connectionUri)
        XCTAssertNil(manager.errorMessage)
    }

    func testWalletBoundaryCancelsQueuedOldRepositoryWork() async throws {
        let coordinator = WalletOperationCoordinator(watchdogThreshold: 0)
        let entered = expectation(description: "Boundary holds the lane")
        var release: CheckedContinuation<Void, Never>?
        let boundary = Task {
            try await coordinator.perform(kind: .recovery) { lease in
                await withCheckedContinuation {
                    release = $0
                    entered.fulfill()
                }
                await coordinator.cancelPendingOperations(holding: lease)
            }
        }
        await fulfillment(of: [entered], timeout: 3)
        let pending = Task {
            try await coordinator.perform(kind: .send) { _ in XCTFail("Old repository work ran after replacement") }
        }
        let deadline = Date().addingTimeInterval(3)
        while await coordinator.snapshot().waitingCount == 0, Date() < deadline { await Task.yield() }
        let queued = await coordinator.snapshot().waitingCount
        XCTAssertEqual(queued, 1)
        release?.resume()
        try await boundary.value
        do {
            try await pending.value
            XCTFail("Expected cancellation at the wallet boundary")
        } catch { XCTAssertTrue(error is CancellationError) }
        try await coordinator.perform(kind: .balance) { _ in }
    }

    func testSceneForegroundResumeGateIgnoresColdLaunchAndTransientInactiveTransitions() {
        var gate = SceneForegroundResumeGate()

        // Cold launch: inactive -> active must not fire foreground resume.
        XCTAssertFalse(gate.handleTransition(from: .inactive, to: .active))

        // Face ID / Share Sheet / Control Center: active -> inactive -> active.
        XCTAssertFalse(gate.handleTransition(from: .active, to: .inactive))
        XCTAssertFalse(gate.handleTransition(from: .inactive, to: .active))

        // True background -> foreground (standard iOS path passes through .inactive).
        XCTAssertFalse(gate.handleTransition(from: .active, to: .inactive))
        XCTAssertFalse(gate.handleTransition(from: .inactive, to: .background))
        XCTAssertFalse(gate.handleTransition(from: .background, to: .inactive))
        XCTAssertTrue(gate.handleTransition(from: .inactive, to: .active))

        // Subsequent transient inactive transition does not re-trigger resume.
        XCTAssertFalse(gate.handleTransition(from: .active, to: .inactive))
        XCTAssertFalse(gate.handleTransition(from: .inactive, to: .active))

        // Direct background -> active transition also triggers resume once.
        XCTAssertTrue(gate.handleTransition(from: .background, to: .active))
        XCTAssertFalse(gate.handleTransition(from: .inactive, to: .active))
    }

    func testCoordinatorPrioritizesUserInitiatedOverMaintenanceAndSignalsWaiter() async throws {
        let coordinator = WalletOperationCoordinator(watchdogThreshold: 0)
        let holderEntered = expectation(description: "Maintenance holds the lane")
        var releaseHolder: CheckedContinuation<Void, Never>?
        var executionOrder: [String] = []

        let holder = Task {
            try await coordinator.perform(kind: .mintInfo, priority: .maintenance) { _ in
                await withCheckedContinuation {
                    releaseHolder = $0
                    holderEntered.fulfill()
                }
                let waitingUser = await coordinator.hasWaitingUserOperation()
                XCTAssertTrue(waitingUser)
                executionOrder.append("holder")
            }
        }
        await fulfillment(of: [holderEntered], timeout: 3)

        let queuedMaintenance = Task {
            try await coordinator.perform(kind: .mintInfo, priority: .maintenance) { _ in
                executionOrder.append("maintenance")
            }
        }
        let deadline1 = Date().addingTimeInterval(3)
        while await coordinator.snapshot().waitingCount < 1, Date() < deadline1 {
            await Task.yield()
        }

        let queuedUser = Task {
            try await coordinator.perform(kind: .receiveFee, priority: .userInitiated) { _ in
                executionOrder.append("userInitiated")
            }
        }
        let deadline2 = Date().addingTimeInterval(3)
        while await coordinator.snapshot().waitingUserOperationCount < 1, Date() < deadline2 {
            await Task.yield()
        }

        releaseHolder?.resume()
        try await holder.value
        try await queuedUser.value
        try await queuedMaintenance.value

        XCTAssertEqual(executionOrder, ["holder", "userInitiated", "maintenance"])
    }

    private func quote(reservation: String?, issued: UInt64 = 0) -> MintQuote {
        MintQuote(
            id: "quote", amount: nil, unit: .sat, request: "receive-request", state: .paid,
            expiry: 0, mintUrl: MintUrl(url: "https://mint.example"),
            amountIssued: Amount(value: issued), amountPaid: Amount(value: 12), updatedAt: 0,
            estimatedBlocks: nil, paymentMethod: .bolt12, secretKey: nil,
            usedByOperation: reservation, version: 0
        )
    }
    private func onchainQuote(request: String, paid: UInt64, version: UInt32) -> MintQuote {
        MintQuote(
            id: "onchain-quote", amount: nil, unit: .sat, request: request, state: .unpaid,
            expiry: 0, mintUrl: MintUrl(url: "https://mint.example"),
            amountIssued: Amount(value: 0), amountPaid: Amount(value: paid), updatedAt: 0,
            estimatedBlocks: nil, paymentMethod: .onchain, secretKey: nil,
            usedByOperation: nil, version: version
        )
    }
}

/// Emulates CDK's on-chain quotes and persisted status over its real SQLite backend.
private final class OnchainStatusWallet: Wallet, @unchecked Sendable {
    /// How a test mint answers with a quote for something other than the request.
    enum QuoteTamper {
        case request(String)
        case amount(UInt64)
        case selectedRequest(String)
    }

    private let database: WalletSqliteDatabase
    private(set) var mintCalls = 0
    private(set) var restoreCalls = 0
    private(set) var selectedMeltFeeIndex: UInt32?
    var failRestore = false
    var failStatus = false
    var quoteTamper: QuoteTamper?

    init(database: WalletSqliteDatabase) throws {
        self.database = database
        // CDK 0.18's NoHandle initializer still frees handle zero on teardown.
        let native = try Wallet(
            mintUrl: "https://mint.example", unit: .sat, mnemonic: generateMnemonic(),
            store: customWalletStore(db: database), config: WalletConfig(targetProofCount: nil)
        )
        super.init(unsafeFromHandle: native.uniffiCloneHandle())
    }

    required init(unsafeFromHandle handle: UInt64) { fatalError("Test double only") }

    override func quoteOnchainMeltOptions(address: String, amount: Amount, maxFeeAmount: Amount?) async throws -> [MeltQuote] {
        [500, 300].enumerated().map { index, fee in
            var request = address
            var quoted = amount
            switch quoteTamper {
            case .request(let other) where index == 1: request = other
            case .amount(let other): quoted = Amount(value: other)
            default: break
            }
            return meltQuote(index: UInt32(index), request: request, amount: quoted, fee: UInt64(fee))
        }
    }

    override func selectOnchainMeltQuote(quote: MeltQuote) async throws -> MeltQuote {
        selectedMeltFeeIndex = quote.feeIndex
        guard case .selectedRequest(let other) = quoteTamper else { return quote }
        return meltQuote(index: quote.feeIndex ?? 0, request: other, amount: quote.amount, fee: quote.feeReserve.value)
    }

    override func prepareMelt(quoteId: String) async throws -> PreparedMelt {
        throw URLError(.networkConnectionLost)
    }

    private func meltQuote(index: UInt32, request: String, amount: Amount, fee: UInt64) -> MeltQuote {
        MeltQuote(id: "onchain-melt", mintUrl: nil, amount: amount, unit: .sat, request: request,
                  feeReserve: Amount(value: fee), state: .unpaid, expiry: 0, paymentProof: nil,
                  estimatedBlocks: nil, feeIndex: index, paymentMethod: .onchain,
                  usedByOperation: nil, version: 0)
    }

    override func restore() async throws -> Restored {
        restoreCalls += 1
        if failRestore { throw URLError(.notConnectedToInternet) }
        return Restored(spent: Amount(value: 0), unspent: Amount(value: 0), pending: Amount(value: 0))
    }

    override func checkMintQuoteStatus(quoteId: String) async throws -> MintQuote {
        if failStatus { throw URLError(.notConnectedToInternet) }
        let current = try await database.getMintQuote(quoteId: quoteId)!
        let checked = MintQuote(
            id: current.id, amount: current.amount, unit: current.unit, request: current.request,
            state: mintCalls == 0 ? .paid : .issued, expiry: current.expiry, mintUrl: current.mintUrl,
            amountIssued: mintCalls == 0 ? current.amountIssued : current.amountPaid,
            amountPaid: current.amountPaid, updatedAt: current.updatedAt,
            estimatedBlocks: current.estimatedBlocks, paymentMethod: current.paymentMethod,
            secretKey: current.secretKey, usedByOperation: current.usedByOperation, version: current.version
        )
        try await database.addMintQuote(quote: checked)
        return try await database.getMintQuote(quoteId: quoteId)!
    }

    override func mintUnified(
        quoteId: String, amountSplitTarget: SplitTarget, spendingConditions: SpendingConditions?
    ) async throws -> [Proof] {
        mintCalls += 1
        return [Proof(amount: Amount(value: 1_000), secret: "test-secret",
            c: "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
            keysetId: "001234567890abcd", witness: nil, dleq: nil, p2pkE: nil)]
    }
}

private final class OnchainStatusRepository: WalletRepository, @unchecked Sendable {
    private let wallet: Wallet

    init(wallet: Wallet, database: WalletSqliteDatabase) throws {
        self.wallet = wallet
        let native = try WalletRepository(mnemonic: generateMnemonic(), store: customWalletStore(db: database))
        super.init(unsafeFromHandle: native.uniffiCloneHandle())
    }

    required init(unsafeFromHandle handle: UInt64) { fatalError("Test double only") }

    override func getWallet(mintUrl: MintUrl, unit: Cdk.CurrencyUnit) async throws -> Wallet { wallet }
}

private final class ReplacementJournalStorage: SecureStorageProtocol {
    private var values: [String: String] = [:]
    var failWrite = 0
    private var writes = 0
    func saveSecret(_ secret: String, forKey key: String) throws {
        writes += 1
        if writes == failWrite { throw CocoaError(.fileWriteUnknown) }
        values[key] = secret
    }
    func loadSecret(forKey key: String) throws -> String? { values[key] }
    func deleteSecret(forKey key: String) throws { values.removeValue(forKey: key) }
    func hasSecret(forKey key: String) -> Bool { values[key] != nil }
}

/// Fee-aware Max for Lightning and on-chain sends. Mirrors Android's
/// `MeltMaxAmountTest`.
final class SendMaxMeltAmountTests: XCTestCase {
    private static let mintURL = "https://mint.example"

    private func makeQuote(
        id: String,
        amount: UInt64,
        feeReserve: UInt64,
        mintURL: String = SendMaxMeltAmountTests.mintURL,
        state: MeltQuoteState = .unpaid,
        expiry: UInt64? = 2_000
    ) -> MeltQuoteInfo {
        MeltQuoteInfo(
            id: id,
            mintUrl: mintURL,
            amount: amount,
            feeReserve: feeReserve,
            paymentMethod: .bolt11,
            state: state,
            expiry: expiry
        )
    }

    private func largest(
        balance: UInt64,
        reserve: @escaping (UInt64) -> UInt64,
        quotes: inout Int
    ) async throws -> PayableMeltQuote? {
        var count = 0
        let result = try await largestPayableMeltAmount(balance: balance) { amount in
            count += 1
            let fee = reserve(amount)
            let total = amount + fee
            if total > balance {
                return .insufficientBalance(requiredTotal: total)
            }
            return .quote(self.makeQuote(id: "quote-\(count)-\(amount)", amount: amount, feeReserve: fee))
        }
        quotes = count
        return result
    }

    func testFlatReserveSettlesOnTheSecondQuoteAndReturnsWinningQuote() async throws {
        var quotes = 0
        let payable = try await largest(balance: 1_314, reserve: { _ in 13 }, quotes: &quotes)
        let winner = try XCTUnwrap(payable)
        XCTAssertEqual(winner.amount, 1_301)
        XCTAssertEqual(winner.quote.id, "quote-2-1301")
        XCTAssertEqual(winner.quote.amount, 1_301)
        XCTAssertEqual(winner.quote.feeReserve, 13)
        XCTAssertEqual(winner.quote.mintUrl, Self.mintURL)
        XCTAssertEqual(quotes, 2)
    }

    func testPercentageReserveWithFloorFitsTheBalanceAndReturnsWinningQuote() async throws {
        var quotes = 0
        // 1% rounded up, at least 2 sat — a common Lightning backend shape.
        let reserve: (UInt64) -> UInt64 = { max(2, ($0 + 99) / 100) }
        let payable = try await largest(balance: 1_314, reserve: reserve, quotes: &quotes)
        let winner = try XCTUnwrap(payable)
        XCTAssertEqual(winner.amount, 1_300)
        XCTAssertEqual(winner.quote.amount, 1_300)
        XCTAssertEqual(winner.quote.feeReserve, reserve(1_300))
        XCTAssertLessThanOrEqual(1_300 + reserve(1_300), 1_314)
        XCTAssertGreaterThan(1_301 + reserve(1_301), 1_314, "1,300 is the largest amount that fits")
    }

    func testOvershootingQuoteProbeStepsDownAndReturnsWinningQuote() async throws {
        var count = 0
        let payable = try await largestPayableMeltAmount(balance: 500) { amount in
            count += 1
            return .quote(self.makeQuote(id: "quote-\(count)-\(amount)", amount: amount, feeReserve: 2))
        }
        let winner = try XCTUnwrap(payable)
        XCTAssertEqual(winner.amount, 498)
        XCTAssertEqual(winner.quote.id, "quote-2-498")
        XCTAssertEqual(winner.quote.amount, 498)
        XCTAssertEqual(winner.quote.feeReserve, 2)
        XCTAssertEqual(count, 2)
    }

    func testNoReserveKeepsTheWholeBalanceWithOneQuote() async throws {
        var quotes = 0
        let payable = try await largest(balance: 500, reserve: { _ in 0 }, quotes: &quotes)
        let winner = try XCTUnwrap(payable)
        XCTAssertEqual(winner.amount, 500)
        XCTAssertEqual(winner.quote.id, "quote-1-500")
        XCTAssertEqual(quotes, 1)
    }

    func testBalanceBelowTheReserveFloorPaysNothing() async throws {
        var quotes = 0
        let payable = try await largest(balance: 1, reserve: { _ in 2 }, quotes: &quotes)
        XCTAssertNil(payable)
    }

    func testInconclusiveQuotesDoNotReportAnEmptyBalance() async {
        do {
            _ = try await largestPayableMeltAmount(balance: 100, rounds: 1) {
                .insufficientBalance(requiredTotal: $0 + 2)
            }
            XCTFail("Expected an inconclusive calculation error")
        } catch {
            XCTAssertTrue(error.localizedDescription.contains("Try again or enter an amount"))
        }
    }

    func testQuoteFailuresReachTheCaller() async {
        struct MintDown: Error {}
        do {
            _ = try await largestPayableMeltAmount(balance: 100) { _ in throw MintDown() }
            XCTFail("expected the quote error")
        } catch {
            XCTAssertTrue(error is MintDown)
        }
    }

    /// An on-chain melt's review adds the input and swap fees of the proofs
    /// it spends (the melt hardening): Max fits them too, never a shortfall.
    private func largestReviewed(
        balance: UInt64,
        reserve: UInt64,
        fees: MeltPreparationFees,
        coversFees: @escaping (UInt64) -> Bool = { _ in true }
    ) async throws -> (payable: PayableMeltQuote?, quotes: Int, reviews: Int) {
        var quotes = 0
        var reviews = 0
        let payable = try await largestPayableMeltAmount(
            balance: balance,
            rounds: reviewedMeltMaxRounds,
            probe: { amount in
                quotes += 1
                return .quote(self.makeQuote(id: "quote-\(quotes)-\(amount)", amount: amount, feeReserve: reserve))
            },
            review: { quote in
                reviews += 1
                return coversFees(quote.amount) ? .fees(fees) : .unaffordable
            }
        )
        return (payable, quotes, reviews)
    }

    func testReviewedFeesAreTakenOffMax() async throws {
        let fees = MeltPreparationFees(input: 2, swap: 1)
        let result = try await largestReviewed(balance: 1_314, reserve: 13, fees: fees)
        let winner = try XCTUnwrap(result.payable)
        XCTAssertEqual(winner.amount, 1_298)
        XCTAssertEqual(winner.quote.preparationFees, fees)
        XCTAssertEqual(winner.quote.amount + winner.quote.maximumFee, 1_314)
        XCTAssertEqual(result.quotes, 3)
        XCTAssertEqual(result.reviews, 2)
    }

    func testProofsThatCannotCoverTheirFeesStepDownUntilTheyDo() async throws {
        // The wallet refuses to prepare a melt its proofs can't cover with
        // their fees, without saying what they would be.
        let result = try await largestReviewed(
            balance: 1_314, reserve: 13, fees: MeltPreparationFees(input: 3, swap: 0),
            coversFees: { $0 + 13 + 3 <= 1_314 }
        )
        let winner = try XCTUnwrap(result.payable)
        XCTAssertEqual(winner.amount, 1_298)
        XCTAssertLessThanOrEqual(winner.quote.amount + winner.quote.maximumFee, 1_314)
    }

    func testNoReviewedFeesKeepTheReserveOnlyMax() async throws {
        let result = try await largestReviewed(balance: 1_314, reserve: 13, fees: MeltPreparationFees(input: 0, swap: 0))
        XCTAssertEqual(try XCTUnwrap(result.payable).amount, 1_301)
    }

    func testCachedMaxMeltQuoteMatchesOnlyFreshMatchingSelection() {
        let quote = makeQuote(id: "q-498", amount: 498, feeReserve: 2, expiry: 2_000)
        let cached = CachedMaxMeltQuote(
            request: "alice@example.com",
            amount: 498,
            mintURL: "https://mint.example/",
            quote: quote
        )

        XCTAssertTrue(
            cached.matches(
                request: "alice@example.com",
                amount: 498,
                mintURL: "https://mint.example",
                now: Date(timeIntervalSince1970: 1_999)
            )
        )
        XCTAssertFalse(
            cached.matches(
                request: "alice@example.com",
                amount: 498,
                mintURL: "https://mint.example",
                now: Date(timeIntervalSince1970: 2_001)
            ),
            "Expired quote must not be reused"
        )
        XCTAssertFalse(
            cached.matches(
                request: "alice@example.com",
                amount: 490,
                mintURL: "https://mint.example",
                now: Date(timeIntervalSince1970: 1_999)
            ),
            "Edited or fiat-rounded amount must not reuse a quote for a different amount"
        )
        XCTAssertFalse(
            cached.matches(
                request: "alice@example.com",
                amount: 498,
                mintURL: "https://other-mint.example",
                now: Date(timeIntervalSince1970: 1_999)
            ),
            "Switched mint must not reuse the previous mint's quote"
        )
        XCTAssertFalse(
            cached.matches(
                request: "bob@example.com",
                amount: 498,
                mintURL: "https://mint.example",
                now: Date(timeIntervalSince1970: 1_999)
            ),
            "Different recipient must not reuse the previous quote"
        )
        let paidCached = CachedMaxMeltQuote(
            request: "alice@example.com",
            amount: 498,
            mintURL: "https://mint.example",
            quote: makeQuote(id: "q-paid", amount: 498, feeReserve: 2, state: .paid, expiry: 2_000)
        )
        XCTAssertFalse(
            paidCached.matches(
                request: "alice@example.com",
                amount: 498,
                mintURL: "https://mint.example",
                now: Date(timeIntervalSince1970: 1_999)
            ),
            "Only unpaid quotes may be reused"
        )
    }
}
