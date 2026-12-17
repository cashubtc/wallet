import XCTest
@testable import CashuWallet

// MARK: - Shared contract vectors

/// CI/fixtures/payment-routing-vectors.json, shared with Android. Every
/// `routing` and `network` vector must pass unchanged.
private enum RoutingVectors {
    struct File: Decodable {
        let version: Int
        let routing: Routing
        let network: Network
    }

    struct Routing: Decodable {
        let vectors: [Vector]
    }

    struct Vector: Decodable {
        let name: String
        let preference: String
        let rails: [Rail]
        let expected: Expected
    }

    struct Rail: Decodable {
        let id: String
        let privacy: String
        let available: Bool
        let canPay: Bool
        let quote: Quote?
    }

    struct Quote: Decodable {
        let result: String
        let feeSat: UInt64?
        let availableSat: UInt64?
    }

    struct Expected: Decodable {
        let selected: String?
        let payable: Bool
        let `switch`: String
        let note: String
    }

    struct Network: Decodable {
        let vectors: [NetworkVector]
    }

    struct NetworkVector: Decodable {
        let address: String
        let host: String
        let expected: String?
    }

    static func load(file: StaticString = #filePath) throws -> File {
        let url = URL(fileURLWithPath: "\(file)")
            .deletingLastPathComponent()   // CashuWalletTests
            .deletingLastPathComponent()   // ios
            .deletingLastPathComponent()   // repo
            .appendingPathComponent("CI/fixtures/payment-routing-vectors.json")
        try XCTSkipUnless(
            FileManager.default.fileExists(atPath: url.path),
            "The shared vectors aren't readable from the test host"
        )
        return try JSONDecoder().decode(File.self, from: Data(contentsOf: url))
    }

    static let amount: UInt64 = 10_000

    static func privacy(_ raw: String) -> PaymentPrivacy {
        PaymentPrivacy(rawValue: raw)!
    }

    static func result(for rail: Rail, request: RailQuoteRequest) -> RailQuoteResult {
        let id = PaymentRailID(rawValue: rail.id)
        switch rail.quote?.result {
        case "quoted":
            return .quoted(RailQuote(
                railID: id,
                privacy: privacy(rail.privacy),
                request: request,
                amountSat: amount,
                feeSat: rail.quote?.feeSat ?? 0,
                feeKind: .exact,
                payload: .balanceEstimate
            ))
        case "unaffordable":
            return .unaffordable(availableSat: rail.quote?.availableSat ?? 0, neededSat: amount)
        default:
            return .failed(message: "\(rail.id) couldn't quote.")
        }
    }
}

/// A rail answering exactly as a vector says, recording what it was asked.
@MainActor
private final class VectorRail: SendingRail {
    let id: PaymentRailID
    let privacy: PaymentPrivacy
    let isAvailable: Bool
    let balance = RailBalance.zero
    let activity: [RailActivity] = []
    private let payable: Bool
    private let answer: (RailQuoteRequest) -> RailQuoteResult
    private(set) var quoteCalls = 0
    private(set) var paid: [RailQuote] = []

    init(id: PaymentRailID, privacy: PaymentPrivacy, available: Bool = true, canPay: Bool = true,
         answer: @escaping (RailQuoteRequest) -> RailQuoteResult) {
        self.id = id
        self.privacy = privacy
        self.isAvailable = available
        self.payable = canPay
        self.answer = answer
    }

    func canPay(_ destination: PaymentDestination) -> Bool { payable }
    func canReceive(_ kind: ReceiveKind) -> Bool { false }
    func refresh() async {}
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 { 0 }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        quoteCalls += 1
        return answer(request)
    }

    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult { .unavailable }

    func pay(_ quote: RailQuote) async throws -> RailPaymentResult {
        paid.append(quote)
        return .settled(RailPaymentReceipt(
            railID: id, reference: "ref-\(id.rawValue)", amountSat: quote.amountSat, feeSat: quote.feeSat,
            explorerURL: nil, payload: .onchain(RailSendResult(reference: "ref", amountSat: quote.amountSat, feeSat: quote.feeSat))
        ))
    }

    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

@MainActor
final class PaymentRoutingVectorTests: XCTestCase {
    private let destination = PaymentDestination.bitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")

    func testTheFileIsTheVersionThisAppImplements() throws {
        let file = try RoutingVectors.load()
        XCTAssertEqual(file.version, 1)
        XCTAssertFalse(file.routing.vectors.isEmpty)
        XCTAssertFalse(file.network.vectors.isEmpty)
    }

    /// The pure decision, fed the candidates' quote results.
    func testEveryRoutingVectorThroughTheDecision() throws {
        for vector in try RoutingVectors.load().routing.vectors {
            let request = RailQuoteRequest(destination: destination, amountSat: RoutingVectors.amount)
            let candidates = vector.rails
                .filter { $0.available && $0.canPay }
                .map { rail in
                    RouteCandidate(
                        railID: PaymentRailID(rawValue: rail.id),
                        privacy: RoutingVectors.privacy(rail.privacy),
                        result: RoutingVectors.result(for: rail, request: request)
                    )
                }
            let plan = RoutePlan.decide(
                request: request,
                preference: RoutingVectors.privacy(vector.preference),
                candidates: candidates
            )
            assert(plan, matches: vector)
        }
    }

    /// The same vectors through `PaymentRouter.plan` with rails that answer
    /// as the vector says: candidates are filtered and quoted by the router.
    func testEveryRoutingVectorThroughTheRouter() async throws {
        for vector in try RoutingVectors.load().routing.vectors {
            let rails = vector.rails.map { rail in
                VectorRail(
                    id: PaymentRailID(rawValue: rail.id),
                    privacy: RoutingVectors.privacy(rail.privacy),
                    available: rail.available,
                    canPay: rail.canPay,
                    answer: { RoutingVectors.result(for: rail, request: $0) }
                )
            }
            let plan = await PaymentRouter(rails: rails).plan(
                destination: destination,
                amount: RoutingVectors.amount,
                preference: RoutingVectors.privacy(vector.preference)
            )
            assert(plan, matches: vector)
            for (rail, spec) in zip(rails, vector.rails) {
                XCTAssertEqual(
                    rail.quoteCalls, spec.available && spec.canPay ? 1 : 0,
                    "\(vector.name): \(spec.id) is quoted only when it's a candidate"
                )
            }
        }
    }

    func testEveryNetworkVector() throws {
        for vector in try RoutingVectors.load().network.vectors {
            XCTAssertEqual(
                OnchainNetwork.detect(address: vector.address, host: vector.host)?.rawValue,
                vector.expected,
                "\(vector.address) @ \(vector.host)"
            )
        }
    }

    private func assert(_ plan: RoutePlan, matches vector: RoutingVectors.Vector, line: UInt = #line) {
        XCTAssertEqual(plan.selected?.railID.rawValue, vector.expected.selected, "\(vector.name): selected", line: line)
        XCTAssertEqual(plan.payable, vector.expected.payable, "\(vector.name): payable", line: line)
        XCTAssertEqual(plan.switchState.rawValue, vector.expected.switch, "\(vector.name): switch", line: line)
        XCTAssertEqual(plan.note.rawValue, vector.expected.note, "\(vector.name): note", line: line)
        XCTAssertEqual(plan.selectedQuote != nil, vector.expected.payable, "\(vector.name): a payable plan has its quote", line: line)
    }
}

// MARK: - Plan wiring

/// A rail whose quote waits until another rail's quote has started: it only
/// prices when the two run side by side.
@MainActor
private final class GatedRail: SendingRail {
    let id: PaymentRailID
    let privacy: PaymentPrivacy
    let isAvailable = true
    let balance = RailBalance.zero
    let activity: [RailActivity] = []
    weak var waitsFor: GatedRail?
    private(set) var started = false

    init(id: PaymentRailID, privacy: PaymentPrivacy) {
        self.id = id
        self.privacy = privacy
    }

    func canPay(_ destination: PaymentDestination) -> Bool { true }
    func canReceive(_ kind: ReceiveKind) -> Bool { false }
    func refresh() async {}
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 { 0 }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        started = true
        if let other = waitsFor {
            for _ in 0..<300 where !other.started {
                try? await Task.sleep(for: .milliseconds(10))
            }
            guard other.started else { return .failed(message: "quoted one after the other") }
        }
        return .quoted(RailQuote(
            railID: id, privacy: privacy, request: request, amountSat: request.amountSat,
            feeSat: 1, feeKind: .exact, payload: .balanceEstimate
        ))
    }

    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult { .unavailable }
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult { .pending(RailPendingPayment(kind: .processing, railID: id, reference: nil)) }
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

