import XCTest
@testable import CashuWallet

/// Asking for a payment driven without its screen: what is requested, what a
/// late answer may touch, and the receipt.
@MainActor
final class ReceiveRequestFlowTests: XCTestCase {
    private var wallet: FakeReceiveWallet!
    private var store: CashuRequestStore!
    private var screen: Screen!
    /// While set, every pause the flow is in lasts until `elapse`.
    private var holdsPauses = false
    private var pauses: [DeferredAnswer<Void>] = []

    private let alpha = FakeReceiveWallet.alpha
    private let beta = FakeReceiveWallet.beta

    override func setUp() async throws {
        wallet = FakeReceiveWallet()
        let suite = "ReceiveRequestFlowTests"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defaults.removePersistentDomain(forName: suite)
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        store = CashuRequestStore(userDefaults: defaults)
        holdsPauses = false
        pauses = []
    }

    // MARK: - The screen

    /// The flow with the effects its screen gives it.
    @MainActor
    private final class Screen {
        private struct Seen: Equatable {
            let mint: String?
            let describesOffers: Bool
            let unit: String
            /// The request face, by its quote.
            let request: String?
        }

        let flow: ReceiveRequestFlow
        private var seen: Seen

        init(_ flow: ReceiveRequestFlow) {
            self.flow = flow
            seen = Self.look(at: flow)
        }

        private static func look(at flow: ReceiveRequestFlow) -> Seen {
            Seen(
                mint: flow.mint?.id, describesOffers: flow.supportsOfferDescription, unit: flow.unit,
                request: flow.step == .request ? flow.quote?.id : nil
            )
        }

        func open() async {
            flow.start()
            if flow.step == .request { flow.present() }
            await act()
        }

        func act(_ action: (ReceiveRequestFlow) -> Void = { _ in }) async {
            action(flow)
            for _ in 0..<5 {
                let now = Self.look(at: flow), before = seen
                seen = now
                if now.mint != before.mint { flow.mintChanged() }
                if now.describesOffers != before.describesOffers { flow.offerContextChanged() }
                if now.unit != before.unit { flow.offerContextChanged() }
                if now.request != nil, now.request != before.request { flow.present() }
                flow.typedAmount = flow.typedAmount.reexpressed(unit: flow.amount.unit, display: flow.amount.display)
                await settle()
            }
        }
    }

    @discardableResult
    private func open(_ quote: MintQuoteInfo? = nil) async -> ReceiveRequestFlow {
        let flow = ReceiveRequestFlow(
            wallet: wallet,
            requestStore: store,
            quote: quote,
            display: { AmountDisplayContext() },
            pause: { [unowned self] length in
                XCTAssertEqual(length, .milliseconds(1))
                guard holdsPauses else { return }
                let end = DeferredAnswer<Void>()
                pauses.append(end)
                try await end.value()
            }
        )
        screen = Screen(flow)
        await screen.open()
        return flow
    }

    /// Ends every pause the flow is in.
    private func elapse() async {
        let ending = pauses
        pauses = []
        ending.forEach { $0.resolve(()) }
        await screen.act()
    }

    private func type(_ raw: String) async {
        await screen.act { $0.type($0.amount.withRaw(raw)) }
    }

    /// The wallet's watches of `quote` report.
    private func report(
        _ quote: MintQuoteInfo, retry: MintQuoteRetryState = .none, isIssuing: Bool = false,
        deposit: OnchainPaymentObservation? = nil
    ) async {
        wallet.report(WatchedMintQuote(
            quote: quote, retryStatus: MintQuoteRetryStatus(state: retry), isIssuing: isIssuing, deposit: deposit
        ))
        await screen.act()
    }

    private func quote(
        _ id: String, _ method: PaymentMethodKind, amount: UInt64? = nil, unit: String = "sat"
    ) -> MintQuoteInfo {
        FakeReceiveWallet.quote(id, method, amount: amount, unit: unit)
    }

