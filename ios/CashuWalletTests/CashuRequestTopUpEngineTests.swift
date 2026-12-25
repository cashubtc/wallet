import XCTest
@testable import CashuWallet

/// Android parity: `CashuRequestTopUpEngineTest.kt`.
@MainActor
final class CashuRequestTopUpEngineTests: XCTestCase {
    private let wallet = FakeWallet()

    func testARequestIsFundedFromAnotherMintIssuedAndPaid() async throws {
        let funding = try await wallet.pay()

        XCTAssertEqual(funding?.preimage, "funding-1")
        XCTAssertEqual(wallet.payments, [100])
        XCTAssertEqual(wallet.targetBalance, 0)
    }

    func testTryingAgainWhileTheMintIsStillIssuingResumesTheFundedTopUp() async throws {
        wallet.mintIssues = false
        let settling = await wallet.failure() as? MintSettling
        XCTAssertEqual(settling?.funding?.preimage, "funding-1")
        let stillSettling = await wallet.failure()
        XCTAssertTrue(stillSettling is MintSettling)

        wallet.mintIssues = true
        let funding = try await wallet.pay()

        XCTAssertEqual(wallet.topUpQuotes.count, 1)
        XCTAssertEqual(wallet.fundingAttempts, 1)
        XCTAssertEqual(funding?.preimage, "funding-1")
        XCTAssertEqual(wallet.payments, [100])
    }

