import XCTest
@testable import CashuWallet

/// A transfer driven without its screen: what is quoted, what is paid, and what
/// a late answer may touch.
@MainActor
final class MintTransferFlowTests: XCTestCase {
    private var wallet: FakeTransferWallet!
    private var display = AmountDisplayContext()

    override func setUp() async throws {
        wallet = FakeTransferWallet()
        display = AmountDisplayContext()
    }

    private func makeFlow() -> MintTransferFlow {
        let flow = MintTransferFlow(wallet: wallet, display: { self.display })
        flow.openRoute(from: FakeTransferWallet.alpha.url)
        return flow
    }

    private func type(_ raw: String, in flow: MintTransferFlow) {
        flow.type(flow.amount.withRaw(raw))
    }

    // MARK: - Review

    func testReviewQuotesTheTypedAmountAndTransferPaysThatQuote() async {
        let flow = makeFlow()
        XCTAssertNil(flow.review(), "Nothing is typed")
        XCTAssertEqual(flow.step, .entry)

        type("100", in: flow)
        let quote = flow.review()
        XCTAssertEqual(flow.step, .review, "The review opens on the tap, not on the quote")
        await quote?.value
        let plan = flow.plan
        XCTAssertEqual(wallet.calls, ["prepare alpha>beta 100"])

        let transfer = flow.transfer()
        XCTAssertEqual(flow.step, .transferring)
        await transfer?.value
        XCTAssertEqual(flow.step, .done(.completed(amount: 100, feePaid: 1)))
        XCTAssertEqual(wallet.executed, [plan])
        XCTAssertEqual(wallet.discarded, [])
    }

    func testAQuoteThatArrivesAfterBackIsForgotten() async {
        let late = DeferredAnswer<MintTransferPlan>()
        wallet.prepare = { _ in try await late.value() }
        let flow = makeFlow()
        type("100", in: flow)
        let quote = flow.review()

        flow.backToEntry()
        let quoted = wallet.plan("late", 100)
        late.resolve(quoted)
        await quote?.value

        XCTAssertEqual(flow.step, .entry)
        XCTAssertNil(flow.plan)
        XCTAssertEqual(wallet.discarded, [quoted])
    }

    func testAQuoteThatArrivesDuringTheNextReviewIsNotShownThere() async {
        let late = DeferredAnswer<MintTransferPlan>()
        let next = DeferredAnswer<MintTransferPlan>()
        wallet.prepare = { try await ($0 == 100 ? late : next).value() }
        let flow = makeFlow()
        type("100", in: flow)
        let first = flow.review()
        flow.backToEntry()
        type("200", in: flow)
        let second = flow.review()

        let unwanted = wallet.plan("late", 100)
        late.resolve(unwanted)
        await first?.value
        XCTAssertNil(flow.plan)
        XCTAssertEqual(wallet.discarded, [unwanted])

        let wanted = wallet.plan("wanted", 200)
        next.resolve(wanted)
        await second?.value
        XCTAssertEqual(flow.plan, wanted)
    }

    func testTheLastReviewsCleanUpLeavesTheNextOneAlone() async {
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value
        flow.backToEntry()
        flow.reviewHasGone()
        XCTAssertNil(flow.plan)

        // Continue again inside Back's fade, so the clean-up runs during the
        // next review.
        flow.backToEntry()
        await flow.review()?.value
        let shown = flow.plan
        XCTAssertNotNil(shown)
        flow.reviewHasGone()
        XCTAssertEqual(flow.plan, shown)
    }

    func testAShortfallSaysWhatTheMintHoldsAndAsksForASmallerAmount() async {
        wallet.prepare = { _ in throw MintTransferError.insufficientBalance(required: 1_020, available: 1_000) }
        let flow = makeFlow()
        type("999", in: flow)
        await flow.review()?.value

        XCTAssertEqual(flow.reviewFailure?.message, "Not enough balance.")
        XCTAssertEqual(
            flow.reviewFailure?.detail,
            "This mint holds \(AmountFormatter.sats(1_000, useBitcoinSymbol: false)); "
                + "the transfer reserves up to \(AmountFormatter.sats(1_020, useBitcoinSymbol: false))."
        )
        XCTAssertEqual(flow.reviewFailure?.isShortfall, true)
    }

