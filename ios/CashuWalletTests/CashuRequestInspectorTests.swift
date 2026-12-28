import XCTest
@testable import CashuWallet

/// The Cashu Request page's facts: which rows show, in what order, which can
/// be edited, and what Nearby's line says.
final class CashuRequestInspectorTests: XCTestCase {
    private let testnut = "https://testnut.cashu.space"

    private func format(_ amount: UInt64, _ unit: String) -> String { "\(amount) \(unit)" }

    private func rows(
        _ request: CashuRequest,
        mints: [MintInfo]? = nil,
        transferActive: Bool = false
    ) -> [CashuRequestInspectorRow] {
        CashuRequestInspectorRows.build(
            request: request,
            mints: mints ?? [MintInfo(url: testnut, name: "Testnut", isActive: true, balance: 0)],
            transferActive: transferActive,
            formatAmount: format
        )
    }

    private func row(_ field: CashuRequestInspectorRow.Field, in rows: [CashuRequestInspectorRow]) -> CashuRequestInspectorRow? {
        rows.first { $0.id == field }
    }

    /// Testnut with more than one unit to ask for.
    private var multiUnitMints: [MintInfo] {
        [MintInfo(url: testnut, name: "Testnut", isActive: true, balance: 0,
                  units: ["sat", "usd"], mintUnits: ["sat", "usd"])]
    }

    // MARK: - Rows

