import XCTest
@testable import CashuWallet

@MainActor
final class CashuRequestPaymentObservationTests: XCTestCase {
    private var suiteName: String!
    private var defaults: UserDefaults!
    private var store: CashuRequestStore!

    override func setUp() {
        super.setUp()
        suiteName = "CashuRequestPaymentObservationTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)
        defaults.removePersistentDomain(forName: suiteName)
        store = CashuRequestStore(userDefaults: defaults)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        store = nil
        defaults = nil
        suiteName = nil
        super.tearDown()
    }

    func testCumulativeTotalSurvivesReopeningAndDuplicateDelivery() throws {
        let request = store.createNew(id: "total-request", unit: "usd", encoded: "creqAtotal")
        XCTAssertEqual(request.totalReceived, 0)
        store.attachPayment(requestId: request.id, transactionId: "first", amount: 1234)
        XCTAssertEqual(store.request(withId: request.id)?.totalReceived, 1234)
        store.attachPayment(requestId: request.id, transactionId: "second", amount: 66)
        store.attachPayment(requestId: request.id, transactionId: "second", amount: 66)
        let reopened = CashuRequestStore(userDefaults: defaults)
        let saved = try XCTUnwrap(reopened.request(withId: request.id))
        XCTAssertEqual(saved.totalReceived, 1300)
        XCTAssertEqual(saved.receivedPayments.count, 2)
        XCTAssertEqual(saved.unit, "usd")
        XCTAssertNil(saved.amount, "Received totals must not become the requested amount")
    }

    func testUnrelatedConcurrentBalanceIncreaseDoesNotProduceRequestSuccess() throws {
        let watchedRequest = store.createNew(id: "watched-request", encoded: "creqAwatched")
        _ = store.createNew(id: "unrelated-request", encoded: "creqAunrelated")
        var observation = CashuRequestPaymentObservation(
            existingPayments: watchedRequest.receivedPayments
        )
        var walletBalance: UInt64 = 100

        store.attachPayment(
            requestId: "unrelated-request",
            transactionId: "unrelated-payment",
            amount: 25
        )
        walletBalance += 25

        XCTAssertEqual(walletBalance, 125)
        let watchedPayments = try XCTUnwrap(
            store.request(withId: "watched-request")?.receivedPayments
        )
        XCTAssertNil(observation.newlyLinkedPayment(in: watchedPayments))
    }

    func testNewlyLinkedRequestPaymentProducesRequestSuccess() throws {
        let request = store.createNew(id: "watched-request", encoded: "creqAwatched")
        var observation = CashuRequestPaymentObservation(
            existingPayments: request.receivedPayments
        )
        store.attachPayment(
            requestId: request.id,
            transactionId: "request-payment",
            amount: 21
        )
        let linkedPayments = try XCTUnwrap(
            store.request(withId: request.id)?.receivedPayments
        )
        let payment = try XCTUnwrap(linkedPayments.first)

        XCTAssertEqual(
            observation.newlyLinkedPayment(in: linkedPayments),
            payment
        )
        XCTAssertNil(observation.newlyLinkedPayment(in: linkedPayments))
    }

    func testExistingRequestPaymentsEstablishBaselineWithoutReplayingSuccess() {
        let existing = CashuRequestPayment(
            transactionId: "existing-payment",
            amount: 13,
            receivedAt: Date()
        )
        var observation = CashuRequestPaymentObservation(existingPayments: [existing])

        XCTAssertNil(observation.newlyLinkedPayment(in: [existing]))
    }

    func testSameRequestReceivesAgainAfterAcknowledgingFirstPayment() throws {
        let request = store.createNew(id: "reusable-request", encoded: "creqAreusable")
        var observation = CashuRequestPaymentObservation(existingPayments: [])
        for id in ["first", "second"] {
            store.attachPayment(requestId: request.id, transactionId: id, amount: 21)
            let current = try XCTUnwrap(store.request(withId: request.id))
            XCTAssertEqual(current.encoded, request.encoded)
            XCTAssertEqual(observation.newlyLinkedPayment(in: current.receivedPayments)?.transactionId, id)
            XCTAssertNil(observation.newlyLinkedPayment(in: current.receivedPayments))
        }
    }

