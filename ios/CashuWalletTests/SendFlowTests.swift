import XCTest
@testable import CashuWallet

/// A payment driven without its screen: what is quoted, what is paid, and what
/// a late answer may touch.
@MainActor
final class SendFlowTests: XCTestCase {
    private var wallet: FakePaymentWallet!
    private var screen: Screen!
    private var display = AmountDisplayContext()
    /// Every pause the flow is in, until `elapse`.
    private var pauses: [(length: Duration, end: DeferredAnswer<Void>)] = []

    private var routed: [SendAmountDestination] = []
    private var explanations: [CashuRequestRouteExplanation?] = []
    private var tokens: [String] = []
    private var edits = 0

    private let address = "alice@example.com"

    override func setUp() async throws {
        wallet = FakePaymentWallet()
        display = AmountDisplayContext()
        pauses = []
        routed = []
        explanations = []
        tokens = []
        edits = 0
    }

    // MARK: - The screen

    /// The flow with the effects its screen gives it.
    @MainActor
    private final class Screen {
        private struct Seen: Equatable {
            let destination: String
            let mint: String?
            let requestAmount: UInt64?
            let needsAcquire: Bool
            let primary: AmountDisplayPrimary
        }

        let flow: SendFlow
        private var seen: Seen
        private var settlement: (quoteID: String, task: Task<Void, Never>)?

        init(_ flow: SendFlow) {
            self.flow = flow
            seen = Self.look(at: flow)
        }

        private static func look(at flow: SendFlow) -> Seen {
            Seen(
                destination: flow.destination, mint: flow.mint?.id, requestAmount: flow.requestAmount,
                needsAcquire: flow.needsAcquire, primary: flow.amount.primary
            )
        }

        func act(_ action: (SendFlow) -> Void = { _ in }) async {
            action(flow)
            for _ in 0..<5 {
                await settle()
                let now = Self.look(at: flow), before = seen
                seen = now
                if now.destination != before.destination { flow.destinationChanged() }
                if now.mint != before.mint { flow.mintChanged() }
                if now.requestAmount != before.requestAmount { flow.repriceRequest() }
                if now.needsAcquire != before.needsAcquire { flow.repriceRequest() }
                flow.typedAmount = flow.typedAmount.reexpressed(unit: flow.amount.unit, display: flow.amount.display)
                if now.primary != before.primary { flow.displayChanged() }
                if flow.awaitedQuoteID != settlement?.quoteID {
                    settlement?.task.cancel()
                    settlement = flow.awaitedQuoteID.map { id in (id, Task { await flow.followSettlement() }) }
                }
            }
        }
    }

    @discardableResult
    private func open(
        _ destination: SendAmountDestination? = nil,
        initialDestination: String? = nil,
        autoAdvances: Bool = true,
        explanation: CashuRequestRouteExplanation? = nil
    ) async -> SendFlow {
        let flow = SendFlow(
            wallet: wallet,
            initialDestination: initialDestination,
            initialAmountDestination: destination,
            autoAdvancesInitialDestination: autoAdvances,
            initialRouteExplanation: explanation,
            routePayment: { [unowned self] in
                routed.append($0)
                explanations.append($1)
            },
            openReceiveToken: { [unowned self] in tokens.append($0) },
            editDestination: { [unowned self] in edits += 1 },
            display: { [unowned self] in display },
            pause: { [unowned self] length in
                let end = DeferredAnswer<Void>()
                pauses.append((length, end))
                try await end.value()
            }
        )
        screen = Screen(flow)
        await screen.act { $0.start() }
        return flow
    }

    /// Ends every pause the flow is in.
    private func elapse() async {
        let ending = pauses
        pauses = []
        ending.forEach { $0.end.resolve(()) }
        await screen.act()
    }

    private func type(_ raw: String) async {
        await screen.act { $0.type($0.amount.withRaw(raw)) }
    }

    private var addressPayment: SendAmountDestination {
        .melt(request: address, mode: .lightning, decoded: .lightningAddress(address))
    }

    private var invoicePayment: SendAmountDestination {
        .melt(request: "invoice", mode: .lightning, decoded: .bolt11(amountSats: 100, description: nil))
    }

    private func request(
        _ amount: UInt64?, unit: String? = "sat", mints: [String] = []
    ) -> SendAmountDestination {
        .cashuRequest(CashuPaymentRequestSummary(
            encoded: "request", amount: amount, unit: unit, description: nil, mints: mints
        ))
    }

    /// A Lightning address on the review.
    private func reviewAddress(_ sats: String = "100") async -> SendFlow {
        let flow = await open(addressPayment)
        await type(sats)
        await screen.act { $0.continueToReview() }
        return flow
    }

    // MARK: - Destination

    func testTypingWaitsForAPauseAndPastingDoesNot() async {
        let flow = await open()
        await screen.act { $0.destination = "alice@example.co" }
        XCTAssertEqual(pauses.map(\.length), [.milliseconds(400)])
        await screen.act { $0.destination = address }
        XCTAssertTrue(routed.isEmpty)
        await elapse()
        XCTAssertEqual(routed, [addressPayment], "Only the text typed last is routed")
        XCTAssertEqual(flow.step, .input, "The payment has its own sheet")

        await screen.act { $0.paste(" bob@example.com ") }
        XCTAssertEqual(routed.map(\.rawInput), [address, "bob@example.com"])
        XCTAssertEqual(flow.destination, "bob@example.com")
        XCTAssertTrue(pauses.isEmpty, "The field's own echo does not start a pause")
    }