    func testAnyAmountRequestShowsAmountThenMint() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(built.map(\.id), [.amount, .mint])
        XCTAssertEqual(row(.amount, in: built)?.value, "Any amount")
        XCTAssertEqual(row(.amount, in: built)?.amount, 0, "Any amount stays a money row so the digits roll in")
        XCTAssertEqual(row(.mint, in: built)?.value, "Testnut")
    }

    func testUnitShowsOnlyWhenThereIsOneToChoose() {
        XCTAssertNil(row(.unit, in: rows(CashuRequest(encoded: "creqA", amount: 21, mints: [testnut]))),
                     "The amount already reads in sats")
        XCTAssertNil(row(.unit, in: rows(CashuRequest(encoded: "creqA"))), "No mint, no units to choose from")

        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]), mints: multiUnitMints)
        XCTAssertEqual(built.map(\.id), [.amount, .mint, .unit])
        XCTAssertEqual(row(.unit, in: built)?.value, "SAT")
    }

    func testAUnitOtherThanSatIsAlwaysSaid() {
        let built = rows(CashuRequest(encoded: "creqA", unit: "usd", mints: [testnut]))

        XCTAssertEqual(row(.unit, in: built)?.value, "USD")
        XCTAssertEqual(row(.unit, in: built)?.isEditable, false, "One unit leaves nothing to choose")
    }

    func testAnAmountThatCanStillBeAddedIsABadge() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.badge, "Set an amount")
        XCTAssertEqual(built.filter { $0.badge != nil }.map(\.id), [.amount], "Everything else is a row")
    }

    func testFixedAmountIsFormattedAndCarriesItsValue() {
        let built = rows(CashuRequest(encoded: "creqA", amount: 21, mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.value, "21 sat")
        XCTAssertEqual(row(.amount, in: built)?.amount, 21)
        XCTAssertNil(row(.amount, in: built)?.badge, "A set amount is a row")
    }

    func testZeroAmountReadsAsAnyAmount() {
        let built = rows(CashuRequest(encoded: "creqA", amount: 0, mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.value, "Any amount")
        XCTAssertEqual(row(.amount, in: built)?.badge, "Set an amount")
    }

    func testRequestWithoutMintReadsAnyMintAndCanChooseOne() {
        let built = rows(CashuRequest(encoded: "creqA"))

        XCTAssertEqual(row(.mint, in: built)?.value, "Any mint")
        XCTAssertEqual(row(.mint, in: built)?.isEditable, true)
        XCTAssertNil(row(.mint, in: built)?.badge, "Any mint is an answer, not something missing")
    }

    func testReadOnlyRowsKeepAnyAmountAndAnyMintAsValues() {
        let arriving = rows(CashuRequest(encoded: "creqA"), transferActive: true)
        XCTAssertEqual(row(.amount, in: arriving)?.value, "Any amount")
        XCTAssertEqual(row(.mint, in: arriving)?.value, "Any mint")
        XCTAssertTrue(arriving.allSatisfy { $0.badge == nil }, "Nothing can be added while a payment arrives")

        let offer = rows(CashuRequest(encoded: "lno1", rail: .bolt12, quoteId: "q"))
        XCTAssertEqual(row(.amount, in: offer)?.value, "Any amount")
        XCTAssertTrue(offer.allSatisfy { $0.badge == nil })
    }

    func testUnknownMintFallsBackToItsHost() {
        let built = rows(CashuRequest(encoded: "creqA", mints: ["https://mint.example.com/Bitcoin"]))

        XCTAssertEqual(row(.mint, in: built)?.value, "mint.example.com")
    }

    func testEcashRequestEditsAmountMintAndAUnitThatHasChoices() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]), mints: multiUnitMints)

        XCTAssertTrue(built.allSatisfy(\.isEditable))
        XCTAssertEqual(row(.amount, in: built)?.accessibilityHint, "Edits the amount")
        XCTAssertEqual(row(.unit, in: built)?.accessibilityHint, "Edits the unit")
    }

    func testNothingIsEditableWhileANearbyPaymentArrives() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]), mints: multiUnitMints, transferActive: true)

        XCTAssertTrue(built.allSatisfy { !$0.isEditable })
        XCTAssertNil(row(.amount, in: built)?.accessibilityHint)
        XCTAssertEqual(built.map(\.id), [.amount, .mint, .unit], "The rows hold still while it does")
    }

    func testOtherRailsShowTheSameFactsReadOnlyWithoutUnit() {
        let request = CashuRequest(encoded: "lno1", amount: 2_100, mints: [testnut], rail: .bolt12, quoteId: "q")
        let built = rows(request)

        XCTAssertEqual(built.map(\.id), [.amount, .mint])
        XCTAssertTrue(built.allSatisfy { !$0.isEditable })
    }

    func testDescriptionAndTotalReceivedFollowWhenPresent() {
        let request = CashuRequest(
            encoded: "creqA",
            mints: [testnut],
            memo: "Coffee tips",
            receivedPayments: [
                CashuRequestPayment(transactionId: "a", amount: 1_200, receivedAt: .now),
                CashuRequestPayment(transactionId: "b", amount: 34, receivedAt: .now),
            ]
        )
        let built = rows(request)

        XCTAssertEqual(built.map(\.id), [.amount, .mint, .description, .totalReceived])
        XCTAssertEqual(row(.description, in: built)?.value, "Coffee tips")
        XCTAssertEqual(row(.description, in: built)?.isEditable, false)
        XCTAssertEqual(row(.totalReceived, in: built)?.value, "1234 sat")
        XCTAssertEqual(row(.totalReceived, in: built)?.amount, 1_234)
        XCTAssertEqual(row(.totalReceived, in: built)?.isEditable, false)
    }

    func testBlankMemoAndNothingReceivedShowNeither() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut], memo: "   "))

        XCTAssertNil(row(.description, in: built))
        XCTAssertNil(row(.totalReceived, in: built))
    }

    // MARK: - Nearby's line

    private func nearby(
        _ phase: BitchatReceivePhase,
        offered: Bool = true,
        name: String = "Bright Falcon",
        sender: String? = nil
    ) -> NearbyReceiveRowModel? {
        var state = BitchatReceiveState(phase: phase, localNickname: name)
        state.senderNickname = sender
        return NearbyReceiveRowModel.make(offered: offered, state: state, fallbackName: "Saved Name")
    }

    func testNoNearbyWhenNotOfferedOrNotVisible() {
        XCTAssertNil(nearby(.broadcasting, offered: false))
        XCTAssertNil(nearby(.inactive))
        XCTAssertNil(nearby(.unavailable))
    }

    func testVisibleLineBreathesAndItsNameCanBeEdited() throws {
        let model = try XCTUnwrap(nearby(.broadcasting))

        XCTAssertEqual(model.face, .visible)
        XCTAssertEqual(model.overline, "Visible nearby")
        XCTAssertEqual(model.name, "Bright Falcon")
        XCTAssertTrue(model.breathes)
        XCTAssertTrue(model.isEditable)
    }

    func testSessionWithoutANameUsesTheSavedOne() throws {
        XCTAssertEqual(try XCTUnwrap(nearby(.broadcasting, name: " ")).name, "Saved Name")
    }

    func testConnectedPayerTakesTheOverline() throws {
        let model = try XCTUnwrap(nearby(.connected, sender: "Quiet Otter"))

        XCTAssertEqual(model.face, .connected)
        XCTAssertEqual(model.overline, "Quiet Otter connected")
        XCTAssertFalse(model.breathes)
        XCTAssertFalse(model.isEditable)
        XCTAssertEqual(try XCTUnwrap(nearby(.verifying, sender: "Quiet Otter")).face, .connected)
    }

    func testConnectedPayerWithoutANameIsTheSender() throws {
        XCTAssertEqual(try XCTUnwrap(nearby(.connected)).overline, "Sender connected")
    }

    func testArrivingPaymentKeepsTheVisibleLineBehindTheOverlay() throws {
        XCTAssertEqual(try XCTUnwrap(nearby(.receiving)).face, .visible)
    }

    func testSetupStatesKeepTheirPromptWords() throws {
        let permission = try XCTUnwrap(nearby(.permissionRequired))
        XCTAssertTrue(permission.isSetup)
        XCTAssertEqual(permission.setupTitle, "Allow Bluetooth for Nearby")

        let off = try XCTUnwrap(nearby(.bluetoothOff))
        XCTAssertTrue(off.isSetup)
        XCTAssertEqual(off.setupTitle, "Turn on Bluetooth for Nearby")
        XCTAssertFalse(off.isEditable)
    }

    // MARK: - QR size

    func testQRKeepsItsFullSizeWhenThereIsRoom() {
        XCTAssertEqual(CashuRequestPageMetrics.qrSize(width: 402, height: 900, detailsHeight: 300), 280)
    }

    func testQRShrinksToFitTheDetailsThenStopsAtItsFloor() {
        let fitted = CashuRequestPageMetrics.qrSize(width: 402, height: 660, detailsHeight: 360)
        XCTAssertLessThan(fitted, 280)
        XCTAssertGreaterThan(fitted, 200)
        XCTAssertEqual(CashuRequestPageMetrics.qrSize(width: 402, height: 500, detailsHeight: 900), 200)
    }

    func testQRNeverOutgrowsANarrowWindow() {
        XCTAssertEqual(CashuRequestPageMetrics.qrSize(width: 240, height: 900, detailsHeight: 100), 176)
    }
}
