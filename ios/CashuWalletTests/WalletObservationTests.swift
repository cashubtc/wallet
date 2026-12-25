import Observation
import XCTest
@testable import CashuWallet

/// What a screen reads of the wallet has to tell it when it changes, or the
/// screen goes on showing the old value.
@MainActor
final class WalletObservationTests: XCTestCase {
    private var manager: WalletManager!

    override func setUp() async throws {
        manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
    }

    func testBalancesTellTheirReaders() {
        assertTold(reading: { manager.balances.sat }, when: { manager.balance = 21 }, now: 21)
        assertTold(reading: { manager.balances.byUnit }, when: { manager.balancesByUnit = ["usd": 5] }, now: ["usd": 5])
        assertTold(reading: { manager.balances.hasAny }, when: { manager.balancesByUnit = [:] }, now: false)
    }

    func testMintsTellTheirReaders() {
        let mint = MintInfo(url: "https://mint.example", name: "Example", isActive: true, balance: 0)

        assertTold(reading: { manager.mintList.all }, when: { manager.mintService.mints = [mint] }, now: [mint])
        assertTold(reading: { manager.mintList.active }, when: { manager.mintService.activeMint = mint }, now: mint)
        assertTold(
            reading: { manager.mintList.all.first?.balance },
            when: { _ = manager.mintService.updateMintBalances([mint.url: 8]) },
            now: 8
        )
        assertTold(reading: { manager.isMintKnown(url: mint.url) }, when: { manager.mintService.clearState() }, now: false)
    }

    func testHistoryTellsItsReaders() {
        let service = manager.transactionService
        let token = PendingReceiveToken(
            tokenId: "held", token: "cashuB", amount: 3, unit: "sat", date: .now, mintUrl: "https://mint.example"
        )
        let payment = WalletTransaction(
            id: "payment", amount: 3, type: .incoming, kind: .ecash, date: .now, memo: nil, status: .completed
        )

        assertTold(reading: { manager.history.transactions.map(\.id) }, when: { service.transactions = [payment] }, now: ["payment"])
        assertTold(reading: { manager.history.hasLoaded }, when: { service.publishCatalogTransactions([]) }, now: true)
        assertTold(
            reading: { manager.history.pendingReceiveTokens },
            when: { service.pendingReceiveTokens = [token] },
            now: [token]
        )
        assertTold(reading: { manager.history.hasLoaded }, when: { service.clearState() }, now: false)
    }

    private func assertTold<Value: Equatable>(
        reading value: () -> Value,
        when change: () -> Void,
        now expected: Value,
        line: UInt = #line
    ) {
        let told = expectation(description: "told")
        withObservationTracking { _ = value() } onChange: { told.fulfill() }
        change()
        XCTAssertEqual(XCTWaiter.wait(for: [told], timeout: 0), .completed, line: line)
        XCTAssertEqual(value(), expected, line: line)
    }
}
