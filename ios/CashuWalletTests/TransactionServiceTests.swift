import XCTest
import Cdk
@testable import CashuWallet

@MainActor
final class TransactionServiceTests: XCTestCase {
    private var service: TransactionService!
    private var walletStore: CashuWallet.WalletStore!

    override func setUp() {
        super.setUp()
        walletStore = WalletStore(storage: InMemoryStorage())
        service = TransactionService(
            walletRepository: { nil },
            walletDatabase: { nil },
            getTrackedMintUrls: { [] },
            walletStore: walletStore
        )
    }

    func testHomeActivityShowsPendingOutgoingEcashAlongsideCompletedPayments() {
        let now = Date()
        var completedIncoming = transaction(
            id: "received-via-request",
            status: .completed,
            date: now.addingTimeInterval(-10),
            type: .incoming
        )
        completedIncoming.cashuRequestId = "request"
        let completedOutgoing = transaction(
            id: "sent",
            status: .completed,
            date: now
        )
        let pending = transaction(
            id: "pending-request",
            status: .pending,
            date: now.addingTimeInterval(10)
        )
        let failed = transaction(
            id: "failed",
            status: .failed,
            date: now.addingTimeInterval(20)
        )
        let expired = transaction(
            id: "expired",
            status: .expired,
            date: now.addingTimeInterval(30)
        )

        let pendingReceive = transaction(id: "pending-receive", status: .pending,
                                         date: now.addingTimeInterval(40), type: .incoming)
        let recent = HomeActivity.recentTransactions(
            from: [completedIncoming, pending, pendingReceive, failed, completedOutgoing, expired],
            limit: 5
        )

        XCTAssertEqual(recent.map(\.id), ["pending-request", "sent", "received-via-request"])
        XCTAssertEqual(
            HomeActivity.recentTransactions(
                from: [completedIncoming, completedOutgoing],
                limit: 1
            ).map(\.id),
            ["sent"]
        )
    }

    func testPendingLightningPaymentIsNotTitledPaidUntilItSettles() {
        var payment = WalletTransaction(id: "melt", amount: 21, type: .outgoing, kind: .lightning,
                                        date: Date(), memo: nil, status: .pending)
        XCTAssertTrue(payment.isPendingLightningPayment)
        XCTAssertEqual(payment.displayTitle, "Lightning payment")
        XCTAssertEqual(payment.displayStatusText, "Pending")
        XCTAssertTrue(payment.isUnsettled, "The muted amount marks it pending")
        payment.status = .completed
        XCTAssertEqual(payment.displayTitle, "Lightning paid")
        payment.status = .failed
        XCTAssertEqual(payment.displayTitle, "Payment failed")
        XCTAssertTrue(payment.showsFailure)
        // A Lightning invoice waiting to be paid to the wallet keeps its own title.
        let invoice = WalletTransaction(id: "mint", amount: 21, type: .incoming, kind: .lightning,
                                        date: Date(), memo: nil, status: .pending)
        XCTAssertFalse(invoice.isPendingLightningPayment)
    }

    func testReclaimedEcashReadsAsReclaimedNotFailed() {
        let reclaimed = WalletTransaction(id: "send", amount: 21, type: .outgoing, kind: .ecash,
                                          date: Date(), memo: nil, status: .failed)
        XCTAssertTrue(reclaimed.isReclaimedEcash)
        XCTAssertFalse(reclaimed.showsFailure)
        XCTAssertEqual(reclaimed.displayTitle, "Ecash reclaimed")
        XCTAssertEqual(reclaimed.displayStatusText, "Reclaimed")
        XCTAssertTrue(HistorySearch.matches(query: "reclaimed", transaction: reclaimed))
        let failedPayment = WalletTransaction(id: "melt", amount: 21, type: .outgoing, kind: .lightning,
                                              date: Date(), memo: nil, status: .failed)
        XCTAssertFalse(failedPayment.isReclaimedEcash)
        XCTAssertEqual(failedPayment.displayStatusText, "Failed")
    }

    func testRecentIncludesPendingOnchainInBothDirections() {
        let deposit = WalletTransaction(id: "deposit", amount: 42, type: .incoming, kind: .onchain,
                                        date: Date(), memo: nil, status: .pending)
        let send = WalletTransaction(id: "send", amount: 21, type: .outgoing, kind: .onchain,
                                     date: Date().addingTimeInterval(-10), memo: nil, status: .pending)
        var failed = send
        failed.status = .failed
        XCTAssertEqual(HomeActivity.recentTransactions(from: [send, deposit], limit: 5).map(\.id), ["deposit", "send"])
        XCTAssertTrue(HomeActivity.recentTransactions(from: [failed], limit: 5).isEmpty)
        XCTAssertTrue(HomeActivity.recentTransactions(from: [deposit], limit: 0).isEmpty)
    }

    func testAmountlessOnchainDepositAppearsBeforeMintReportsPayment() async {
        let mintURL = "https://mint.example.com"
        var observation: OnchainPaymentObservation? = nil
        service = TransactionService(
            walletRepository: { nil }, walletDatabase: { nil }, getTrackedMintUrls: { [mintURL] },
            walletStore: WalletStore(storage: InMemoryStorage()),
            observeOnchainPayment: { _, _, expected, _ in
                XCTAssertEqual(expected, 1)
                return observation
            }
        )
        func makeQuote(amount: UInt64? = nil, issued: UInt64 = 0) -> MintQuote {
            MintQuote(
                id: "deposit", amount: amount.map { Amount(value: $0) }, unit: .sat,
                request: "bc1qdeposit", state: .unpaid, expiry: 0, mintUrl: MintUrl(url: mintURL),
                amountIssued: Amount(value: issued), amountPaid: Amount(value: issued),
                updatedAt: 1, estimatedBlocks: nil, paymentMethod: .onchain,
                secretKey: nil, usedByOperation: nil, version: 0
            )
        }
        var quote = makeQuote()
        var timestamps: [String: TimeInterval] = [:]
        func rows(owned: Bool = false, remote: Bool = true) async -> [WalletTransaction] {
            await service.pendingTransactions(
                from: [quote], trackedMintUrls: [mintURL],
                quoteIdsWithTransactions: owned ? [quote.id] : [], timestamps: &timestamps,
                includeRemoteObservations: remote
            )
        }
        let unfunded = await rows()
        XCTAssertEqual(unfunded.count, 1)
        XCTAssertEqual(unfunded.first?.isUnfundedAddress, true)
        XCTAssertEqual(unfunded.first?.displayTitle, "Bitcoin address")
        XCTAssertEqual(unfunded.first?.amount, 0)
        XCTAssertEqual(unfunded.first?.status, .pending)
        XCTAssertEqual(unfunded.first?.statusNote, "Waiting for deposit")
        XCTAssertEqual(unfunded.first?.invoice, "bc1qdeposit")
        XCTAssertTrue(HomeActivity.recentTransactions(from: unfunded, limit: 5).isEmpty)
        quote = makeQuote(amount: 100)
        let requestedOnly = await rows()
        XCTAssertEqual(requestedOnly.first?.isUnfundedAddress, true)
        XCTAssertEqual(requestedOnly.first?.amount, 0, "A requested amount is not evidence of funding")
        quote = makeQuote()
        observation = OnchainPaymentObservation(txid: "txid", amount: 42, confirmed: false, confirmations: nil)
        let pending = await rows()
        XCTAssertEqual(pending.first?.isUnfundedAddress, false)
        XCTAssertEqual(pending.first?.displayTitle, "Receiving Bitcoin", "Seen is not received")
        XCTAssertEqual(pending.first?.amount, 42)
        XCTAssertEqual(pending.first?.status, .pending)
        XCTAssertEqual(pending.first?.preimage, "txid")
        XCTAssertEqual(pending.first?.statusNote, "Pending")
        XCTAssertEqual(pending.first?.onchainDeposit, .inMempool(amount: 42))
        XCTAssertEqual(HomeActivity.recentTransactions(from: pending, limit: 5).map(\.id), ["deposit"])
        service.transactions = pending
        let local = await rows(remote: false)
        XCTAssertEqual(local.first?.amount, 42)
        quote = makeQuote(issued: 42)
        let completed = await rows()
        XCTAssertEqual(completed.first?.status, .completed)
        let owned = await rows(owned: true)
        XCTAssertTrue(owned.isEmpty)
    }

