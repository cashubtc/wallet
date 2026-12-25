import Cdk
import XCTest
@testable import CashuWallet

@MainActor
final class FocusedMintQuoteMonitorTests: XCTestCase {
    func testDetailMonitoringIncludesSettledOffersButExcludesPaidInvoicesAndOutgoingPayments() {
        func transaction(
            status: WalletTransaction.TransactionStatus,
            invoice: String,
            type: WalletTransaction.TransactionType = .incoming
        ) -> WalletTransaction {
            WalletTransaction(
                id: "payment", amount: 21, type: type, kind: .lightning, date: Date(),
                status: status, invoice: invoice, quoteId: "quote"
            )
        }
        XCTAssertEqual(transaction(status: .pending, invoice: "lnbc1").mintQuoteIdForStatusRefresh, "quote")
        XCTAssertEqual(transaction(status: .expired, invoice: "lnbc1").mintQuoteIdForStatusRefresh, "quote")
        XCTAssertEqual(transaction(status: .completed, invoice: "LNO1").mintQuoteIdForStatusRefresh, "quote")
        XCTAssertNil(transaction(status: .completed, invoice: "lnbc1").mintQuoteIdForStatusRefresh)
        XCTAssertNil(transaction(status: .pending, invoice: "lno1", type: .outgoing).mintQuoteIdForStatusRefresh)
    }

    func testChecksOnlyDisplayedInvoiceImmediatelyAndStopsAfterIssuance() async {
        let monitor = FocusedMintQuoteMonitor()
        var ids: [String] = []
        var intervals: [Duration] = []
        await monitor.monitor(quoteID: "displayed", refresh: { id in
            XCTAssertTrue(monitor.isActive)
            ids.append(id)
            return self.quote(method: .bolt11, paid: 21, issued: ids.count == 1 ? 0 : 21)
        }, sleep: { interval in
            intervals.append(interval)
        })

        XCTAssertEqual(ids, ["displayed", "displayed"])
        XCTAssertEqual(intervals, [.seconds(5)])
        XCTAssertFalse(monitor.isActive)
    }

    func testPreviouslyPaidReusableOfferKeepsCheckingForLaterPayments() async {
        let monitor = FocusedMintQuoteMonitor()
        var checks = 0
        var intervals: [Duration] = []
        await monitor.monitor(quoteID: "displayed", refresh: { _ in
            checks += 1
            // An issued BOLT12 counter is a baseline, never a terminal state.
            return self.quote(method: .bolt12, paid: checks == 1 ? 10 : 31,
                              issued: checks == 1 ? 10 : 31)
        }, sleep: { interval in
            intervals.append(interval)
            if intervals.count == 2 { throw CancellationError() }
        })

        XCTAssertEqual(checks, 2)
        XCTAssertEqual(intervals, [.seconds(5), .seconds(6)])
        XCTAssertFalse(monitor.isActive)
    }

    func testCancellationReleasesFocusAndReopeningChecksImmediately() async {
        let monitor = FocusedMintQuoteMonitor()
        let sleeping = expectation(description: "Waiting between checks")
        var ids: [String] = []
        let task = Task {
            await monitor.monitor(quoteID: "first", refresh: { id in
                ids.append(id)
                return nil // Missing/temporarily unavailable quote keeps retrying.
            }, sleep: { _ in
                sleeping.fulfill()
                try await Task.sleep(for: .seconds(60))
            })
        }
        await fulfillment(of: [sleeping], timeout: 2)
        XCTAssertTrue(monitor.isActive)
        task.cancel()
        await task.value
        XCTAssertFalse(monitor.isActive)

        await monitor.monitor(quoteID: "second", refresh: { id in
            ids.append(id)
            return self.quote(method: .bolt11, paid: 21, issued: 21)
        }, sleep: { _ in XCTFail("Settled invoice must stop") })
        XCTAssertEqual(ids, ["first", "second"])
        XCTAssertFalse(monitor.isActive)
    }

    func testExpiredUnpaidInvoiceStopsButPaidUnissuedInvoiceKeepsRetrying() async {
        let monitor = FocusedMintQuoteMonitor()
        await monitor.monitor(quoteID: "displayed", refresh: { _ in
            self.quote(method: .bolt11, expiry: 1)
        }, sleep: { _ in XCTFail("Expired unpaid invoice must stop") })

        var checks = 0
        await monitor.monitor(quoteID: "displayed", refresh: { _ in
            checks += 1
            return self.quote(method: .bolt11, paid: 21, issued: checks == 1 ? 0 : 21, expiry: 1)
        }, sleep: { _ in })
        XCTAssertEqual(checks, 2)
    }

