import Cdk
import Combine
import XCTest
@testable import CashuWallet

/// The watch as the wallet runs it: the rules of the watch itself are in
/// `FocusedMintQuoteMonitorTests` (Android parity:
/// `WalletManagerMintQuoteWatchTest.kt`).
@MainActor
final class MintQuoteWatchTests: XCTestCase {
    private var mint: FakeMint!
    private var manager: WalletManager!
    private var receipts: [UInt64] = []
    private var receiptObserver: AnyCancellable?

    override func setUp() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        mint = try FakeMint(database: database)
        manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
        manager.db = database
        manager.walletRepository = try FakeRepository(wallet: mint, database: database)
        manager.isRuntimeReady = true
        receiptObserver = NotificationCenter.default.publisher(for: .cashuTokenReceived)
            .compactMap { $0.userInfo?["amount"] as? UInt64 }
            .sink { [unowned self] in receipts.append($0) }
    }

    override func tearDown() async throws {
        receiptObserver = nil
        manager = nil
        mint = nil
    }

    func testAPaymentIsIssuedAlthoughTheScreenClosedAsItArrived() async throws {
        try await mint.addQuote("quote", paid: 40)
        mint.holdsIssuance = true
        let screen = open("quote")
        await eventually { self.mint.issuances == 1 }

        screen.cancel()
        _ = await screen.value
        mint.release()

        await eventually { self.receipts == [40] }
        let issued = await manager.lightningService.storedMintQuote(quoteId: "quote")
        XCTAssertEqual(issued?.hasSettledPayment, true)
        XCTAssertEqual(mint.issuances, 1)
        await eventually { !self.manager.focusedMintQuoteMonitor.isActive }
    }

    func testTwoScreensAndAPullToRefreshIssueOnePaymentOnce() async throws {
        try await mint.addQuote("quote", paid: 40)
        let screens = [open("quote"), open("quote")]
        await manager.syncPendingMintQuotes(force: true)
        let results = await [screens[0].value, screens[1].value]

        for result in results { XCTAssertEqual(result.last?.quote.hasSettledPayment, true) }
        XCTAssertEqual(mint.issuances, 1)
        XCTAssertEqual(receipts, [40])
    }

    /// An invoice that is up for minutes must not keep the wallet's other
    /// payments waiting.
    func testASweepGoesOnForTheQuotesThatAreNotOnScreen() async throws {
        try await mint.addQuote("on-screen", paid: 0)
        try await mint.addQuote("other", paid: 2)
        let screen = open("on-screen")
        await eventually { self.manager.walletStore.loadMintQuoteSchedules()["on-screen"] != nil }
        let checkedByItsScreen = manager.walletStore.loadMintQuoteSchedules()["on-screen"]

        // A pass gives way to whatever the wallet is doing, so like the
        // foreground poll this comes back for another.
        let deadline = Date().addingTimeInterval(5)
        while receipts.isEmpty, Date() < deadline {
            await manager.syncPendingMintQuotes(force: false)
            await Task.yield()
        }

        XCTAssertEqual(receipts, [2])
        XCTAssertEqual(manager.walletStore.loadMintQuoteSchedules()["on-screen"], checkedByItsScreen)
        XCTAssertTrue(manager.focusedMintQuoteMonitor.isActive)
        screen.cancel()
    }

    func testAPaymentThatCannotBeIssuedYetKeepsItsScreenAndSaysSo() async throws {
        try await mint.addQuote("quote", paid: 40)
        mint.failsIssuance = true
        var updates: [WatchedMintQuote] = []
        let screen = Task {
            for await update in manager.watchMintQuote(quoteID: "quote", confirmationOwner: .inFlow) {
                updates.append(update)
            }
        }
        await eventually { updates.last?.retryStatus.state == .retryScheduled }
        XCTAssertEqual(updates.last?.isPaid, true)
        XCTAssertEqual(updates.last?.isIssuing, false)

        // The Retry Now button.
        mint.failsIssuance = false
        await manager.refreshPendingMintQuote(quoteId: "quote", confirmationOwner: .inFlow, force: true)
        await screen.value
        XCTAssertEqual(updates.last?.quote.hasSettledPayment, true)
        XCTAssertEqual(receipts, [40])
    }

    /// The wallet pays a top-up itself, so nobody sent the user anything.
    func testAWatchedTopUpIsIssuedWithoutAReceipt() async throws {
        try await mint.addQuote("quote", paid: 40)
        let result = await open("quote", confirmationOwner: nil).value

        XCTAssertEqual(result.last?.quote.hasSettledPayment, true)
        XCTAssertTrue(receipts.isEmpty)
    }

    /// A move from Savings is the user's own money arriving, on its screen
    /// or in a sweep.
    func testAMoveFromSavingsIsIssuedWithoutAReceipt() async throws {
        try await mint.addQuote("watched", paid: 40)
        try await mint.addQuote("swept", paid: 40)
        manager.walletStore.saveSavingsMoves(["watched", "swept"].map { quoteID in
            SavingsMoveRecord(
                id: "move-\(quoteID)", direction: .toSpending, mintURL: "https://mint.example",
                quoteID: quoteID, address: "tb1qdeposit", amount: 40, createdAt: Date(), state: .committed
            )
        })

        let result = await open("watched", confirmationOwner: .inFlow).value
        XCTAssertEqual(result.last?.quote.hasSettledPayment, true)
        await manager.syncPendingMintQuotes(force: true)

        XCTAssertEqual(mint.issuances, 2)
        XCTAssertTrue(receipts.isEmpty)
    }

    private func open(
        _ quoteID: String, confirmationOwner: ReceiveConfirmationOwner? = .inFlow
    ) -> Task<[WatchedMintQuote], Never> {
        Task {
            var updates: [WatchedMintQuote] = []
            for await update in manager.watchMintQuote(quoteID: quoteID, confirmationOwner: confirmationOwner) {
                updates.append(update)
            }
            return updates
        }
    }

    private func eventually(
        _ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line
    ) async {
        let deadline = Date().addingTimeInterval(5)
        while !condition(), Date() < deadline { try? await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition(), file: file, line: line)
    }
}

