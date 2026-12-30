import XCTest
@testable import CashuWallet

/// The mints a move sees, without a wallet or a network.
@MainActor
private final class FakeMoveMints: SavingsMoveMints {
    var mints: [MintInfo]
    var activeMintURL: String?
    var networks: [String: OnchainNetwork] = [:]
    var depositAddress = SavingsMoveTests.depositAddress
    private(set) var depositQuotesCreated = 0
    private(set) var meltRequests: [RailQuoteRequest] = []
    private(set) var paidQuotes: [RailQuote] = []
    /// The store as the melt was paid: the record must already be there.
    var onPay: (() -> Void)?
    var payResult: RailPaymentResult?
    var maxResult: RailMaxResult = .unavailable

    init(mints: [MintInfo], activeMintURL: String? = nil) {
        self.mints = mints
        self.activeMintURL = activeMintURL
    }

    func network(ofMint url: String) -> OnchainNetwork? { networks[url] }

    func createDepositQuote(
        mintURL: String,
        onCreated: @escaping (String, String) -> Void
    ) async throws -> (quoteID: String, address: String) {
        depositQuotesCreated += 1
        let id = "deposit-\(depositQuotesCreated)"
        onCreated(id, depositAddress)
        return (id, depositAddress)
    }

    func quoteMelt(_ request: RailQuoteRequest) async -> RailQuoteResult {
        meltRequests.append(request)
        let mintURL = request.options.mintURL ?? mints.first?.url ?? ""
        let melt = MeltQuoteInfo(
            id: "melt-\(meltRequests.count)", mintUrl: mintURL, amount: request.amountSat,
            feeReserve: 300, paymentMethod: .onchain, state: .unpaid, expiry: nil, estimatedBlocks: 6
        )
        return .quoted(RailQuote(
            railID: .cashu, privacy: .private, request: request,
            amountSat: request.amountSat, feeSat: 300, feeKind: .upTo, payload: .ecashMelt(melt)
        ))
    }

    func maxMelt(_ request: RailQuoteRequest) async -> RailMaxResult { maxResult }

    func payMelt(_ quote: RailQuote) async throws -> RailPaymentResult {
        paidQuotes.append(quote)
        onPay?()
        if let payResult { return payResult }
        guard case .ecashMelt(let melt) = quote.payload else { fatalError("not a melt") }
        let receipt = RailPaymentReceipt(
            railID: .cashu, reference: nil, amountSat: melt.amount, feeSat: 300, explorerURL: nil,
            payload: .ecashMelt(MeltPaymentResult(preimage: nil, amount: melt.amount, feePaid: 300, mintUrl: melt.mintUrl, settlement: .pending)),
            meltQuoteID: melt.id
        )
        return .pending(RailPendingPayment(kind: .processing, railID: .cashu, reference: nil, receipt: receipt))
    }
}

@MainActor
final class SavingsMoveTests: XCTestCase {
    static let depositAddress = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
    static let savingsAddress = "tb1qkyzz3792u7a8daa6lrfaggthpmyezxdwglfscy"
    private let mintURL = "https://mint.example.com"
    private let otherMintURL = "https://other.example.com"
    private let sentTxid = FakeOnchainWalletService.sentTxid

    private var storage: InMemoryStorage!
    private var store: WalletStore!
    private var onchainService: FakeOnchainWalletService!
    private var rail: OnchainPaymentRail!
    private var mints: FakeMoveMints!
    private var center: NotificationCenter!

    override func setUp() async throws {
        storage = InMemoryStorage()
        store = WalletStore(storage: storage)
        onchainService = FakeOnchainWalletService(
            snapshot: Self.snapshot(spendable: 500_000),
            nextAddress: Self.savingsAddress
        )
        center = NotificationCenter()
        rail = OnchainPaymentRail(
            service: onchainService,
            settings: OnchainRailSettings(storage: InMemoryStorage()),
            notificationCenter: center,
            mnemonicProvider: { "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" }
        )
        rail.apply(.init(network: .signet, reason: .userEnabled))
        await rail.waitForActivation()
        mints = FakeMoveMints(mints: [Self.mint(mintURL, balance: 50_000)], activeMintURL: mintURL)
    }