@MainActor
final class RoutePlanWiringTests: XCTestCase {
    private let address = PaymentDestination.bitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")

    private func quoted(_ id: PaymentRailID, _ privacy: PaymentPrivacy, fee: UInt64 = 10) -> (RailQuoteRequest) -> RailQuoteResult {
        { request in
            .quoted(RailQuote(railID: id, privacy: privacy, request: request, amountSat: request.amountSat,
                              feeSat: fee, feeKind: .exact, payload: .balanceEstimate))
        }
    }

    func testCandidatesAreQuotedConcurrently() async {
        let mint = GatedRail(id: .cashu, privacy: .private)
        let own = GatedRail(id: .onchain, privacy: .standard)
        mint.waitsFor = own
        let plan = await PaymentRouter(rails: [mint, own]).plan(destination: address, amount: 1_000, preference: .private)
        XCTAssertTrue(plan.candidates.allSatisfy { $0.result.isAffordable }, "both quotes ran side by side")
        XCTAssertEqual(plan.selected?.railID, .cashu)
    }

    func testPayGoesToTheRailThatQuoted() async throws {
        let mint = VectorRail(id: .cashu, privacy: .private, answer: quoted(.cashu, .private))
        let own = VectorRail(id: .onchain, privacy: .standard, answer: quoted(.onchain, .standard))
        let router = PaymentRouter(rails: [mint, own])
        let plan = await router.plan(destination: address, amount: 2_000, preference: .standard)
        let quote = try XCTUnwrap(plan.selectedQuote)
        let result = try await router.pay(quote)
        guard case .settled(let receipt) = result else { return XCTFail("settled") }
        XCTAssertEqual(receipt.railID, .onchain)
        XCTAssertEqual(own.paid.map(\.railID), [.onchain])
        XCTAssertTrue(mint.paid.isEmpty, "the other rail is never asked to pay")
    }

    func testAnOptionChangeKeepsTheSelectedRail() async {
        let own = VectorRail(id: .onchain, privacy: .standard) { request in
            // A custom rate this high can't be afforded.
            if case .custom = request.options.fee {
                return .unaffordable(availableSat: 500, neededSat: 50_000)
            }
            return .quoted(RailQuote(railID: .onchain, privacy: .standard, request: request,
                                     amountSat: request.amountSat, feeSat: 100, feeKind: .exact, payload: .balanceEstimate))
        }
        let mint = VectorRail(id: .cashu, privacy: .private, answer: quoted(.cashu, .private))
        let router = PaymentRouter(rails: [mint, own])
        let plan = await router.plan(destination: address, amount: 1_000, preference: .standard)
        XCTAssertEqual(plan.selected?.railID, .onchain)

        var options = plan.request.options
        options.fee = .custom(satPerVb: 5_000)
        let requoted = await router.requote(plan, options: options)
        XCTAssertEqual(requoted.selected?.railID, .onchain, "the rail whose review changed stays selected")
        XCTAssertFalse(requoted.payable)
        XCTAssertEqual(requoted.switchState, .enabled, "the user can still move to the mint")
        XCTAssertEqual(requoted.note, .none, "the rail's own review says it's short")
        XCTAssertEqual(mint.quoteCalls, 1, "only the changed rail is priced again")
        XCTAssertEqual(own.quoteCalls, 2)
    }

    func testTheSessionFlipShowsTheOldQuotesAtOnceThenPlansAgain() async {
        let mint = VectorRail(id: .cashu, privacy: .private, answer: quoted(.cashu, .private))
        let own = VectorRail(id: .onchain, privacy: .standard, answer: quoted(.onchain, .standard))
        let router = PaymentRouter(rails: [mint, own])
        let session = RoutedPaymentSession()
        session.start(router: router, request: RailQuoteRequest(destination: address, amountSat: 1_000), preference: .private)
        await waitUntilSettled(session)
        XCTAssertEqual(session.plan?.selected?.railID, .cashu)
        XCTAssertEqual(session.plan?.isPrivate, true)

        session.flip(router: router, to: .standard)
        XCTAssertEqual(session.plan?.selected?.railID, .onchain, "the flip shows at once")
        XCTAssertTrue(session.isPlanning, "Send waits for fresh quotes")
        await waitUntilSettled(session)
        XCTAssertEqual(session.plan?.preference, .standard)
        XCTAssertEqual(mint.quoteCalls, 2, "the flip re-plans with fresh quotes")
        XCTAssertEqual(own.quoteCalls, 2)
    }

    func testTheSessionKeepsTheReviewsChoicesAcrossPlans() async {
        let own = VectorRail(id: .onchain, privacy: .standard, answer: quoted(.onchain, .standard))
        let router = PaymentRouter(rails: [own])
        let session = RoutedPaymentSession()
        session.start(router: router, request: RailQuoteRequest(destination: address, amountSat: 1_000), preference: .private)
        await waitUntilSettled(session)
        session.update(router: router) { $0.fee = .tier(.fast) }
        await waitUntilSettled(session)
        XCTAssertEqual(session.plan?.request.options.fee, .tier(.fast))

        // Back to the amount and Continue again: the fee choice stays.
        session.clearPlan()
        session.start(router: router, request: RailQuoteRequest(destination: address, amountSat: 2_000), preference: .private)
        await waitUntilSettled(session)
        XCTAssertEqual(session.plan?.request.options.fee, .tier(.fast))
        XCTAssertEqual(session.plan?.request.amountSat, 2_000)

        session.reset()
        XCTAssertNil(session.plan)
        XCTAssertEqual(session.options, RailQuoteOptions(), "a new destination starts clean")
    }

    func testTheAmountStepShowsWhatTheSelectedRailCanSpend() {
        let mint = BalanceRail(id: .cashu, privacy: .private, spendable: 3_000)
        let own = BalanceRail(id: .onchain, privacy: .standard, spendable: 8_000)
        let router = PaymentRouter(rails: [mint, own])

        let small = router.amountStep(RailQuoteRequest(destination: address, amountSat: 1_000), preference: .private)
        XCTAssertEqual(small.selectedRailID, .cashu)
        XCTAssertEqual(small.spendableSat, 3_000)
        XCTAssertTrue(small.canContinue)

        let mintShort = router.amountStep(RailQuoteRequest(destination: address, amountSat: 5_000), preference: .private)
        XCTAssertEqual(mintShort.selectedRailID, .cashu, "privacy is never lowered automatically")
        XCTAssertTrue(mintShort.canContinue, "another rail can afford it; the review offers the switch")

        let ownShort = router.amountStep(RailQuoteRequest(destination: address, amountSat: 2_000), preference: .standard)
        XCTAssertEqual(ownShort.selectedRailID, .onchain)
        let mintCovers = router.amountStep(RailQuoteRequest(destination: address, amountSat: 2_500), preference: .standard)
        XCTAssertEqual(mintCovers.selectedRailID, .onchain)

        let tooMuch = router.amountStep(RailQuoteRequest(destination: address, amountSat: 9_000), preference: .standard)
        XCTAssertFalse(tooMuch.canContinue, "blocked only when no rail can afford it")
        XCTAssertEqual(tooMuch.selectedRailID, .onchain)
        XCTAssertEqual(tooMuch.spendableSat, 8_000)

        let fellBack = PaymentRouter(rails: [mint, BalanceRail(id: .onchain, privacy: .standard, spendable: 100)])
            .amountStep(RailQuoteRequest(destination: address, amountSat: 1_000), preference: .standard)
        XCTAssertEqual(fellBack.selectedRailID, .cashu, "moving toward privacy is automatic")
    }

    private func waitUntilSettled(_ session: RoutedPaymentSession, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<200 where session.isPlanning || session.plan == nil {
            try? await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertFalse(session.isPlanning, "the plan should land", file: file, line: line)
    }
}

/// A rail known only by what it can spend.
@MainActor
private final class BalanceRail: SendingRail {
    let id: PaymentRailID
    let privacy: PaymentPrivacy
    let isAvailable = true
    let balance: RailBalance
    let activity: [RailActivity] = []

    init(id: PaymentRailID, privacy: PaymentPrivacy, spendable: UInt64) {
        self.id = id
        self.privacy = privacy
        balance = RailBalance(spendableSat: spendable, pendingIncomingSat: 0, pendingOutgoingSat: 0)
    }