    func testRetryQuoteAsksAgainForTheSameAmount() async {
        wallet.prepare = { _ in throw URLError(.notConnectedToInternet) }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value
        XCTAssertEqual(flow.reviewFailure?.isShortfall, false)

        wallet.prepare = { [wallet] in wallet!.plan("second", $0) }
        await flow.retryQuote()?.value

        XCTAssertNil(flow.reviewFailure)
        XCTAssertEqual(flow.plan?.id, "second")
        XCTAssertEqual(wallet.calls, ["prepare alpha>beta 100", "prepare alpha>beta 100"])
    }

    func testLapsedQuotesAreReplacedAndNeverPaid() async {
        let lapsed = wallet.plan("lapsed", 100, expiresAt: Date(timeIntervalSince1970: 1))
        wallet.prepare = { _ in lapsed }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value

        let replacement = DeferredAnswer<MintTransferPlan>()
        wallet.prepare = { _ in try await replacement.value() }
        let requote = flow.transfer()

        // The review holds still with its fee pending, and says so when it lands.
        XCTAssertEqual(flow.step, .review)
        XCTAssertEqual(flow.lapsedPlan, lapsed)
        XCTAssertNil(flow.transfer(), "There is no quote to pay yet")

        let fresh = wallet.plan("fresh", 100)
        replacement.resolve(fresh)
        await requote?.value
        XCTAssertNil(flow.lapsedPlan)
        XCTAssertTrue(flow.requoted)
        XCTAssertEqual(wallet.discarded, [lapsed])

        await flow.transfer()?.value
        XCTAssertEqual(wallet.executed, [fresh])
    }

    // MARK: - Max

    func testAMaxQuoteIsReusedByReviewAndDroppedByAKeystroke() async {
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value
        let max = flow.maxPlan
        XCTAssertNotNil(max)
        XCTAssertEqual(flow.amount.raw, "990")
        XCTAssertEqual(flow.amountSats, 990)

        XCTAssertNil(flow.review(), "Already quoted: nothing to wait for")
        XCTAssertEqual(flow.plan, max)
        flow.backToEntry()
        XCTAssertEqual(flow.maxPlan, max, "Continue stays instant")

        type("99", in: flow)
        XCTAssertNil(flow.maxPlan)
        await settle(until: { !self.wallet.discarded.isEmpty })
        XCTAssertEqual(wallet.discarded, [max])
        XCTAssertEqual(wallet.calls, ["max alpha>beta"])
    }

    func testAMaxAmountIsTheQuotesWhileFiatIsTyped() async {
        display = AmountDisplayContext(preferredPrimary: .fiat, btcPrice: 50_000)
        wallet.prepareMax = { [wallet] in wallet!.plan("max", 991, mode: .max) }
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value
        XCTAssertEqual(flow.amount.raw, "0.50")
        XCTAssertEqual(flow.amountSats, 991)

        display = AmountDisplayContext(preferredPrimary: .sats, btcPrice: 50_000)
        XCTAssertEqual(flow.amount.raw, "991")
    }

    func testAMaxThatLandsAfterTheMintsChangedIsForgotten() async {
        let late = DeferredAnswer<MintTransferPlan>()
        wallet.prepareMax = { try await late.value() }
        let flow = makeFlow()
        let max = flow.useMax(reduceMotion: false)
        XCTAssertTrue(flow.isFindingMax)

        flow.choose(FakeTransferWallet.gamma.url, as: .destination)
        XCTAssertFalse(flow.isFindingMax, "The new pair has asked for nothing")

        let quoted = wallet.plan("late", 990, mode: .max)
        late.resolve(quoted)
        await max?.value
        XCTAssertNil(flow.maxPlan)
        XCTAssertEqual(flow.amount.raw, "")
        XCTAssertEqual(wallet.discarded, [quoted])
    }

    func testASupersededMaxDoesNotStopTheSpinnerOfTheNext() async {
        let first = DeferredAnswer<MintTransferPlan>()
        let second = DeferredAnswer<MintTransferPlan>()
        wallet.prepareMax = { try await first.value() }
        let flow = makeFlow()
        let superseded = flow.useMax(reduceMotion: false)
        await settle(until: { self.wallet.calls.count == 1 })
        flow.choose(FakeTransferWallet.gamma.url, as: .destination)
        wallet.prepareMax = { try await second.value() }
        flow.useMax(reduceMotion: false)

        first.resolve(wallet.plan("late", 990, mode: .max))
        await superseded?.value

        XCTAssertTrue(flow.isFindingMax)
        XCTAssertNil(flow.useMax(reduceMotion: false), "One search at a time")
        second.resolve(wallet.plan("wanted", 980, mode: .max))
        await settle(until: { !flow.isFindingMax })
        XCTAssertEqual(flow.maxPlan?.id, "wanted")
        XCTAssertEqual(wallet.calls, ["max alpha>beta", "max alpha>gamma"])
    }

