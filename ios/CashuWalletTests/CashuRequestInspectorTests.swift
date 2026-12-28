import XCTest
@testable import CashuWallet

/// What the Cashu Request page says about a request: which choices sit on
/// chips, what is said in lines, and what the Nearby line says.
final class CashuRequestInspectorTests: XCTestCase {
    private let testnut = "https://testnut.cashu.space"

    private func format(_ amount: UInt64, _ unit: String) -> String { "\(amount) \(unit)" }

    private func facts(
        _ request: CashuRequest,
        mints: [MintInfo]? = nil,
        transferActive: Bool = false
    ) -> CashuRequestFacts {
        CashuRequestInspector.facts(
            request: request,
            mints: mints ?? [MintInfo(url: testnut, name: "Testnut", isActive: true, balance: 0)],
            transferActive: transferActive,
            formatAmount: format
        )
    }

    private func choice(_ field: CashuRequestChoice.Field, in facts: CashuRequestFacts) -> CashuRequestChoice? {
        facts.choices.first { $0.id == field }
    }

    // MARK: - Facts

    func testAnAnyAmountRequestOffersItsAmountThenItsMint() {
        let built = facts(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(built.choices.map(\.id), [.amount, .mint])
        XCTAssertEqual(choice(.amount, in: built)?.title, "Set an amount")
        XCTAssertEqual(choice(.amount, in: built)?.isPrompt, true)
        XCTAssertEqual(choice(.amount, in: built)?.amount, 0, "No amount stays on the money's text view so the digits roll in")
        XCTAssertEqual(choice(.mint, in: built)?.title, "Testnut")
        XCTAssertEqual(choice(.mint, in: built)?.isPrompt, false, "A chosen mint reads as its name")
        XCTAssertEqual(built.lines, [], "Sats go without saying")
        XCTAssertNil(built.description)
        XCTAssertNil(built.received)
    }

    func testAFixedAmountIsFormattedAndCarriesItsValue() {
        let amount = choice(.amount, in: facts(CashuRequest(encoded: "creqA", amount: 21, mints: [testnut])))

        XCTAssertEqual(amount?.title, "21 sat")
        XCTAssertEqual(amount?.amount, 21)
        XCTAssertEqual(amount?.isPrompt, false)
    }

    func testAZeroAmountIsNoAmount() {
        let amount = choice(.amount, in: facts(CashuRequest(encoded: "creqA", amount: 0, mints: [testnut])))

        XCTAssertEqual(amount?.title, "Set an amount")
        XCTAssertEqual(amount?.isPrompt, true)
    }

    func testARequestWithoutAMintAsksForOne() {
        let mint = choice(.mint, in: facts(CashuRequest(encoded: "creqA")))

        XCTAssertEqual(mint?.title, "Choose a mint")
        XCTAssertEqual(mint?.isPrompt, true)
    }

    func testAnUnknownMintFallsBackToItsHost() {
        let built = facts(CashuRequest(encoded: "creqA", mints: ["https://mint.example.com/Bitcoin"]))

        XCTAssertEqual(choice(.mint, in: built)?.title, "mint.example.com")
    }

    func testVoiceOverHearsWhatAChipEdits() {
        let built = facts(CashuRequest(encoded: "creqA", mints: [testnut]))

        XCTAssertEqual(choice(.amount, in: built)?.label, "Amount")
        XCTAssertEqual(choice(.amount, in: built)?.accessibilityHint, "Edits the amount")
        XCTAssertEqual(choice(.mint, in: built)?.accessibilityHint, "Edits the mint")
    }

    func testTheUnitIsAChoiceOnlyWhenTheMintHasSeveral() {
        let mints = [MintInfo(url: testnut, name: "Testnut", isActive: true, balance: 0,
                              units: ["sat", "usd"], mintUnits: ["sat", "usd"])]
        let built = facts(CashuRequest(encoded: "creqA", mints: [testnut]), mints: mints)

        XCTAssertEqual(built.choices.map(\.id), [.amount, .mint, .unit])
        XCTAssertEqual(choice(.unit, in: built)?.title, "SAT")
        XCTAssertEqual(built.lines, [])
    }

    func testAUnitThatIsNotSatsIsSaidWhenItCannotBeChanged() {
        let built = facts(CashuRequest(encoded: "creqA", unit: "usd", mints: [testnut]))

        XCTAssertEqual(built.choices.map(\.id), [.amount, .mint])
        XCTAssertEqual(built.lines, ["Paid in USD"])
    }

    func testNothingCanBeChangedWhileANearbyPaymentArrives() {
        let built = facts(CashuRequest(encoded: "creqA", mints: [testnut]), transferActive: true)

        XCTAssertEqual(built.choices.map(\.id), [.amount, .mint], "The chips stay, so the page holds still")
        XCTAssertTrue(built.choices.allSatisfy { !$0.isEnabled })
    }

    func testOtherRailsSayTheSameFactsInALine() {
        let offer = facts(CashuRequest(encoded: "lno1", amount: 2_100, mints: [testnut], rail: .bolt12, quoteId: "q"))
        XCTAssertEqual(offer.choices, [])
        XCTAssertEqual(offer.lines, ["2100 sat to Testnut"])

        let open = facts(CashuRequest(encoded: "lno1", mints: [testnut], rail: .bolt12, quoteId: "q"))
        XCTAssertEqual(open.lines, ["Any amount to Testnut"])
    }

    func testTheDescriptionAndWhatCameInFollowWhenPresent() {
        let request = CashuRequest(
            encoded: "creqA",
            mints: [testnut],
            memo: "Coffee tips",
            receivedPayments: [
                CashuRequestPayment(transactionId: "a", amount: 1_200, receivedAt: .now),
                CashuRequestPayment(transactionId: "b", amount: 34, receivedAt: .now),
            ]
        )
        let built = facts(request)

        XCTAssertEqual(built.description, "Coffee tips")
        XCTAssertEqual(built.received, "1234 sat received")
    }

    func testABlankMemoAndNothingReceivedSayNothing() {
        let built = facts(CashuRequest(encoded: "creqA", mints: [testnut], memo: "   "))

        XCTAssertNil(built.description)
        XCTAssertNil(built.received)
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