    func testUnfundedOnchainAddressExpiresButLateDepositStaysPending() async {
        let mintURL = "https://mint.example.com"
        var observation: OnchainPaymentObservation?
        service = TransactionService(
            walletRepository: { nil }, walletDatabase: { nil }, getTrackedMintUrls: { [mintURL] },
            walletStore: WalletStore(storage: InMemoryStorage()),
            observeOnchainPayment: { _, _, _, _ in observation }
        )
        let quote = MintQuote(
            id: "expired-address", amount: nil, unit: .sat, request: "bc1qexpired", state: .unpaid,
            expiry: 1, mintUrl: MintUrl(url: mintURL), amountIssued: Amount(value: 0),
            amountPaid: Amount(value: 0), updatedAt: 1, estimatedBlocks: nil, paymentMethod: .onchain,
            secretKey: nil, usedByOperation: nil, version: 0
        )
        var timestamps: [String: TimeInterval] = [:]
        let expired = await service.pendingTransactions(
            from: [quote], trackedMintUrls: [mintURL], quoteIdsWithTransactions: [],
            timestamps: &timestamps, includeRemoteObservations: true
        )
        XCTAssertEqual(expired.first?.isUnfundedAddress, true)
        XCTAssertEqual(expired.first?.status, .expired)
        XCTAssertFalse(expired.first?.hasActionablePaymentCode ?? true)

        observation = OnchainPaymentObservation(txid: "late", amount: 21, confirmed: true, confirmations: 1)
        let late = await service.pendingTransactions(
            from: [quote], trackedMintUrls: [mintURL], quoteIdsWithTransactions: [],
            timestamps: &timestamps, includeRemoteObservations: true
        )
        XCTAssertEqual(late.first?.isUnfundedAddress, false)
        XCTAssertEqual(late.first?.status, .pending)
        XCTAssertEqual(late.first?.amount, 21)
    }

    func testObservedOnchainDepositsSurviveRelaunchWithoutExplorerAccess() async throws {
        for requestedAmount: UInt64? in [nil, 100] {
            let suiteName = "OnchainObservationTests.\(UUID().uuidString)"
            let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
            defer { defaults.removePersistentDomain(forName: suiteName) }
            let mintURL = "https://mint.example.com"
            let quote = MintQuote(
                id: "deposit", amount: requestedAmount.map { Amount(value: $0) }, unit: .sat,
                request: "bc1qdeposit", state: .unpaid, expiry: 0, mintUrl: MintUrl(url: mintURL),
                amountIssued: Amount(value: 0), amountPaid: Amount(value: 0), updatedAt: 1,
                estimatedBlocks: nil, paymentMethod: .onchain, secretKey: nil,
                usedByOperation: nil, version: 0
            )
            var observation: OnchainPaymentObservation?
            var observerCalls = 0
            func reopenedService() throws -> TransactionService {
                let reopenedDefaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
                return TransactionService(
                    walletRepository: { nil }, walletDatabase: { nil }, getTrackedMintUrls: { [mintURL] },
                    walletStore: WalletStore(storage: UserDefaultsStorage(defaults: reopenedDefaults)),
                    observeOnchainPayment: { _, _, _, _ in
                        observerCalls += 1
                        return observation
                    }
                )
            }
            func rows(_ service: TransactionService, remote: Bool, quotes: [MintQuote]? = nil) async -> [WalletTransaction] {
                var timestamps: [String: TimeInterval] = [:]
                return await service.pendingTransactions(
                    from: quotes ?? [quote], trackedMintUrls: [mintURL], quoteIdsWithTransactions: [],
                    timestamps: &timestamps, includeRemoteObservations: remote
                )
            }

            let unfunded = await rows(try reopenedService(), remote: true)
            XCTAssertEqual(unfunded.map(\.isUnfundedAddress), [true], "A requested amount alone must not create a payment")
            XCTAssertEqual(unfunded.first?.amount, 0)
            observation = OnchainPaymentObservation(txid: "first-txid", amount: 42, confirmed: false, confirmations: nil)
            let detected = await rows(try reopenedService(), remote: true)
            XCTAssertEqual(detected.first?.amount, 42)
            XCTAssertEqual(detected.first?.statusNote, "Pending")

            observation = nil
            for remote in [false, true] {
                let callsBeforeLoad = observerCalls
                let reopened = try reopenedService()
                XCTAssertTrue(reopened.transactions.isEmpty)
                let restored = await rows(reopened, remote: remote)
                XCTAssertEqual(observerCalls - callsBeforeLoad, remote ? 1 : 0)
                XCTAssertEqual(restored.count, 1)
                XCTAssertEqual(restored.first?.amount, 42)
                XCTAssertEqual(restored.first?.preimage, "first-txid")
                XCTAssertEqual(restored.first?.status, .pending)
                XCTAssertEqual(restored.first?.onchainDeposit, .inMempool(amount: 42), "The stored sighting outlives the explorer")
                XCTAssertEqual(HomeActivity.recentTransactions(from: restored, limit: 5).map(\.id), [quote.id])
            }

            observation = OnchainPaymentObservation(txid: "replacement-txid", amount: 64, confirmed: true, confirmations: 2)
            let refreshed = await rows(try reopenedService(), remote: true)
            XCTAssertEqual(refreshed.first?.amount, 64)
            XCTAssertEqual(refreshed.first?.status, .pending, "Explorer confirmation does not prove ecash issuance")
            XCTAssertEqual(refreshed.first?.statusNote, "Pending")
            XCTAssertEqual(refreshed.first?.onchainDeposit, .confirming(amount: 64, confirmations: 2))
            observation = nil
            let latest = await rows(try reopenedService(), remote: false)
            XCTAssertEqual(latest.first?.amount, 64)
            XCTAssertEqual(latest.first?.preimage, "replacement-txid")

            // A successful empty quote read means CDK no longer needs a synthetic receipt.
            let settled = await rows(try reopenedService(), remote: false, quotes: [])
            XCTAssertTrue(settled.isEmpty)
            XCTAssertTrue(WalletStore(storage: UserDefaultsStorage(defaults: defaults)).loadOnchainPaymentObservations().isEmpty)
        }
    }

    func testMintReceiptProjectionKeepsSettlementOrActiveAttemptWithoutSumming() {
        let failed = mintAttempt("failed", status: .failed, time: 30)
        let pending = mintAttempt("pending", status: .pending, time: 20)
        let completed = mintAttempt("completed", status: .completed, time: 10)
        for input in [[failed, pending, completed], [completed, pending, failed]] {
            let rows = MintReceiptProjection.project(input)
            XCTAssertEqual(rows.map(\.id), ["completed"])
            XCTAssertEqual(rows.first?.amount, 64)
            XCTAssertEqual(MintReceiptProjection.project(rows).map(\.id), rows.map(\.id))
        }
        XCTAssertEqual(MintReceiptProjection.project([failed, pending]).map(\.id), ["pending"])
        XCTAssertEqual(MintReceiptProjection.project([
            mintAttempt("older", status: .failed, time: 10), failed
        ]).map(\.id), ["failed"])
        XCTAssertEqual(MintReceiptProjection.project([
            mintAttempt("a", status: .failed, time: 30), failed
        ]).map(\.id), ["failed"])
    }