    func testChangingTheMintsKeepsATypedAmountButNotAMaximum() async {
        let flow = makeFlow()
        type("100", in: flow)
        flow.swap()
        XCTAssertEqual(flow.amount.raw, "100")
        XCTAssertEqual(flow.sourceMint?.name, "Beta")
        XCTAssertEqual(flow.entryState, .overBalance)

        flow.swap()
        await flow.useMax(reduceMotion: false)?.value
        flow.swap()
        XCTAssertEqual(flow.amount.raw, "")
        await settle(until: { !self.wallet.discarded.isEmpty })
        XCTAssertEqual(wallet.discarded.count, 1)
    }

    func testAMintTooSmallToPayTheFeeSaysSoUntilItsBalanceChanges() async {
        wallet.prepareMax = { throw MintTransferError.nothingToTransfer }
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value

        XCTAssertEqual(flow.sourceProblem, "too little to cover the fee")
        XCTAssertNil(flow.entryNotice)
        XCTAssertFalse(flow.isFindingMax)

        wallet.mints[0].balance = 5_000
        XCTAssertNil(flow.sourceProblem)
    }

    func testAFailedMaxIsSaidUnderTheAmountUntilTheNextKeystroke() async {
        wallet.prepareMax = { throw URLError(.notConnectedToInternet) }
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value
        XCTAssertFalse(flow.isFindingMax)
        XCTAssertEqual(flow.entryNotice?.spoken, URLError(.notConnectedToInternet).walletMessage.text)

        type("1", in: flow)
        XCTAssertNil(flow.entryNotice)
    }

    func testTheWholeBalanceTypedByHandAsksForMax() {
        let flow = makeFlow()
        type("1000", in: flow)
        XCTAssertTrue(flow.isWholeBalance)
        type("999", in: flow)
        XCTAssertFalse(flow.isWholeBalance)
    }

    // MARK: - Transfer

    func testASecondTapDoesNotTransferTwice() async {
        let payment = DeferredAnswer<MintTransferOutcome>()
        wallet.execute = { _ in try await payment.value() }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value

        let transfer = flow.transfer()
        XCTAssertNil(flow.transfer())
        payment.resolve(.settling(.issuance))
        await transfer?.value

        XCTAssertEqual(flow.step, .done(.settling(.issuance)))
        XCTAssertNil(flow.transfer())
        XCTAssertEqual(wallet.executed.count, 1)
    }

    func testTheLegTheTransferReachedIsShown() async {
        let payment = DeferredAnswer<MintTransferOutcome>()
        wallet.execute = { onStage in
            onStage(.issuing)
            return try await payment.value()
        }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value
        let transfer = flow.transfer()
        XCTAssertNil(flow.stage)
        await settle(until: { flow.stage != nil })
        XCTAssertEqual(flow.stage, .issuing)
        payment.resolve(.completed(amount: 100, feePaid: 0))
        await transfer?.value
    }

    func testRetryingATypedTransferQuotesItsAmountAgain() async {
        wallet.execute = { _ in throw MintTransferError.paymentReturned }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value
        let failed = flow.plan
        await flow.transfer()?.value
        guard case .failed(let failure) = flow.step else { return XCTFail("Expected a failure") }
        XCTAssertFalse(failure.isTerminal)

        wallet.prepare = { [wallet] in wallet!.plan("second", $0) }
        wallet.execute = { _ in .completed(amount: 100, feePaid: 0) }
        let requote = flow.retryTransfer()
        XCTAssertEqual(flow.step, .review)
        await requote?.value
        XCTAssertEqual(flow.plan?.id, "second", "The failed plan is never sent again")
        await flow.transfer()?.value
        XCTAssertEqual(wallet.executed, [failed, flow.plan])
    }