    func testOnchainDepositKeepsCheckingAfterExpiry() async {
        let monitor = FocusedMintQuoteMonitor()
        var checks = 0
        await monitor.monitor(quoteID: "displayed", refresh: { _ in
            checks += 1
            return self.quote(method: .onchain, paid: checks == 1 ? 0 : 21,
                              issued: checks == 1 ? 0 : 21, expiry: 1)
        }, sleep: { interval in XCTAssertEqual(interval, .seconds(30)) })
        XCTAssertEqual(checks, 2)
        XCTAssertFalse(monitor.isActive)
    }

    func testThePollSlowsDownForAnIdleQuoteAndNotForOneThatWaitsToBeIssued() {
        let idle = quote(method: .bolt12, paid: 5, issued: 5)
        var intervals: [Duration] = []
        for _ in 0..<12 {
            intervals.append(FocusedMintQuoteMonitor.pollInterval(for: idle, after: intervals.last))
        }
        XCTAssertEqual(intervals, (5...15).map { .seconds($0) } + [.seconds(15)])

        let paid = quote(method: .bolt11, paid: 5, expiry: 1)
        XCTAssertEqual(FocusedMintQuoteMonitor.pollInterval(for: paid, after: .seconds(15)), .seconds(5))
        let address = quote(method: .onchain)
        XCTAssertEqual(FocusedMintQuoteMonitor.pollInterval(for: address, after: .seconds(30)), .seconds(30))
        // An unreachable mint reports no method to go by.
        XCTAssertEqual(FocusedMintQuoteMonitor.pollInterval(for: nil, after: .seconds(5)), .seconds(6))
    }