    func testAFailedClaimStaysPendingWhileTheMintHoldsThePayment() {
        let attempts = [mintAttempt("first", status: .failed, time: 10), mintAttempt("last", status: .failed, time: 20)]
        let held = MintReceiptProjection.project(
            MintReceiptProjection.keepingClaimable(attempts, paidQuoteIDs: ["quote"])
        )
        XCTAssertEqual(held.map(\.id), ["last"])
        XCTAssertEqual(held.map(\.status), [.pending])

        XCTAssertEqual(MintReceiptProjection.keepingClaimable(attempts, paidQuoteIDs: ["another"]).map(\.status),
                       [.failed, .failed])
        let completed = mintAttempt("completed", status: .completed, time: 30)
        XCTAssertEqual(MintReceiptProjection.keepingClaimable([completed], paidQuoteIDs: ["quote"]).map(\.status),
                       [.completed])
        let outgoing = WalletTransaction(id: "out", amount: 64, type: .outgoing, kind: .lightning,
            date: Date(), status: .failed, sagaId: "out", paymentMethod: .bolt11, quoteId: "quote")
        XCTAssertEqual(MintReceiptProjection.keepingClaimable([outgoing], paidQuoteIDs: ["quote"]).map(\.status),
                       [.failed])
    }

    func testMintReceiptProjectionPreservesDistinctPaymentsAndUncertainRecords() {
        let first = mintAttempt("first", status: .failed, time: 1)
        let second = mintAttempt("second", status: .completed, time: 2)
        var differentQuote = second; differentQuote.quoteId = "another-quote"
        var differentMint = second; differentMint.mintUrl = "https://another.example"
        var differentUnit = second; differentUnit.unit = "usd"
        var differentInvoice = second; differentInvoice.invoice = "another-invoice"
        var missingQuote = second; missingQuote.quoteId = nil
        var missingMint = second; missingMint.mintUrl = nil
        var missingSaga = second; missingSaga.sagaId = nil
        var missingMethod = second; missingMethod.paymentMethod = nil
        for other in [differentQuote, differentMint, differentUnit, differentInvoice,
                      missingQuote, missingMint, missingSaga, missingMethod] {
            XCTAssertEqual(MintReceiptProjection.project([first, other]).count, 2)
        }
        for method: PaymentMethodKind in [.bolt12, .onchain] {
            var a = first; a.paymentMethod = method
            var b = second; b.paymentMethod = method
            XCTAssertEqual(MintReceiptProjection.project([a, b]).count, 2)
        }
        let outgoingA = WalletTransaction(id: "out-a", amount: 64, type: .outgoing, kind: .lightning,
            date: Date(), status: .failed, mintUrl: first.mintUrl, sagaId: "out-a",
            paymentMethod: .bolt11, quoteId: first.quoteId)
        let outgoingB = WalletTransaction(id: "out-b", amount: 64, type: .outgoing, kind: .lightning,
            date: Date(), status: .completed, mintUrl: first.mintUrl, sagaId: "out-b",
            paymentMethod: .bolt11, quoteId: first.quoteId)
        XCTAssertEqual(MintReceiptProjection.project([outgoingA, outgoingB]).count, 2)
        let changedAmount = WalletTransaction(id: "amount", amount: 65, type: .incoming, kind: .lightning,
            date: Date(), status: .completed, mintUrl: first.mintUrl, sagaId: "amount",
            paymentMethod: .bolt11, quoteId: first.quoteId)
        XCTAssertEqual(MintReceiptProjection.project([first, changedAmount]).count, 2)
        var alsoCompleted = first; alsoCompleted.status = .completed
        XCTAssertEqual(MintReceiptProjection.project([alsoCompleted, second]).count, 2)
    }

    private func mintAttempt(_ id: String, status: WalletTransaction.TransactionStatus, time: TimeInterval) -> WalletTransaction {
        WalletTransaction(id: id, amount: 64, type: .incoming, kind: .lightning,
            date: Date(timeIntervalSince1970: time), status: status,
            mintUrl: "https://mint.example", invoice: "lnbc-fixture", sagaId: id,
            paymentMethod: .bolt11, quoteId: "quote")
    }

    // MARK: - Saved token (txId ↔ encoded token)

    func testNoTokensAreSavedByDefault() {
        XCTAssertTrue(walletStore.loadSavedTokens().isEmpty)
    }

    func testSaveTokenStoresItUnderItsTransaction() {
        service.saveToken(txId: "tx1", token: "cashuAtoken123")
        XCTAssertEqual(walletStore.loadSavedTokens()["tx1"], "cashuAtoken123")
    }

    func testSaveTokenOverwritesPrevious() {
        service.saveToken(txId: "tx1", token: "cashuAold")
        service.saveToken(txId: "tx1", token: "cashuAnew")
        XCTAssertEqual(walletStore.loadSavedTokens()["tx1"], "cashuAnew")
    }

    func testSaveMultipleTokensIndependently() {
        service.saveToken(txId: "a", token: "cashuAaaa")
        service.saveToken(txId: "b", token: "cashuAbbb")
        XCTAssertEqual(walletStore.loadSavedTokens()["a"], "cashuAaaa")
        XCTAssertEqual(walletStore.loadSavedTokens()["b"], "cashuAbbb")
    }

    func testTransactionIdLookupByTokenString() {
        XCTAssertNil(service.transactionId(forToken: "cashuAmissing"))
        service.saveToken(txId: "tx1", token: "cashuAtoken123")
        XCTAssertEqual(service.transactionId(forToken: "cashuAtoken123"), "tx1")
    }

    // MARK: - Preimage (quoteId ↔ preimage)

    func testGetPreimageNilByDefault() {
        XCTAssertNil(service.getPreimage(quoteId: "nonexistent"))
    }

    func testSaveAndGetPreimage() {
        service.savePreimage(quoteId: "quote1", preimage: "deadbeef")
        XCTAssertEqual(service.getPreimage(quoteId: "quote1"), "deadbeef")
    }

    func testSaveMultiplePreimagesIndependently() {
        service.savePreimage(quoteId: "q1", preimage: "pre1")
        service.savePreimage(quoteId: "q2", preimage: "pre2")
        XCTAssertEqual(service.getPreimage(quoteId: "q1"), "pre1")
        XCTAssertEqual(service.getPreimage(quoteId: "q2"), "pre2")
    }

    // MARK: - Manual pending-send claim checks

    func testManualClaimCheckIsOnlyOfferedWhenAutomaticChecksAreDisabled() {
        var pending = transaction(id: "manual", status: .pending, date: Date())
        pending.token = "cashuAtokenmanual"
        pending.sagaId = "operation-id"

        XCTAssertTrue(
            shouldOfferManualClaimCheck(
                automaticChecksEnabled: false,
                transaction: pending
            )
        )
        XCTAssertFalse(
            shouldOfferManualClaimCheck(
                automaticChecksEnabled: true,
                transaction: pending
            )
        )

        let completed = transaction(id: "settled", status: .completed, date: Date())
        XCTAssertFalse(
            shouldOfferManualClaimCheck(
                automaticChecksEnabled: false,
                transaction: completed
            )
        )
    }