    func canPay(_ destination: PaymentDestination) -> Bool { true }
    func canReceive(_ kind: ReceiveKind) -> Bool { false }
    func refresh() async {}
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 { balance.spendableSat }
    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult { .failed(message: "not used") }
    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult { .unavailable }
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult { .pending(RailPendingPayment(kind: .processing, railID: id, reference: nil)) }
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

// MARK: - The on-chain rail as a quote-based rail

@MainActor
final class OnchainRailQuoteTests: XCTestCase {
    private var settings: OnchainRailSettings!

    override func setUp() {
        super.setUp()
        settings = OnchainRailSettings(
            storage: InMemoryStorage(),
            launchArguments: UserDefaults(suiteName: "onchain-quote-\(UUID().uuidString)")!
        )
    }

    private func loadedRail(_ service: FakeOnchainWalletService, sats: UInt64 = 100_000) async -> OnchainPaymentRail {
        await service.configure(snapshot: OnchainWalletSnapshot(
            balance: OnchainBalance(confirmed: sats, trustedPending: 0, untrustedPending: 0, immature: 0, total: sats),
            transactions: [], tipHeight: 1
        ))
        let rail = OnchainPaymentRail(
            service: service,
            settings: settings,
            notificationCenter: NotificationCenter(),
            mnemonicProvider: { "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about" }
        )
        rail.apply(.init(network: .signet, reason: .mint))
        await rail.waitForActivation()
        return rail
    }

    private func request(_ amount: UInt64, fee: FeeSelection = .tier(.normal), max: Bool = false) -> RailQuoteRequest {
        RailQuoteRequest(
            destination: .bitcoinAddress("tb1qdest"),
            amountSat: amount,
            sendMaxRailID: max ? .onchain : nil,
            options: RailQuoteOptions(fee: fee)
        )
    }

    func testAQuoteCarriesTheExactFeeAndThePricedTransaction() async throws {
        let rail = await loadedRail(FakeOnchainWalletService())
        let result = await rail.quote(request(50_000))
        let quote = try XCTUnwrap(result.quote)
        XCTAssertEqual(quote.railID, .onchain)
        XCTAssertEqual(quote.privacy, .standard)
        XCTAssertEqual(quote.amountSat, 50_000)
        XCTAssertEqual(quote.feeKind, .exact)
        XCTAssertEqual(quote.totalSat, 50_000 + quote.feeSat)
        guard case .onchain(let priced) = quote.payload else { return XCTFail("the wallet's transaction") }
        XCTAssertFalse(priced.inputs.isEmpty, "pinned inputs travel with the quote")
        XCTAssertNotNil(rail.feeEstimates, "the fee line has its rates")
    }

    func testOverTheBalanceIsUnaffordableWithWhatItHolds() async {
        let rail = await loadedRail(FakeOnchainWalletService(), sats: 4_000)
        let result = await rail.quote(request(10_000))
        XCTAssertEqual(result.shortfall?.availableSat, 4_000)
        XCTAssertFalse(result.isAffordable)
    }

    func testNoFeeRatesFailsATierButNotACustomRate() async {
        let service = FakeOnchainWalletService()
        let rail = await loadedRail(service)
        await service.configureOutcomes(feeFailure: .some(.feeRatesUnavailable))
        let tier = await rail.quote(request(10_000, fee: .tier(.fast)))
        XCTAssertNotNil(tier.failure)
        XCTAssertTrue(rail.feeEstimatesFailed)
        let custom = await rail.quote(request(10_000, fee: .custom(satPerVb: 3)))
        XCTAssertTrue(custom.isAffordable)
    }

    func testMaxIsOnlyTheRailItWasFilledFrom() async throws {
        let rail = await loadedRail(FakeOnchainWalletService())
        let max = await rail.maxSendable(request(0, fee: .custom(satPerVb: 1)))
        guard case .amount(let amount, let adjusted) = max else { return XCTFail("a max") }
        XCTAssertTrue(adjusted)
        XCTAssertEqual(amount, 100_000 - 141)

        let drainedResult = await rail.quote(request(amount, fee: .custom(satPerVb: 1), max: true))
        let drained = try XCTUnwrap(drainedResult.quote)
        XCTAssertEqual(drained.totalSat, 100_000, "Send max drains the wallet")
        var other = request(amount, fee: .custom(satPerVb: 1))
        other.sendMaxRailID = .cashu
        let fixedResult = await rail.quote(other)
        let fixed = try XCTUnwrap(fixedResult.quote)
        XCTAssertEqual(fixed.amountSat, amount, "another rail's Max is just an amount here")
    }

    func testPayingSettlesWithTheBroadcastTransaction() async throws {
        let service = FakeOnchainWalletService()
        let rail = await loadedRail(service)
        let result = await rail.quote(request(20_000))
        let quote = try XCTUnwrap(result.quote)
        guard case .settled(let receipt) = try await rail.pay(quote) else { return XCTFail("settled") }
        XCTAssertEqual(receipt.amountSat, 20_000)
        XCTAssertEqual(receipt.reference, FakeOnchainWalletService.sentTxid)
        XCTAssertEqual(receipt.explorerURL?.host, "mutinynet.com")
    }

    func testAnUnknownBroadcastIsPendingAndRecheckedNotPaidAgain() async throws {
        let service = FakeOnchainWalletService()
        let rail = await loadedRail(service)
        await service.configureOutcomes(sendFailure: .possiblySent(txid: "tx9"), confirmFailure: .possiblySent(txid: "tx9"))
        let result = await rail.quote(request(20_000))
        let quote = try XCTUnwrap(result.quote)
        guard case .pending(let pending) = try await rail.pay(quote) else { return XCTFail("possibly sent") }
        XCTAssertEqual(pending.kind, .possiblySent)
        XCTAssertEqual(pending.reference, "tx9")
        XCTAssertNotNil(pending.message)

        guard case .pending = await rail.recheck(pending) else { return XCTFail("still unknown") }
        await service.configureOutcomes(confirmFailure: .some(nil))
        guard case .settled(let receipt) = await rail.recheck(pending) else { return XCTFail("the network has it") }
        XCTAssertEqual(receipt.reference, "tx9")
        let sends = await service.sentDrafts
        XCTAssertEqual(sends.count, 1, "never a second payment")
    }

    func testADefiniteFailureAsksForAFreshQuote() async throws {
        let service = FakeOnchainWalletService()
        let rail = await loadedRail(service)
        await service.configureOutcomes(sendFailure: .broadcastRejected)
        let result = await rail.quote(request(20_000))
        let quote = try XCTUnwrap(result.quote)
        guard case .failed(let failure) = try await rail.pay(quote) else { return XCTFail("failed") }
        XCTAssertTrue(failure.requiresFreshQuote)
        XCTAssertFalse(failure.message.isEmpty)
    }
}

// MARK: - Network from the mint's deposit address

@MainActor
final class OnchainMintNetworkDetectionTests: XCTestCase {
    private var storage: InMemoryStorage!
    private var settings: OnchainRailSettings!

    override func setUp() {
        super.setUp()
        storage = InMemoryStorage()
        settings = OnchainRailSettings(storage: storage, launchArguments: UserDefaults(suiteName: "onchain-net-\(UUID().uuidString)")!)
    }

    func testDetectsOnceCachesAndPersistsPerMint() async {
        var asked: [String] = []
        let detector = OnchainMintNetworkDetector(settings: settings) { url in
            asked.append(url)
            return ("bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080", "q1")
        }
        let network = await detector.detect("http://127.0.0.1:3338")
        XCTAssertEqual(network, .regtest, "a local mint is what its address says, not mainnet")
        let again = await detector.detect("http://127.0.0.1:3338/")
        XCTAssertEqual(again, .regtest)
        XCTAssertEqual(asked, ["http://127.0.0.1:3338"], "cached: the mint is asked once")

        let relaunched = OnchainRailSettings(storage: storage, launchArguments: UserDefaults(suiteName: "onchain-net-\(UUID().uuidString)")!)
        XCTAssertEqual(relaunched.mintNetwork(for: "http://127.0.0.1:3338"), .regtest, "persisted")
    }

    func testTheHostOnlyTellsTestnetFromSignet() async {
        let detector = OnchainMintNetworkDetector(settings: settings) { _ in
            ("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", nil)
        }
        let signet = await detector.detect("https://mint.mutinynet.example")
        let testnet = await detector.detect("https://testnet.mint.example")
        XCTAssertEqual(signet, .signet)
        XCTAssertEqual(testnet, .testnet)
    }