    func testOnlyACompleteInputIsCalledUnrecognized() async {
        let flow = await open()
        await screen.act { $0.destination = "not a destination" }
        await elapse()
        XCTAssertNil(flow.inputHint, "A paused keystroke is not a submit")

        await screen.act { $0.scan("still not one") }
        XCTAssertNotNil(flow.inputHint, "The field's own echo keeps it")
        await screen.act { $0.destination = "still not one!" }
        XCTAssertNil(flow.inputHint)
        await screen.act { $0.scan("  ") }
        XCTAssertEqual(flow.destination, "still not one!")
    }

    func testAClosingSheetHoldsATypedDestinationUntilItIsCaught() async {
        let flow = await open()
        await screen.act { $0.destination = address }
        await screen.act { $0.sheetClosing(true) }
        await elapse()
        XCTAssertTrue(routed.isEmpty)

        await screen.act { $0.sheetClosing(false) }
        await elapse()
        XCTAssertEqual(routed, [addressPayment])

        await screen.act { $0.sheetClosing(true) }
        await screen.act { $0.sheetClosing(false) }
        XCTAssertTrue(pauses.isEmpty, "Nothing was held this time")
        XCTAssertEqual(flow.destination, address)
    }

    func testClosingDropsATypedDestination() async {
        await open()
        await screen.act { $0.destination = address }
        await screen.act { $0.stopPreparing() }
        await elapse()
        XCTAssertTrue(routed.isEmpty)
    }

    func testARecipientBeingEditedDoesNotBounceForward() async {
        let flow = await open(initialDestination: address, autoAdvances: false)
        await screen.act { $0.destinationChanged() }
        XCTAssertTrue(pauses.isEmpty)

        await screen.act { $0.destination = "bob@example.com" }
        await screen.act { $0.destination = address }
        await elapse()
        XCTAssertEqual(routed, [addressPayment], "Edited since, it is a new recipient")

        await screen.act { $0.destination = "" }
        await screen.act { $0.start() }
        XCTAssertEqual(flow.destination, "", "Consumed once")
    }

    func testAnOpenedDestinationIsRoutedOnce() async {
        await open(initialDestination: address)
        await screen.act { $0.start() }
        XCTAssertEqual(routed, [addressPayment])
    }

    func testAPastedTokenIsHandedToReceive() async {
        await open()
        await screen.act { $0.paste("cashuAeyJ0b2tlbiI6W119") }
        XCTAssertEqual(tokens, ["cashuAeyJ0b2tlbiI6W119"])
        XCTAssertTrue(routed.isEmpty)
    }

    func testTheRecipientCannotChangeUnderAPayment() async {
        let paid = DeferredAnswer<MeltPaymentResult>()
        wallet.melt = { try await paid.value() }
        await open(invoicePayment)
        await screen.act { $0.pay() }
        await screen.act { $0.editRecipient() }
        XCTAssertEqual(edits, 0)
        paid.fail(WalletError.notInitialized)
        await screen.act()
        await screen.act { $0.retryPayment() }
        await screen.act { $0.editRecipient() }
        XCTAssertEqual(edits, 1)
    }

    // MARK: - Max

    func testMaxFillsWhatTheMintCanPayAndTheReviewReusesItsQuote() async {
        wallet.fee = 10
        let flow = await open(addressPayment)
        await screen.act { $0.useMax() }
        XCTAssertEqual(flow.amount.raw, "990")
        XCTAssertEqual(flow.maxNotice, AmountNote(text: "Amount adjusted for the network fee.", severity: .info))
        XCTAssertFalse(flow.isFindingMax)

        await screen.act { $0.continueToReview() }
        XCTAssertEqual(flow.meltQuote?.amount, 990)
        XCTAssertEqual(
            wallet.calls, ["address alice@example.com 1000 alpha", "address alice@example.com 990 alpha"],
            "1000 is too much, 990 fits, and it is not asked twice"
        )
        await screen.act { $0.back() }
        XCTAssertNil(flow.maxNotice)
        await type("990")
        await screen.act { $0.continueToReview() }
        XCTAssertEqual(wallet.calls.count, 3, "A typed amount is quoted afresh")
    }

    func testTheTotalARefusalNamesIsWhatMaxStepsDownBy() async {
        wallet.quote = { [unowned self] amount, _ in
            guard amount == 1_000 else { return wallet.meltQuote(amount) }
            throw NFCPaymentError.insufficientBalance(required: 1_020, available: 1_000)
        }
        let flow = await open(addressPayment)
        await screen.act { $0.useMax() }
        XCTAssertEqual(flow.amount.raw, "980")
    }

    func testTypingWhileMaxIsSearchedWins() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        let flow = await open(addressPayment)
        await type("9")
        await screen.act { $0.useMax() }
        XCTAssertTrue(flow.isFindingMax)
        await screen.act { $0.continueToReview() }
        XCTAssertEqual(flow.step, .amount, "Continue waits for Max")