    func testIsPendingSentTokenMatchesOnlyUnclaimedOutgoingEcash() {
        var pending = transaction(id: "p", status: .pending, date: Date())
        pending.token = "cashuAtokenp"
        XCTAssertTrue(isPendingSentToken(pending))

        // Without the token string the row is not actionable (no QR/Copy).
        var tokenless = transaction(id: "t", status: .pending, date: Date())
        tokenless.sagaId = "operation-id"
        XCTAssertFalse(isPendingSentToken(tokenless))

        var incoming = transaction(id: "i", status: .pending, date: Date(), type: .incoming)
        incoming.token = "cashuAtokeni"
        XCTAssertFalse(isPendingSentToken(incoming))

        var claimed = transaction(id: "c", status: .completed, date: Date())
        claimed.token = "cashuAtokenc"
        XCTAssertFalse(isPendingSentToken(claimed))
    }

    func testPendingTokenClaimCheckDistinguishesAllOutcomes() async throws {
        let claimed = try await runPendingTokenClaimCheck { true }
        guard case .claimed = claimed else {
            return XCTFail("Expected claimed result")
        }

        let notClaimed = try await runPendingTokenClaimCheck { false }
        guard case .notClaimed = notClaimed else {
            return XCTFail("Expected not-claimed result")
        }

        let failed = try await runPendingTokenClaimCheck {
            throw WalletError.networkError("network connection failed")
        }
        guard case .failed(let message) = failed else {
            return XCTFail("Expected failed result")
        }
        XCTAssertEqual(
            message.text,
            "Couldn't reach the mint. Check your connection and try again."
        )
        XCTAssertEqual(message.recoverability, .retryable)
    }

    func testPendingTokenClaimCheckPreservesCancellation() async {
        do {
            _ = try await runPendingTokenClaimCheck {
                throw CancellationError()
            }
            XCTFail("Expected cancellation")
        } catch is CancellationError {
            // Expected: leaving the screen must cancel instead of showing an error.
        } catch {
            XCTFail("Expected CancellationError, got \(error)")
        }
    }

    // MARK: - Pending Receive Tokens

    func testPendingReceiveTokensEmptyInitially() {
        XCTAssertTrue(service.pendingReceiveTokens.isEmpty)
    }

    func testSavePendingReceiveToken() {
        service.savePendingReceiveToken(receiveToken(id: "r1", amount: 50))
        XCTAssertEqual(service.pendingReceiveTokens.count, 1)
        XCTAssertEqual(service.pendingReceiveTokens[0].tokenId, "r1")
    }

    func testSavePendingReceiveTokenUpdatesExisting() {
        service.savePendingReceiveToken(receiveToken(id: "r1", amount: 10))
        service.savePendingReceiveToken(receiveToken(id: "r1", amount: 99))
        XCTAssertEqual(service.pendingReceiveTokens.count, 1)
        XCTAssertEqual(service.pendingReceiveTokens[0].amount, 99)
    }

    func testSavePendingReceiveTokenDeduplicatesSameEcash() {
        service.savePendingReceiveToken(receiveToken(id: "r1", token: "cashuAsame", amount: 10))
        service.savePendingReceiveToken(receiveToken(id: "r2", token: "cashuAsame", amount: 99))

        XCTAssertEqual(service.pendingReceiveTokens.count, 1)
        XCTAssertEqual(service.pendingReceiveTokens[0].tokenId, "r1")
        XCTAssertEqual(service.pendingReceiveTokens[0].amount, 99)
    }

    func testRemovePendingReceiveToken() {
        service.savePendingReceiveToken(receiveToken(id: "r1", amount: 10))
        service.savePendingReceiveToken(receiveToken(id: "r2", amount: 20))
        service.removePendingReceiveToken(tokenId: "r1")
        XCTAssertEqual(service.pendingReceiveTokens.count, 1)
        XCTAssertEqual(service.pendingReceiveTokens[0].tokenId, "r2")
    }

    // MARK: - clearState

    func testClearStateEmptiesAllCollections() {
        service.savePendingReceiveToken(receiveToken(id: "r", amount: 2))
        service.clearState()
        XCTAssertTrue(service.pendingReceiveTokens.isEmpty)
        XCTAssertTrue(service.transactions.isEmpty)
    }



    // MARK: - Detail lookup (quote-row → transaction-row follow)

    func testLiveDetailPrefersExactIdMatch() {
        let open = transaction(id: "quote-1", status: .pending, date: Date())
        let other = WalletTransaction(
            id: "cdk-9", amount: 1, type: .incoming, kind: .lightning,
            date: Date(), memo: nil, status: .completed
        )

        XCTAssertEqual([other, open].liveDetail(openId: "quote-1")?.id, "quote-1")
    }

    func testLiveDetailFallsBackToQuoteIdAfterMintSwap() {
        // The pending row's id was the quote id; after minting, only the CDK
        // transaction (saga-derived id, same quoteId) remains.
        var completed = transaction(id: "cdk-9", status: .completed, date: Date())
        completed.quoteId = "quote-1"
        let unrelated = transaction(id: "other", status: .completed, date: Date())

        let resolved = [unrelated, completed].liveDetail(openId: "quote-1", openQuoteId: "quote-1")

        XCTAssertEqual(resolved?.id, "cdk-9")
    }

    func testLiveDetailResolvesReusableOfferToNewestPayment() {
        // Rows are stored newest-first; several payments share one offer's
        // quoteId, so the fallback yields the latest one.
        var newer = transaction(id: "cdk-2", status: .completed, date: Date())
        newer.quoteId = "offer"
        var older = transaction(id: "cdk-1", status: .completed, date: Date(timeIntervalSince1970: 100))
        older.quoteId = "offer"

        XCTAssertEqual(
            [newer, older].liveDetail(openId: "offer", openQuoteId: "offer")?.id,
            "cdk-2"
        )
    }

    func testLiveDetailReturnsNilWhenNothingMatches() {
        XCTAssertNil(
            [transaction(id: "a", status: .completed, date: Date())]
                .liveDetail(openId: "missing", openQuoteId: "also-missing")
        )
    }

    // MARK: - Unpaid / expired invoice display

    func testUnpaidInvoiceTitlesAsInvoiceUntilPaid() {
        var transaction = WalletTransaction(
            id: "quote",
            amount: 500,
            type: .incoming,
            kind: .lightning,
            date: Date(),
            memo: nil,
            status: .pending
        )
        transaction.isUnpaidInvoice = true

        XCTAssertEqual(transaction.displayTitle, "Lightning invoice")

        transaction.isUnpaidInvoice = false
        XCTAssertEqual(transaction.displayTitle, "Lightning received")
    }

    func testExpiredStatusDisplayAndQuietPending() {
        var transaction = WalletTransaction(
            id: "quote",
            amount: 500,
            type: .incoming,
            kind: .lightning,
            date: Date(),
            memo: nil,
            status: .expired
        )
        transaction.isUnpaidInvoice = true

        XCTAssertEqual(transaction.status.displayText, "Expired")
        XCTAssertEqual(transaction.displayStatusText, "Expired")
        XCTAssertEqual(transaction.displayTitle, "Lightning invoice")
        XCTAssertTrue(transaction.isUnsettled)
        XCTAssertFalse(WalletTransaction(
            id: "settled",
            amount: 500,
            type: .incoming,
            kind: .lightning,
            date: Date(),
            memo: nil,
            status: .completed
        ).isUnsettled)
    }

    // MARK: - Helpers

    private func transaction(
        id: String,
        status: WalletTransaction.TransactionStatus,
        date: Date,
        type: WalletTransaction.TransactionType = .outgoing
    ) -> WalletTransaction {
        WalletTransaction(
            id: id,
            amount: 1,
            type: type,
            kind: .ecash,
            date: date,
            memo: nil,
            status: status
        )
    }