    func testAnUnreadableAddressOrAFailureLeavesItUnknown() async {
        var calls = 0
        let invalid = OnchainMintNetworkDetector(settings: settings) { _ in
            calls += 1
            return ("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5", nil)
        }
        let unreadable = await invalid.detect("https://mint.example.com")
        XCTAssertNil(unreadable)
        XCTAssertNil(settings.mintNetwork(for: "https://mint.example.com"), "no guessing")

        let failing = OnchainMintNetworkDetector(settings: settings) { _ in
            throw WalletError.networkError("offline")
        }
        let failed = await failing.detect("https://mint.example.com")
        XCTAssertNil(failed)
        XCTAssertTrue(settings.mintNetworks.isEmpty)
        XCTAssertEqual(calls, 1)
    }

    func testDetectMissingSkipsKnownMintsAndWaitsBeforeAskingAgain() async {
        var now = Date(timeIntervalSince1970: 1_000)
        var asked: [String] = []
        var succeed = false
        let detector = OnchainMintNetworkDetector(settings: settings, retryInterval: 300, now: { now }) { url in
            asked.append(url)
            guard succeed else { throw WalletError.networkError("offline") }
            return ("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", nil)
        }
        var detected = 0
        detector.onDetected = { detected += 1 }
        settings.setMintNetwork(.signet, for: "https://known.example")

        detector.detectMissing(["https://known.example", "https://new.example"])
        await settle()
        XCTAssertEqual(asked, ["https://new.example"], "a known mint isn't asked")

        detector.detectMissing(["https://new.example"])
        await settle()
        XCTAssertEqual(asked.count, 1, "a failed mint waits before it's asked again")

        now = now.addingTimeInterval(301)
        succeed = true
        detector.detectMissing(["https://new.example"])
        await settle()
        XCTAssertEqual(asked.count, 2)
        XCTAssertEqual(settings.mintNetwork(for: "https://new.example"), .bitcoin)
        XCTAssertEqual(detected, 1, "activation is re-checked once the network is known")
    }

    func testDetectedNetworksActivateTheRailAndGoWithTheWallet() {
        settings.setMintNetwork(.regtest, for: "http://127.0.0.1:3338")
        let input = OnchainRailActivation.Input(
            isWalletReady: true,
            onchainMintURLs: ["http://127.0.0.1:3338"],
            mintNetworks: settings.mintNetworks,
            networkOverride: nil,
            retainedNetworks: [],
            debugForcedNetwork: nil
        )
        XCTAssertEqual(OnchainRailActivation.resolve(input), .init(network: .regtest, reason: .mint))

        settings.setNetworkProbeQuote(true, quoteID: "probe")
        settings.clearWalletScopedData()
        XCTAssertTrue(settings.mintNetworks.isEmpty, "wallet-scoped: a reset forgets it")
        XCTAssertTrue(settings.networkProbeQuoteIDs.isEmpty)
    }

    func testProbeQuotesAreRememberedUntilShown() {
        settings.setNetworkProbeQuote(true, quoteID: "q1")
        XCTAssertEqual(settings.networkProbeQuoteIDs, ["q1"])
        XCTAssertEqual(WalletStore(storage: storage).loadOnchainNetworkProbeQuoteIDs(), ["q1"], "History reads the same list")
        settings.setNetworkProbeQuote(false, quoteID: "q1")
        XCTAssertTrue(settings.networkProbeQuoteIDs.isEmpty)
    }

    private func settle() async {
        for _ in 0..<20 { await Task.yield() }
        try? await Task.sleep(for: .milliseconds(20))
    }
}

// MARK: - Words for the plan

@MainActor
final class RouteCopyTests: XCTestCase {
    private let request = RailQuoteRequest(destination: .bitcoinAddress("bc1q"), amountSat: 10_000)

    private func quoted(_ id: PaymentRailID, _ privacy: PaymentPrivacy) -> RailQuoteResult {
        .quoted(RailQuote(railID: id, privacy: privacy, request: request, amountSat: 10_000,
                          feeSat: 10, feeKind: .exact, payload: .balanceEstimate))
    }

    private func plan(_ preference: PaymentPrivacy, cashu: RailQuoteResult, onchain: RailQuoteResult) -> RoutePlan {
        RoutePlan.decide(request: request, preference: preference, candidates: [
            RouteCandidate(railID: .cashu, privacy: .private, result: cashu),
            RouteCandidate(railID: .onchain, privacy: .standard, result: onchain),
        ])
    }

    private func sats(_ value: UInt64) -> String {
        AmountFormatter.sats(value, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)
    }

    func testSpendingShortPointsToSavingsWithSavingsBalance() throws {
        let short = plan(.private, cashu: .unaffordable(availableSat: 12_000, neededSat: 20_000), onchain: quoted(.onchain, .standard))
        let note = try XCTUnwrap(RouteCopy.note(for: short, savingsAvailableSat: 79_438))
        XCTAssertEqual(note.text, "Not enough in Spending. Pay from Savings instead (\(sats(79_438)) available).")
        XCTAssertEqual(note.severity, .caution, "a caution, never red")

        let down = plan(.private, cashu: .failed(message: "Couldn't reach the mint. Try again later."), onchain: quoted(.onchain, .standard))
        XCTAssertEqual(RouteCopy.note(for: down, savingsAvailableSat: 0)?.text, "Couldn't reach the mint. Pay from Savings instead.")
    }

    func testFallingBackToSpendingSaysSo() {
        let fellBack = plan(.standard, cashu: quoted(.cashu, .private), onchain: .unaffordable(availableSat: 4_000, neededSat: 10_000))
        XCTAssertEqual(RouteCopy.note(for: fellBack, savingsAvailableSat: 4_000)?.text, "Not enough in Savings, paying from Spending.")
        XCTAssertEqual(RouteCopy.note(for: fellBack, savingsAvailableSat: 4_000)?.severity, .info)
        XCTAssertEqual(fellBack.switchState, .disabled)
    }

    func testOtherSideCannotPayHasNoNote() {
        let serverDown = plan(.private, cashu: quoted(.cashu, .private), onchain: .failed(message: "The Bitcoin server didn't answer."))
        XCTAssertEqual(serverDown.note, .otherSideCannotPay)
        XCTAssertNil(RouteCopy.note(for: serverDown, savingsAvailableSat: 0), "the source list says why")
    }

    func testNothingCanPayUsesTheSelectedSourcesOwnWords() {
        let spending = plan(.private, cashu: .unaffordable(availableSat: 12_000, neededSat: 20_000),
                            onchain: .unaffordable(availableSat: 4_000, neededSat: 20_000))
        XCTAssertEqual(spending.note, .nothingCanPay)
        XCTAssertEqual(RouteCopy.note(for: spending, savingsAvailableSat: 4_000)?.text, "Not enough in Spending. \(sats(12_000)) available")

        let savings = plan(.standard, cashu: .unaffordable(availableSat: 12_000, neededSat: 20_000),
                           onchain: .unaffordable(availableSat: 4_000, neededSat: 20_000))
        XCTAssertEqual(RouteCopy.note(for: savings, savingsAvailableSat: 4_000)?.text, "Not enough in Savings. \(sats(4_000)) available")
    }