        await type("7")
        XCTAssertFalse(flow.isFindingMax)
        late.fail(WalletError.notInitialized)
        await screen.act()
        XCTAssertEqual(flow.amount.raw, "7")
        XCTAssertNil(flow.maxNotice)
    }

    func testAPriceArrivingWhileMaxIsSearchedWins() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        let flow = await open(addressPayment)
        await type("100000")
        await screen.act { $0.useMax() }
        display = AmountDisplayContext(preferredPrimary: .fiat, btcPrice: 100_000)
        await screen.act()
        late.resolve(wallet.meltQuote(1_000, fee: 0))
        await screen.act()
        XCTAssertEqual(flow.amount.raw, "100")
        XCTAssertFalse(flow.isFindingMax)
    }

    func testASupersededMaxDoesNotStopTheNextOnesSpinner() async {
        let first = DeferredAnswer<MeltQuoteInfo>()
        let second = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await first.value() }
        let flow = await open(addressPayment)
        await screen.act { $0.useMax() }
        wallet.quote = { _, _ in try await second.value() }
        await screen.act { $0.selectMint(FakePaymentWallet.beta) }
        XCTAssertFalse(flow.isFindingMax)
        await screen.act { $0.useMax() }

        first.fail(WalletError.notInitialized)
        await screen.act()
        XCTAssertTrue(flow.isFindingMax)
        XCTAssertNil(flow.maxNotice)

        second.resolve(wallet.meltQuote(500, mint: FakePaymentWallet.beta, fee: 0))
        await screen.act()
        XCTAssertEqual(flow.amount.raw, "500")
        XCTAssertFalse(flow.isFindingMax)
    }

    func testABalanceUnderTheFeeSaysSo() async {
        wallet.fee = 2_000
        let flow = await open(addressPayment)
        await screen.act { $0.useMax() }
        XCTAssertEqual(flow.maxNotice, AmountNote(
            text: "This mint's balance can't cover the network fee for this payment. Choose another mint.",
            severity: .caution
        ))
        XCTAssertEqual(flow.amount.raw, "")
    }

    func testMaxForACashuRequestIsTheWholeBalance() async {
        let flow = await open(request(nil))
        await screen.act { $0.useMax() }
        XCTAssertEqual(flow.amount.raw, "1000")
        XCTAssertTrue(wallet.calls.isEmpty)
    }

    // MARK: - Quote

    func testAnInvoiceOpensOnItsReviewWithNoAmountToGoBackTo() async {
        let flow = await open(invoicePayment)
        await screen.act { $0.start() }
        XCTAssertEqual(flow.step, .confirm)
        XCTAssertFalse(flow.canChangeAmount)
        XCTAssertEqual(wallet.calls, ["invoice invoice - alpha"], "The invoice carries the amount; asked for once")
        XCTAssertEqual(flow.meltQuote?.amount, 100)
        XCTAssertFalse(flow.isWorking)
    }

    func testAQuoteAskedForBeforeBackDoesNotLand() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        let flow = await reviewAddress()
        XCTAssertTrue(flow.isQuotePending)
        XCTAssertTrue(flow.isWorking)
        await screen.act { $0.back() }
        XCTAssertEqual(flow.step, .amount)
        XCTAssertFalse(flow.isWorking)

        let next = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await next.value() }
        await type("50")
        await screen.act { $0.continueToReview() }
        late.resolve(wallet.meltQuote(100))
        await screen.act()
        XCTAssertTrue(flow.isQuotePending, "The quote for 100 is not the one for 50")
        XCTAssertTrue(flow.isWorking)
        next.resolve(wallet.meltQuote(50))
        await screen.act()
        XCTAssertEqual(flow.meltQuote?.amount, 50)
        XCTAssertFalse(flow.isWorking)
    }

    func testAFailedQuoteAskedForBeforeBackSaysNothing() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        let flow = await reviewAddress()
        await screen.act { $0.back() }
        late.fail(WalletError.notInitialized)
        await screen.act()
        XCTAssertNil(flow.reviewFailure)
    }

    func testAReviewReopenedWhileItFadedKeepsItsQuote() async {
        let flow = await reviewAddress()
        await screen.act { $0.back() }
        XCTAssertNil(flow.meltQuote, "Dropped once the review is gone")
        await screen.act { $0.continueToReview() }
        await screen.act { $0.reviewLeft() }
        XCTAssertNotNil(flow.meltQuote)
    }

    func testARefusalForBalanceOffersAnotherMintAndPickingOneQuotesThere() async {
        wallet.quote = { _, _ in throw WalletError.insufficientBalance }
        let flow = await reviewAddress()
        XCTAssertEqual(flow.reviewFailure?.showsMintAction, true)
        XCTAssertEqual(flow.shortMint?.id, FakePaymentWallet.alpha.id)

        wallet.quote = { [unowned self] in wallet.meltQuote($0, mint: $1) }
        await screen.act { $0.selectMint(FakePaymentWallet.beta) }
        XCTAssertNil(flow.reviewFailure)
        XCTAssertEqual(flow.meltQuote?.mintUrl, FakePaymentWallet.beta.url)
        XCTAssertEqual(flow.mint?.id, FakePaymentWallet.beta.id)
    }

    func testRetryQuoteAsksAgain() async {
        wallet.quote = { _, _ in throw WalletError.notInitialized }
        let flow = await reviewAddress()
        XCTAssertEqual(flow.reviewFailure, SendFailure(WalletError.notInitialized))
        XCTAssertFalse(flow.isQuotePending)

        display = AmountDisplayContext(preferredPrimary: .fiat, btcPrice: 100_000)
        await screen.act()
        XCTAssertNotNil(flow.reviewFailure, "A price arriving does not leave the review waiting for nothing")

        wallet.quote = { [unowned self] amount, _ in wallet.meltQuote(amount) }
        await screen.act { $0.retryQuote() }
        XCTAssertNil(flow.reviewFailure)
        XCTAssertEqual(flow.meltQuote?.amount, 100)
    }

    func testARailNoMintPaysHasNoQuote() async {
        let flow = await open(.melt(
            request: "offer", mode: .lightning, decoded: .bolt12(amountSats: 5, description: nil)
        ))
        XCTAssertEqual(flow.reviewFailure?.message.text, "No mint supports BOLT12 payments.")
        XCTAssertTrue(wallet.calls.isEmpty)
    }

    func testAnOnchainAddressIsQuotedAsOne() async {
        wallet.mints[0].supportedMeltMethods = [.bolt11, .onchain]
        await open(.melt(request: "bc1", mode: .onchain, decoded: .onchain("bc1")))
        await type("100")
        await screen.act { $0.continueToReview() }
        XCTAssertEqual(wallet.calls, ["onchain bc1 100 alpha"])
    }

    func testClosingTheScreenDropsItsQuoteAndMax() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        let flow = await reviewAddress()
        await screen.act { $0.stopPreparing() }
        late.resolve(wallet.meltQuote(100))
        await screen.act()
        XCTAssertNil(flow.meltQuote)
    }

    // MARK: - Lightning payment

    func testPayingSendsTheReviewedQuoteOnce() async {
        let paid = DeferredAnswer<MeltPaymentResult>()
        wallet.melt = { try await paid.value() }
        let flow = await reviewAddress()
        wallet.calls = []
        await screen.act {
            $0.pay()
            $0.pay()
        }
        XCTAssertTrue(flow.isPaying)
        XCTAssertEqual(flow.face, .confirm)

        paid.resolve(wallet.result())
        await screen.act()
        XCTAssertEqual(wallet.calls, ["melt quote-1 alpha"])
        XCTAssertEqual(flow.step, .sent(wallet.result()))
        XCTAssertFalse(flow.isPaying)
        XCTAssertNil(flow.awaitedQuoteID)
    }

    func testThereIsNothingToPayWhileTheQuoteIsOnItsWay() async {
        let late = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await late.value() }
        await reviewAddress().pay()
        XCTAssertEqual(wallet.calls, ["address alice@example.com 100 alpha"])
        late.resolve(wallet.meltQuote(100))
        await screen.act()
    }

    func testAPaymentRunsOnWhenItsScreenCloses() async {
        let paid = DeferredAnswer<MeltPaymentResult>()
        wallet.melt = { try await paid.value() }
        let flow = await reviewAddress()
        let payment = flow.pay()
        flow.stopPreparing()
        XCTAssertEqual(payment?.isCancelled, false)
        paid.resolve(wallet.result())
        await payment?.value
        XCTAssertEqual(flow.step, .sent(wallet.result()))
    }

    func testARetryPaysTheSameQuoteAgain() async {
        wallet.melt = { throw WalletError.notInitialized }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.step, .failed(SendFailure(WalletError.notInitialized)))
        await screen.act { $0.retryPayment() }
        XCTAssertEqual(flow.step, .confirm)
        XCTAssertEqual(flow.reviewFailure, SendFailure(WalletError.notInitialized), "The review still says why")

        wallet.melt = { [unowned self] in wallet.result() }
        await screen.act { $0.pay() }
        XCTAssertEqual(
            wallet.calls, ["address alice@example.com 100 alpha", "melt quote-1 alpha", "melt quote-1 alpha"]
        )
    }

    func testARefundedPaymentIsRetriedOnAFreshQuote() async {
        wallet.melt = { throw MeltPaymentRecoveryError.compensated(operationID: "op") }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.failure?.needsFreshQuote, true)

        let fresh = DeferredAnswer<MeltQuoteInfo>()
        wallet.quote = { _, _ in try await fresh.value() }
        flow.retryPayment()
        XCTAssertNil(flow.meltQuote, "The spent quote is gone at once")
        XCTAssertNil(flow.pay())
        fresh.resolve(wallet.meltQuote(100, id: "fresh"))
        await screen.act()
        wallet.melt = { [unowned self] in wallet.result() }
        await screen.act { $0.pay() }
        XCTAssertEqual(wallet.calls.last, "melt fresh alpha")
    }

    func testAPaymentTheMintIsSettlingIsFollowedToItsEnd() async {
        let outcome = DeferredAnswer<MeltFinalOutcome?>()
        wallet.outcome = { _ in try? await outcome.value() }
        wallet.melt = { [unowned self] in wallet.result(.pending) }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.awaitedQuoteID, "quote-1")
        XCTAssertEqual(flow.meltResult?.settlement, .pending)

        outcome.resolve(.paid(amount: 0, fee: 3))
        await screen.act()
        XCTAssertEqual(flow.step, .sent(MeltPaymentResult(
            preimage: "preimage", amount: 100, feePaid: 3, mintUrl: FakePaymentWallet.alpha.url
        )))
        XCTAssertNil(flow.awaitedQuoteID)
    }

    func testAPaymentTheMintNeverConfirmedMovesToItsRealOutcome() async {
        let outcome = DeferredAnswer<MeltFinalOutcome?>()
        wallet.outcome = { _ in try? await outcome.value() }
        wallet.melt = { throw FakePaymentWallet.unresolved }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.awaitedQuoteID, "quote-1")
        XCTAssertEqual(flow.failure?.message.awaitsMintConfirmation, true)

        outcome.resolve(.failed)
        await screen.act()
        XCTAssertNil(flow.awaitedQuoteID)
        XCTAssertEqual(flow.failure?.needsFreshQuote, true)
        XCTAssertEqual(flow.failure?.message.fundsReturned, true)
    }

    func testAnOutcomeForAPaymentNoLongerOnScreenIsIgnored() async {
        let outcome = DeferredAnswer<MeltFinalOutcome?>()
        wallet.outcome = { _ in try? await outcome.value() }
        wallet.melt = { throw FakePaymentWallet.unresolved }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        await screen.act { $0.retryPayment() }
        outcome.resolve(.paid(amount: 100, fee: 0))
        await screen.act()
        XCTAssertEqual(flow.step, .confirm)
    }

    func testAShortfallIsFinalOnlyWithNoOtherMintToPayFrom() async {
        wallet.melt = { throw WalletError.insufficientBalance }
        let flow = await reviewAddress()
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.failure.map(flow.isTerminal), false)
        wallet.mints = [FakePaymentWallet.alpha]
        XCTAssertEqual(flow.failure.map(flow.isTerminal), true)
    }

    func testEcashStillOutBlocksOnlyThePaymentItStopped() async {
        wallet.payRequest = {
            throw PendingSendRecovery(mintURL: FakePaymentWallet.alpha.url, unit: "sat", preventedNewSend: true)
        }
        let flow = await open(request(21))
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.recovery?.preventedNewSend, true)
        XCTAssertFalse(flow.isPaying)
        await screen.act { $0.recoveryIsWorking(true) }
        XCTAssertTrue(flow.isPaying, "The sheet stays while ecash is reclaimed")
        await screen.act { $0.recoveryIsWorking(false) }
        await screen.act { $0.returnToReview() }
        XCTAssertEqual(flow.step, .confirm)
        XCTAssertNil(flow.reviewFailure)
        XCTAssertFalse(flow.isPaying)
    }

    // MARK: - Cashu Request

    func testARequestIsPaidFromTheMintAndAmountOnTheReview() async {
        let flow = await open(request(nil))
        await type("21")
        guard case .loading = flow.feeEstimate else { return XCTFail("\(flow.feeEstimate)") }
        await elapse()
        XCTAssertEqual(flow.feeEstimate, .amount(key(21), sats: 3))
        await screen.act { $0.continueToReview() }
        XCTAssertEqual(wallet.calls, ["ppk alpha", "fee 21 alpha"], "Continue keeps the fee")

        await screen.act {
            $0.pay()
            $0.pay()
        }
        XCTAssertEqual(wallet.calls.filter { $0.hasPrefix("pay") }, ["pay 21 alpha"])
        XCTAssertEqual(flow.step, .sent(nil))
        wallet.mints[0].balance = 0
        XCTAssertEqual(flow.receipt.amount, 21)
        XCTAssertEqual(flow.receipt.payingMint?.id, FakePaymentWallet.alpha.id)
    }

    func testTheFeeOfAnOlderAmountDoesNotLand() async {
        let late = DeferredAnswer<UInt64?>()
        wallet.estimate = { try? await late.value() }
        let flow = await open(request(nil))
        await type("21")
        await elapse()
        wallet.estimate = { 0 }
        await type("22")
        late.resolve(9)
        await screen.act()
        XCTAssertEqual(flow.feeEstimate, .loading(key(22)))
        await elapse()
        XCTAssertEqual(flow.feeEstimate, .noFee(key(22)))
        await type("")
        XCTAssertEqual(flow.feeEstimate, .unrequested)
    }

    func testAMintLeftBehindIsNotAskedForItsFee() async {
        await open(request(nil))
        await type("21")
        await screen.act { $0.selectMint(FakePaymentWallet.beta) }
        await elapse()
        XCTAssertEqual(wallet.calls, ["ppk beta", "fee 21 beta"])
    }

    func testAMintWithoutInputFeesIsNotAskedForAnEstimate() async {
        wallet.ppk = 0
        let flow = await open(request(nil))
        await type("21")
        await elapse()
        XCTAssertEqual(flow.feeEstimate, .noFee(key(21)))
        await type("22")
        XCTAssertEqual(flow.feeEstimate, .noFee(key(22)))
        XCTAssertEqual(wallet.calls, ["ppk alpha"])
    }

    func testAFailedFeeIsAskedForAgainAfterAPayment() async {
        wallet.estimate = { nil }
        wallet.payRequest = { throw WalletError.notInitialized }
        let flow = await open(request(21))
        await elapse()
        XCTAssertEqual(flow.feeEstimate, .unavailable(key(21)))
        await screen.act { $0.pay() }
        wallet.estimate = { 2 }
        await screen.act { $0.retryPayment() }
        await elapse()
        XCTAssertEqual(flow.feeEstimate, .amount(key(21), sats: 2))
    }

    func testAPaymentUnderWayKeepsTheFeeItWasConfirmedWith() async {
        let paid = DeferredAnswer<Void>()
        wallet.payRequest = { try await paid.value() }
        let flow = await open(request(21))
        await elapse()
        await screen.act { $0.pay() }
        wallet.mints[0].balance = 0
        await screen.act()
        XCTAssertEqual(flow.feeEstimate, .amount(key(21), sats: 3))
        XCTAssertEqual(flow.receipt.payingMint?.id, FakePaymentWallet.alpha.id)
        paid.resolve(())
        await screen.act()
    }

    func testAMintOnTheWayIsPickedAddedAndPaysTheRequestOnce() async {
        let paid = DeferredAnswer<MeltPaymentResult?>()
        wallet.acquire = { try await paid.value() }
        let flow = await open(request(21, mints: ["https://gamma.example", "https://delta.example"]))
        await screen.act { $0.pay() }
        XCTAssertTrue(flow.isChoosingTargetMint, "Several mints to add: the user picks one")
        XCTAssertTrue(wallet.payments.isEmpty)

        await screen.act { $0.payThrough("https://delta.example") }
        await screen.act {
            $0.closeTargetMints()
            $0.payThrough("https://gamma.example")
            $0.pay()
        }
        XCTAssertEqual(wallet.payments, ["acquire 21 https://delta.example"])
        XCTAssertEqual(flow.selectedTargetMintURL, "https://delta.example")
        XCTAssertNil(flow.receipt.payingMint)
        XCTAssertEqual(flow.receipt.fundingFee?.isFree, false)

        paid.resolve(wallet.result(fee: 0))
        await screen.act()
        XCTAssertEqual(flow.step, .sent(nil))
        XCTAssertEqual(flow.receipt.fundingFee?.isFree, true)
        XCTAssertNotNil(flow.activeRouteExplanation)
    }

    func testAMintStillSettlingIsNoLostPayment() async {
        wallet.acquire = { [unowned self] in throw MintSettling(funding: wallet.result()) }
        let flow = await open(request(21, mints: ["https://gamma.example"]))
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.failure?.message, .caution(MintSettling.message))
        XCTAssertNotNil(flow.receipt.fundingFee?.text { "\($0)" })
    }

    func testAFundingMeltTheMintHasNotConfirmedIsNotFollowedAsThePayment() async {
        wallet.acquire = { throw FakePaymentWallet.unresolved }
        let flow = await open(request(21, mints: ["https://gamma.example"]))
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.failure?.message.awaitsMintConfirmation, true)
        XCTAssertNil(flow.awaitedQuoteID)
    }

    func testARequestInAnotherUnitIsNotPaid() async {
        let flow = await open(request(21, unit: "usd"))
        XCTAssertFalse(flow.canPayRequest)
        await screen.act { $0.pay() }
        XCTAssertEqual(flow.step, .confirm)
        XCTAssertTrue(wallet.payments.isEmpty)
        XCTAssertTrue(wallet.calls.isEmpty)
    }

    // MARK: - Top-up

    func testATopUpFromAnotherWalletPaysTheRequestOnce() async {
        let finish = DeferredAnswer<Void>()
        wallet.finishTopUp = { try await finish.value() }
        let (flow, topUp) = await openTopUp()
        XCTAssertEqual(flow.step, .confirm, "The review waits under the invoice")
        XCTAssertNil(flow.receipt.fundingFee)

        let followed = await follow(topUp)
        wallet.invoice.yield(WatchedMintQuote(quote: wallet.topUpQuote()))
        await screen.act()
        XCTAssertEqual(flow.topUpPhase, .awaitingPayment)
        wallet.invoice.yield(WatchedMintQuote(quote: wallet.topUpQuote(paid: 21)))
        await screen.act()
        XCTAssertEqual(flow.topUpPhase, .payingRequest)

        finish.resolve(())
        await followed.value
        XCTAssertEqual(flow.step, .sent(nil))
        XCTAssertNil(flow.topUp)
        XCTAssertEqual(flow.topUpPhase, .payingRequest, "The sheet slides away as it was")
        XCTAssertEqual(flow.receipt.topUp?.id, topUp.id)
        XCTAssertEqual(wallet.payments, ["acquire 21 https://gamma.example", "finish 21 https://gamma.example top-up"])
    }

    func testATopUpNoLongerWantedIsNotShown() async {
        wallet.acquire = { throw FakePaymentWallet.needsTopUp(FakePaymentWallet().topUpQuote()) }
        let flow = await open(request(nil, mints: ["https://gamma.example"]))
        await type("21")
        await screen.act { $0.continueToReview() }
        await screen.act { $0.pay() }
        XCTAssertNil(flow.topUp, "The review settles first")
        await screen.act { $0.back() }
        await elapse()
        XCTAssertNil(flow.topUp)
    }

    func testATopUpThatCanNoLongerBePaidSaysSo() async {
        let (flow, topUp) = await openTopUp()
        let followed = await follow(topUp)
        wallet.invoice.finish()
        await followed.value
        guard case .failed(let failure) = flow.topUpPhase else { return XCTFail("\(flow.topUpPhase)") }
        XCTAssertEqual(failure.message.text, "This top-up quote is no longer payable. Close it and try again.")
        XCTAssertEqual(wallet.payments.count, 1)
        flow.closeTopUp()
        XCTAssertEqual(flow.step, .confirm)
    }

    func testAPaidTopUpWhoseMintIsStillSettlingSaysSo() async {
        wallet.finishTopUp = { throw MintSettling() }
        let (flow, topUp) = await openTopUp()
        let followed = await follow(topUp)
        wallet.invoice.yield(WatchedMintQuote(quote: wallet.topUpQuote(paid: 21)))
        await followed.value
        XCTAssertEqual(flow.topUpPhase, .failed(.mintSettling))
        XCTAssertEqual(flow.step, .confirm)
        XCTAssertNotNil(flow.topUp)
    }

    func testAClosedTopUpStopsWaitingAndLeavesTheNextOneAlone() async {
        let finish = DeferredAnswer<Void>()
        wallet.finishTopUp = { try await finish.value() }
        let (flow, first) = await openTopUp()
        let followed = await follow(first)
        wallet.invoice.yield(WatchedMintQuote(quote: wallet.topUpQuote(paid: 21)))
        await screen.act()
        flow.closeTopUp()
        followed.cancel()

        await screen.act { $0.pay() }
        await elapse()
        XCTAssertNotNil(flow.topUp)
        finish.fail(WalletError.notInitialized)
        await followed.value
        XCTAssertEqual(flow.topUpPhase, .awaitingPayment)

        // Closed before its invoice was paid: nothing is minted for it.
        let second = await follow(flow.topUp!)
        second.cancel()
        await second.value
        XCTAssertEqual(flow.topUpPhase, .awaitingPayment)
        XCTAssertEqual(wallet.payments.filter { $0.hasPrefix("finish") }.count, 1)
    }

    func testAPaymentStartedSinceATopUpReportsItsOwnOutcome() async {
        let finish = DeferredAnswer<Void>()
        wallet.finishTopUp = { try await finish.value() }
        let (flow, topUp) = await openTopUp()
        let followed = await follow(topUp)
        wallet.invoice.yield(WatchedMintQuote(quote: wallet.topUpQuote(paid: 21)))
        await screen.act()
        flow.closeTopUp()

        let paid = DeferredAnswer<MeltPaymentResult?>()
        wallet.acquire = { try await paid.value() }
        await screen.act { $0.pay() }
        finish.resolve(())
        await followed.value
        XCTAssertEqual(flow.step, .sending)
        XCTAssertNil(flow.receipt.topUp)
        paid.fail(WalletError.notInitialized)
        await screen.act()
        XCTAssertEqual(flow.failure, SendFailure(WalletError.notInitialized))
    }

    // MARK: - Helpers

    private func key(_ amount: UInt64) -> CashuRequestFeeEstimateKey {
        CashuRequestFeeEstimateKey(request: "request", amountSats: amount, mintURL: FakePaymentWallet.alpha.url)
    }

    private func openTopUp() async -> (SendFlow, TopUpContext) {
        let quote = wallet.topUpQuote()
        wallet.acquire = { throw FakePaymentWallet.needsTopUp(quote) }
        let flow = await open(request(21, mints: ["https://gamma.example"]))
        await screen.act { $0.pay() }
        XCTAssertEqual(pauses.last?.length, .milliseconds(300))
        await elapse()
        return (flow, flow.topUp!)
    }

    /// The top-up's sheet is up and watches its invoice.
    private func follow(_ topUp: TopUpContext) async -> Task<Void, Never> {
        let flow = screen.flow
        let following = Task { await flow.followTopUp(topUp) }
        await settle()
        return following
    }
}