    private func paid(_ quote: MintQuoteInfo, _ total: UInt64) -> MintQuoteInfo {
        var quote = quote
        quote.state = .issued
        quote.amountPaid = total
        quote.amountIssued = total
        return quote
    }

    private func owed(_ quote: MintQuoteInfo, _ amount: UInt64) -> MintQuoteInfo {
        var quote = quote
        quote.state = .paid
        quote.amountPaid = quote.amountIssued + amount
        return quote
    }

    private func sighting(_ confirmations: Int) -> OnchainPaymentObservation {
        OnchainPaymentObservation(txid: "txid", amount: 500, confirmed: true, confirmations: confirmations)
    }

    // MARK: - Making a request

    func testTheTypedAmountIsRequestedInItsUnitAtThePickedMint() async {
        let flow = await open()
        await screen.act { $0.selectUnit("usd") }
        await type("5")
        await screen.act { $0.createRequest() }
        XCTAssertEqual(wallet.calls, ["create bolt11 500 usd alpha -"], "In cents")
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(flow.quote?.id, "quote-1")
        XCTAssertFalse(flow.isCreating)
        XCTAssertEqual(flow.unit, "usd")
    }

    func testAnotherMintIsForThisReceiveAndStartsOnItsOwnUnit() async {
        let flow = await open()
        await type("21")
        await screen.act { $0.selectMint(FakeReceiveWallet.beta) }
        XCTAssertEqual(flow.amount.raw, "21", "The same unit keeps the amount")
        await screen.act { $0.createRequest() }
        XCTAssertEqual(wallet.calls, ["create bolt11 21 sat beta -"])

        wallet.calls = []
        let another = await open()
        await screen.act { $0.selectUnit("usd") }
        await type("5")
        await screen.act { $0.selectMint(FakeReceiveWallet.beta) }
        XCTAssertEqual(another.unit, "sat")
        XCTAssertEqual(another.amount.raw, "", "Five dollars are not five sats")
    }

    func testNothingIsRequestedWithoutAnAmount() async {
        let flow = await open()
        XCTAssertFalse(flow.canCreate)
        await screen.act { $0.createRequest() }
        XCTAssertEqual(flow.step, .input)
        XCTAssertFalse(flow.isCreating)
        XCTAssertTrue(wallet.calls.isEmpty)
    }

    func testARailWithoutAnAmountRequestsAtOnceAndReusesWhatIsStillOpen() async {
        wallet.address = quote("address", .onchain)
        let flow = await open()
        await type("21")
        await screen.act { $0.selectMethod(.onchain) }
        XCTAssertEqual(wallet.calls, ["reuse address alpha"])
        XCTAssertEqual(flow.quote?.id, "address")

        wallet.calls = []
        await screen.act { $0.newAddress() }
        XCTAssertEqual(wallet.calls, ["create onchain - sat alpha -"], "Not the old one again")

        wallet.calls = []
        wallet.offer = quote("offer", .bolt12)
        let offer = await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(wallet.calls, ["reuse offer sat alpha -"])
        XCTAssertEqual(offer.quote?.id, "offer")
        wallet.calls = []
        await screen.act { $0.newReusableOffer() }
        XCTAssertEqual(wallet.calls, ["create bolt12 - sat alpha -"])
    }

    func testAMintWithoutTheKeypadsMethodLandsOnOneItHas() async {
        wallet.mints = [FakeReceiveWallet.mint("Alpha", methods: [.onchain])]
        let flow = await open()
        XCTAssertEqual(flow.method, .onchain)
        XCTAssertTrue(wallet.calls.isEmpty)

        wallet.mints = [FakeReceiveWallet.mint("Alpha", methods: [.bolt12])]
        let offers = await open()
        XCTAssertTrue(offers.isAmountlessOffer)
        XCTAssertTrue(offers.canCreate)
        await screen.act { $0.createRequest() }
        XCTAssertEqual(wallet.calls, ["create bolt12 - sat alpha -"])
    }

