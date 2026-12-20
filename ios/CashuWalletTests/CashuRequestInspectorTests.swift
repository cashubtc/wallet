import XCTest
@testable import CashuWallet

/// The Cashu Request page's grouped list: which rows show, in what order,
/// which can be edited, and what the Nearby row says.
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

    // MARK: - Rows

    func testAnyAmountRequestShowsAmountMintAndUnitInOrder() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(built.map(\.id), [.amount, .mint, .unit])
        XCTAssertEqual(row(.amount, in: built)?.value, "Any amount")
        XCTAssertEqual(row(.amount, in: built)?.amount, 0, "Any amount stays a money row so the digits roll in")
        XCTAssertEqual(row(.mint, in: built)?.value, "Testnut")
        XCTAssertNil(row(.mint, in: built)?.actionLabel, "A chosen mint reads as its name")
        XCTAssertEqual(row(.unit, in: built)?.value, "SAT")
        XCTAssertNil(row(.unit, in: built)?.actionLabel)
    }

    func testUnsetEditableAmountReadsAsItsAction() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.actionLabel, "Set an amount")
        XCTAssertEqual(row(.amount, in: built)?.isEditable, true)
    }

    func testFixedAmountIsFormattedAndCarriesItsValue() {
        let built = rows(CashuRequest(encoded: "creqA", amount: 21, mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.value, "21 sat")
        XCTAssertEqual(row(.amount, in: built)?.amount, 21)
        XCTAssertNil(row(.amount, in: built)?.actionLabel, "A set amount reads as label and value")
    }

    func testZeroAmountReadsAsAnyAmount() {
        let built = rows(CashuRequest(encoded: "creqA", amount: 0, mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.value, "Any amount")
        XCTAssertEqual(row(.amount, in: built)?.actionLabel, "Set an amount")
    }

    func testRequestWithoutMintReadsAnyMint() {
        let built = rows(CashuRequest(encoded: "creqA"))

        XCTAssertEqual(row(.mint, in: built)?.value, "Any mint")
        XCTAssertEqual(row(.mint, in: built)?.actionLabel, "Choose a mint")
    }

    func testReadOnlyRowsKeepAnyAmountAndAnyMintAsValues() {
        let arriving = rows(CashuRequest(encoded: "creqA"), transferActive: true)
        XCTAssertEqual(row(.amount, in: arriving)?.value, "Any amount")
        XCTAssertEqual(row(.mint, in: arriving)?.value, "Any mint")
        XCTAssertTrue(arriving.allSatisfy { $0.actionLabel == nil }, "A row that can't be tapped is no action")

        let offer = rows(CashuRequest(encoded: "lno1", rail: .bolt12, quoteId: "q"))
        XCTAssertEqual(row(.amount, in: offer)?.value, "Any amount")
        XCTAssertTrue(offer.allSatisfy { $0.actionLabel == nil })
    }

    func testUnknownMintFallsBackToItsHost() {
        let built = rows(CashuRequest(encoded: "creqA", mints: ["https://mint.example.com/Bitcoin"]))

        XCTAssertEqual(row(.mint, in: built)?.value, "mint.example.com")
    }

    func testEcashRequestEditsAmountAndMintButNotASingleUnit() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(row(.amount, in: built)?.isEditable, true)
        XCTAssertEqual(row(.mint, in: built)?.isEditable, true)
        XCTAssertEqual(row(.unit, in: built)?.isEditable, false, "One unit leaves nothing to choose")
        XCTAssertEqual(row(.amount, in: built)?.accessibilityHint, "Edits the amount")
        XCTAssertNil(row(.unit, in: built)?.accessibilityHint)
    }

    func testUnitIsEditableWhenTheMintHasSeveral() {
        let mints = [MintInfo(url: testnut, name: "Testnut", isActive: true, balance: 0,
                              units: ["sat", "usd"], mintUnits: ["sat", "usd"])]
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]), mints: mints)

        XCTAssertEqual(row(.unit, in: built)?.isEditable, true)
    }

    func testNothingIsEditableWhileANearbyPaymentArrives() {
        let built = rows(CashuRequest(encoded: "creqA", mints: [testnut]), transferActive: true)

        XCTAssertTrue(built.allSatisfy { !$0.isEditable })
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

        XCTAssertEqual(built.map(\.id), [.amount, .mint, .unit, .description, .totalReceived])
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

    // MARK: - Nearby row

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

    func testVisibleRowBreathesAndCanBeEdited() throws {
        let model = try XCTUnwrap(nearby(.broadcasting))

        XCTAssertEqual(model.face, .visible)
        XCTAssertEqual(model.overline, "Visible nearby as")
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

    func testArrivingPaymentKeepsTheVisibleRowBehindTheOverlay() throws {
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
