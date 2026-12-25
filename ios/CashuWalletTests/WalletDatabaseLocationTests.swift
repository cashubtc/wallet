import XCTest
@testable import CashuWallet

/// Where the wallet database is on disk. An app that looked anywhere else would
/// not find the wallet of an earlier version, so these paths never change.
final class WalletDatabaseLocationTests: XCTestCase {
    private let container = NSHomeDirectory()

    func testTheDatabaseIsWhereEveryVersionLooksForIt() throws {
        XCTAssertEqual(
            try WalletDatabaseLocation.preparedDatabaseURL().path,
            "\(container)/Library/Application Support/cashu-swift/wallet.db"
        )
    }

    /// The replacement journal lists what existed by position, so the order is
    /// part of its format too.
    func testAReplacementCoversTheDatabaseAndTheOneBeforeIt() throws {
        XCTAssertEqual(try WalletDatabaseLocation.boundaryURLs().map(\.path), [
            "\(container)/Library/Application Support/cashu-swift",
            "\(container)/Documents/cashu_wallet.db",
            "\(container)/Documents/cashu_wallet.db-wal",
            "\(container)/Documents/cashu_wallet.db-shm",
            "\(container)/Documents/cashu_wallet.db-journal",
        ])
    }

    func testASeedIsTriedInADirectoryOfItsOwn() throws {
        let first = try WalletDatabaseLocation.temporaryDirectoryURL()
        let second = try WalletDatabaseLocation.temporaryDirectoryURL()

        XCTAssertEqual(first.deletingLastPathComponent().path, "\(container)/Library/Application Support")
        XCTAssertTrue(first.lastPathComponent.hasPrefix("cashu-swift.restore."))
        XCTAssertNotNil(UUID(uuidString: String(first.lastPathComponent.dropFirst("cashu-swift.restore.".count))))
        XCTAssertNotEqual(first, second)
    }

    func testTheFirstVersionsDatabaseMovesWithTheFilesNextToIt() throws {
        let directory = try makeDirectory()
        let legacy = directory.appendingPathComponent("cashu_wallet.db")
        let current = directory.appendingPathComponent("wallet.db")
        try write("first", to: legacy)
        try write("first wal", to: URL(fileURLWithPath: legacy.path + "-wal"))

        try WalletDatabaseLocation.migrateLegacyDatabaseIfNeeded(from: legacy, to: current)

        XCTAssertEqual(try contents(of: directory), ["wallet.db": "first", "wallet.db-wal": "first wal"])
    }

    func testTheFirstVersionsDatabaseNeverReplacesTheWalletInUse() throws {
        let directory = try makeDirectory()
        let legacy = directory.appendingPathComponent("cashu_wallet.db")
        let current = directory.appendingPathComponent("wallet.db")
        try write("first", to: legacy)
        try write("in use", to: current)

        try WalletDatabaseLocation.migrateLegacyDatabaseIfNeeded(from: legacy, to: current)

        XCTAssertEqual(try contents(of: directory), ["cashu_wallet.db": "first", "wallet.db": "in use"])
    }

    func testACorruptDatabaseIsKeptUnderAnotherName() throws {
        let directory = try makeDirectory()
        let database = directory.appendingPathComponent("wallet.db")
        try write("corrupt", to: database)
        try write("corrupt journal", to: URL(fileURLWithPath: database.path + "-journal"))

        try WalletDatabaseLocation.moveCorruptDatabaseAside(database)

        let kept = try contents(of: directory)
        let name = try XCTUnwrap(kept.keys.min())
        XCTAssertEqual(kept, [name: "corrupt", "\(name)-journal": "corrupt journal"])
        XCTAssertTrue(name.hasPrefix("wallet.db.corrupt."))
        XCTAssertNotNil(Int(name.dropFirst("wallet.db.corrupt.".count)))
    }

    private func makeDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        return directory
    }

    private func write(_ text: String, to url: URL) throws {
        try Data(text.utf8).write(to: url)
    }

    private func contents(of directory: URL) throws -> [String: String] {
        let names = try FileManager.default.contentsOfDirectory(atPath: directory.path)
        return try Dictionary(uniqueKeysWithValues: names.map { name in
            (name, try String(contentsOf: directory.appendingPathComponent(name), encoding: .utf8))
        })
    }
}