    func testTypingADigitTakesOverFromAnOfferForAny() async {
        wallet.mints = [FakeReceiveWallet.mint("Alpha", methods: [.bolt12])]
        let flow = await open()
        await type("21")
        XCTAssertFalse(flow.isAmountlessOffer)
        await screen.act { $0.createRequest() }
        XCTAssertEqual(wallet.calls, ["create bolt12 21 sat alpha -"])
    }

    func testTheLatestRequestWinsOverASlowerOne() async {
        let slow = DeferredAnswer<MintQuoteInfo>()
        let latest = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await slow.value() }
        let flow = await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        wallet.create = { try await latest.value() }
        await screen.act { $0.selectMethod(.onchain) }

        slow.resolve(quote("slow", .bolt12))
        await screen.act()
        XCTAssertEqual(flow.step, .input)
        XCTAssertTrue(flow.isCreating, "The latest is still being made")

        latest.resolve(quote("latest", .onchain))
        await screen.act()
        XCTAssertEqual(flow.quote?.id, "latest")
        XCTAssertFalse(flow.isCreating)
    }

    func testASlowerRequestThatFailsSaysNothing() async {
        let slow = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await slow.value() }
        let flow = await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        wallet.create = nil
        await screen.act { $0.selectMethod(.onchain) }
        slow.fail(WalletError.notInitialized)
        await screen.act()
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(flow.quote?.paymentMethod, .onchain)
    }

    func testARequestReplacedInTheBeatBeforeItLandsIsDropped() async {
        holdsPauses = true
        let flow = await open()
        await type("21")
        await screen.act { $0.createRequest() }
        XCTAssertEqual(pauses.count, 1)
        await screen.act { $0.close() }
        await elapse()
        XCTAssertEqual(flow.step, .input)
        XCTAssertNil(flow.quote)
    }

    func testARequestOnScreenStaysUntilTheNextOneLands() async {
        let flow = await open(quote("offer", .bolt12))
        let pending = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await pending.value() }
        await screen.act { $0.setOfferAmount(500) }
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(flow.quote?.id, "offer")
        XCTAssertTrue(flow.isCreating)
        XCTAssertEqual(wallet.watched, [], "The one being replaced is not watched")
        pending.resolve(quote("fixed", .bolt12, amount: 500))
        await screen.act()
        XCTAssertEqual(flow.quote?.id, "fixed")
        XCTAssertEqual(wallet.watched, ["fixed"])
    }

    func testClosingStopsTheWaiting() async {
        let pending = DeferredAnswer<MintQuoteInfo>()
        let flow = await open(quote("address", .onchain))
        wallet.create = { try await pending.value() }
        await screen.act { $0.newAddress() }
        XCTAssertEqual(wallet.watched, ["address"], "The old address")
        await screen.act { $0.close() }
        XCTAssertFalse(flow.isCreating)
        XCTAssertEqual(wallet.watched, [])
        pending.resolve(quote("late", .onchain))
        await screen.act()
        XCTAssertEqual(flow.quote?.id, "address")
    }

    // MARK: - Failure

    func testTryAgainAsksForTheSameRequest() async {
        wallet.create = { throw WalletError.notInitialized }
        let flow = await open()
        await type("21")
        await screen.act { $0.createRequest() }
        XCTAssertEqual(flow.failure?.title, "Couldn't Create Invoice")
        XCTAssertFalse(flow.isCreating)
        await screen.act { $0.dismissFailure() }
        XCTAssertEqual(flow.step, .input)
        XCTAssertEqual(flow.amount.raw, "21")

        await screen.act { $0.createRequest() }
        wallet.create = nil
        wallet.calls = []
        await screen.act { $0.tryAgain() }
        XCTAssertEqual(wallet.calls, ["create bolt11 21 sat alpha -"])
        XCTAssertEqual(flow.step, .request)
    }

    func testAFailedChangeLeavesTheOfferAndIsRetriedAtItsMint() async {
        var dollars = quote("offer", .bolt12, unit: "usd")
        dollars.mintURL = beta.url
        let flow = await open(dollars)
        wallet.create = { throw WalletError.notInitialized }
        await screen.act { $0.setOfferAmount(500) }
        XCTAssertNotNil(flow.failure)
        XCTAssertEqual(wallet.watched, [])
        await screen.act { $0.tryAgain() }
        XCTAssertEqual(wallet.calls, Array(repeating: "create bolt12 500 usd beta -", count: 2))

        await screen.act { $0.dismissFailure() }
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(flow.quote?.id, "offer")
        XCTAssertEqual(wallet.watched, ["offer"], "Back on screen, it is watched again")
    }

    func testAnOfferIsRetriedAtTheMintItWasAskedOf() async {
        wallet.create = { throw WalletError.notInitialized }
        await open()
        await screen.act { $0.selectUnit("usd") }
        await screen.act { $0.selectMethod(.reusableAny) }
        wallet.calls = []
        wallet.mints = [FakeReceiveWallet.gamma, alpha].map {
            var mint = $0
            mint.isActive = mint.name == "Gamma"
            return mint
        }
        await screen.act { $0.tryAgain() }
        XCTAssertEqual(wallet.calls, ["reuse offer usd alpha -", "create bolt12 - usd alpha -"])
    }

    func testTryAgainNeverHandsOutTheOldAddress() async {
        wallet.address = quote("address", .onchain)
        let flow = await open(quote("address", .onchain))
        wallet.create = { throw WalletError.notInitialized }
        await screen.act { $0.newAddress() }
        XCTAssertEqual(flow.failure?.title, "Couldn't Create Address")
        await screen.act { $0.tryAgain() }
        XCTAssertEqual(wallet.calls, Array(repeating: "create onchain - sat alpha -", count: 2))
    }

    // MARK: - The payment

    func testAReceiptNeedsIssuedEcash() async {
        let invoice = quote("invoice", .bolt11, amount: 21)
        let flow = await open(invoice)
        await report(owed(invoice, 21))
        XCTAssertEqual(flow.quote?.mintableAmount, 21)
        await report(owed(invoice, 21), isIssuing: true)
        XCTAssertTrue(flow.isIssuing)
        await report(owed(invoice, 21), retry: .retryScheduled)
        await report(owed(invoice, 21), isIssuing: true)
        XCTAssertEqual(flow.retryStatus.state, .retryScheduled, "Kept until this try has ended")
        await report(paid(invoice, 21), isIssuing: true)
        XCTAssertEqual(flow.step, .request, "Issuing still runs")

        await report(paid(invoice, 21))
        XCTAssertEqual(flow.step, .received(.init(amount: 21, unit: "sat", mintName: "Alpha", method: .bolt11)))
        XCTAssertFalse(flow.isIssuing)
        XCTAssertEqual(wallet.watched, [])
    }

    func testAReceiptOfARequestReplacedInTheMeantimeIsDropped() async {
        let offer = quote("offer", .bolt12)
        let flow = await open(offer)
        holdsPauses = true
        await report(paid(offer, 21))
        XCTAssertEqual(pauses.count, 1)
        await screen.act { $0.newReusableOffer() }
        holdsPauses = false
        await elapse()
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(flow.quote?.id, "quote-1")
    }

    func testAReusableOfferCountsEachPaymentOnce() async {
        let offer = quote("offer", .bolt12)
        let flow = await open(paid(offer, 100))
        await report(paid(offer, 100))
        XCTAssertEqual(flow.step, .request, "What was paid before is not news")

        await report(paid(offer, 121))
        XCTAssertEqual(flow.receipt?.amount, 21)
        await screen.act { $0.returnToRequest() }
        XCTAssertEqual(flow.step, .request)
        XCTAssertEqual(wallet.watched, ["offer"])
        await report(paid(offer, 121))
        XCTAssertEqual(flow.step, .request, "The same payment does not come up again")
        await report(paid(offer, 130))
        XCTAssertEqual(flow.receipt?.amount, 9)
    }

    func testAnotherOfferStartsItsOwnCount() async {
        let flow = await open(paid(quote("offer", .bolt12), 100))
        let fixed = quote("fixed", .bolt12, amount: 50)
        wallet.create = { fixed }
        await screen.act { $0.setOfferAmount(50) }
        await report(paid(fixed, 50))
        XCTAssertEqual(flow.receipt?.amount, 50)
    }

    func testAPaymentToAReplacedAddressStillLands() async {
        let old = quote("old", .onchain)
        let flow = await open(old)
        await screen.act { $0.newAddress() }
        XCTAssertEqual(wallet.watched, ["old", "quote-1"])
        await report(owed(old, 500))
        XCTAssertEqual(flow.step, .request, "Not issued yet")
        XCTAssertEqual(flow.quote?.id, "quote-1")

        await report(paid(old, 500))
        XCTAssertEqual(flow.receipt, .init(amount: 500, unit: "sat", mintName: "Alpha", method: .onchain))
        XCTAssertEqual(wallet.watched, [])
    }

    func testAnAddressReplacedTwiceIsWatchedOnce() async {
        await open(quote("old", .onchain))
        let pending = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await pending.value() }
        await screen.act { $0.newAddress() }
        await screen.act { $0.newAddress() }
        XCTAssertEqual(wallet.watched, ["old"])
        await screen.act { $0.close() }
        XCTAssertEqual(wallet.watched, [])
    }

    func testAnAddressThatWasPaidIsNotWatchedAgain() async {
        await open(paid(quote("address", .onchain), 500))
        await screen.act { $0.newAddress() }
        XCTAssertEqual(wallet.watched, ["quote-1"])
    }

    func testARequestMadeWhileAReceiptIsUpWaitsBehindIt() async {
        let old = quote("old", .onchain)
        let flow = await open(old)
        let pending = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await pending.value() }
        await screen.act { $0.newAddress() }
        await report(paid(old, 500))
        XCTAssertEqual(flow.receipt?.amount, 500)
        pending.resolve(quote("new", .onchain))
        await screen.act()
        XCTAssertEqual(flow.receipt?.amount, 500, "The receipt stays")
        XCTAssertFalse(flow.isCreating)
    }

    func testAReceiptUnderAFailureWaitsForIt() async {
        let old = quote("old", .onchain)
        let flow = await open(old)
        wallet.create = { throw WalletError.notInitialized }
        await screen.act { $0.newAddress() }
        await report(paid(old, 500))
        XCTAssertNotNil(flow.failure)
        await screen.act { $0.dismissFailure() }
        XCTAssertEqual(flow.step, .received(.init(amount: 500, unit: "sat", mintName: "Alpha", method: .onchain)))
    }

    func testOneReceiptAtATime() async {
        let old = quote("old", .onchain)
        let flow = await open(old)
        await screen.act { $0.newAddress() }
        let new = quote("quote-1", .onchain)
        holdsPauses = true
        await report(paid(old, 500))
        await report(paid(new, 700))
        XCTAssertEqual(pauses.count, 2)
        // The second swap would run in the same turn as the first.
        await elapse()
        XCTAssertEqual(flow.receipt?.amount, 500)
        XCTAssertEqual(flow.quote?.id, "old")
    }

    func testAnUpdateUnderAReceiptChangesNothing() async {
        let offer = quote("offer", .bolt12)
        let flow = await open(offer)
        holdsPauses = true
        await report(paid(offer, 21))
        wallet.report(WatchedMintQuote(quote: paid(offer, 50)))
        holdsPauses = false
        await elapse()
        XCTAssertEqual(flow.receipt?.amount, 21)
        await screen.act { $0.returnToRequest() }
        await report(paid(offer, 50))
        XCTAssertEqual(flow.receipt?.amount, 29, "The payment missed meanwhile has its own")
    }

    // MARK: - Issuing again

    func testOneRetryAtATimeAndItShowsAtOnce() async {
        let invoice = quote("invoice", .bolt11, amount: 21)
        let flow = await open(invoice)
        await screen.act { $0.retryIssuing() }
        XCTAssertTrue(wallet.calls.isEmpty, "Nothing was paid")
        await report(owed(invoice, 21), retry: .needsAttention)
        XCTAssertEqual(flow.retryStatus.state, .needsAttention)

        let answer = DeferredAnswer<MintQuoteReconciliationResult?>()
        wallet.refresh = { try? await answer.value() }
        await screen.act {
            $0.retryIssuing()
            $0.retryIssuing()
        }
        XCTAssertEqual(wallet.calls, ["refresh invoice forced"])
        XCTAssertTrue(flow.isIssuing)
        answer.resolve(nil)
        await screen.act()
        XCTAssertFalse(flow.isIssuing, "A failed one can be tried again")
    }

    func testARetryThatWorkedStaysUpUntilItsReceipt() async {
        let invoice = quote("invoice", .bolt11, amount: 21)
        let flow = await open(invoice)
        await report(owed(invoice, 21), retry: .needsAttention)
        let settled = paid(invoice, 21)
        wallet.refresh = { MintQuoteReconciliationResult(observed: settled) }
        await screen.act { $0.retryIssuing() }
        XCTAssertTrue(flow.isIssuing)
        await report(settled)
        XCTAssertEqual(flow.receipt?.amount, 21)
    }

    func testARetryOfAReplacedOfferLeavesTheNextOneAlone() async {
        let offer = quote("offer", .bolt12)
        let flow = await open(offer)
        await report(owed(offer, 21), retry: .needsAttention)
        let answer = DeferredAnswer<MintQuoteReconciliationResult?>()
        wallet.refresh = { try? await answer.value() }
        await screen.act { $0.retryIssuing() }
        await screen.act { $0.newReusableOffer() }
        XCTAssertFalse(flow.isIssuing)
        await report(owed(quote("quote-1", .bolt12), 5), isIssuing: true)
        answer.resolve(nil)
        await screen.act()
        XCTAssertTrue(flow.isIssuing)
    }

    // MARK: - An on-chain deposit

    func testAReopenedAddressStartsFromItsLastSighting() async {
        wallet.sighting = sighting(2)
        let address = quote("address", .onchain)
        let flow = await open(address)
        XCTAssertEqual(flow.depositStatus, .confirming(amount: 500, confirmations: 2))
        await report(address)
        XCTAssertEqual(
            flow.depositStatus, .confirming(amount: 500, confirmations: 2), "An update without a sighting keeps the last"
        )
        await report(address, deposit: sighting(3))
        XCTAssertEqual(flow.depositStatus, .confirming(amount: 500, confirmations: 3))

        wallet.sighting = nil
        let pending = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await pending.value() }
        await screen.act { $0.newAddress() }
        XCTAssertEqual(flow.quote?.id, "address")
        XCTAssertEqual(flow.depositStatus, .waiting, "The address gives up its deposit when it is replaced")
        pending.resolve(quote("new", .onchain))
        await screen.act()
        XCTAssertEqual(flow.quote?.id, "new")
        XCTAssertEqual(flow.depositStatus, .waiting, "A new address has none")
    }

    // MARK: - Expiry

    func testARequestCountsDownToItsExpiry() async {
        let flow = await open(FakeReceiveWallet.quote("invoice", .bolt11, amount: 21, expiry: .now + 60))
        (1...50).forEach { _ in flow.countDown() }
        XCTAssertGreaterThan(flow.expiryTimeRemaining, 0)
        XCTAssertFalse(flow.isExpired)
        (1...12).forEach { _ in flow.countDown() }
        XCTAssertTrue(flow.isExpired)

        let pending = DeferredAnswer<MintQuoteInfo>()
        wallet.create = { try await pending.value() }
        await screen.act { $0.newAddress() }
        XCTAssertFalse(flow.isExpired, "Over while the next request is made")
        pending.resolve(quote("next", .onchain))
        await screen.act()
        XCTAssertFalse(flow.isExpired, "The next request has its own")
        XCTAssertEqual(flow.expiryTimeRemaining, 0)

        let reopened = await open(FakeReceiveWallet.quote("old", .bolt11, amount: 21, expiry: .now - 60))
        XCTAssertTrue(reopened.isExpired)
        screen.flow.close()
    }

    // MARK: - The reusable offer

    func testAnOfferOnScreenJoinsHistory() async {
        await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(store.requests.map(\.quoteId), ["quote-1"])
        XCTAssertNotNil(store.requests.first?.lastPresentedAt)
        await screen.act { $0.newAddress() }
        XCTAssertEqual(store.requests.count, 1, "Only offers are kept as requests")
    }

    func testADescriptionMintsAFreshOfferAndIsRememberedForTheNextVisit() async {
        await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        wallet.calls = []
        await screen.act { $0.setOfferDescription("  Coffee  ") }
        XCTAssertEqual(wallet.calls, ["reuse offer sat alpha Coffee", "create bolt12 - sat alpha Coffee"])

        await open()
        wallet.calls = []
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(wallet.calls.first, "reuse offer sat alpha Coffee")
        wallet.calls = []
        await screen.act { $0.setOfferDescription(" ") }
        XCTAssertEqual(wallet.calls.first, "reuse offer sat alpha -")
    }

    func testADescriptionKeepsAFixedAmount() async {
        await open(quote("offer", .bolt12, amount: 500))
        await screen.act { $0.setOfferDescription("Coffee") }
        XCTAssertEqual(wallet.calls, ["create bolt12 500 sat alpha Coffee"])

        // CDK fills in what an offer for any amount has been paid.
        var any = quote("any", .bolt12)
        any = MintQuoteInfo(
            id: any.id, request: any.request, amount: 21, isAmountless: true, paymentMethod: .bolt12,
            state: .pending, expiry: nil, createdAt: nil, mintURL: any.mintURL
        )
        await open(any)
        wallet.calls = []
        await screen.act { $0.setOfferDescription("Tea") }
        XCTAssertEqual(wallet.calls.first, "reuse offer sat alpha Tea")
    }

    func testADescriptionBelongsToItsMintAndUnitAndNeedsTheMintsSupport() async {
        await open()
        await screen.act { $0.selectMethod(.reusableAny) }
        await screen.act { $0.setOfferDescription("Coffee") }

        await open()
        wallet.calls = []
        await type("21")
        await screen.act { $0.createRequest() }
        XCTAssertEqual(wallet.calls, ["create bolt11 21 sat alpha -"], "An invoice does not carry it")

        await open()
        await screen.act { $0.selectUnit("usd") }
        wallet.calls = []
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(wallet.calls.first, "reuse offer usd alpha -")

        await open()
        await screen.act { $0.selectMint(FakeReceiveWallet.gamma) }
        wallet.calls = []
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(wallet.calls.first, "reuse offer sat gamma -")

        await open()
        wallet.mints = [FakeReceiveWallet.mint("Alpha", methods: [.bolt11, .bolt12], describesOffers: false)]
        await screen.act()
        wallet.calls = []
        await screen.act { $0.selectMethod(.reusableAny) }
        XCTAssertEqual(wallet.calls.first, "reuse offer sat alpha -")
    }

    func testTheOfferOnScreenIsStillWatchedWhenItIsAskedForAgain() async {
        let any = quote("any", .bolt12)
        wallet.offer = any
        let flow = await open(any)
        await screen.act { $0.setOfferAmount(nil) }
        XCTAssertEqual(wallet.calls, ["reuse offer sat alpha -"])
        XCTAssertEqual(wallet.watched, ["any"])
        await report(paid(any, 21))
        XCTAssertEqual(flow.receipt?.amount, 21)
    }
}