    func testTheReviewPicksTheRailsViewFromItsPayload() {
        let melt = MeltQuoteInfo(id: "m", mintUrl: "https://mint.example", amount: 1, feeReserve: 1,
                                 paymentMethod: .onchain, state: .unpaid, expiry: nil)
        let ecash = RouteCandidate(railID: PaymentRailID(rawValue: "other"), privacy: .private, result: .quoted(RailQuote(
            railID: .cashu, privacy: .private, request: request, amountSat: 1, feeSat: 1, feeKind: .upTo, payload: .ecashMelt(melt)
        )))
        XCTAssertEqual(RailReviewKind(ecash), .ecash)
        XCTAssertEqual(RailReviewKind(RouteCandidate(railID: .onchain, privacy: .standard, result: .failed(message: "x"))), .onchain)
        XCTAssertEqual(RailReviewTraits.of(.onchain).payButtonIdentifier, "cashu.send.onchain.send")
        XCTAssertEqual(RailReviewTraits.of(.ecash).payVerb, "Pay")
    }
}

// MARK: - Send screens never name a rail

final class SendScreenRailGuardTests: XCTestCase {
    /// Send screens ask `PaymentRouter` and render its quote; the on-chain
    /// rail and BDK stay behind it (onchain-wallet.md §7).
    func testSendScreensNeverReferenceTheOnchainRailOrBDK() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()   // CashuWalletTests
            .deletingLastPathComponent()   // ios
            .appendingPathComponent("CashuWallet/Views/Send")
            .resolvingSymlinksInPath()
        try XCTSkipUnless(
            FileManager.default.fileExists(atPath: root.path),
            "Source tree not readable from the test host — source-scanning guards skipped"
        )
        let forbidden = ["OnchainPaymentRail", "rails.onchain", "BdkOnchain", "import BitcoinDevKit"]
        let walker = try XCTUnwrap(FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil))
        var scanned = 0
        var offenders: [String] = []
        for case let url as URL in walker where url.pathExtension == "swift" {
            scanned += 1
            let text = try String(contentsOf: url, encoding: .utf8)
            for term in forbidden where text.contains(term) {
                offenders.append("\(url.lastPathComponent): \(term)")
            }
        }
        XCTAssertGreaterThan(scanned, 0, "the Send screens were scanned")
        XCTAssertTrue(offenders.isEmpty, "Send screens must go through PaymentRouter: \(offenders)")
    }
}

// MARK: - One look for both rails (§8)

@MainActor
final class BitcoinReviewLookTests: XCTestCase {
    private let request = RailQuoteRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 10_000)

    private func context(options: RailQuoteOptions = RailQuoteOptions(), mint: MintInfo? = nil) -> RailReviewContext {
        RailReviewContext(
            requestedAmount: 10_000, sendMaxRailID: nil, options: options, isWorking: false,
            isRefreshing: false, noteExplainsShortfall: false, fallbackMint: mint,
            mintForURL: { _ in mint }, canChangeMint: true, onChooseMint: {}, updateOptions: { _ in }
        )
    }

    private func melt(blocks: UInt32?, options: [OnchainMeltFeeOption]) -> MeltQuoteInfo {
        var quote = MeltQuoteInfo(id: "m", mintUrl: "https://mint.example", amount: 10_000, feeReserve: 500,
                                  paymentMethod: .onchain, state: .unpaid, expiry: nil)
        quote.estimatedBlocks = blocks
        quote.onchainFeeOptions = options
        return quote
    }

    func testTheMintsFeeOptionsMapToSpeedsByConfirmationTarget() {
        XCTAssertEqual(FeeTier(estimatedBlocks: 1), .fast)
        XCTAssertEqual(FeeTier(estimatedBlocks: 2), .fast)
        XCTAssertEqual(FeeTier(estimatedBlocks: 3), .normal)
        XCTAssertEqual(FeeTier(estimatedBlocks: 12), .normal)
        XCTAssertEqual(FeeTier(estimatedBlocks: 13), .slow)
        XCTAssertEqual(FeeTier(estimatedBlocks: 144), .slow)
    }

    func testEcashSpeedsAreTheMintsOptionsWithTheOthersDisabled() {
        var mint = MintInfo(url: "https://mint.example", name: "Coinmint", isActive: true, balance: 50_000)
        mint.supportedMeltMethods = [.onchain]
        let quote = melt(blocks: 6, options: [
            OnchainMeltFeeOption(estimatedBlocks: 6, feeReserve: 500),
            OnchainMeltFeeOption(estimatedBlocks: 1, feeReserve: 900),
        ])
        let candidate = RouteCandidate(railID: .cashu, privacy: .private, result: .quoted(RailQuote(
            railID: .cashu, privacy: .private, request: request, amountSat: 10_000, feeSat: 500,
            feeKind: .upTo, payload: .ecashMelt(quote)
        )))
        let rows = EcashBitcoinReview.rows(candidate: candidate, context: context(mint: mint))
        XCTAssertEqual(rows.speed.options.map(\.tier), [.fast, .normal], "the mint's options, fastest first; Slow isn't offered")
        XCTAssertEqual(rows.speed.options.map(\.detail), ([900, 500] as [UInt64]).map { "Fee up to \(AmountFormatter.sats($0, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol))" }, "each with the mint's reserve")
        XCTAssertEqual(rows.speed.selected, .normal, "the quote's own target")
        XCTAssertEqual(rows.speed.value, "~1 hr", "the Arrives row says when")
        XCTAssertTrue(rows.speed.canChange, "two options: the row opens the Speed sheet")
        XCTAssertFalse(rows.speed.offersCustom)
        XCTAssertNil(rows.coins, "coin control is Savings' own")
        XCTAssertTrue(rows.networkFee?.hasPrefix("Up to") == true, rows.networkFee ?? "")
        XCTAssertEqual(rows.mintName, "Coinmint", "without a route row the first row names the mint")
        XCTAssertTrue(rows.canChooseMint, "and chooses it")
        var listed = context(mint: mint)
        listed.mintChosenInSourceList = true
        let listedRows = EcashBitcoinReview.rows(candidate: candidate, context: listed)
        XCTAssertNil(listedRows.mintName, "with the route row, From names the mint")
        XCTAssertFalse(listedRows.canChooseMint, "and the source list chooses it")

        var picked = RailQuoteOptions()
        picked.mintFeeTier = .fast
        XCTAssertEqual(EcashBitcoinReview.rows(candidate: candidate, context: context(options: picked, mint: mint)).speed.selected, .fast)
    }

    func testBothRailsGiveTheSameRowsForStatus() {
        let melt = melt(blocks: 6, options: [])
        let ecash = RailQuote(railID: .cashu, privacy: .private, request: request, amountSat: 10_000, feeSat: 500,
                              feeKind: .upTo, payload: .ecashMelt(melt))
        let sendQuote = RailSendQuote(request: RailSendRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 10_000),
                                      amountSat: 10_000, feeSat: 846, feeRateSatPerVb: 6)
        let own = RailQuote(railID: .onchain, privacy: .standard, request: request, amountSat: 10_000, feeSat: 846,
                            feeKind: .exact, payload: .onchain(sendQuote))
        let sent = RailPaymentReceipt(railID: .onchain, reference: String(repeating: "ab", count: 32), amountSat: 10_000,
                                      feeSat: 846, explorerURL: nil,
                                      payload: .onchain(RailSendResult(reference: String(repeating: "ab", count: 32), amountSat: 10_000, feeSat: 846)))
        let rows = { (quote: RailQuote, receipt: RailPaymentReceipt?) in
            RailStatusRows.bitcoinRows(for: quote, receipt: receipt, destination: "tb1qdest",
                                       mintForURL: { _ in nil }, fallbackMint: nil, useBitcoinSymbol: false)
        }
        let viaMint = rows(ecash, nil)
        let onchain = rows(own, sent)
        let order = ["Amount", "To", "Network fee", "Total", "From"]
        XCTAssertEqual(viaMint.map(\.label), order)
        XCTAssertEqual(Array(onchain.map(\.label).prefix(order.count)), order, "the rail's extras come last")
        XCTAssertEqual(onchain.last?.label, "Transaction ID")
        XCTAssertFalse((viaMint + onchain).contains { $0.label == "Private" })
        XCTAssertEqual(viaMint.first { $0.label == "From" }?.value, "Spending")
        XCTAssertEqual(onchain.first { $0.label == "From" }?.value, "Savings")
        XCTAssertEqual(RailStatusRows.bitcoinSentTitle, "Bitcoin sent")
    }
}

// MARK: - The mint sees the destination only once it's chosen (§7 step 2)

/// A rail like the mint: asking it for a quote shows it the destination.
@MainActor
private final class RevealingRail: SendingRail {
    let id = PaymentRailID.cashu
    let privacy = PaymentPrivacy.private
    let revealsDestination = true
    let isAvailable = true
    let activity: [RailActivity] = []
    var spendable: UInt64
    var fee: UInt64
    private(set) var quoteCalls = 0

    init(spendable: UInt64, fee: UInt64) {
        self.spendable = spendable
        self.fee = fee
    }

    var balance: RailBalance { RailBalance(spendableSat: spendable, pendingIncomingSat: 0, pendingOutgoingSat: 0) }
    func canPay(_ destination: PaymentDestination) -> Bool { true }
    func canReceive(_ kind: ReceiveKind) -> Bool { false }
    func refresh() async {}
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 { spendable }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        quoteCalls += 1
        let needed = request.amountSat + fee
        guard needed <= spendable else { return .unaffordable(availableSat: spendable, neededSat: needed) }
        return .quoted(RailQuote(railID: id, privacy: privacy, request: request, amountSat: request.amountSat,
                                 feeSat: fee, feeKind: .upTo, payload: .balanceEstimate))
    }

    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult { .unavailable }
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult { .pending(RailPendingPayment(kind: .processing, railID: id, reference: nil)) }
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