    func testRetryingAMaximumStartsOverAtTheAmount() async {
        wallet.execute = { _ in throw MintTransferError.paymentReturned }
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value
        flow.review()
        await flow.transfer()?.value
        XCTAssertNil(flow.maxPlan, "The plan is spent whatever happens next")

        XCTAssertNil(flow.retryTransfer())
        XCTAssertEqual(flow.step, .entry)
        XCTAssertEqual(flow.amount.raw, "")
        XCTAssertEqual(wallet.calls, ["max alpha>beta"])
    }

    // MARK: - Leaving

    func testLeavingForgetsTheQuotesAndWhatIsStillBeingQuoted() async {
        let late = DeferredAnswer<MintTransferPlan>()
        let flow = makeFlow()
        await flow.useMax(reduceMotion: false)?.value
        let held = flow.maxPlan
        flow.review()
        flow.abandonQuotes()
        await settle(until: { !self.wallet.discarded.isEmpty })
        XCTAssertEqual(Set(wallet.discarded.map { $0?.id }), [held?.id])

        wallet.discarded = []
        wallet.prepare = { _ in try await late.value() }
        let other = makeFlow()
        type("100", in: other)
        let quote = other.review()
        other.abandonQuotes()
        late.resolve(wallet.plan("late", 100))
        await quote?.value
        XCTAssertNil(other.plan)
        XCTAssertEqual(wallet.discarded.map { $0?.id }, ["late"])
    }

    func testATransferThatHasBegunSurvivesLeaving() async {
        let payment = DeferredAnswer<MintTransferOutcome>()
        wallet.execute = { _ in try await payment.value() }
        let flow = makeFlow()
        type("100", in: flow)
        await flow.review()?.value
        let transfer = flow.transfer()

        flow.abandonQuotes()
        XCTAssertEqual(transfer?.isCancelled, false)
        payment.resolve(.completed(amount: 100, feePaid: 0))
        await transfer?.value
        XCTAssertEqual(flow.step, .done(.completed(amount: 100, feePaid: 0)))
    }
}

@MainActor
private final class FakeTransferWallet: MintTransferFlowWallet {
    static let alpha = MintInfo(url: "https://alpha.example", name: "Alpha", isActive: true, balance: 1_000)
    static let beta = MintInfo(url: "https://beta.example", name: "Beta", isActive: false, balance: 10)
    static let gamma = MintInfo(url: "https://gamma.example", name: "Gamma", isActive: false, balance: 500)

    var mints = [alpha, beta, gamma]
    var activeMint: MintInfo? { mints[1] }

    var calls: [String] = []
    var executed: [MintTransferPlan?] = []
    var discarded: [MintTransferPlan?] = []

    lazy var prepare: (UInt64) async throws -> MintTransferPlan = { [unowned self] in plan("exact", $0) }
    lazy var prepareMax: () async throws -> MintTransferPlan = { [unowned self] in plan("max", 990, mode: .max) }
    var execute: ((MintTransferStage) -> Void) async throws -> MintTransferOutcome = { _ in
        .completed(amount: 100, feePaid: 1)
    }

    func plan(
        _ id: String,
        _ amount: UInt64,
        mode: MintTransferPlan.Mode = .exact,
        expiresAt: Date? = nil
    ) -> MintTransferPlan {
        MintTransferPlan(
            id: id,
            mode: mode,
            sourceMintURL: Self.alpha.url,
            destinationMintURL: Self.beta.url,
            mintQuoteID: "mint-\(id)",
            meltQuoteID: "melt-\(id)",
            amount: amount,
            feeReserve: 5,
            inputFee: 0,
            selection: .automatic,
            expiresAt: expiresAt
        )
    }

    private func name(_ url: String) -> String {
        url.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: ".example", with: "")
    }

    func prepareMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String,
        amount: UInt64
    ) async throws -> MintTransferPlan {
        calls.append("prepare \(name(sourceMintURL))>\(name(destinationMintURL)) \(amount)")
        return try await prepare(amount)
    }

    func prepareMaxMintTransfer(
        from sourceMintURL: String,
        to destinationMintURL: String
    ) async throws -> MintTransferPlan {
        calls.append("max \(name(sourceMintURL))>\(name(destinationMintURL))")
        return try await prepareMax()
    }

    func executeMintTransfer(
        _ plan: MintTransferPlan,
        onStage: (MintTransferStage) -> Void
    ) async throws -> MintTransferOutcome {
        executed.append(plan)
        return try await execute(onStage)
    }

    func discardMintTransferPlan(_ plan: MintTransferPlan) async {
        discarded.append(plan)
    }
}