    private func makeService() -> SavingsMoveService {
        SavingsMoveService(store: store, onchain: rail, mints: mints, now: { Date(timeIntervalSince1970: 1_800_000_000) })
    }

    static func mint(
        _ url: String,
        name: String = "Test Mint",
        balance: UInt64 = 0,
        mints: Bool = true,
        melts: Bool = true,
        limits: OnchainSatLimits? = nil
    ) -> MintInfo {
        var mint = MintInfo(url: url, name: name, isActive: true, balance: balance)
        mint.supportedMintMethods = mints ? [.bolt11, .onchain] : [.bolt11]
        mint.supportedMeltMethods = melts ? [.bolt11, .onchain] : [.bolt11]
        mint.onchainSat = limits
        return mint
    }

    static func snapshot(spendable: UInt64, transactions: [OnchainTransaction] = [], tip: UInt32 = 100) -> OnchainWalletSnapshot {
        OnchainWalletSnapshot(
            balance: OnchainBalance(confirmed: spendable, trustedPending: 0, untrustedPending: 0, immature: 0, total: spendable),
            transactions: transactions,
            tipHeight: tip
        )
    }

    private func outgoing(_ txid: String, to address: String, amount: UInt64, fee: UInt64 = 846, height: UInt32? = nil) -> OnchainTransaction {
        OnchainTransaction(
            txid: txid, sent: amount + fee + 10_000, received: 10_000, fee: fee, vsize: 141,
            confirmationHeight: height, confirmationTime: nil, lastSeen: Date(timeIntervalSince1970: 1_800_000_100),
            recipientAddress: address, ownAddress: nil, signalsRBF: true
        )
    }

    private func incoming(_ txid: String, to address: String, amount: UInt64, height: UInt32? = nil) -> OnchainTransaction {
        OnchainTransaction(
            txid: txid, sent: 0, received: amount, fee: nil, vsize: 141,
            confirmationHeight: height, confirmationTime: nil, lastSeen: Date(timeIntervalSince1970: 1_800_000_200),
            recipientAddress: nil, ownAddress: address, signalsRBF: false
        )
    }

    private func onchainRows(_ transactions: [OnchainTransaction], tip: UInt32 = 100) -> [WalletTransaction] {
        OnchainActivityProjection.walletTransactions(
            from: Self.snapshot(spendable: 0, transactions: transactions, tip: tip), network: .signet
        )
    }

    private func deposit(quoteID: String, amount: UInt64, status: WalletTransaction.TransactionStatus, address: String = depositAddress) -> WalletTransaction {
        var row = WalletTransaction(
            id: "cdk-\(quoteID)-\(status)", amount: amount, type: .incoming, kind: .onchain,
            date: Date(timeIntervalSince1970: 1_800_000_300), memo: nil, status: status,
            mintUrl: mintURL, invoice: address
        )
        row.quoteId = quoteID
        return row
    }

    private func melt(quoteID: String, amount: UInt64, fee: UInt64 = 250, status: WalletTransaction.TransactionStatus, address: String = savingsAddress) -> WalletTransaction {
        var row = WalletTransaction(
            id: "cdk-\(quoteID)", amount: amount, type: .outgoing, kind: .onchain,
            date: Date(timeIntervalSince1970: 1_800_000_300), memo: nil, status: status,
            mintUrl: mintURL, invoice: address
        )
        row.quoteId = quoteID
        row.fee = fee
        return row
    }

    // MARK: - Who can take part