@MainActor
final class MintPrivacyRoutingTests: XCTestCase {
    private let address = PaymentDestination.bitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")

    private func onchain(fee: UInt64 = 281, spendable: UInt64 = 100_000) -> VectorRail {
        VectorRail(id: .onchain, privacy: .standard) { request in
            let needed = request.amountSat + fee
            guard needed <= spendable else { return .unaffordable(availableSat: spendable, neededSat: needed) }
            return .quoted(RailQuote(railID: .onchain, privacy: .standard, request: request, amountSat: request.amountSat,
                                     feeSat: fee, feeKind: .exact, payload: .balanceEstimate))
        }
    }

    func testTheMintIsNeverAskedWhenOnchainIsPreferred() async {
        let mint = RevealingRail(spendable: 50_000, fee: 100)
        let plan = await PaymentRouter(rails: [mint, onchain()]).plan(destination: address, amount: 10_000, preference: .standard)
        XCTAssertEqual(plan.selected?.railID, .onchain)
        XCTAssertTrue(plan.payable)
        XCTAssertEqual(mint.quoteCalls, 0, "the mint never learns the address")
        XCTAssertEqual(plan.switchState, .enabled, "its balance says it could pay")
        XCTAssertEqual(plan.candidates.first?.result.quote?.isEstimate, true)
    }

    func testFlippingToTheMintAsksItExactlyOnce() async {
        let mint = RevealingRail(spendable: 50_000, fee: 100)
        let router = PaymentRouter(rails: [mint, onchain()])
        let session = RoutedPaymentSession()
        session.start(router: router, request: RailQuoteRequest(destination: address, amountSat: 10_000), preference: .standard)
        await settle(session)
        XCTAssertEqual(mint.quoteCalls, 0)

        session.flip(router: router, to: .private)
        XCTAssertEqual(session.plan?.selected?.railID, .cashu, "the flip shows at once")
        XCTAssertEqual(session.plan?.payable, false, "an estimate can't be paid: its rows wait")
        await settle(session)
        XCTAssertEqual(mint.quoteCalls, 1, "asked once, on the flip")
        XCTAssertEqual(session.plan?.selectedQuote?.feeSat, 100, "its real fee")
        XCTAssertEqual(session.plan?.payable, true)
    }

    func testWhenPrivateIsPreferredTheMintsRealFeeDecides() async {
        // The balance covers the amount but not the mint's fee.
        let mint = RevealingRail(spendable: 10_050, fee: 100)
        let plan = await PaymentRouter(rails: [mint, onchain()]).plan(destination: address, amount: 10_000, preference: .private)
        XCTAssertEqual(mint.quoteCalls, 1, "asked at once")
        XCTAssertEqual(plan.selected?.railID, .cashu, "privacy is never lowered")
        XCTAssertFalse(plan.payable)
        XCTAssertEqual(plan.note, .keepPrivateCannotPay)
    }

    func testFallingBackToTheMintAsksItThen() async {
        let mint = RevealingRail(spendable: 50_000, fee: 100)
        let plan = await PaymentRouter(rails: [mint, onchain(spendable: 500)])
            .plan(destination: address, amount: 10_000, preference: .standard)
        XCTAssertEqual(mint.quoteCalls, 1, "selected, so asked")
        XCTAssertEqual(plan.note, .fellBackToPrivate)
        XCTAssertTrue(plan.payable)
        XCTAssertEqual(plan.selectedQuote?.feeSat, 100)
    }

    func testAMintOnlyPaymentAsksAtOnce() async {
        let mint = RevealingRail(spendable: 50_000, fee: 3)
        let plan = await PaymentRouter(rails: [mint]).plan(destination: .lightningInvoice("lnbc1"), amount: 1_000, preference: .standard)
        XCTAssertEqual(mint.quoteCalls, 1)
        XCTAssertTrue(plan.payable)
        XCTAssertEqual(plan.switchState, .hidden)
    }

    func testAnEstimateIsNeverPayable() {
        let request = RailQuoteRequest(destination: address, amountSat: 10_000)
        let estimate = RailQuote(railID: .cashu, privacy: .private, request: request, amountSat: 10_000,
                                 feeSat: 0, feeKind: .unknown, payload: .balanceEstimate)
        let plan = RoutePlan.decide(request: request, preference: .private, candidates: [
            RouteCandidate(railID: .cashu, privacy: .private, result: .quoted(estimate)),
        ])
        XCTAssertEqual(plan.selected?.railID, .cashu)
        XCTAssertFalse(plan.payable)
        XCTAssertNil(plan.selectedQuote)
    }

    private func settle(_ session: RoutedPaymentSession) async {
        for _ in 0..<200 where session.isPlanning || session.plan == nil {
            try? await Task.sleep(for: .milliseconds(10))
        }
    }
}

// MARK: - The mint's own calls use its detected network

final class MintNetworkUseTests: XCTestCase {
    func testTheDetectedNetworkWinsOverTheHostname() {
        let settings = OnchainRailSettings(storage: InMemoryStorage(), launchArguments: UserDefaults(suiteName: "mint-net-\(UUID().uuidString)")!)
        XCTAssertEqual(OnchainNetwork.forMint("http://127.0.0.1:3338", settings: settings), .bitcoin, "before detection: the hostname guess")
        settings.setMintNetwork(.regtest, for: "http://127.0.0.1:3338")
        XCTAssertEqual(OnchainNetwork.forMint("http://127.0.0.1:3338", settings: settings), .regtest)
        settings.setMintNetwork(.bitcoin, for: "https://onchain.cashudevkit.org")
        XCTAssertEqual(OnchainNetwork.forMint("https://onchain.cashudevkit.org", settings: settings), .bitcoin)
    }

    func testTheDepositExplorerFollowsTheDetectedNetwork() throws {
        let mintURL = "https://explorer-network-test-\(UUID().uuidString.prefix(8)).example"
        defer { OnchainRailSettings.shared.setMintNetwork(nil, for: mintURL) }
        let address = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"
        let guessed = try XCTUnwrap(OnchainExplorer.addressWebURL(for: address, mintURL: mintURL))
        XCTAssertEqual(guessed.host, "mempool.space", "a tb1 address alone reads as mempool's signet")
        OnchainRailSettings.shared.setMintNetwork(.signet, for: mintURL)
        let detected = try XCTUnwrap(OnchainExplorer.addressWebURL(for: address, mintURL: mintURL))
        XCTAssertEqual(detected.host, "mutinynet.com", "the mint's signet is mutinynet")
    }
}

// MARK: - History receipts converge (§8)

final class BitcoinReceiptRowTests: XCTestCase {
    private func facts(outgoing: Bool, rail: String, extras: Bool) -> BitcoinReceiptRows.Facts {
        BitcoinReceiptRows.Facts(
            isOutgoing: outgoing, amount: 10_000, fee: outgoing ? 281 : nil,
            counterpartyAddress: outgoing ? "tb1qdestination0000000000" : nil,
            ownAddress: outgoing ? nil : "tb1qreceiving00000000000",
            sourceName: rail,
            status: "Confirmed", date: Date(timeIntervalSince1970: 1_700_000_000),
            feeRate: extras && outgoing ? "2 sat/vB" : nil,
            blockHeight: extras ? 840_000 : nil,
            txid: String(repeating: "ab", count: 32)
        )
    }

    func testSentReceiptsHaveTheSameRowsInTheSameOrder() {
        let viaMint = BitcoinReceiptRows.rows(facts(outgoing: true, rail: BitcoinReceiptRows.spendingName("Coinmint"), extras: false))
        let own = BitcoinReceiptRows.rows(facts(outgoing: true, rail: BitcoinReceiptRows.savingsName, extras: true))
        let lead = ["Amount", "To", "Network fee", "Total", "From", "Status", "Date"]
        XCTAssertEqual(Array(viaMint.map(\.label).prefix(lead.count)), lead)
        XCTAssertEqual(Array(own.map(\.label).prefix(lead.count)), lead)
        XCTAssertEqual(viaMint.map(\.label).last, "Transaction ID")
        XCTAssertEqual(Array(own.map(\.label).dropFirst(lead.count)), ["Fee rate", "Block height", "Transaction ID"], "extras last")
        XCTAssertEqual(viaMint.first { $0.label == "From" }?.value, "Spending · Coinmint")
        XCTAssertEqual(own.first { $0.label == "From" }?.value, "Savings")
        XCTAssertFalse((viaMint + own).contains { $0.label == "Private" }, "receipts drop Private")
        XCTAssertEqual(viaMint.first { $0.label == "To" }?.copyValue, "tb1qdestination0000000000")
    }