    private func receiveToken(id: String, token: String? = nil, amount: UInt64) -> PendingReceiveToken {
        PendingReceiveToken(
            tokenId: id,
            token: token ?? "cashuArecv\(id)",
            amount: amount,
            date: Date(),
            mintUrl: "https://mint.example.com"
        )
    }
}

@MainActor
final class MintQuoteContextPolicyTests: XCTestCase {
    private let mintA = "https://mint-a.example"
    private let mintB = "https://mint-b.example"

    func testServiceReopensOfferForRequestedMintAndUnit() async throws {
        let database = try WalletSqliteDatabase.newInMemory()
        for quote in [
            quote(id: "offer-b-usd", mintURL: mintB, unit: .usd),
            quote(id: "offer-a-sat", mintURL: mintA, unit: .sat),
            quote(id: "offer-a-usd", mintURL: mintA, unit: .usd)
        ] {
            try await database.addMintQuote(quote: quote)
        }
        let service = LightningService(
            walletRepository: { nil },
            walletDatabase: { database },
            getActiveMint: { nil }
        )

        let aUSD = try await service.existingAmountlessOffer(mintURL: mintA, unit: .usd)
        let aSAT = try await service.existingAmountlessOffer(mintURL: mintA, unit: .sat)
        let bUSD = try await service.existingAmountlessOffer(mintURL: mintB, unit: .usd)

        XCTAssertEqual(aUSD?.id, "offer-a-usd")
        XCTAssertEqual(aUSD?.unit, "usd")
        XCTAssertEqual(aUSD?.mintURL, mintA)
        XCTAssertEqual(aSAT?.id, "offer-a-sat")
        XCTAssertEqual(aSAT?.unit, "sat")
        XCTAssertEqual(aSAT?.mintURL, mintA)
        XCTAssertEqual(bUSD?.id, "offer-b-usd")
        XCTAssertEqual(bUSD?.mintURL, mintB)
    }

    func testStoredQuoteContextPreservesMintAndUnitAndMissingContextFailsClosed() {
        for unit: Cdk.CurrencyUnit in [.sat, .usd] {
            let storedQuote = quote(id: "offer", mintURL: mintA, unit: unit)
            let resolved = MintQuoteContextPolicy.walletContext(storedQuote: storedQuote)

            XCTAssertEqual(
                resolved,
                MintQuoteWalletContext(mintURL: mintA, unit: unit)
            )
        }

        XCTAssertNil(MintQuoteContextPolicy.walletContext(storedQuote: nil))
    }

    private func quote(
        id: String,
        mintURL: String,
        unit: Cdk.CurrencyUnit,
        amount: UInt64? = nil,
        paymentMethod: Cdk.PaymentMethod = .bolt12
    ) -> MintQuote {
        MintQuote(
            id: id,
            amount: amount.map { Amount(value: $0) },
            unit: unit,
            request: "request-\(id)",
            state: .unpaid,
            expiry: 0,
            mintUrl: MintUrl(url: mintURL),
            amountIssued: Amount(value: 0),
            amountPaid: Amount(value: 0),
            updatedAt: 0,
            estimatedBlocks: nil,
            paymentMethod: paymentMethod,
            secretKey: nil,
            usedByOperation: nil,
            version: 0
        )
    }
}

@MainActor
final class HistoryDescriptionTests: XCTestCase {
    private let offer = "lno1pg95xmmxvejk2g8sn7xtz93pqfumuen7l8wthtz45p3ftn58pvrs9xlumvkuu2xet8egzkcklqtes"
    private let expectedDescription = "Coffee 🌱"

    private func payment(_ id: String = "payment", type: WalletTransaction.TransactionType = .incoming) -> WalletTransaction {
        var tx = WalletTransaction(id: id, amount: 21, type: type, kind: .lightning,
            date: Date(), memo: nil, status: .completed, mintUrl: "https://mint.example/")
        tx.quoteId = "quote"
        return tx
    }

    func testPaidReusableRequestAndEveryReceiptKeepDescriptionAfterStoreReload() throws {
        let suite = "HistoryDescriptionTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CashuRequestStore(userDefaults: defaults)
        let request = store.upsertQuoteIntent(rail: .bolt12, quoteId: "quote", encoded: offer,
            mints: ["https://mint.example"], reusable: true)
        store.attachPayment(requestId: request.id, transactionId: "first", amount: 21)
        store.attachPayment(requestId: request.id, transactionId: "second", amount: 42)
        let reloaded = WalletStore(storage: UserDefaultsStorage(defaults: defaults)).loadCashuRequests()
        XCTAssertEqual(reloaded.count, 1)
        XCTAssertEqual(reloaded.first?.totalReceived, 63)
        XCTAssertEqual(reloaded.first?.displayDescription, expectedDescription)
        for id in ["first", "second"] {
            let receipt = payment(id).restoringDescription(from: reloaded)
            XCTAssertEqual(receipt.memo, expectedDescription)
            XCTAssertTrue(HistorySearch.matches(query: "coffee", transaction: receipt))
        }
        XCTAssertTrue(HistorySearch.matches(query: "coffee", request: try XCTUnwrap(reloaded.first), receivedTotal: 63))
    }

    func testOutgoingInvoiceRecoversDescriptionWithoutLocalRequest() {
        var tx = payment(type: .outgoing)
        tx.invoice = offer
        XCTAssertEqual(tx.restoringDescription(from: []).memo, expectedDescription)
        tx.status = .pending
        XCTAssertEqual(tx.displayDescription, expectedDescription)
    }

    func testQuoteLinkDoesNotCopyDescriptionFromAnotherMintUnitOrDirection() {
        let request = CashuRequest(encoded: offer, mints: ["https://mint.example"], rail: .bolt12, quoteId: "quote")
        var wrongMint = payment()
        wrongMint.mintUrl = "https://other.example"
        var wrongUnit = payment()
        wrongUnit.unit = "usd"
        for tx in [wrongMint, wrongUnit, payment(type: .outgoing)] {
            XCTAssertNil(tx.restoringDescription(from: [request]).memo)
        }
        XCTAssertEqual(payment().restoringDescription(from: [request]).memo, expectedDescription)
    }

    func testLocalMemoTakesPrecedenceAndEmptyDescriptionsStayHidden() {
        var tx = payment()
        tx.invoice = offer
        tx.memo = "Personal memo"
        XCTAssertEqual(tx.displayDescription, "Personal memo")
        tx.invoice = nil
        tx.memo = " \n "
        XCTAssertNil(tx.displayDescription)
        XCTAssertNil(CashuRequest(encoded: "invalid", memo: " ").displayDescription)
    }

    func testHashedDescriptionIsAReferenceWithoutChangingStoredText() {
        let hash = String(repeating: "0123456789abcdef", count: 4)
        for type: WalletTransaction.TransactionType in [.incoming, .outgoing] {
            var tx = payment(type: type)
            tx.memo = "Hash: \(hash)"
            XCTAssertEqual(tx.descriptionHash, hash)
            XCTAssertEqual(tx.displayDescription, tx.memo)
            XCTAssertEqual(PaymentRequestDecoder.middleTruncated(hash), "01234567…abcdef")
            tx.memo = " \nHash:\n\(hash.uppercased()) \n"
            XCTAssertEqual(tx.descriptionHash, hash.uppercased())
        }
    }

    func testOrdinaryDescriptionsAreNotMistakenForHashReferences() {
        let hash = String(repeating: "a", count: 64)
        var tx = payment()
        for memo in ["Hash: breakfast", "Hash: \(hash) extra", "Hash: \(hash.dropLast())",
                     "Hash: \(String(repeating: "g", count: 64))", hash, "Personal memo"] {
            tx.memo = memo
            XCTAssertNil(tx.descriptionHash)
            XCTAssertEqual(tx.displayDescription, memo)
        }
        let ecash = WalletTransaction(id: "ecash", amount: 21, type: .incoming, kind: .ecash,
            date: Date(), memo: "Hash: \(hash)", status: .completed)
        XCTAssertNil(ecash.descriptionHash)
    }