    func testMoveGroupNeedsAMintThatCanMintOrMeltOnchain() {
        mints.mints = [Self.mint(mintURL, mints: false, melts: false)]
        let service = makeService()
        XCTAssertTrue(service.offeredDirections.isEmpty, "no on-chain mint: no Move group")

        mints.mints = [Self.mint(mintURL, mints: true, melts: false)]
        XCTAssertEqual(service.offeredDirections, [.toSpending])
        mints.mints = [Self.mint(mintURL, mints: false, melts: true)]
        XCTAssertEqual(service.offeredDirections, [.toSavings])
        mints.mints = [Self.mint(mintURL)]
        XCTAssertEqual(service.offeredDirections, [.toSpending, .toSavings])

        mints.networks[mintURL] = .bitcoin
        XCTAssertTrue(service.offeredDirections.isEmpty, "a mint on another network can't take part")
        mints.networks[mintURL] = .signet
        XCTAssertEqual(service.offeredDirections, [.toSpending, .toSavings])
    }

    func testMoveGroupIsHiddenWhileSavingsIsOff() async {
        let service = makeService()
        rail.apply(nil)
        await rail.waitForActivation()
        XCTAssertTrue(service.offeredDirections.isEmpty)
    }

    func testARowWithAnEmptySourceIsDisabled() async {
        mints.mints = [Self.mint(mintURL, balance: 0)]
        let service = makeService()
        XCTAssertTrue(service.hasSourceFunds(.toSpending), "Savings holds 500,000")
        XCTAssertFalse(service.hasSourceFunds(.toSavings), "the mint holds nothing")

        await onchainService.configure(snapshot: Self.snapshot(spendable: 0))
        await rail.syncNow()
        mints.mints = [Self.mint(mintURL, balance: 1_000)]
        XCTAssertFalse(service.hasSourceFunds(.toSpending))
        XCTAssertTrue(service.hasSourceFunds(.toSavings))
    }

    func testDefaultMintIsTheActiveOneElseTheFullestForPayouts() {
        mints.mints = [Self.mint(otherMintURL, balance: 9_000), Self.mint(mintURL, balance: 0)]
        mints.activeMintURL = mintURL
        let service = makeService()
        XCTAssertEqual(service.defaultMint(for: .toSpending)?.url, mintURL)
        XCTAssertEqual(service.defaultMint(for: .toSavings)?.url, otherMintURL, "an empty active mint can't pay out")
    }

    // MARK: - Savings → Spending

