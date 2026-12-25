import XCTest
@testable import CashuWallet

/// Where the wallet database is on disk. An app that looked anywhere else would
/// not find the wallet of an earlier version, so these paths never change.
@MainActor
final class WalletDatabaseLocationTests: XCTestCase {
    private let container = NSHomeDirectory()

    func testTheDatabaseIsWhereEveryVersionLooksForIt() throws {
        XCTAssertEqual(
            try WalletManager().walletDatabaseURL().path,
            "\(container)/Library/Application Support/cashu-swift/wallet.db"
        )
    }

    /// The replacement journal lists what existed by position, so the order is
    /// part of its format too.
    func testAReplacementCoversTheDatabaseAndTheOneBeforeIt() throws {
        XCTAssertEqual(try WalletManager().walletDatabaseBoundaryURLs().map(\.path), [
            "\(container)/Library/Application Support/cashu-swift",
            "\(container)/Documents/cashu_wallet.db",
            "\(container)/Documents/cashu_wallet.db-wal",
            "\(container)/Documents/cashu_wallet.db-shm",
            "\(container)/Documents/cashu_wallet.db-journal",
        ])
    }

    func testASeedIsTriedInADirectoryOfItsOwn() throws {
        let first = try WalletManager().temporaryWalletDirectoryURL()
        let second = try WalletManager().temporaryWalletDirectoryURL()

        XCTAssertEqual(first.deletingLastPathComponent().path, "\(container)/Library/Application Support")
        XCTAssertTrue(first.lastPathComponent.hasPrefix("cashu-swift.restore."))
        XCTAssertNotNil(UUID(uuidString: String(first.lastPathComponent.dropFirst("cashu-swift.restore.".count))))
        XCTAssertNotEqual(first, second)
    }
}
