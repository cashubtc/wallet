import XCTest
@testable import CashuWallet

final class HistorySearchTests: XCTestCase {
    func testFailedHistoryIconUsesXForBothDirections() {
        for direction in [WalletTransaction.TransactionType.incoming, .outgoing] {
            XCTAssertEqual(TransactionIcon(direction: direction, isFailed: true).symbolName, "xmark")
        }
        XCTAssertEqual(TransactionIcon(direction: .incoming).symbolName, "arrow.down")
        XCTAssertEqual(TransactionIcon(direction: .outgoing).symbolName, "arrow.up")
    }


    private func makeTransaction(
        amount: UInt64 = 210,
        memo: String? = nil
    ) -> WalletTransaction {
        WalletTransaction(
            id: "tx-1",
            amount: amount,
            type: .incoming,
            kind: .ecash,
            date: Date(),
            memo: memo,
            status: .completed
        )
    }

    private func makeRequest(
        amount: UInt64? = 500,
        memo: String? = nil
    ) -> CashuRequest {
        CashuRequest(
            encoded: "creqAtest",
            amount: amount,
            memo: memo
        )
    }

    func testTransactionMatchesMemoCaseInsensitively() {
        let tx = makeTransaction(memo: "Coffee with Alice")
        XCTAssertTrue(HistorySearch.matches(query: "coffee", transaction: tx))
        XCTAssertTrue(HistorySearch.matches(query: "ALICE", transaction: tx))
        XCTAssertTrue(HistorySearch.matches(query: "  With Alice  ", transaction: tx))
    }

    func testTransactionWithoutMemoDoesNotMatchMemoQuery() {
        let tx = makeTransaction(memo: nil)
        XCTAssertFalse(HistorySearch.matches(query: "coffee", transaction: tx))
    }

    func testTransactionStillMatchesTitleAndAmount() {
        let tx = makeTransaction(amount: 210, memo: nil)
        XCTAssertTrue(HistorySearch.matches(query: "ecash", transaction: tx))
        XCTAssertTrue(HistorySearch.matches(query: "21", transaction: tx))
    }

    func testRequestMatchesMemoCaseInsensitively() {
        let req = makeRequest(memo: "Dinner split Friday")
        XCTAssertTrue(HistorySearch.matches(query: "dinner", request: req, receivedTotal: 0))
        XCTAssertTrue(HistorySearch.matches(query: "FRIDAY", request: req, receivedTotal: 0))
    }

    func testRequestWithoutMemoDoesNotMatchMemoQuery() {
        let req = makeRequest(memo: nil)
        XCTAssertFalse(HistorySearch.matches(query: "dinner", request: req, receivedTotal: 0))
    }

    func testRequestStillMatchesTitleAndAmounts() {
        let req = makeRequest(amount: 500, memo: nil)
        XCTAssertTrue(HistorySearch.matches(query: "cashu", request: req, receivedTotal: 0))
        XCTAssertTrue(HistorySearch.matches(query: "50", request: req, receivedTotal: 0))
        XCTAssertTrue(HistorySearch.matches(query: "42", request: req, receivedTotal: 420))
    }

    func testBlankQueryMatchesEverything() {
        let tx = makeTransaction(memo: nil)
        let req = makeRequest(amount: nil, memo: nil)
        XCTAssertTrue(HistorySearch.matches(query: "", transaction: tx))
        XCTAssertTrue(HistorySearch.matches(query: "   ", transaction: tx))
        XCTAssertTrue(HistorySearch.matches(query: "", request: req, receivedTotal: 0))
        XCTAssertTrue(HistorySearch.matches(query: "   ", request: req, receivedTotal: 0))
    }

    func testReceivedTotalsByRequestIDAggregatesInSinglePass() {
        let now = Date()
        let tx1 = WalletTransaction(id: "tx-1", amount: 100, type: .incoming, kind: .ecash, date: now, memo: nil, status: .completed)
        let tx2 = WalletTransaction(id: "tx-2", amount: 250, type: .incoming, kind: .ecash, date: now, memo: nil, status: .completed)
        let tx3 = WalletTransaction(id: "tx-3", amount: 500, type: .incoming, kind: .ecash, date: now, memo: nil, status: .completed)

        let reqMulti = CashuRequest(
            id: "req-multi",
            encoded: "creqAmulti",
            amount: 500,
            receivedPayments: [
                .init(transactionId: "tx-1", amount: 100, receivedAt: now),
                .init(transactionId: "tx-2", amount: 250, receivedAt: now),
                .init(transactionId: "tx-1", amount: 100, receivedAt: now), // duplicate tx id counted once
            ]
        )
        let reqMissing = CashuRequest(
            id: "req-missing",
            encoded: "creqAmissing",
            amount: 100,
            receivedPayments: [
                .init(transactionId: "tx-unknown", amount: 100, receivedAt: now),
            ]
        )
        let reqEmpty = CashuRequest(id: "req-empty", encoded: "creqAempty", amount: 100)

        let totals = HistoryView.receivedTotalsByRequestID(
            requests: [reqMulti, reqMissing, reqEmpty],
            transactions: [tx1, tx2, tx3]
        )

        XCTAssertEqual(totals["req-multi"], 350)
        XCTAssertEqual(totals["req-missing"], 0)
        XCTAssertNil(totals["req-empty"])
    }
}

final class HistoryRelativeDateTests: XCTestCase {
    /// History used to read "Now" for anything ahead of the phone's clock.
    func testADateAheadOfTheClockReadsAsItsTimeOrDateNotNow() {
        let calendar = Calendar.current
        let now = calendar.date(from: DateComponents(year: 2026, month: 8, day: 2, hour: 12))!
        let soon = now.addingTimeInterval(30)
        let laterToday = now.addingTimeInterval(20 * 60)
        let inThreeDays = calendar.date(byAdding: .day, value: 3, to: now)!

        XCTAssertEqual(TransactionRowView.formatRelativeDate(soon, now: now), "Now")
        XCTAssertNotEqual(TransactionRowView.formatRelativeDate(laterToday, now: now), "Now")
        XCTAssertFalse(TransactionRowView.formatRelativeDate(laterToday, now: now).contains("ago"))
        XCTAssertNotEqual(TransactionRowView.formatRelativeDate(inThreeDays, now: now), "Now")
        XCTAssertFalse(TransactionRowView.formatRelativeDate(inThreeDays, now: now).contains("ago"))
    }

    func testThePastStillReadsAsBefore() {
        let calendar = Calendar.current
        let now = calendar.date(from: DateComponents(year: 2026, month: 8, day: 2, hour: 12))!
        XCTAssertEqual(TransactionRowView.formatRelativeDate(now.addingTimeInterval(-30), now: now), "Now")
        XCTAssertEqual(TransactionRowView.formatRelativeDate(now.addingTimeInterval(-15 * 60), now: now), "15 min ago")
        XCTAssertTrue(
            TransactionRowView.formatRelativeDate(calendar.date(byAdding: .day, value: -1, to: now)!, now: now)
                .hasPrefix("Yesterday ")
        )
    }
}