    func testAPaymentTheSubscriptionReportsFirstIsIssuedWithoutWaitingForThePoll() async {
        let wallet = FakeWallet(quote(method: .bolt11))
        wallet.pollLimit = 0
        let (changes, signal) = AsyncStream.makeStream(of: Void.self)
        let screen = Screen(wallet.watch(changes))
        await eventually { wallet.checks == 1 && !screen.updates.isEmpty }

        wallet.pay(21)
        signal.yield()
        await screen.reading.value

        XCTAssertEqual(wallet.issued, [21])
        XCTAssertFalse(screen.updates[0].isPaid)
        XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true)
        XCTAssertEqual(screen.updates.last?.isIssuing, false)
        XCTAssertFalse(wallet.monitor.isActive)
    }

    func testAPaymentThePollFindsFirstIsNotIssuedAgainWhenTheSubscriptionReportsIt() async {
        let wallet = FakeWallet(quote(method: .bolt12))
        wallet.pollLimit = 1
        wallet.beforeCheck = { if wallet.checks == 2 { wallet.pay(21) } }
        let (changes, signal) = AsyncStream.makeStream(of: Void.self)
        let screen = Screen(wallet.watch(changes))
        await eventually { wallet.issued == [21] }

        signal.yield()
        await eventually { wallet.checks == 3 }

        XCTAssertEqual(wallet.issued, [21])
        await screen.close()
    }

    func testThePollGoesOnBesideASubscriptionThatIsSilentOrOver() async {
        let (silent, _) = AsyncStream.makeStream(of: Void.self)
        for subscription in [silent, AsyncStream { $0.finish() }] {
            let wallet = FakeWallet(quote(method: .bolt11))
            wallet.beforeCheck = { if wallet.checks == 4 { wallet.pay(21) } }
            await Screen(wallet.watch(subscription)).reading.value

            XCTAssertEqual(wallet.checks, 4)
            XCTAssertEqual(wallet.issued, [21])
        }
    }

    func testUpdatesThatArriveDuringACheckLeadToOneMoreCheck() async {
        let wallet = FakeWallet(quote(method: .bolt11))
        wallet.pollLimit = 0
        let (changes, signal) = AsyncStream.makeStream(of: Void.self)
        let mintAnswers = Gate()
        wallet.beforeCheck = { await mintAnswers.wait() }
        let screen = Screen(wallet.watch(changes))
        await eventually { wallet.checks == 1 }

        for _ in 0..<3 { signal.yield() }
        await settle()
        mintAnswers.open()
        await settle()

        XCTAssertEqual(wallet.checks, 2)
        await screen.close()
    }

    func testAnInvoiceEndsUnpaidOnlyOnceItsMintSaysSoAfterItRanOut() async {
        let wallet = FakeWallet(quote(method: .bolt11, expiry: 7))
        // The mint cannot be reached when the invoice runs out.
        wallet.answers = { wallet.clock < 6 || wallet.clock > 20 }
        let screen = Screen(wallet.watch())
        await screen.reading.value

        XCTAssertEqual(screen.updates.last?.isPaid, false)
        // Answered at 0 s and 5 s, unanswered at 11 s and 18 s, then answered.
        XCTAssertEqual(wallet.clock, 26)
    }

    func testAnInvoicePaidInTimeIsIssuedAfterItRanOut() async {
        let wallet = FakeWallet(quote(method: .bolt11, expiry: 7))
        wallet.failuresBeforeIssuance = 2
        wallet.beforeCheck = { if wallet.checks == 2 { wallet.pay(21) } }
        let screen = Screen(wallet.watch())
        await screen.reading.value

        XCTAssertEqual(wallet.issued, [21])
        XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true)
        // Found at 5 s, and tried again after the shortest wait each time.
        XCTAssertEqual(wallet.clock, 15)
    }

    func testAnOfferStaysWatchedThroughRepeatedPayments() async {
        let wallet = FakeWallet(quote(method: .bolt12))
        wallet.pollLimit = 9
        let payments: [Int: UInt64] = [2: 10, 5: 5, 8: 5]
        wallet.beforeCheck = { if let amount = payments[wallet.checks] { wallet.pay(amount) } }
        let screen = Screen(wallet.watch())
        await eventually { wallet.checks == 10 }

        XCTAssertEqual(wallet.issued, [10, 5, 5])
        XCTAssertEqual(screen.updates.last?.quote.amountIssued, 20)
        XCTAssertTrue(wallet.monitor.isActive)
        await screen.close()
        XCTAssertFalse(wallet.monitor.isActive)
    }

    func testAnAddressPaidAgainWhileItIsBeingIssuedIsIssuedInFull() async {
        let wallet = FakeWallet(quote(method: .onchain))
        wallet.beforeIssuance = { if wallet.issued.isEmpty { wallet.pay(500) } }
        wallet.pay(1_000)
        let screen = Screen(wallet.watch())
        await screen.reading.value

        XCTAssertEqual(wallet.issued, [1_000, 500])
        XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true)
    }

    func testTwoWatchersOfOneQuoteBothSeeItIssuedOnce() async {
        let wallet = FakeWallet(quote(method: .bolt11))
        wallet.beforeCheck = {
            XCTAssertEqual(wallet.monitor.watchedQuoteIDs, ["displayed"])
            if wallet.checks == 4 { wallet.pay(21) }
        }
        let screens = [Screen(wallet.watch()), Screen(wallet.watch())]
        for screen in screens { await screen.reading.value }

        XCTAssertEqual(wallet.issued, [21])
        for screen in screens { XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true) }
        XCTAssertFalse(wallet.monitor.isActive)
    }

    func testOneWatcherLeavingDoesNotEndTheOther() async {
        let wallet = FakeWallet(quote(method: .bolt11))
        wallet.pollLimit = 0
        let (changes, signal) = AsyncStream.makeStream(of: Void.self)
        let leaving = Screen(wallet.watch())
        let staying = Screen(wallet.watch(changes))
        await eventually { wallet.checks == 2 }

        await leaving.close()
        XCTAssertEqual(wallet.monitor.watchedQuoteIDs, ["displayed"])
        wallet.pay(21)
        signal.yield()
        await staying.reading.value

        XCTAssertEqual(staying.updates.last?.quote.hasSettledPayment, true)
    }

    func testAQuoteIssuedBySomeoneElseEndsTheWatchWithoutWaitingForThePoll() async {
        let wallet = FakeWallet(quote(method: .bolt11))
        wallet.pollLimit = 0
        let screen = Screen(wallet.watch())
        await eventually { wallet.checks == 1 }

        wallet.pay(21)
        _ = await wallet.reconcile() // A pull to refresh.
        await screen.reading.value

        XCTAssertEqual(wallet.checks, 2)
        XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true)
    }

    func testASightingIsKeptThroughTheChecksThatFollowIt() async {
        let wallet = FakeWallet(quote(method: .onchain))
        wallet.pollLimit = 0
        let sighting = OnchainPaymentObservation(txid: "txid", amount: 1_000, confirmed: false, confirmations: 0)
        let (changes, signal) = AsyncStream.makeStream(of: Void.self)
        let screen = Screen(wallet.watch(changes))
        await eventually { wallet.checks == 1 }

        wallet.monitor.publishDeposit(sighting, for: wallet.quote)
        await eventually { screen.updates.last?.deposit == sighting }
        wallet.pay(1_000)
        signal.yield()
        await screen.reading.value

        XCTAssertEqual(screen.updates.last?.deposit, sighting)
        XCTAssertEqual(screen.updates.last?.quote.hasSettledPayment, true)
    }

    /// CDK keeps a subscription open until its last reference goes, so a watch
    /// that ends must not wait for the mint's next update.
    func testAClosedWatchLetsGoOfASilentSubscription() async {
        final class SilentSubscription: MintQuoteSubscription {
            func tryRecv() async throws -> NotificationPayload? { nil }
        }
        weak var subscription: SilentSubscription?
        let reading = Task {
            for await _ in AsyncStream.mintQuoteUpdates(quoteID: "displayed", subscribe: {
                let opened = SilentSubscription()
                subscription = opened
                return opened
            }) {}
        }
        await eventually { subscription != nil }

        reading.cancel()
        await eventually { subscription == nil }
    }

    /// What the wallet does for a check: ask, issue what is paid, and publish
    /// each step. `clock` moves on by every wait of the poll.
    @MainActor
    private final class FakeWallet {
        private(set) lazy var monitor = FocusedMintQuoteMonitor(
            now: { Date(timeIntervalSince1970: TimeInterval(self.clock)) }
        )
        var quote: MintQuoteInfo
        var clock: Int64 = 0
        var checks = 0
        var issued: [UInt64] = []
        var failuresBeforeIssuance = 0
        /// How often the poll fires before it only waits.
        var pollLimit = 100
        var answers: () -> Bool = { true }
        var beforeCheck: () async -> Void = {}
        var beforeIssuance: () -> Void = {}
        private var lane = Task<MintQuoteInfo?, Never> { nil }

        init(_ quote: MintQuoteInfo) { self.quote = quote }

        func pay(_ amount: UInt64) {
            quote.amountPaid += amount
            quote.state = .paid
        }

        func watch(_ changes: AsyncStream<Void>...) -> AsyncStream<WatchedMintQuote> {
            monitor.watch(quoteID: quote.id, changes: changes, refresh: { _ in await self.reconcile() }, sleep: { wait in
                guard self.pollLimit > 0 else { return try await Task.sleep(for: .seconds(60)) }
                self.pollLimit -= 1
                self.clock += wait.components.seconds
            })
        }

        /// One at a time, like the wallet's lane.
        func reconcile() async -> MintQuoteInfo? {
            let previous = lane
            let next = Task { () -> MintQuoteInfo? in
                _ = await previous.value
                return await check()
            }
            lane = next
            return await next.value
        }

        private func check() async -> MintQuoteInfo? {
            checks += 1
            await beforeCheck()
            guard answers() else { return nil }
            if quote.mintableAmount > 0 {
                monitor.publish(quote, retryStatus: MintQuoteRetryStatus(), isIssuing: true)
                let amount = quote.mintableAmount
                beforeIssuance()
                if failuresBeforeIssuance > 0 {
                    failuresBeforeIssuance -= 1
                } else {
                    issued.append(amount)
                    quote.amountIssued += amount
                }
            }
            monitor.publish(quote, retryStatus: MintQuoteRetryStatus(), isIssuing: false)
            return quote
        }
    }

    /// A screen that shows a watched quote.
    @MainActor
    private final class Screen {
        private(set) var updates: [WatchedMintQuote] = []
        private(set) var reading = Task<Void, Never> {}

        init(_ watch: AsyncStream<WatchedMintQuote>) {
            reading = Task { for await update in watch { self.updates.append(update) } }
        }

        func close() async {
            reading.cancel()
            await reading.value
            await Task { try? await Task.sleep(for: .milliseconds(20)) }.value
        }
    }

    @MainActor
    private final class Gate {
        private var isOpen = false
        private var waiting: [CheckedContinuation<Void, Never>] = []

        func wait() async {
            if !isOpen { await withCheckedContinuation { waiting.append($0) } }
        }

        func open() {
            isOpen = true
            waiting.forEach { $0.resume() }
            waiting = []
        }
    }

    private func eventually(
        _ condition: () -> Bool, file: StaticString = #filePath, line: UInt = #line
    ) async {
        let deadline = Date().addingTimeInterval(5)
        while !condition(), Date() < deadline { try? await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition(), file: file, line: line)
    }

    private func settle() async {
        try? await Task.sleep(for: .milliseconds(50))
    }

    private func quote(
        method: PaymentMethodKind, paid: UInt64 = 0, issued: UInt64 = 0, expiry: UInt64? = nil
    ) -> MintQuoteInfo {
        MintQuoteInfo(
            id: "displayed", request: "request", amount: nil, isAmountless: true,
            paymentMethod: method, state: paid > issued ? .paid : paid > 0 ? .issued : .pending,
            expiry: expiry, createdAt: nil, amountPaid: paid, amountIssued: issued
        )
    }
}