@MainActor
private final class FakePaymentWallet: SendFlowWallet {
    static let alpha = MintInfo(url: "https://alpha.example", name: "Alpha", isActive: true, balance: 1_000)
    static let beta = MintInfo(url: "https://beta.example", name: "Beta", isActive: false, balance: 500)
    static let unresolved = MeltPaymentRecoveryError.unresolved(
        quoteID: "quote-1", mintURL: alpha.url, operationID: "op"
    )

    static func needsTopUp(_ quote: MintQuoteInfo) -> NeedsExternalTopUp {
        NeedsExternalTopUp(targetQuote: quote, targetMintURL: "https://gamma.example", mintAmount: 21)
    }

    var mints = [alpha, beta]
    var activeMint: MintInfo? { mints.first(where: \.isActive) }

    var calls: [String] = []
    var payments: [String] = []
    var fee: UInt64 = 1
    var ppk: UInt64? = 100
    lazy var quote: (UInt64, MintInfo) async throws -> MeltQuoteInfo = { [unowned self] in meltQuote($0, mint: $1) }
    lazy var melt: () async throws -> MeltPaymentResult = { [unowned self] in result() }
    var outcome: (String) async -> MeltFinalOutcome? = { _ in nil }
    var estimate: () async -> UInt64? = { 3 }
    var payRequest: () async throws -> Void = {}
    var acquire: () async throws -> MeltPaymentResult? = { nil }
    var finishTopUp: () async throws -> Void = {}
    private(set) var invoice = AsyncStream<WatchedMintQuote>.makeStream().continuation