    func testPaymentArrivingDuringReceiptRemainsAvailableAfterDone() {
        var observation = CashuRequestPaymentObservation(existingPayments: [])
        let first = CashuRequestPayment(transactionId: "first", amount: 21, receivedAt: Date())
        let second = CashuRequestPayment(transactionId: "second", amount: 34, receivedAt: Date())
        XCTAssertEqual(observation.newlyLinkedPayment(in: [first]), first)
        // The screen pauses observation while showing the first receipt.
        XCTAssertEqual(observation.newlyLinkedPayment(in: [first, second]), second)
        XCTAssertNil(observation.newlyLinkedPayment(in: [first, second]))
    }
}

final class ReusableMintPaymentObservationTests: XCTestCase {
    func testSuccessUsesEachPaymentDeltaAcrossRepeatedQRPresentations() {
        var observation = ReusableMintPaymentObservation()
        observation.startObserving(quoteID: "offer", amountIssued: 0)
        XCTAssertNil(observation.newlyIssuedAmount(0))
        XCTAssertEqual(observation.newlyIssuedAmount(21), 21)
        observation.startObserving(quoteID: "offer", amountIssued: 21)
        XCTAssertNil(observation.newlyIssuedAmount(21))
        XCTAssertEqual(observation.newlyIssuedAmount(42), 21)
        observation.startObserving(quoteID: "offer", amountIssued: 42)
        XCTAssertEqual(observation.newlyIssuedAmount(76), 34)
    }

    func testSavedOfferAndStaleSnapshotsDoNotReplaySuccess() {
        var observation = ReusableMintPaymentObservation()
        observation.startObserving(quoteID: "saved-offer", amountIssued: 100)
        XCTAssertNil(observation.newlyIssuedAmount(100))
        XCTAssertNil(observation.newlyIssuedAmount(0))
        XCTAssertEqual(observation.newlyIssuedAmount(121), 21)
        XCTAssertNil(observation.newlyIssuedAmount(100))
        XCTAssertNil(observation.newlyIssuedAmount(121))
    }

    func testPaymentIssuedWhileReceiptIsOpenIsNotAbsorbedIntoBaseline() {
        var observation = ReusableMintPaymentObservation()
        observation.startObserving(quoteID: "offer", amountIssued: 0)
        XCTAssertEqual(observation.newlyIssuedAmount(21), 21)
        observation.startObserving(quoteID: "offer", amountIssued: 55)
        XCTAssertEqual(observation.newlyIssuedAmount(55), 34)
    }

    func testSwitchingOfferEstablishesItsOwnBaseline() {
        var observation = ReusableMintPaymentObservation()
        observation.startObserving(quoteID: "first-offer", amountIssued: 100)
        observation.startObserving(quoteID: "second-offer", amountIssued: 7)
        XCTAssertNil(observation.newlyIssuedAmount(7))
        XCTAssertEqual(observation.newlyIssuedAmount(28), 21)
    }
}

final class CashuRequestReceiptMintTests: XCTestCase {
    private let mints = [
        MintInfo(url: "https://first.example", name: "First Mint", isActive: true, balance: 0),
        MintInfo(url: "https://second.example", name: "Second Mint", isActive: true, balance: 0),
    ]

    private func transaction(id: String, mintUrl: String?) -> WalletTransaction {
        var tx = WalletTransaction(
            id: id, amount: 21, type: .incoming, kind: .ecash,
            date: Date(), memo: nil, status: .completed
        )
        tx.mintUrl = mintUrl
        return tx
    }

    private func payment(_ id: String = "paid", mintUrl: String? = nil) -> CashuRequestPayment {
        CashuRequestPayment(transactionId: id, amount: 21, receivedAt: Date(), mintUrl: mintUrl)
    }

    func testNamesTheMintRecordedOnThePaymentBeforeTransactionsLoad() {
        let name = CashuRequestReceiptMint.displayName(
            payment: payment("nostr-event-id", mintUrl: "https://second.example/"),
            requestMints: [],
            transactions: [],
            mints: mints
        )
        XCTAssertEqual(name, "Second Mint", "A payment recorded under an event id still names its mint")
    }