    func testCashuRequestDescriptionSurvivesClaimedReceiptWithoutInvoice() {
        let request = CashuRequest(id: "cashu", encoded: "creq", memo: expectedDescription,
            receivedPayments: [.init(transactionId: "payment", amount: 21, receivedAt: Date())])
        var tx = payment()
        tx.quoteId = nil
        XCTAssertEqual(tx.restoringDescription(from: [request]).memo, expectedDescription)
    }
}

final class OnchainDepositStatusTests: XCTestCase {
    private func resolve(
        paid: UInt64 = 0,
        issued: UInt64 = 0,
        observation: OnchainPaymentObservation? = nil,
        retry: MintQuoteRetryState = .none,
        expired: Bool = false
    ) -> OnchainDepositStatus {
        OnchainDepositStatus.resolve(
            amountPaid: paid, amountIssued: issued, observation: observation,
            retryState: retry, isPastExpiry: expired
        )
    }

    private func sats(_ amount: UInt64) -> AmountParts {
        AmountFormatter.satsParts(amount, useBitcoinSymbol: false)
    }

    func testWalksFromWaitingToReceived() {
        XCTAssertEqual(resolve(), .waiting)
        let mempool = OnchainPaymentObservation(txid: "tx", amount: 2_317, confirmed: false, confirmations: nil)
        XCTAssertEqual(resolve(observation: mempool), .inMempool(amount: 2_317))
        let confirmed = OnchainPaymentObservation(txid: "tx", amount: 2_317, confirmed: true, confirmations: 3)
        XCTAssertEqual(resolve(observation: confirmed), .confirming(amount: 2_317, confirmations: 3))
        let countless = OnchainPaymentObservation(txid: "tx", amount: 2_317, confirmed: true, confirmations: nil)
        XCTAssertEqual(resolve(observation: countless), .confirming(amount: 2_317, confirmations: 1))
        XCTAssertEqual(resolve(paid: 2_317, observation: confirmed), .adding(amount: 2_317),
                       "The mint's credit outranks the explorer")
        XCTAssertEqual(resolve(paid: 2_317, issued: 2_317, observation: confirmed), .received(amount: 2_317))
    }

    func testRetryStatesAndASecondDepositShowTheOutstandingDelta() {
        XCTAssertEqual(resolve(paid: 500, retry: .retryScheduled), .retrying(amount: 500, needsAttention: false))
        XCTAssertTrue(resolve(paid: 500, retry: .needsAttention).needsAttention)
        XCTAssertFalse(resolve(paid: 500).needsAttention)
        XCTAssertEqual(resolve(paid: 3_000, issued: 2_000), .adding(amount: 1_000))
    }

    func testALateDepositBeatsExpiry() {
        XCTAssertEqual(resolve(expired: true), .expired)
        let late = OnchainPaymentObservation(txid: "tx", amount: 21, confirmed: false, confirmations: nil)
        XCTAssertEqual(resolve(observation: late, expired: true), .inMempool(amount: 21))
    }

