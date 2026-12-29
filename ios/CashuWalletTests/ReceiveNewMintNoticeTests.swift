import XCTest
import Cdk
@testable import CashuWallet

/// The "New mint" notice on the Receive Ecash page shows from the first frame, for every token.
/// It used to wait for the mint's fee preview, so it appeared after Receive was live.
final class ReceiveNewMintNoticeTests: XCTestCase {
    /// A token from https://preview.invalid (TokenServiceTests' preview fixture).
    private let token = "cashuBpGFtd2h0dHBzOi8vcHJldmlldy5pbnZhbGlkYXVjdXNkYWRsUHJldmlldyBtZW1vYXSBomFpSAGrq6urq6urYXCBo2FhCGFzaXByZXZpZXctMGFjWCECeb5mfvncu6xVoGKVzocLBwKb_NstzijZWfKBWxb4F5g"

    func testTheMintIsReadFromTheTokenAsThePageIsMade() throws {
        // What init has, with no wallet and before any fee: the same mint parseToken reads later.
        let decoded = try Token.decode(encodedToken: token)
        XCTAssertEqual(ReceiveTokenDetailView.tokenMintUrl(decoded), "https://preview.invalid")
        XCTAssertEqual(ReceiveTokenDetailView.tokenMintUrl(decoded), try decoded.mintUrl().url)
        XCTAssertEqual(ReceiveTokenDetailView.tokenMintUrl(nil), "")
    }

    func testOnlyTheMintDecidesTheNotice() {
        // The fee isn't an input: the notice is the same while it loads, once it lands and if
        // the mint can't be reached.
        XCTAssertTrue(ReceiveTokenDetailView.warnsOfNewMint(mintUrl: "https://preview.invalid", mintIsKnown: false))
        XCTAssertFalse(ReceiveTokenDetailView.warnsOfNewMint(mintUrl: "https://preview.invalid", mintIsKnown: true))
        // A token that didn't decode names no mint.
        XCTAssertFalse(ReceiveTokenDetailView.warnsOfNewMint(mintUrl: "", mintIsKnown: false))
    }
}

/// Return in the Send "To" and Receive token fields closes the keyboard rather
/// than typing a line break; a paste is left alone.
final class ReturnClosesKeyboardTests: XCTestCase {
    func testReturnTypedAnywhereCounts() {
        XCTAssertTrue(ReturnClosesKeyboard.isTypedReturn(old: "", new: "\n"))
        XCTAssertTrue(ReturnClosesKeyboard.isTypedReturn(old: "cashuB", new: "cashuB\n"))
        XCTAssertTrue(ReturnClosesKeyboard.isTypedReturn(old: "cashuB", new: "cas\nhuB"))
    }

    func testOtherEditsDoNot() {
        XCTAssertFalse(ReturnClosesKeyboard.isTypedReturn(old: "cashu", new: "cashuB"))
        XCTAssertFalse(ReturnClosesKeyboard.isTypedReturn(old: "", new: "line one\nline two"))
        XCTAssertFalse(ReturnClosesKeyboard.isTypedReturn(old: "a\n", new: "a"))
        XCTAssertFalse(ReturnClosesKeyboard.isTypedReturn(old: "ab", new: "a\nc"))
    }
}

/// Picking a mint in Receive Bitcoin applies to that receive only, so the
/// screen keeps its own pick and falls back to the default mint.
final class ReceiveMintSelectionTests: XCTestCase {
    private let alpha = MintInfo(url: "https://alpha.example", name: "Alpha", isActive: true, balance: 0)
    private let beta = MintInfo(url: "https://beta.example", name: "Beta", isActive: true, balance: 0)

    func testOpensOnTheDefaultMint() {
        let mint = ReceiveMintSelection.mint(in: [alpha, beta], pickedURL: nil, defaultMint: beta)
        XCTAssertEqual(mint?.url, beta.url)
    }

    func testAPickOverridesTheDefaultForThisReceive() {
        let mint = ReceiveMintSelection.mint(in: [alpha, beta], pickedURL: alpha.url, defaultMint: beta)
        XCTAssertEqual(mint?.url, alpha.url)
    }

    func testARemovedPickFallsBackToTheDefault() {
        let mint = ReceiveMintSelection.mint(in: [beta], pickedURL: alpha.url, defaultMint: beta)
        XCTAssertEqual(mint?.url, beta.url)
    }

    func testNoDefaultFallsBackToTheFirstMint() {
        let mint = ReceiveMintSelection.mint(in: [alpha, beta], pickedURL: nil, defaultMint: nil)
        XCTAssertEqual(mint?.url, alpha.url)
    }

    func testNoMintsMeansNoSelection() {
        XCTAssertNil(ReceiveMintSelection.mint(in: [], pickedURL: alpha.url, defaultMint: nil))
    }

    func testUsesTheLatestRecordForThePickedMint() {
        let refreshed = MintInfo(url: alpha.url, name: "Alpha", isActive: true, balance: 42)
        let mint = ReceiveMintSelection.mint(in: [refreshed, beta], pickedURL: alpha.url, defaultMint: beta)
        XCTAssertEqual(mint?.balance, 42)
    }
}

final class RequestSheetSizeTests: XCTestCase {
    func testWaitsForBothMeasurementsInEitherOrder() {
        var size = RequestSheetSize()
        XCTAssertNil(size.height)
        size.action = 73
        XCTAssertNil(size.height)
        size.body = 490
        XCTAssertEqual(size.height, 563)

        size = RequestSheetSize(body: 490)
        XCTAssertNil(size.height)
        size.action = 73
        XCTAssertEqual(size.height, 563)
        size.body = 534
        XCTAssertEqual(size.height, 607)
    }
}