    func testReceivedReceiptsHaveTheSameRowsInTheSameOrder() {
        let deposit = BitcoinReceiptRows.rows(facts(outgoing: false, rail: BitcoinReceiptRows.spendingName("Coinmint"), extras: false))
        let own = BitcoinReceiptRows.rows(facts(outgoing: false, rail: BitcoinReceiptRows.savingsName, extras: true))
        let lead = ["Address", "To", "Status", "Date"]
        XCTAssertEqual(Array(deposit.map(\.label).prefix(lead.count)), lead)
        XCTAssertEqual(Array(own.map(\.label).prefix(lead.count)), lead)
        XCTAssertFalse(own.contains { $0.label == "Fee rate" }, "a receive's fee is the sender's")
        XCTAssertEqual(deposit.first { $0.label == "To" }?.value, "Spending · Coinmint")
        XCTAssertEqual(own.first { $0.label == "To" }?.value, "Savings")
    }
}

final class OnchainReceiveCopyTests: XCTestCase {
    func testTheToastNamesARequestWithAnAmountElseTheAddress() {
        XCTAssertEqual(OnchainReceiveCopy.toast(for: "bc1qaddress"), "Copied Bitcoin address")
        XCTAssertEqual(OnchainReceiveCopy.toast(for: "bitcoin:bc1qaddress?amount=0.0001"), "Copied payment request")
        XCTAssertTrue(OnchainReceiveCopy.isPaymentRequest("BITCOIN:BC1QADDRESS?amount=1"))
    }
}

// MARK: - Route row and source list (§1)

@MainActor
final class PaymentSourceListTests: XCTestCase {
    private let request = RailQuoteRequest(destination: .bitcoinAddress("tb1qdest"), amountSat: 40_000)

    private func sats(_ value: UInt64) -> String {
        AmountFormatter.sats(value, useBitcoinSymbol: SettingsManager.shared.useBitcoinSymbol)
    }

    private func mint(_ name: String, balance: UInt64) -> MintInfo {
        var mint = MintInfo(url: "https://\(name.lowercased()).example", name: name, isActive: true, balance: balance)
        mint.supportedMeltMethods = [.onchain]
        mint.supportedMintMethods = [.onchain]
        return mint
    }

    private func meltQuote(at mint: MintInfo, fee: UInt64) -> RailQuoteResult {
        let melt = MeltQuoteInfo(id: "m", mintUrl: mint.url, amount: 40_000, feeReserve: fee,
                                 paymentMethod: .onchain, state: .unpaid, expiry: nil)
        return .quoted(RailQuote(railID: .cashu, privacy: .private, request: request, amountSat: 40_000,
                                 feeSat: fee, feeKind: .upTo, payload: .ecashMelt(melt)))
    }

    private func onchainQuote(fee: UInt64, kind: RailFeeKind = .exact) -> RailQuoteResult {
        .quoted(RailQuote(railID: .onchain, privacy: .standard, request: request, amountSat: 40_000,
                          feeSat: fee, feeKind: kind, payload: .balanceEstimate))
    }

    private func plan(_ preference: PaymentPrivacy, cashu: RailQuoteResult, onchain: RailQuoteResult) -> RoutePlan {
        RoutePlan.decide(request: request, preference: preference, candidates: [
            RouteCandidate(railID: .cashu, privacy: .private, result: cashu),
            RouteCandidate(railID: .onchain, privacy: .standard, result: onchain),
        ])
    }

    func testBothCanPayListsEachMintThenSavingsWithRealFees() {
        let testnut = mint("Testnut", balance: 849_719)
        let other = mint("Coinmint", balance: 12_000)
        let options = PaymentSourceList.send(
            plan: plan(.private, cashu: meltQuote(at: testnut, fee: 1_022), onchain: onchainQuote(fee: 281)),
            amountSat: 40_000, spendingMints: [testnut, other], evaluatedMintURL: testnut.url,
            savingsCanPay: true, savingsSpendableSat: 79_438, pendingSelection: .private
        )
        XCTAssertEqual(options.map(\.title), ["Spending · Testnut", "Spending · Coinmint", "Savings"], "mints first, then Savings")
        XCTAssertEqual(options[0].supportingText, "\(sats(849_719)) available")
        XCTAssertEqual(options[0].fee, "Fee up to \(sats(1_022))")
        XCTAssertEqual(PaymentSourceCopy.supportingLine(options[0].supportingText, fee: options[0].fee),
                       "\(sats(849_719)) available · fee up to \(sats(1_022))", "one supporting line: balance, then the fee")
        XCTAssertEqual(PaymentSourceCopy.supportingLine("Arrives at your mint", fee: nil), "Arrives at your mint")
        XCTAssertTrue(options[0].isSelected)
        XCTAssertTrue(options[0].isEnabled)
        XCTAssertEqual(options[1].disabledReason, "Not enough · \(sats(12_000)) available", "a mint short of the amount is listed, disabled")
        XCTAssertEqual(options[1].supportingText, options[1].disabledReason, "its reason replaces the supporting text")
        XCTAssertNil(options[1].fee)
        XCTAssertEqual(options[2].supportingText, "\(sats(79_438)) available")
        XCTAssertEqual(options[2].fee, "Fee \(sats(281))")
        XCTAssertFalse(options[2].isSelected)
        XCTAssertEqual(PaymentSourceList.selectedTitle(in: options), "Spending · Testnut")
    }

    func testABalanceEstimateShowsNoFee() {
        let testnut = mint("Testnut", balance: 849_719)
        let estimate = RailQuoteResult.quoted(RailQuote(railID: .cashu, privacy: .private, request: request, amountSat: 40_000,
                                                        feeSat: 0, feeKind: .unknown, payload: .balanceEstimate))
        let options = PaymentSourceList.send(
            plan: plan(.standard, cashu: estimate, onchain: onchainQuote(fee: 281)),
            amountSat: 40_000, spendingMints: [testnut], evaluatedMintURL: testnut.url,
            savingsCanPay: true, savingsSpendableSat: 79_438, pendingSelection: .standard
        )
        XCTAssertNil(options[0].fee, "never an invented number")
        XCTAssertTrue(options[0].isEnabled)
        XCTAssertEqual(PaymentSourceList.selectedTitle(in: options), "Savings")
    }

    func testUnaffordableAndFailedSourcesStayListedWithTheirReason() {
        let testnut = mint("Testnut", balance: 12_000)
        let short = PaymentSourceList.send(
            plan: plan(.private, cashu: .unaffordable(availableSat: 12_000, neededSat: 40_000), onchain: onchainQuote(fee: 281)),
            amountSat: 40_000, spendingMints: [testnut], evaluatedMintURL: testnut.url,
            savingsCanPay: true, savingsSpendableSat: 79_438, pendingSelection: .private
        )
        XCTAssertEqual(short.count, 2)
        XCTAssertEqual(short[0].disabledReason, "Not enough · \(sats(12_000)) available")
        XCTAssertTrue(short[0].isSelected, "Spending stays selected; it is never switched to Savings automatically")
        XCTAssertTrue(short[1].isEnabled)

        let down = PaymentSourceList.send(
            plan: plan(.private, cashu: meltQuote(at: testnut, fee: 10), onchain: .failed(message: "Couldn't reach the Bitcoin server. Check your connection.")),
            amountSat: 1_000, spendingMints: [testnut], evaluatedMintURL: testnut.url,
            savingsCanPay: true, savingsSpendableSat: 79_438, pendingSelection: .private
        )
        XCTAssertEqual(down[1].disabledReason, "Couldn't reach the Bitcoin server.", "the failure's first sentence")
        XCTAssertNil(down[1].fee)
    }

    func testOneSourceOnlyGivesOneRow() {
        let only = RoutePlan.decide(request: request, preference: .private, candidates: [
            RouteCandidate(railID: .onchain, privacy: .standard, result: onchainQuote(fee: 281)),
        ])
        let options = PaymentSourceList.send(
            plan: only, amountSat: 40_000, spendingMints: [], evaluatedMintURL: nil,
            savingsCanPay: true, savingsSpendableSat: 79_438, pendingSelection: .private
        )
        XCTAssertEqual(options.map(\.title), ["Savings"], "the row names it without a chevron")
        XCTAssertTrue(options[0].isSelected)
    }