    func testTryingAgainAfterASweepIssuedTheTopUpPaysWithoutFundingItAgain() async throws {
        wallet.mintIssues = false
        _ = await wallet.failure()
        wallet.mintIssues = true
        _ = wallet.issue("top-up-0")

        let funding = try await wallet.pay()

        XCTAssertEqual(funding?.preimage, "funding-1")
        XCTAssertEqual(wallet.fundingAttempts, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    /// The mint took the payment and its answer was lost, so nobody knows yet
    /// whether it paid.
    func testAnUnresolvedFundingIsWaitedForNotRepeated() async throws {
        wallet.fundingFailure = .unresolved(quoteID: "funding-0", mintURL: FakeWallet.source, operationID: "melt")
        let unresolved = await wallet.failure() as? MeltPaymentRecoveryError
        XCTAssertNotNil(unresolved?.unresolvedQuote)
        wallet.fundingFailure = nil

        let settling = await wallet.failure()
        XCTAssertTrue(settling is MintSettling)
        XCTAssertEqual(wallet.fundingAttempts, 1)

        wallet.markPaid("top-up-0")
        _ = try await wallet.pay()

        XCTAssertEqual(wallet.fundingAttempts, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    func testAFundingThatEndedUnpaidIsMadeAgainForTheSameInvoice() async throws {
        wallet.fundingFailure = .unresolved(quoteID: "funding-0", mintURL: FakeWallet.source, operationID: "melt")
        _ = await wallet.failure()
        wallet.fundingFailure = nil
        wallet.endedUnpaid = true

        _ = try await wallet.pay()

        XCTAssertEqual(wallet.topUpQuotes.count, 1)
        XCTAssertEqual(wallet.fundingAttempts, 2)
        XCTAssertEqual(wallet.payments, [100])
    }

    func testAFundingWhoseMoneyCameBackIsMadeAgainAtOnce() async throws {
        wallet.fundingFailure = .compensated(operationID: "melt")
        let compensated = await wallet.failure() as? MeltPaymentRecoveryError
        XCTAssertEqual(compensated?.retryRequiresFreshQuote, true)
        wallet.fundingFailure = nil

        _ = try await wallet.pay()

        XCTAssertEqual(wallet.topUpQuotes.count, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    func testAnExternalTopUpKeepsItsInvoiceUntilThatIsPaid() async throws {
        wallet.sourceBalance = 0
        let first = await wallet.failure() as? NeedsExternalTopUp
        let reopened = await wallet.failure() as? NeedsExternalTopUp
        XCTAssertEqual(first?.targetQuote.id, "top-up-0")
        XCTAssertEqual(reopened?.targetQuote.id, "top-up-0")

        wallet.markPaid("top-up-0")
        try await wallet.engine.finishAndPay(
            encoded: "request", amount: 100, targetMintURL: FakeWallet.target, quoteID: "top-up-0"
        )
        XCTAssertEqual(wallet.payments, [100])
    }

    func testAnExternalTopUpWhoseInvoiceRanOutGetsAnother() async throws {
        wallet.sourceBalance = 0
        wallet.invoiceExpiry = 1
        let first = await wallet.failure() as? NeedsExternalTopUp
        let renewed = await wallet.failure() as? NeedsExternalTopUp
        XCTAssertEqual(first?.targetQuote.id, "top-up-0")
        XCTAssertEqual(renewed?.targetQuote.id, "top-up-1")
    }

    func testAnExternalTopUpPaidAfterItsSheetClosedPaysTheRequest() async throws {
        wallet.sourceBalance = 0
        _ = await wallet.failure()
        wallet.markPaid("top-up-0")

        let funding = try await wallet.pay()

        XCTAssertNil(funding)
        XCTAssertEqual(wallet.topUpQuotes.count, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    /// The balance it read last can be the one from before the issuance.
    func testAResumedTopUpPaysForItsAmountWithoutMeasuringAgain() async throws {
        wallet.mintIssues = false
        _ = await wallet.failure()
        wallet.issuesAfterAttempts = 2
        wallet.measuredBalance = 0

        _ = try await wallet.pay()

        XCTAssertEqual(wallet.fundingAttempts, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    func testAResumedTopUpLeavesOnlyTheRestOfARaisedAmountToFund() async throws {
        wallet.mintIssues = false
        _ = await wallet.failure()
        wallet.issuesAfterAttempts = 2

        _ = try await wallet.pay(500)

        XCTAssertEqual(wallet.topUpQuotes.values.compactMap(\.amount).sorted(), [100, 400])
        XCTAssertEqual(wallet.payments, [500])
    }

    func testAnInvoiceThatRanOutUncheckedIsKeptUntilThereIsAnother() async throws {
        wallet.sourceBalance = 0
        wallet.invoiceExpiry = 1
        _ = await wallet.failure()
        wallet.mintAnswers = false
        let offline = await wallet.failure()
        XCTAssertTrue(offline is URLError)

        // Someone had paid it in time.
        wallet.markPaid("top-up-0")
        wallet.mintAnswers = true
        _ = try await wallet.pay()

        XCTAssertEqual(wallet.topUpQuotes.count, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    /// Its ecash is spent or still at the mint; either way it is no longer the
    /// top-up's failure.
    func testAPaymentThatFailsAfterIssuanceIsNotReportedAsStillSettling() async throws {
        wallet.paymentFailure = URLError(.badServerResponse)
        let refused = await wallet.failure()
        XCTAssertTrue(refused is URLError)
        wallet.paymentFailure = nil

        _ = try await wallet.pay()

        XCTAssertEqual(wallet.fundingAttempts, 1)
        XCTAssertEqual(wallet.payments, [100])
    }

    func testASecondRequestHasATopUpOfItsOwn() async throws {
        wallet.mintIssues = false
        _ = await wallet.failure()
        wallet.mintIssues = true

        _ = try await wallet.engine.acquireAndPay(
            encoded: "another request", amount: 100, targetMintURL: FakeWallet.target
        )

        XCTAssertEqual(wallet.topUpQuotes.count, 2)
    }

    func testOnlyTheFirstAndTheLastWaitIgnoreAFailingMintsBackoff() async {
        wallet.mintIssues = false
        _ = await wallet.failure()

        let last = CashuRequestTopUpEngine.issuanceAttempts - 1
        XCTAssertEqual(wallet.forced, (0...last).map { $0 == 0 || $0 == last })
        XCTAssertEqual(
            wallet.pauses, Array(repeating: CashuRequestTopUpEngine.issuanceInterval, count: last)
        )
    }

    @MainActor
    private final class FakeWallet {
        static let source = "https://source.example"
        static let target = "https://target.example"

        var topUpQuotes: [String: MintQuoteInfo] = [:]
        var payments: [UInt64] = []
        var forced: [Bool] = []
        var pauses: [Duration] = []
        var fundingAttempts = 0
        var invoiceExpiry: UInt64?
        var sourceBalance: UInt64 = 1_000
        var targetBalance: UInt64 = 0
        var mintIssues = true
        /// Makes the mint issue again at this attempt from now.
        var issuesAfterAttempts = 0
        var mintAnswers = true
        /// What the wallet reads as its balance, when that is not up to date.
        var measuredBalance: UInt64?
        var fundingFailure: MeltPaymentRecoveryError?
        var endedUnpaid = false
        var paymentFailure: Error?
        private let topUps = CashuRequestTopUpEngine.TopUps()

        /// A new one for every attempt, like the wallet makes them.
        var engine: CashuRequestTopUpEngine {
            CashuRequestTopUpEngine(
                topUps: topUps,
                shortfall: { amount, _ in
                    let held = self.measuredBalance ?? self.targetBalance
                    return amount > held ? amount - held : 0
                },
                createTopUpQuote: { amount, mintURL in
                    guard self.mintAnswers else { throw URLError(.notConnectedToInternet) }
                    let quote = MintQuoteInfo(
                        id: "top-up-\(self.topUpQuotes.count)", request: "invoice", amount: amount,
                        isAmountless: false, paymentMethod: .bolt11, state: .pending, expiry: self.invoiceExpiry,
                        createdAt: nil, mintURL: mintURL
                    )
                    self.topUpQuotes[quote.id] = quote
                    return quote
                },
                fundingSource: { amount, _ in
                    guard self.sourceBalance >= amount else { return nil }
                    return MintInfo(url: Self.source, name: "Source", isActive: true, balance: self.sourceBalance)
                },
                createFundingQuote: { _, mintURL in
                    MeltQuoteInfo(
                        id: "funding-\(self.fundingAttempts)", mintUrl: mintURL, amount: 100, feeReserve: 2,
                        paymentMethod: .bolt11, state: .unpaid, expiry: nil
                    )
                },
                fund: { _, _ in
                    self.fundingAttempts += 1
                    if let failure = self.fundingFailure { throw failure }
                    self.markPaid("top-up-\(self.topUpQuotes.count - 1)")
                    return MeltPaymentResult(
                        preimage: "funding-\(self.fundingAttempts)", amount: 100, feePaid: 1, mintUrl: Self.source
                    )
                },
                fundingEndedUnpaid: { _ in self.endedUnpaid },
                issue: { quoteID, force in
                    self.forced.append(force)
                    if self.issuesAfterAttempts > 0 {
                        self.issuesAfterAttempts -= 1
                        self.mintIssues = self.issuesAfterAttempts == 0
                    }
                    return self.issue(quoteID)
                },
                pay: { _, amount, _ in
                    if let failure = self.paymentFailure { throw failure }
                    guard self.targetBalance >= amount else { return XCTFail("Insufficient balance") }
                    self.targetBalance -= amount
                    self.payments.append(amount)
                },
                pause: { self.pauses.append($0) }
            )
        }

        func pay(_ amount: UInt64 = 100) async throws -> MeltPaymentResult? {
            try await engine.acquireAndPay(encoded: "request", amount: amount, targetMintURL: Self.target)
        }

        func failure() async -> Error? {
            do {
                _ = try await pay()
                return nil
            } catch {
                return error
            }
        }

        func markPaid(_ quoteID: String) {
            let amount = topUpQuotes[quoteID]?.amount ?? 0
            topUpQuotes[quoteID]?.amountPaid = amount
            topUpQuotes[quoteID]?.state = .paid
        }

        func issue(_ quoteID: String) -> MintQuoteInfo? {
            if mintIssues, mintAnswers, let quote = topUpQuotes[quoteID], quote.mintableAmount > 0 {
                targetBalance += quote.mintableAmount
                topUpQuotes[quoteID]?.amountIssued = quote.amountPaid
                topUpQuotes[quoteID]?.state = .issued
            }
            return topUpQuotes[quoteID]
        }
    }
}