    func testSheetValuesCarryTheAmountAndHistoryTextNeverDoes() {
        XCTAssertEqual(OnchainDepositStatus.waiting.sheetValue(amount: sats).text, "Waiting for deposit")
        XCTAssertEqual(OnchainDepositStatus.expired.sheetValue(amount: sats).text, "Expired")
        XCTAssertEqual(OnchainDepositStatus.inMempool(amount: 2_317).sheetValue(amount: sats).text, "2,317 sat, in mempool")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 2_317, confirmations: 1).sheetValue(amount: sats).text,
                       "2,317 sat, 1 confirmation")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 2_317, confirmations: 2).sheetValue(amount: sats).text,
                       "2,317 sat, 2 confirmations")
        XCTAssertEqual(OnchainDepositStatus.adding(amount: 2_317).sheetValue(amount: sats).text, "Adding 2,317 sat to wallet…")
        XCTAssertEqual(OnchainDepositStatus.retrying(amount: 2_317, needsAttention: false).sheetValue(amount: sats).text,
                       "2,317 sat, retrying")
        let attention = OnchainDepositStatus.retrying(amount: 2_317, needsAttention: true).sheetValue(amount: sats)
        XCTAssertEqual(attention.text, "2,317 sat, not added yet")
        XCTAssertEqual(attention.spoken,
                       "2,317 sat, not added to your wallet yet. It's safe and we'll keep trying.",
                       "The reassurance the screen leaves to the retry glyph is spoken")

        let symbol = OnchainDepositStatus.inMempool(amount: 2_317).sheetValue {
            AmountFormatter.satsParts($0, useBitcoinSymbol: true)
        }
        XCTAssertEqual(symbol.text, "₿2,317, in mempool")
        XCTAssertEqual(symbol.spoken, "2,317 sats, in mempool", "VoiceOver never reads a bare ₿")

        XCTAssertEqual(OnchainDepositStatus.waiting.historyText, "Waiting for deposit")
        // Until the ecash is in the wallet, a seen deposit is only pending.
        XCTAssertEqual(OnchainDepositStatus.inMempool(amount: 2_317).historyText, "Pending")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 2_317, confirmations: 1).historyText, "Pending")
        XCTAssertEqual(OnchainDepositStatus.adding(amount: 2_317).historyText, "Pending")
        XCTAssertEqual(OnchainDepositStatus.retrying(amount: 2_317, needsAttention: false).historyText, "Pending")
        XCTAssertEqual(OnchainDepositStatus.retrying(amount: 2_317, needsAttention: true).historyText, "Couldn’t add it yet")
        XCTAssertNil(OnchainDepositStatus.expired.historyText)
        XCTAssertNil(OnchainDepositStatus.received(amount: 2_317).historyText)
    }

    func testProgressLinesUnderTheDepositAmount() {
        XCTAssertNil(OnchainDepositStatus.waiting.progressLine)
        XCTAssertNil(OnchainDepositStatus.expired.progressLine)
        XCTAssertEqual(OnchainDepositStatus.inMempool(amount: 1).progressLine, "Pending")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 2).progressLine, "Pending")
        XCTAssertEqual(OnchainDepositStatus.adding(amount: 1).progressLine, "Adding to wallet…")
        XCTAssertEqual(OnchainDepositStatus.retrying(amount: 1, needsAttention: false).progressLine, "Retrying")
        XCTAssertEqual(OnchainDepositStatus.retrying(amount: 1, needsAttention: true).progressLine, "Couldn’t add it yet")

        XCTAssertTrue(OnchainDepositStatus.confirming(amount: 1, confirmations: 1).showsProgress)
        XCTAssertTrue(OnchainDepositStatus.adding(amount: 1).showsProgress)
        XCTAssertFalse(OnchainDepositStatus.retrying(amount: 1, needsAttention: true).showsProgress,
                       "Still once the person has to act")
        XCTAssertFalse(OnchainDepositStatus.waiting.isSeen)
        XCTAssertFalse(OnchainDepositStatus.expired.isSeen)
        XCTAssertTrue(OnchainDepositStatus.inMempool(amount: 1).isSeen)
    }

    func testConfirmationCountIsMeasuredAgainstTheMint() {
        let mempool = OnchainDepositStatus.inMempool(amount: 1)
        XCTAssertEqual(mempool.confirmationLine(required: 3), "0 of 3 confirmations")
        XCTAssertNil(mempool.confirmationLine(required: nil), "Nothing to count against yet")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 1).confirmationLine(required: 3),
                       "1 of 3 confirmations")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 7).confirmationLine(required: 3),
                       "3 of 3 confirmations")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 1).confirmationLine(required: 1),
                       "1 of 1 confirmation")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 2).confirmationLine(required: nil),
                       "2 confirmations")
        XCTAssertEqual(OnchainDepositStatus.confirming(amount: 1, confirmations: 1).confirmationLine(required: 0),
                       "1 confirmation")
        XCTAssertNil(OnchainDepositStatus.adding(amount: 1).confirmationLine(required: 3))
    }

    func testMintConfirmationRequirementIsReadFromRawInfo() {
        func parse(_ json: String) -> Int? { MintInfo.onchainMintConfirmations(fromInfoJSON: Data(json.utf8)) }
        XCTAssertEqual(parse(#"{"nuts":{"4":{"methods":[{"method":"bolt11","unit":"sat"},{"method":"onchain","unit":"sat","options":{"confirmations":3}}]}}}"#), 3)
        XCTAssertEqual(parse(#"{"nuts":{"4":{"methods":[{"method":"onchain","unit":"usd","options":{"confirmations":6}},{"method":"onchain","unit":"sat","options":{"confirmations":2}}]}}}"#), 2)
        XCTAssertEqual(parse(#"{"nuts":{"4":{"methods":[{"method":"onchain","unit":"sat","confirmations":1}]}}}"#), 1)
        XCTAssertNil(parse(#"{"nuts":{"4":{"methods":[{"method":"onchain","unit":"sat"}]}}}"#))
        XCTAssertNil(parse(#"{"nuts":{"4":{"methods":[{"method":"bolt11","unit":"sat"}]}}}"#))
        XCTAssertNil(parse("not json"))
    }

    func testHomeEmptyActivityStaysHiddenUntilTransactionsHaveLoaded() {
        XCTAssertFalse(
            MainWalletView.showsNoActivityEmptyState(hasMints: true, hasLoadedTransactions: false)
        )
        XCTAssertFalse(
            MainWalletView.showsNoActivityEmptyState(hasMints: false, hasLoadedTransactions: true)
        )
        XCTAssertTrue(
            MainWalletView.showsNoActivityEmptyState(hasMints: true, hasLoadedTransactions: true)
        )
    }

    func testHistoryEmptyStateWaitsForInitialLoadOrWalletHistoryRead() {
        XCTAssertFalse(
            HistoryView.showsEmptyState(didInitialLoad: false, hasLoadedTransactions: false)
        )
        XCTAssertTrue(
            HistoryView.showsEmptyState(didInitialLoad: true, hasLoadedTransactions: false)
        )
        XCTAssertTrue(
            HistoryView.showsEmptyState(didInitialLoad: false, hasLoadedTransactions: true)
        )
        XCTAssertTrue(
            HistoryView.showsEmptyState(didInitialLoad: true, hasLoadedTransactions: true)
        )
    }

    @MainActor
    func testLocalHistoryPublishesImmediatelyAndRemoteOnchainObservationsRunSeparately() async throws {
        let mintURL = "https://mint.example.com"
        let database = try WalletSqliteDatabase.newInMemory()
        let repository = try WalletRepository(
            mnemonic: try generateMnemonic(),
            store: customWalletStore(db: database)
        )
        let onchainQuote = MintQuote(
            id: "onchain-1",
            amount: nil,
            unit: .sat,
            request: "bc1qlocalfirst",
            state: .unpaid,
            expiry: 0,
            mintUrl: MintUrl(url: mintURL),
            amountIssued: Amount(value: 0),
            amountPaid: Amount(value: 0),
            updatedAt: 100,
            estimatedBlocks: nil,
            paymentMethod: .onchain,
            secretKey: nil,
            usedByOperation: nil,
            version: 0
        )
        let bolt11Quote = MintQuote(
            id: "bolt11-1",
            amount: Amount(value: 50),
            unit: .sat,
            request: "lnbc1localfirst",
            state: .unpaid,
            expiry: 0,
            mintUrl: MintUrl(url: mintURL),
            amountIssued: Amount(value: 0),
            amountPaid: Amount(value: 0),
            updatedAt: 200,
            estimatedBlocks: nil,
            paymentMethod: .bolt11,
            secretKey: nil,
            usedByOperation: nil,
            version: 0
        )
        try await database.addMintQuote(quote: onchainQuote)
        try await database.addMintQuote(quote: bolt11Quote)

        var explorerCalls = 0
        let sighting = OnchainPaymentObservation(
            txid: "tx-observed",
            amount: 42,
            confirmed: false,
            confirmations: nil
        )
        let service = TransactionService(
            walletRepository: { repository },
            walletDatabase: { database },
            getTrackedMintUrls: { [mintURL] },
            walletStore: WalletStore(storage: InMemoryStorage()),
            observeOnchainPayment: { address, _, _, _ in
                explorerCalls += 1
                XCTAssertEqual(address, onchainQuote.request)
                return sighting
            }
        )

        // Local history publishes immediately without invoking the block explorer.
        await service.loadTransactions(includeRemoteObservations: false)
        XCTAssertTrue(service.hasLoadedTransactions)
        XCTAssertEqual(explorerCalls, 0)
        XCTAssertEqual(Set(service.transactions.map(\.id)), ["onchain-1", "bolt11-1"])
        XCTAssertEqual(
            service.transactions.first(where: { $0.id == "onchain-1" })?.isUnfundedAddress,
            true
        )

        // Candidate discovery selects only tracked unissued on-chain quotes.
        let candidates = await service.unissuedOnchainQuoteCandidates()
        XCTAssertEqual(candidates.map(\.id), ["onchain-1"])

        // Remote observation runs separately, persists once, and is idempotent.
        let firstChanged = await service.observeOnchainCandidates(candidates)
        XCTAssertTrue(firstChanged)
        XCTAssertEqual(explorerCalls, 1)

        let repeatChanged = await service.observeOnchainCandidates(candidates)
        XCTAssertFalse(repeatChanged)
        XCTAssertEqual(explorerCalls, 2)

        // A local reload reflects the persisted sighting with zero explorer calls.
        await service.loadTransactions(includeRemoteObservations: false)
        XCTAssertEqual(explorerCalls, 2)
        let updated = try XCTUnwrap(service.transactions.first(where: { $0.id == "onchain-1" }))
        XCTAssertFalse(updated.isUnfundedAddress)
        XCTAssertEqual(updated.amount, 42)
        XCTAssertEqual(updated.preimage, "tx-observed")
    }

    func testOnchainExplorerSkipsTipHeightWhenAddressHasNoTransactions() async {
        OnchainExplorer.clearTipHeightCacheForTesting()
        var requestedURLs: [String] = []

        let result = await OnchainExplorer.observePayment(
            for: "bc1qempty",
            mintURL: nil,
            expectedAmount: 1,
            createdAfter: Date(timeIntervalSince1970: 0),
            now: { Date(timeIntervalSince1970: 1_000) },
            fetch: { url in
                requestedURLs.append(url.absoluteString)
                return Data("[]".utf8)
            }
        )

        XCTAssertNil(result)
        XCTAssertEqual(requestedURLs, ["https://mempool.space/api/address/bc1qempty/txs"])
    }

    func testOnchainExplorerSkipsTipHeightForUnconfirmedTransaction() async {
        OnchainExplorer.clearTipHeightCacheForTesting()
        var requestedURLs: [String] = []
        let payload = #"[{"txid":"mempool-tx","status":{"confirmed":false},"vout":[{"scriptpubkey_address":"bc1qunconfirmed","value":2500}]}]"#

        let result = await OnchainExplorer.observePayment(
            for: "bc1qunconfirmed",
            mintURL: nil,
            expectedAmount: 1,
            createdAfter: Date(timeIntervalSince1970: 0),
            now: { Date(timeIntervalSince1970: 1_000) },
            fetch: { url in
                requestedURLs.append(url.absoluteString)
                return Data(payload.utf8)
            }
        )

        XCTAssertEqual(result, OnchainPaymentObservation(txid: "mempool-tx", amount: 2500, confirmed: false, confirmations: nil))
        XCTAssertEqual(requestedURLs, ["https://mempool.space/api/address/bc1qunconfirmed/txs"])
    }

    func testOnchainExplorerCachesTipHeightWithinTTL() async {
        OnchainExplorer.clearTipHeightCacheForTesting()
        var requestedURLs: [String] = []
        var now = Date(timeIntervalSince1970: 10_000)
        let payload = #"[{"txid":"confirmed-tx","status":{"confirmed":true,"block_height":100,"block_time":5},"vout":[{"scriptpubkey_address":"bc1qconfirmed","value":1000}]}]"#

        let fetch: (URL) async throws -> Data? = { url in
            requestedURLs.append(url.absoluteString)
            if url.absoluteString.hasSuffix("/blocks/tip/height") {
                return Data("102".utf8)
            }
            return Data(payload.utf8)
        }

        let first = await OnchainExplorer.observePayment(
            for: "bc1qconfirmed", mintURL: nil, expectedAmount: 1,
            createdAfter: Date(timeIntervalSince1970: 0), now: { now }, fetch: fetch
        )
        now = now.addingTimeInterval(15)
        let second = await OnchainExplorer.observePayment(
            for: "bc1qconfirmed", mintURL: nil, expectedAmount: 1,
            createdAfter: Date(timeIntervalSince1970: 0), now: { now }, fetch: fetch
        )
        now = now.addingTimeInterval(35)
        let third = await OnchainExplorer.observePayment(
            for: "bc1qconfirmed", mintURL: nil, expectedAmount: 1,
            createdAfter: Date(timeIntervalSince1970: 0), now: { now }, fetch: fetch
        )

        XCTAssertEqual(first?.confirmations, 3)
        XCTAssertEqual(second?.confirmations, 3)
        XCTAssertEqual(third?.confirmations, 3)
        XCTAssertEqual(requestedURLs.filter { $0.hasSuffix("/blocks/tip/height") }.count, 2)
    }

    @MainActor
    func testPendingTransactionsReadsAndWritesPreimagesOncePerLoad() async {
        let mintURL = "https://mint.example.com"
        let storage = CountingStorage()
        let store = WalletStore(storage: storage)
        store.savePaymentPreimages(["quote-1": "existing-txid"])
        storage.resetCounts()

        let service = TransactionService(
            walletRepository: { nil },
            walletDatabase: { nil },
            getTrackedMintUrls: { [mintURL] },
            walletStore: store,
            observeOnchainPayment: { address, _, _, _ in
                OnchainPaymentObservation(txid: "tx-\(address)", amount: 100, confirmed: false, confirmations: nil)
            }
        )

        func makeQuote(id: String, method: Cdk.PaymentMethod, request: String) -> MintQuote {
            MintQuote(
                id: id,
                amount: method == .bolt11 ? Amount(value: 100) : nil,
                unit: .sat,
                request: request,
                state: .unpaid,
                expiry: 0,
                mintUrl: MintUrl(url: mintURL),
                amountIssued: Amount(value: 0),
                amountPaid: Amount(value: 0),
                updatedAt: 1,
                estimatedBlocks: nil,
                paymentMethod: method,
                secretKey: nil,
                usedByOperation: nil,
                version: 0
            )
        }

        let quotes = [
            makeQuote(id: "quote-1", method: .bolt11, request: "lnbc1a"),
            makeQuote(id: "quote-2", method: .bolt11, request: "lnbc1b"),
            makeQuote(id: "quote-3", method: .onchain, request: "bc1qone"),
            makeQuote(id: "quote-4", method: .onchain, request: "bc1qtwo")
        ]
        var timestamps: [String: TimeInterval] = [:]
        let rows = await service.pendingTransactions(
            from: quotes,
            trackedMintUrls: [mintURL],
            quoteIdsWithTransactions: [],
            timestamps: &timestamps,
            includeRemoteObservations: true,
            retryStates: [:]
        )

        XCTAssertEqual(rows.count, 4)
        XCTAssertEqual(storage.readCounts[StorageKeys.paymentPreimages], 1)
        XCTAssertEqual(storage.writeCounts[StorageKeys.paymentPreimages], 1)
        XCTAssertEqual(storage.readCounts[StorageKeys.mintQuoteSchedules] ?? 0, 0)
        XCTAssertEqual(store.loadPaymentPreimages()["quote-3"], "tx-bc1qone")
        XCTAssertEqual(store.loadPaymentPreimages()["quote-4"], "tx-bc1qtwo")
    }

    func testShouldReloadHistoryAfterMintQuoteRefreshSkipsUnchangedUnpaidLightning() {
        func makeResult(
            method: PaymentMethodKind,
            state: MintQuoteState = .pending,
            amountPaid: UInt64 = 0,
            amountIssued: UInt64 = 0,
            expiry: UInt64? = UInt64(Date().addingTimeInterval(600).timeIntervalSince1970),
            retryState: MintQuoteRetryState = .none
        ) -> MintQuoteReconciliationResult {
            let quote = MintQuoteInfo(
                id: "q1",
                request: "req",
                amount: 100,
                isAmountless: method == .bolt12,
                paymentMethod: method,
                state: state,
                expiry: expiry,
                createdAt: nil,
                amountPaid: amountPaid,
                amountIssued: amountIssued
            )
            return MintQuoteReconciliationResult(
                observed: quote,
                retryStatus: MintQuoteRetryStatus(state: retryState)
            )
        }

        XCTAssertFalse(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt11),
                hasExistingHistoryRow: true
            )
        )
        XCTAssertTrue(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt11),
                hasExistingHistoryRow: false
            )
        )
        XCTAssertFalse(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt12),
                hasExistingHistoryRow: false
            )
        )
        XCTAssertTrue(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .onchain),
                hasExistingHistoryRow: true
            ),
            "On-chain polls must still reload so scoped explorer observations update"
        )
        XCTAssertTrue(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt11, expiry: 1),
                hasExistingHistoryRow: true
            )
        )
        XCTAssertTrue(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt11, amountPaid: 100),
                hasExistingHistoryRow: true
            )
        )
        XCTAssertTrue(
            WalletManager.shouldReloadHistoryAfterMintQuoteRefresh(
                result: makeResult(method: .bolt11, retryState: .retryScheduled),
                hasExistingHistoryRow: true
            )
        )
    }
}

private final class CountingStorage: StorageProtocol {
    private let backing = InMemoryStorage()
    var readCounts: [String: Int] = [:]
    var writeCounts: [String: Int] = [:]

    func resetCounts() {
        readCounts.removeAll()
        writeCounts.removeAll()
    }

    func set<T: Codable>(_ value: T, forKey key: String) throws {
        writeCounts[key, default: 0] += 1
        try backing.set(value, forKey: key)
    }

    func get<T: Codable>(forKey key: String) throws -> T? {
        readCounts[key, default: 0] += 1
        return try backing.get(forKey: key)
    }

    func remove(forKey key: String) throws {
        try backing.remove(forKey: key)
    }

    func exists(forKey key: String) -> Bool {
        backing.exists(forKey: key)
    }

    func keys(withPrefix prefix: String) -> [String] {
        backing.keys(withPrefix: prefix)
    }
}