    func testPaymentMintWinsOverTransactionAndRequestMints() {
        let name = CashuRequestReceiptMint.displayName(
            payment: payment(mintUrl: "https://second.example"),
            requestMints: ["https://first.example"],
            transactions: [transaction(id: "paid", mintUrl: "https://first.example")],
            mints: mints
        )
        XCTAssertEqual(name, "Second Mint")
    }

    func testNamesTheMintThePaymentWasCreditedTo() {
        let name = CashuRequestReceiptMint.displayName(
            payment: payment(),
            requestMints: ["https://first.example", "https://second.example"],
            transactions: [transaction(id: "paid", mintUrl: "https://second.example")],
            mints: mints
        )
        XCTAssertEqual(name, "Second Mint", "A multi-mint request must not name its first mint")
    }

    func testCreditedMintOutsideTheWalletShowsItsHost() {
        let name = CashuRequestReceiptMint.displayName(
            payment: payment(),
            requestMints: [],
            transactions: [transaction(id: "paid", mintUrl: "https://unknown.example/")],
            mints: mints
        )
        XCTAssertEqual(name, "unknown.example")
    }

    func testFallsBackToTheRequestsOnlyMintBeforeTheTransactionLoads() {
        let name = CashuRequestReceiptMint.displayName(
            payment: payment(),
            requestMints: ["https://first.example"],
            transactions: [],
            mints: mints
        )
        XCTAssertEqual(name, "First Mint")
    }

    func testBlankMintUrlsCountAsUnknown() {
        XCTAssertEqual(CashuRequestReceiptMint.displayName(
            payment: payment(mintUrl: "  "),
            requestMints: ["https://first.example"],
            transactions: [transaction(id: "paid", mintUrl: "")],
            mints: mints
        ), "First Mint", "Blank URLs fall through to the next source")
        XCTAssertNil(CashuRequestReceiptMint.displayName(
            payment: payment(mintUrl: ""),
            requestMints: [" "],
            transactions: [transaction(id: "paid", mintUrl: "\n")],
            mints: mints
        ), "A blank mint must hide the row, not show an empty value")
    }

    func testOmitsTheRowWhenTheCreditedMintIsUnknown() {
        XCTAssertNil(CashuRequestReceiptMint.displayName(
            payment: payment(),
            requestMints: [],
            transactions: [],
            mints: mints
        ), "An unlocked request must not show \"Any mint\" on a receipt")
        XCTAssertNil(CashuRequestReceiptMint.displayName(
            payment: payment(),
            requestMints: ["https://first.example", "https://second.example"],
            transactions: [transaction(id: "other", mintUrl: "https://first.example")],
            mints: mints
        ))
    }

    func testPaymentsStoredWithoutAMintStillDecode() throws {
        let legacy = Data(#"{"transactionId":"old","amount":21,"receivedAt":0}"#.utf8)
        let decoded = try JSONDecoder().decode(CashuRequestPayment.self, from: legacy)
        XCTAssertEqual(decoded.transactionId, "old")
        XCTAssertNil(decoded.mintUrl)

        let recorded = CashuRequestPayment(
            transactionId: "new", amount: 21, receivedAt: Date(timeIntervalSince1970: 0),
            mintUrl: "https://second.example"
        )
        let roundTrip = try JSONDecoder().decode(
            CashuRequestPayment.self, from: JSONEncoder().encode(recorded)
        )
        XCTAssertEqual(roundTrip, recorded)
    }

    @MainActor
    func testStoreRecordsTheMintOnAttach() {
        let suite = "CashuRequestReceiptMintTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CashuRequestStore(userDefaults: defaults)
        let request = store.createNew(id: "mint-request", encoded: "creqAmint")
        store.attachPayment(
            requestId: request.id, transactionId: "event", amount: 21, mintUrl: "https://second.example"
        )
        let reopened = CashuRequestStore(userDefaults: defaults)
        XCTAssertEqual(
            reopened.request(withId: request.id)?.receivedPayments.first?.mintUrl,
            "https://second.example"
        )
    }
}