    func meltQuote(
        _ amount: UInt64, mint: MintInfo = alpha, id: String = "quote-1", fee: UInt64? = nil
    ) -> MeltQuoteInfo {
        MeltQuoteInfo(
            id: id, mintUrl: mint.url, amount: amount, feeReserve: fee ?? self.fee,
            paymentMethod: .bolt11, state: .unpaid, expiry: nil
        )
    }

    func result(
        _ settlement: MeltPaymentResult.Settlement = .settled, fee: UInt64 = 1
    ) -> MeltPaymentResult {
        MeltPaymentResult(
            preimage: "preimage", amount: 100, feePaid: fee, mintUrl: Self.alpha.url, settlement: settlement
        )
    }

    func topUpQuote(paid: UInt64 = 0) -> MintQuoteInfo {
        MintQuoteInfo(
            id: "top-up", request: "invoice", amount: 21, isAmountless: false, paymentMethod: .bolt11,
            state: .pending, expiry: nil, createdAt: nil, mintURL: "https://gamma.example", amountPaid: paid
        )
    }

    private func name(_ url: String?) -> String {
        url?.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: ".example", with: "") ?? "-"
    }

    private func quoted(_ amount: UInt64?, at url: String?) async throws -> MeltQuoteInfo {
        try await quote(amount ?? 100, mints.first { $0.url == url } ?? Self.alpha)
    }

    func routeForCashuPaymentRequest(
        _ summary: CashuPaymentRequestSummary, rawContent: String
    ) -> CashuRequestRoute { .payWithEcash(summary) }

    func createMeltQuote(request: String, amount: UInt64?, preferredMintURL: String?) async throws -> MeltQuoteInfo {
        calls.append("invoice \(request) \(amount.map(String.init) ?? "-") \(name(preferredMintURL))")
        return try await quoted(amount, at: preferredMintURL)
    }

    func createHumanReadableMeltQuote(
        address: String, amount: UInt64, preferredMintURL: String?
    ) async throws -> MeltQuoteInfo {
        calls.append("address \(address) \(amount) \(name(preferredMintURL))")
        return try await quoted(amount, at: preferredMintURL)
    }

    func createOnchainMeltQuote(
        address: String, amount: UInt64, preferredMintURL: String?
    ) async throws -> MeltQuoteInfo {
        calls.append("onchain \(address) \(amount) \(name(preferredMintURL))")
        return try await quoted(amount, at: preferredMintURL)
    }

    func meltTokens(quoteId: String, mintUrl: String?) async throws -> MeltPaymentResult {
        calls.append("melt \(quoteId) \(name(mintUrl))")
        return try await melt()
    }

    func awaitMeltFinalOutcome(quoteID: String) async -> MeltFinalOutcome? { await outcome(quoteID) }

    func mintInputFeePpk(mintURL: String) async -> UInt64? {
        calls.append("ppk \(name(mintURL))")
        return ppk
    }

    func estimateCashuPaymentFee(amountSats: UInt64, mintURL: String) async -> UInt64? {
        calls.append("fee \(amountSats) \(name(mintURL))")
        return await estimate()
    }

    func payCashuPaymentRequest(
        encoded: String, customAmountSats: UInt64?, preferredMintURL: String?
    ) async throws {
        calls.append("pay \(customAmountSats.map(String.init) ?? "-") \(name(preferredMintURL))")
        try await payRequest()
    }

    func addMintAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary, amount: UInt64, targetMintURL: String,
        onStage: (AddMintPayStage) -> Void
    ) async throws -> MeltPaymentResult? {
        payments.append("acquire \(amount) \(targetMintURL)")
        return try await acquire()
    }

    func watchMintQuote(
        quoteID: String, confirmationOwner: ReceiveConfirmationOwner?
    ) -> AsyncStream<WatchedMintQuote> {
        XCTAssertNil(confirmationOwner)
        let (stream, continuation) = AsyncStream<WatchedMintQuote>.makeStream()
        invoice = continuation
        return stream
    }

    func finishTopUpAndPayCashuRequest(
        _ summary: CashuPaymentRequestSummary, amount: UInt64, targetMintURL: String, targetQuoteId: String
    ) async throws {
        payments.append("finish \(amount) \(targetMintURL) \(targetQuoteId)")
        try await finishTopUp()
    }
}
