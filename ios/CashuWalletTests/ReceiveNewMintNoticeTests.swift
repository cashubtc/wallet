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