@MainActor
private final class FakeReceiveWallet: ReceiveRequestFlowWallet {
    static func mint(
        _ name: String, methods: [PaymentMethodKind], units: [String] = ["sat"], isActive: Bool = true,
        describesOffers: Bool = true
    ) -> MintInfo {
        var mint = MintInfo(
            url: "https://\(name.lowercased()).example", name: name, isActive: isActive, balance: 0, units: units
        )
        mint.mintUnits = units
        mint.supportedMintMethods = methods
        mint.supportsBolt12MintDescription = describesOffers
        return mint
    }

    static let alpha = mint("Alpha", methods: [.bolt11, .bolt12, .onchain], units: ["sat", "usd"])
    static let beta = mint("Beta", methods: [.bolt11], isActive: false)
    static let gamma = mint("Gamma", methods: [.bolt11, .bolt12], isActive: false)

    static func quote(
        _ id: String, _ method: PaymentMethodKind, amount: UInt64? = nil, unit: String = "sat", expiry: Date? = nil
    ) -> MintQuoteInfo {
        MintQuoteInfo(
            id: id, request: "request-\(id)", amount: amount, isAmountless: amount == nil, paymentMethod: method,
            state: .pending, expiry: expiry.map { UInt64($0.timeIntervalSince1970.rounded(.up)) }, createdAt: nil,
            unit: unit, mintURL: alpha.url
        )
    }