/// A mint whose quotes live in the wallet's own database.
@MainActor
private final class FakeMint: Wallet, @unchecked Sendable {
    private static let mintURL = "https://mint.example"
    private let database: WalletSqliteDatabase
    private(set) var issuances = 0
    var failsIssuance = false
    var holdsIssuance = false
    private var held: CheckedContinuation<Void, Never>?

    init(database: WalletSqliteDatabase) throws {
        self.database = database
        // CDK 0.18's NoHandle initializer still frees handle zero on teardown.
        let native = try Wallet(
            mintUrl: Self.mintURL, unit: .sat, mnemonic: generateMnemonic(),
            store: customWalletStore(db: database), config: WalletConfig(targetProofCount: nil)
        )
        super.init(unsafeFromHandle: native.uniffiCloneHandle())
    }

    required nonisolated init(unsafeFromHandle handle: UInt64) { fatalError("Test double only") }

    func addQuote(_ id: String, paid: UInt64) async throws {
        try await save(id: id, paid: paid, issued: 0)
    }

    func release() {
        holdsIssuance = false
        held?.resume()
        held = nil
    }

    override func subscribe(params: SubscribeParams) async throws -> ActiveSubscription {
        throw URLError(.notConnectedToInternet)
    }

    override func restore() async throws -> Restored {
        Restored(spent: Amount(value: 0), unspent: Amount(value: 0), pending: Amount(value: 0))
    }

    override func checkMintQuote(quoteId: String) async throws -> MintQuote {
        try await database.getMintQuote(quoteId: quoteId)!
    }

    override func mintUnified(
        quoteId: String, amountSplitTarget: SplitTarget, spendingConditions: SpendingConditions?
    ) async throws -> [Proof] {
        issuances += 1
        if holdsIssuance { await withCheckedContinuation { held = $0 } }
        if failsIssuance { throw URLError(.timedOut) }
        let quote = try await database.getMintQuote(quoteId: quoteId)!
        try await save(id: quoteId, paid: quote.amountPaid.value, issued: quote.amountPaid.value)
        return [Proof(amount: quote.amountPaid, secret: "test-secret",
            c: "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
            keysetId: "001234567890abcd", witness: nil, dleq: nil, p2pkE: nil)]
    }

    private func save(id: String, paid: UInt64, issued: UInt64) async throws {
        let version = try await database.getMintQuote(quoteId: id)?.version ?? 0
        try await database.addMintQuote(quote: MintQuote(
            id: id, amount: Amount(value: 40), unit: .sat, request: "lnbc1\(id)",
            state: issued > 0 ? .issued : paid > 0 ? .paid : .unpaid,
            expiry: 1_900_000_000, mintUrl: MintUrl(url: Self.mintURL),
            amountIssued: Amount(value: issued), amountPaid: Amount(value: paid), updatedAt: 1,
            estimatedBlocks: nil, paymentMethod: .bolt11, secretKey: nil,
            usedByOperation: nil, version: version
        ))
    }
}

private final class FakeRepository: WalletRepository, @unchecked Sendable {
    private let wallet: Wallet

    init(wallet: Wallet, database: WalletSqliteDatabase) throws {
        self.wallet = wallet
        let native = try WalletRepository(mnemonic: generateMnemonic(), store: customWalletStore(db: database))
        super.init(unsafeFromHandle: native.uniffiCloneHandle())
    }

    required init(unsafeFromHandle handle: UInt64) { fatalError("Test double only") }

    override func getWallet(mintUrl: MintUrl, unit: Cdk.CurrencyUnit) async throws -> Wallet { wallet }
}