    func testReceiveListsMintsThenSavingsWithoutFees() {
        let testnut = mint("Testnut", balance: 0)
        let options = PaymentSourceList.receive(
            spendingMints: [testnut], selectedMintURL: testnut.url, savingsAvailable: true, selected: .standard
        )
        XCTAssertEqual(options.map(\.title), ["Spending · Testnut", "Savings"])
        XCTAssertEqual(options.map(\.supportingText), ["Arrives at your mint", "Your own address"])
        XCTAssertTrue(options.allSatisfy { $0.fee == nil && $0.isEnabled })
        XCTAssertEqual(PaymentSourceList.selectedTitle(in: options), "Savings")
    }

    func testPickingASpendingMintReplansWithThatMint() async {
        let mintRail = MintRecordingRail()
        let own = VectorRail(id: .onchain, privacy: .standard) { request in
            .quoted(RailQuote(railID: .onchain, privacy: .standard, request: request, amountSat: request.amountSat,
                              feeSat: 281, feeKind: .exact, payload: .balanceEstimate))
        }
        let router = PaymentRouter(rails: [mintRail, own])
        let session = RoutedPaymentSession()
        session.start(router: router, request: request, preference: .standard)
        await settle(session)
        XCTAssertEqual(session.plan?.selected?.railID, .onchain)
        XCTAssertTrue(mintRail.askedMints.isEmpty, "the mint isn't asked while Savings is preferred")

        session.choose(router: router, preference: .private, mintURL: "https://coinmint.example")
        XCTAssertEqual(session.plan?.selected?.railID, .cashu, "the pick shows at once")
        await settle(session)
        XCTAssertEqual(session.options.mintURL, "https://coinmint.example")
        XCTAssertEqual(mintRail.askedMints, ["https://coinmint.example"], "asked once, at the picked mint")
        XCTAssertEqual(session.plan?.payable, true)
    }

    private func settle(_ session: RoutedPaymentSession) async {
        for _ in 0..<200 where session.isPlanning || session.plan == nil {
            try? await Task.sleep(for: .milliseconds(10))
        }
    }
}

/// A mint rail that records which mint each quote was asked at.
@MainActor
private final class MintRecordingRail: SendingRail {
    let id = PaymentRailID.cashu
    let privacy = PaymentPrivacy.private
    let revealsDestination = true
    let isAvailable = true
    let activity: [RailActivity] = []
    private(set) var askedMints: [String?] = []

    var balance: RailBalance { RailBalance(spendableSat: 100_000, pendingIncomingSat: 0, pendingOutgoingSat: 0) }
    func canPay(_ destination: PaymentDestination) -> Bool { true }
    func canReceive(_ kind: ReceiveKind) -> Bool { false }
    func refresh() async {}
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64 { 100_000 }

    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult {
        askedMints.append(request.options.mintURL)
        return .quoted(RailQuote(railID: id, privacy: privacy, request: request, amountSat: request.amountSat,
                                 feeSat: 100, feeKind: .upTo, payload: .balanceEstimate))
    }

    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult { .unavailable }
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult { .pending(RailPendingPayment(kind: .processing, railID: id, reference: nil)) }
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult { .pending(pending) }
}

// MARK: - Home balance split (§2)

final class HomeBalanceSplitTests: XCTestCase {
    func testTheSpokenBalanceNamesBothSources() {
        let locale = Locale(identifier: "en_US")
        XCTAssertEqual(
            HomeBalance.spokenSplit(spendingSat: 849_719, savingsSat: 79_438, locale: locale),
            "Spending 849,719 sats, Savings 79,438 sats"
        )
    }
}

// MARK: - No "Private" in what users read (§1)

final class SourceWordingGuardTests: XCTestCase {
    /// User-facing text never says "Private" or "non-private" (onchain-wallet.md
    /// §1). Scans every string literal in the views, skipping comments and
    /// accessibility identifiers. Allowed: the cryptographic term "private
    /// key", and the onboarding tagline (a brand line about ecash, see the
    /// allow-list) until product decides on it.
    func testViewsNeverSayPrivate() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()   // CashuWalletTests
            .deletingLastPathComponent()   // ios
            .appendingPathComponent("CashuWallet/Views")
            .resolvingSymlinksInPath()
        try XCTSkipUnless(
            FileManager.default.fileExists(atPath: root.path),
            "Source tree not readable from the test host — source-scanning guards skipped"
        )
        let allowed = [
            #"Private [Kk]ey"#,                 // nsec / P2PK keys
            #"^Private cash\.\\nIn your pocket\.$"#, // onboarding tagline, pending a product call
        ]
        let literal = try NSRegularExpression(pattern: #""((?:[^"\\]|\\.)*)""#)
        let forbidden = try NSRegularExpression(pattern: #"\bPrivate\b|\b[Nn]on-private\b"#)
        let walker = try XCTUnwrap(FileManager.default.enumerator(at: root, includingPropertiesForKeys: nil))
        var scanned = 0
        var offenders: [String] = []
        for case let url as URL in walker where url.pathExtension == "swift" {
            scanned += 1
            let lines = try String(contentsOf: url, encoding: .utf8).components(separatedBy: .newlines)
            for (index, rawLine) in lines.enumerated() {
                let line = rawLine.trimmingCharacters(in: .whitespaces)
                if line.hasPrefix("//") || line.hasPrefix("*") || line.hasPrefix("/*") { continue }
                if line.contains("accessibilityIdentifier(") || line.contains("#Preview") { continue }
                let range = NSRange(line.startIndex..., in: line)
                for match in literal.matches(in: line, range: range) {
                    guard let textRange = Range(match.range(at: 1), in: line) else { continue }
                    var text = String(line[textRange])
                    for pattern in allowed {
                        text = text.replacingOccurrences(of: pattern, with: "", options: .regularExpression)
                    }
                    let textNSRange = NSRange(text.startIndex..., in: text)
                    if forbidden.firstMatch(in: text, range: textNSRange) != nil {
                        offenders.append("\(url.lastPathComponent):\(index + 1): \(line[textRange])")
                    }
                }
            }
        }
        XCTAssertGreaterThan(scanned, 0, "the views were scanned")
        XCTAssertTrue(offenders.isEmpty, "User-facing text must say Spending/Savings, never Private: \(offenders)")
    }

    /// The guard itself catches the words it is for.
    func testTheGuardPatternCatchesPrivate() throws {
        let forbidden = try NSRegularExpression(pattern: #"\bPrivate\b|\b[Nn]on-private\b"#)
        for text in ["Private", "Private: Yes", "Turn off Private to pay", "non-private"] {
            XCTAssertNotNil(forbidden.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)), text)
        }
        for text in ["Keep it private", "Spending · Testnut", "privacy"] {
            XCTAssertNil(forbidden.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)), text)
        }
    }
}

final class ExpiredMeltQuoteTests: XCTestCase {
    private func melt(expiry: UInt64?) -> MeltQuoteInfo {
        MeltQuoteInfo(id: "q", mintUrl: "https://mint.example.com", amount: 5_000, feeReserve: 1_379,
                      paymentMethod: .onchain, state: .unpaid, expiry: expiry)
    }

    func testAQuoteThatExpiredOrIsAboutToNeedsAFreshOne() {
        let now = Date(timeIntervalSince1970: 1_000)
        XCTAssertTrue(CashuPaymentRail.needsFreshQuote(melt(expiry: 999), now: now))
        XCTAssertTrue(CashuPaymentRail.needsFreshQuote(melt(expiry: 1_004), now: now))
        XCTAssertFalse(CashuPaymentRail.needsFreshQuote(melt(expiry: 1_060), now: now))
        XCTAssertFalse(CashuPaymentRail.needsFreshQuote(melt(expiry: nil), now: now))
        XCTAssertFalse(CashuPaymentRail.needsFreshQuote(melt(expiry: 0), now: now))
    }

    func testARefreshedQuoteStaysAtTheReviewedMint() {
        let request = RailQuoteRequest(destination: .bitcoinAddress("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"), amountSat: 5_000)
        XCTAssertEqual(request.pinningMint("https://mint.example.com").options.mintURL, "https://mint.example.com")
    }
}