    func testMoveToSpendingPaysTheMintsDepositAddressOnce() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSpending, amountSat: 100_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())

        XCTAssertEqual(mints.depositQuotesCreated, 1)
        XCTAssertEqual(plan.address, Self.depositAddress)
        XCTAssertEqual(plan.quote?.amountSat, 100_000)
        XCTAssertEqual(plan.quote?.feeSat, 846, "Normal: 6 sat/vB")
        let draft = try XCTUnwrap(store.loadSavingsMoves().first)
        XCTAssertEqual(draft.state, .draft, "the deposit quote is claimed before any money moves")
        XCTAssertEqual(draft.quoteID, "deposit-1")

        let outcome = await service.move(plan)
        XCTAssertEqual(outcome, .moving(recordID: draft.id))
        let sent = await onchainService.sentDrafts
        XCTAssertEqual(sent.map(\.address), [Self.depositAddress])
        XCTAssertEqual(sent.map(\.amount), [100_000])
        let committed = try XCTUnwrap(store.loadSavingsMoves().first)
        XCTAssertEqual(committed.state, .committed)
        XCTAssertEqual(committed.txid, sentTxid, "the Savings transaction is linked to the quote")
        XCTAssertEqual(committed.amount, 100_000)

        // A second tap, or the same review after a relaunch, sends nothing.
        let again = await makeService().move(plan)
        XCTAssertEqual(again, .moving(recordID: draft.id))
        let sentAfter = await onchainService.sentDrafts
        XCTAssertEqual(sentAfter.count, 1, "never sent twice")
    }

    func testMoveToSpendingWithMaxDrainsToTheDepositAddress() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSpending, amountSat: 0, sendMax: true, mintURL: mintURL, options: RailQuoteOptions())
        XCTAssertEqual(plan.quote?.amountSat, 500_000 - 846)
        _ = await service.move(plan)
        let sent = await onchainService.sentDrafts
        XCTAssertEqual(sent.first?.sendMax, true)
    }

    func testARejectedMoveSendsNothingAndReusesItsDepositQuote() async throws {
        let service = makeService()
        await onchainService.configureOutcomes(sendFailure: .broadcastRejected)
        let plan = try await service.plan(.toSpending, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        let outcome = await service.move(plan)
        guard case .failed(let failure) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertTrue(failure.requiresFreshQuote)
        XCTAssertEqual(store.loadSavingsMoves().first?.state, .draft, "nothing was sent: back to a draft")
        XCTAssertNil(store.loadSavingsMoves().first?.txid)

        _ = try await service.plan(.toSpending, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        XCTAssertEqual(mints.depositQuotesCreated, 1, "the draft's quote is used again, not a new address")
    }

    func testAnUnansweredBroadcastIsCheckedNotSentAgain() async throws {
        let service = makeService()
        await onchainService.configureOutcomes(sendFailure: .possiblySent(txid: sentTxid))
        let plan = try await service.plan(.toSpending, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        let outcome = await service.move(plan)
        let recordID = try XCTUnwrap(plan.recordID)
        XCTAssertEqual(outcome, .checking(recordID: recordID, txid: sentTxid))
        XCTAssertEqual(store.loadSavingsMoves().first?.txid, sentTxid)
        XCTAssertEqual(store.loadSavingsMoves().first?.state, .committed)

        let checked = await service.checkAgain(recordID: recordID)
        XCTAssertEqual(checked, .moving(recordID: recordID))
        let confirmCalls = await onchainService.confirmCalls
        XCTAssertEqual(confirmCalls, [sentTxid], "the same signed transaction, by id")
        let sent = await onchainService.sentDrafts
        XCTAssertEqual(sent.count, 1)
    }

    /// Cut off between committing the move and saving its transaction id:
    /// the wallet keeps every signed payment before it broadcasts, so after
    /// a relaunch the record is linked to it, and nothing is sent again.
    func testARelaunchLinksAMoveCutOffBeforeItsTxidWasSaved() async throws {
        let record = SavingsMoveRecord(
            id: "move-1", direction: .toSpending, mintURL: mintURL, quoteID: "deposit-1",
            address: Self.depositAddress, amount: 30_000, createdAt: Date(timeIntervalSince1970: 1_800_000_000),
            state: .committed, txid: nil
        )
        store.saveSavingsMoves([record])
        await onchainService.configure(snapshot: Self.snapshot(
            spendable: 400_000,
            transactions: [outgoing(sentTxid, to: Self.depositAddress, amount: 30_000)]
        ))
        await rail.syncNow()

        let service = makeService()
        service.reconcile()
        XCTAssertEqual(service.records.first?.txid, sentTxid)
        XCTAssertEqual(store.loadSavingsMoves().first?.txid, sentTxid, "the link is saved")
        let sent = await onchainService.sentDrafts
        XCTAssertTrue(sent.isEmpty)
    }

    func testMoveToSpendingIsOneHistoryRowPendingUntilTheEcashIsIssued() {
        let record = SavingsMoveRecord(
            id: "m1", direction: .toSpending, mintURL: mintURL, quoteID: "q1",
            address: Self.depositAddress, amount: 100_000, createdAt: Date(timeIntervalSince1970: 1_800_000_000),
            state: .committed, txid: sentTxid
        )
        let onchain = onchainRows([outgoing(sentTxid, to: Self.depositAddress, amount: 100_000, height: 99)])
        let other = WalletTransaction(
            id: "ecash-1", amount: 5, type: .incoming, kind: .ecash,
            date: Date(timeIntervalSince1970: 1_700_000_000), memo: nil, status: .completed
        )

        // The mint has seen it, not issued yet.
        var rows = SavingsMoveProjection.project(
            cashu: [deposit(quoteID: "q1", amount: 100_000, status: .pending), other],
            onchain: onchain, records: [record], network: .signet, mintConfirmations: { _ in 3 }
        )
        XCTAssertEqual(rows.map(\.id), ["move-m1", "ecash-1"], "one row for the move, nothing else hidden")
        var move = rows[0]
        XCTAssertEqual(move.displayTitle, "Moved to Spending")
        XCTAssertEqual(move.status, .pending)
        XCTAssertEqual(move.onchainRowNote, "Pending")
        XCTAssertTrue(move.isOwnTransfer)
        XCTAssertEqual(move.amount, 100_000)
        XCTAssertEqual(move.fee, 846)
        XCTAssertEqual(move.savingsMove?.txid, sentTxid)
        XCTAssertEqual(move.savingsMove?.confirmations, 2)
        XCTAssertEqual(
            SavingsMoveReceiptRows.statusText(details: move.savingsMove!, status: move.status),
            "Pending, 2 of 3 confirmations"
        )

        // Issued: done.
        rows = SavingsMoveProjection.project(
            cashu: [deposit(quoteID: "q1", amount: 99_900, status: .completed), other],
            onchain: onchain, records: [record], network: .signet
        )
        move = rows[0]
        XCTAssertEqual(move.status, .completed)
        XCTAssertNil(move.onchainRowNote)
        XCTAssertEqual(move.savingsMove?.mintFee, 100, "the mint issued less than arrived")
        let labels = SavingsMoveReceiptRows.rows(
            details: move.savingsMove!, amount: move.amount, status: move.status,
            date: move.date, mintName: "Test Mint", useBitcoinSymbol: false
        ).map(\.label)
        XCTAssertEqual(labels, ["Amount", "From", "To", "Network fee", "Mint fee", "Status", "Date", "Transaction ID"])
    }

    func testADraftHidesOnlyItsUnfundedAddress() {
        let record = SavingsMoveRecord(
            id: "d1", direction: .toSpending, mintURL: mintURL, quoteID: "q-draft",
            address: Self.depositAddress, createdAt: Date(), state: .draft
        )
        var unfunded = deposit(quoteID: "q-draft", amount: 0, status: .pending)
        unfunded.isUnfundedAddress = true
        XCTAssertTrue(SavingsMoveProjection.project(
            cashu: [unfunded], onchain: [], records: [record], network: .signet
        ).isEmpty, "a review's address never lists")

        let paidAnyway = deposit(quoteID: "q-draft", amount: 7_000, status: .completed)
        XCTAssertEqual(SavingsMoveProjection.project(
            cashu: [paidAnyway], onchain: [], records: [record], network: .signet
        ).map(\.displayTitle), ["Bitcoin received"], "money that reaches it anyway keeps its row")
    }

    // MARK: - Spending → Savings

    func testMoveToSavingsMeltsToSavingsOwnAddress() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSavings, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        XCTAssertEqual(plan.address, Self.savingsAddress, "Savings' next unused address")
        XCTAssertEqual(mints.meltRequests.first?.destination.target, Self.savingsAddress)
        XCTAssertEqual(mints.meltRequests.first?.options.mintURL, mintURL)
        XCTAssertEqual(plan.quote?.feeKind, .upTo)

        var recordAtPay: SavingsMoveRecord?
        mints.onPay = { recordAtPay = self.store.loadSavingsMoves().first }
        let outcome = await service.move(plan)
        let record = try XCTUnwrap(store.loadSavingsMoves().first)
        XCTAssertEqual(outcome, .moving(recordID: record.id))
        XCTAssertEqual(recordAtPay?.state, .committed, "the link is saved before the mint is paid")
        XCTAssertEqual(record.quoteID, "melt-1")
        XCTAssertEqual(record.address, Self.savingsAddress)
        XCTAssertEqual(record.amount, 20_000)

        let again = await makeService().move(plan)
        XCTAssertEqual(again, .moving(recordID: record.id))
        XCTAssertEqual(mints.paidQuotes.count, 1, "never paid twice")
    }

    func testMoveToSavingsFollowsAReQuotedMelt() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSavings, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        let fresh = MeltQuoteInfo(id: "melt-fresh", mintUrl: mintURL, amount: 20_000, feeReserve: 300, paymentMethod: .onchain, state: .pending, expiry: nil)
        mints.payResult = .settled(RailPaymentReceipt(
            railID: .cashu, reference: nil, amountSat: 20_000, feeSat: 280, explorerURL: nil,
            payload: .ecashMelt(MeltPaymentResult(preimage: nil, amount: 20_000, feePaid: 280, mintUrl: fresh.mintUrl)),
            meltQuoteID: fresh.id
        ))
        _ = await service.move(plan)
        XCTAssertEqual(store.loadSavingsMoves().first?.quoteID, "melt-fresh")
    }

    func testAMeltThatSentNothingLeavesNoMove() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSavings, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        let error = WalletError.networkError(CashuPaymentRail.priceChangedMessage)
        mints.payResult = .failed(RailPaymentFailure(error: error, message: CashuPaymentRail.priceChangedMessage, severity: .caution, requiresFreshQuote: true))
        let outcome = await service.move(plan)
        XCTAssertEqual(outcome, .failed(SavingsMoveFailure(message: CashuPaymentRail.priceChangedMessage, severity: .caution, requiresFreshQuote: true)))
        XCTAssertTrue(store.loadSavingsMoves().isEmpty)

        mints.payResult = .failed(RailPaymentFailure(error: error, message: "Waiting for the mint.", awaitsConfirmation: true))
        _ = await service.move(plan)
        XCTAssertEqual(store.loadSavingsMoves().first?.state, .committed, "an unknown outcome keeps the record")
    }

    func testMoveToSavingsIsDoneAtTheFirstConfirmation() {
        let record = SavingsMoveRecord(
            id: "s1", direction: .toSavings, mintURL: mintURL, quoteID: "melt-1",
            address: Self.savingsAddress, amount: 20_000, createdAt: Date(timeIntervalSince1970: 1_800_000_000),
            state: .committed
        )
        let meltRow = melt(quoteID: "melt-1", amount: 20_000, status: .completed)

        var rows = SavingsMoveProjection.project(cashu: [meltRow], onchain: [], records: [record], network: .signet)
        XCTAssertEqual(rows.map(\.id), ["move-s1"])
        XCTAssertEqual(rows[0].displayTitle, "Moved to Savings")
        XCTAssertEqual(rows[0].status, .pending, "paid by the mint, not seen in Savings yet")
        XCTAssertEqual(rows[0].fee, 250)
        XCTAssertEqual(
            SavingsMoveReceiptRows.statusText(details: rows[0].savingsMove!, status: rows[0].status),
            "Pending, the mint is paying it out"
        )

        rows = SavingsMoveProjection.project(
            cashu: [meltRow], onchain: onchainRows([incoming("cd", to: Self.savingsAddress, amount: 20_000)]),
            records: [record], network: .signet
        )
        XCTAssertEqual(rows.map(\.id), ["move-s1"], "the receive is folded in")
        XCTAssertEqual(rows[0].status, .pending)

        let txid = String(repeating: "cd", count: 32)
        rows = SavingsMoveProjection.project(
            cashu: [meltRow], onchain: onchainRows([incoming(txid, to: Self.savingsAddress, amount: 20_000, height: 100)]),
            records: [record], network: .signet
        )
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows[0].status, .completed)
        XCTAssertEqual(rows[0].savingsMove?.txid, txid)
        XCTAssertNotNil(rows[0].savingsMove?.explorerURL)

        let failed = SavingsMoveProjection.project(
            cashu: [melt(quoteID: "melt-1", amount: 20_000, status: .failed)], onchain: [],
            records: [record], network: .signet
        )
        XCTAssertEqual(failed.first?.displayTitle, "Move failed")
    }

    func testReconcileLinksAPayoutArrivingAtSavings() async throws {
        let record = SavingsMoveRecord(
            id: "s1", direction: .toSavings, mintURL: mintURL, quoteID: "melt-1",
            address: Self.savingsAddress, amount: 20_000, createdAt: Date(), state: .committed
        )
        store.saveSavingsMoves([record])
        let txid = String(repeating: "ef", count: 32)
        await onchainService.configure(snapshot: Self.snapshot(
            spendable: 500_000,
            transactions: [
                incoming("other", to: Self.savingsAddress, amount: 999),
                incoming(txid, to: Self.savingsAddress, amount: 20_000),
            ]
        ))
        await rail.syncNow()
        let service = makeService()
        service.reconcile()
        XCTAssertEqual(service.records.first?.txid, txid, "the receive with the move's amount")
    }

    func testAMovesPayoutArrivingAtSavingsIsNoPaymentReceived() async throws {
        let service = makeService()
        let plan = try await service.plan(.toSavings, amountSat: 20_000, sendMax: false, mintURL: mintURL, options: RailQuoteOptions())
        guard case .moving = await service.move(plan) else { return XCTFail("expected the move to start") }
        var received: [UInt64] = []
        let observer = center.addObserver(forName: .cashuTokenReceived, object: nil, queue: nil) { note in
            if let amount = note.userInfo?["amount"] as? UInt64 { received.append(amount) }
        }
        defer { center.removeObserver(observer) }

        let payout = String(repeating: "ef", count: 32)
        let gift = String(repeating: "fe", count: 32)
        await onchainService.configure(
            snapshot: Self.snapshot(
                spendable: 500_000,
                transactions: [
                    incoming(payout, to: Self.savingsAddress, amount: 20_000),
                    incoming(gift, to: Self.savingsAddress, amount: 5_000),
                ]
            ),
            events: [
                .received(txid: payout, amount: 20_000, confirmed: false),
                .received(txid: gift, amount: 5_000, confirmed: false),
            ]
        )
        await rail.syncNow()
        XCTAssertEqual(received, [5_000], "only someone else's payment to the same address arrives")
    }

    func testAPayoutIsFoundByItsTransactionElseByAddressAndAmount() {
        let record = SavingsMoveRecord(
            id: "s1", direction: .toSavings, mintURL: mintURL, quoteID: "melt-1",
            address: Self.savingsAddress, amount: 20_000, createdAt: Date(), state: .committed
        )
        let txid = String(repeating: "ab", count: 32)
        XCTAssertTrue([record].isPayout(txid: txid, address: Self.savingsAddress.uppercased(), amount: 20_000))
        XCTAssertFalse([record].isPayout(txid: txid, address: Self.savingsAddress, amount: 19_999))
        XCTAssertFalse([record].isPayout(txid: txid, address: Self.depositAddress, amount: 20_000))
        var linked = record
        linked.txid = txid
        XCTAssertTrue([linked].isPayout(txid: txid, address: nil, amount: 1))
        let toSpending = SavingsMoveRecord(
            id: "s2", direction: .toSpending, mintURL: mintURL, quoteID: "deposit-1",
            address: Self.savingsAddress, amount: 20_000, createdAt: Date(), state: .committed
        )
        XCTAssertFalse([toSpending].isPayout(txid: txid, address: Self.savingsAddress, amount: 20_000))
    }

    // MARK: - History without a record

    func testAManualSendToOwnDepositAddressIsOneRow() {
        let address = "tb1qmanualdeposit"
        let rows = SavingsMoveProjection.project(
            cashu: [deposit(quoteID: "q-manual", amount: 40_000, status: .completed, address: "bitcoin:\(address.uppercased())?amount=0.0004")],
            onchain: onchainRows([outgoing(sentTxid, to: address, amount: 40_000, height: 90)]),
            records: [], network: .signet
        )
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows[0].displayTitle, "Moved to Spending")
        XCTAssertEqual(rows[0].status, .completed)
        XCTAssertEqual(rows[0].savingsMove?.mintURL, mintURL)
    }

    func testAManualMeltToOwnAddressIsOneRowOnlyForTheSameAmount() {
        let address = "tb1qmanualsavings"
        let paid = melt(quoteID: "melt-x", amount: 15_000, status: .completed, address: address)
        var rows = SavingsMoveProjection.project(
            cashu: [paid], onchain: onchainRows([incoming("r1", to: address, amount: 15_000, height: 100)]),
            records: [], network: .signet
        )
        XCTAssertEqual(rows.map(\.displayTitle), ["Moved to Savings"])
        XCTAssertEqual(rows[0].status, .completed)

        rows = SavingsMoveProjection.project(
            cashu: [paid], onchain: onchainRows([incoming("r1", to: address, amount: 9_000, height: 100)]),
            records: [], network: .signet
        )
        XCTAssertEqual(Set(rows.map(\.displayTitle)), ["Bitcoin sent", "Bitcoin received"], "another payment to that address")
    }

    func testOrdinaryPaymentsAreLeftAlone() {
        let rows = SavingsMoveProjection.project(
            cashu: [melt(quoteID: "melt-y", amount: 15_000, status: .completed, address: "tb1qsomeoneelse")],
            onchain: onchainRows([outgoing(sentTxid, to: "tb1qstranger", amount: 1_000)]),
            records: [], network: .signet
        )
        XCTAssertEqual(rows.count, 2)
        XCTAssertTrue(rows.allSatisfy { $0.savingsMove == nil })
    }

    // MARK: - The screen's rules

    private func sats(_ value: UInt64) -> String {
        AmountFormatter.sats(value, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)
    }

    private func makeFlow(_ direction: SavingsMoveDirection, service: SavingsMoveService) -> SavingsMoveFlow {
        let flow = SavingsMoveFlow(direction: direction, service: service, display: { AmountDisplayContext() })
        flow.open()
        return flow
    }

    func testAnAmountOverTheSourceSaysWhatIsAvailable() {
        let flow = makeFlow(.toSpending, service: makeService())
        flow.type(flow.amount.withRaw("600000"))
        XCTAssertTrue(flow.exceedsAvailable)
        XCTAssertFalse(flow.canContinue)
        XCTAssertEqual(flow.amountNote?.text, "Not enough in Savings. \(sats(500_000)) available")

        let toSavings = makeFlow(.toSavings, service: makeService())
        toSavings.type(toSavings.amount.withRaw("60000"))
        XCTAssertEqual(toSavings.amountNote?.text, "Not enough in Spending. \(sats(50_000)) available")
        toSavings.type(toSavings.amount.withRaw("40000"))
        XCTAssertNil(toSavings.amountNote)
        XCTAssertTrue(toSavings.canContinue)
    }

    func testTheMintsLimitsBlockTheMove() async {
        mints.mints = [Self.mint(mintURL, balance: 50_000, limits: OnchainSatLimits(mintMin: 10_000, mintMax: 200_000, meltMin: 25_000, meltMax: nil))]
        let flow = makeFlow(.toSpending, service: makeService())
        flow.type(flow.amount.withRaw("5000"))
        await flow.continueToReview()?.value
        XCTAssertNotNil(flow.plan?.quote)
        XCTAssertEqual(flow.limitProblem, "Less than this mint's minimum of \(sats(10_000)).")
        XCTAssertFalse(flow.canMove)

        flow.backToEntry()
        flow.type(flow.amount.withRaw("300000"))
        await flow.continueToReview()?.value
        XCTAssertEqual(flow.limitProblem, "More than this mint's maximum of \(sats(200_000)).")

        flow.backToEntry()
        flow.type(flow.amount.withRaw("50000"))
        await flow.continueToReview()?.value
        XCTAssertNil(flow.limitProblem)
        XCTAssertTrue(flow.canMove)

        let payout = makeFlow(.toSavings, service: makeService())
        payout.type(payout.amount.withRaw("20000"))
        await payout.continueToReview()?.value
        XCTAssertEqual(payout.limitProblem, "Less than this mint's minimum of \(sats(25_000)).")
    }

    func testTheFlowMovesOnceAndReportsMoving() async {
        let service = makeService()
        let flow = makeFlow(.toSpending, service: service)
        flow.type(flow.amount.withRaw("10000"))
        await flow.continueToReview()?.value
        XCTAssertTrue(flow.canMove)
        let task = flow.move()
        XCTAssertNil(flow.move(), "a second tap while moving does nothing")
        await task?.value
        guard case .moving(let recordID)? = flow.outcome else { return XCTFail("\(String(describing: flow.outcome))") }
        XCTAssertEqual(flow.recordID, recordID)
        let sent = await onchainService.sentDrafts
        XCTAssertEqual(sent.count, 1)
    }
}