    var mints = [alpha, beta, gamma]
    var activeMint: MintInfo? { mints.first(where: \.isActive) }

    var calls: [String] = []
    var create: (() async throws -> MintQuoteInfo)?
    var refresh: () async -> MintQuoteReconciliationResult? = { nil }
    var offer: MintQuoteInfo?
    var address: MintQuoteInfo?
    var sighting: OnchainPaymentObservation?
    private var made = 0
    private var watches: [UUID: (quoteID: String, updates: AsyncStream<WatchedMintQuote>.Continuation)] = [:]

    /// The quotes that are being watched.
    var watched: [String] { watches.values.map(\.quoteID).sorted() }

    func report(_ update: WatchedMintQuote) {
        for watch in watches.values where watch.quoteID == update.quote.id { watch.updates.yield(update) }
    }

    private func name(_ url: String?) -> String {
        mints.first { $0.url == url }?.name.lowercased() ?? "-"
    }

    func createMintQuote(
        amount: UInt64?, method: PaymentMethodKind, targetMintURL: String?, unit: String, description: String?
    ) async throws -> MintQuoteInfo {
        calls.append(
            "create \(method) \(amount.map(String.init) ?? "-") \(unit) \(name(targetMintURL)) \(description ?? "-")"
        )
        if let create { return try await create() }
        made += 1
        var quote = Self.quote("quote-\(made)", method, amount: amount, unit: unit)
        quote.mintURL = targetMintURL
        quote.description = description
        return quote
    }

    func existingAmountlessOffer(mintURL: String, unit: String, description: String?) async throws -> MintQuoteInfo? {
        calls.append("reuse offer \(unit) \(name(mintURL)) \(description ?? "-")")
        return offer
    }

    func existingOnchainMintQuote(mintURL: String?) async throws -> MintQuoteInfo? {
        calls.append("reuse address \(name(mintURL))")
        return address
    }

    func watchMintQuote(
        quoteID: String, confirmationOwner: ReceiveConfirmationOwner?
    ) -> AsyncStream<WatchedMintQuote> {
        XCTAssertEqual(confirmationOwner, .inFlow)
        let id = UUID()
        let (stream, updates) = AsyncStream<WatchedMintQuote>.makeStream()
        watches[id] = (quoteID, updates)
        updates.onTermination = { _ in Task { @MainActor in self.watches[id] = nil } }
        return stream
    }

    func refreshPendingMintQuote(
        quoteId: String, confirmationOwner: ReceiveConfirmationOwner?, force: Bool
    ) async -> MintQuoteReconciliationResult? {
        XCTAssertEqual(confirmationOwner, .inFlow)
        calls.append("refresh \(quoteId)\(force ? " forced" : "")")
        return await refresh()
    }

    func mintQuoteRetryStatus(quoteID: String) -> MintQuoteRetryStatus { MintQuoteRetryStatus() }
    func storedOnchainObservation(quoteId: String) -> OnchainPaymentObservation? { sighting }
    func refreshOnchainConfirmations(mintURL: String) async {}
    func loadTransactions(includeRemoteObservations: Bool) async {}
}
