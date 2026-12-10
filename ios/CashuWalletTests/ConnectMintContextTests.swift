import XCTest
@testable import CashuWallet

/// Pins the one thing the two connect-a-mint contexts are allowed to differ on.
/// The whole point of the shared surface is that everything below the header is
/// identical, so drift here is the failure mode worth catching.
final class ConnectMintContextTests: XCTestCase {
    func testSendContextKeepsItsOwnTitleAndCarriesTheHeadline() {
        // The sheet is still "Send", so the body has to say why it stalled.
        XCTAssertEqual(ConnectMintContext.send.navigationTitle, "Send")
        XCTAssertTrue(ConnectMintContext.send.showsHeadline)
    }

    func testAddMintContextDropsTheRedundantHeadline() {
        // The CTA said "Add mint" and so does the title — a third restatement is
        // the header stacking this redesign removed.
        XCTAssertEqual(ConnectMintContext.addMint.navigationTitle, "Add mint")
        XCTAssertFalse(ConnectMintContext.addMint.showsHeadline)
    }

    func testCopyIsSharedAcrossBothEntryPoints() {
        XCTAssertEqual(ConnectMintContext.headline, "Add a mint first")
        XCTAssertEqual(
            ConnectMintContext.subtitle,
            "Mints issue the ecash you send and receive. Add one to get started."
        )
    }

    @MainActor
    func testFallbackShortlistIsNonEmptyAndCanonical() {
        // Shown when the directory is unreachable; an empty list would silently
        // degrade the picker to a bare "Add by URL" link.
        XCTAssertFalse(MintDirectory.fallbackRecommendations.isEmpty)
        for mint in MintDirectory.fallbackRecommendations {
            XCTAssertEqual(canonicalDiscoveredMintURL(mint.url), mint.url)
            XCTAssertNotNil(mint.name)
        }
    }

    func testDiscoveryCanonicalizesHTTPSURLs() {
        XCTAssertEqual(
            canonicalDiscoveredMintURL(" HTTPS://MINT.EXAMPLE.COM/path/ "),
            "https://mint.example.com/path"
        )
        XCTAssertNil(canonicalDiscoveredMintURL("http://mint.example.com"))
        XCTAssertNil(canonicalDiscoveredMintURL("not-a-url"))
        XCTAssertNil(canonicalDiscoveredMintURL("https://user:secret@mint.example.com"))
        XCTAssertNil(canonicalDiscoveredMintURL("https://mint.example.com?network=test"))
        XCTAssertNil(canonicalDiscoveredMintURL("https://mint.example.com/#fragment"))
    }

    func testDiscoveryPreviewParsesLiveMintCapabilities() throws {
        let data = try XCTUnwrap(
            """
            {
              "name": "Live Mint",
              "description": "Ready",
              "icon_url": "https://mint.example.com/icon.png",
              "nuts": {
                "4": { "methods": [
                  { "method": "bolt11", "unit": "sat" },
                  { "method": "bolt12", "unit": "usd" }
                ] },
                "5": { "methods": [
                  { "method": "onchain", "unit": "sat" }
                ] }
              }
            }
            """.data(using: .utf8)
        )

        let preview = try XCTUnwrap(MintDiscoveryPreviewParser.parse(data))

        XCTAssertEqual(preview.name, "Live Mint")
        XCTAssertEqual(preview.description, "Ready")
        XCTAssertEqual(preview.iconUrl, "https://mint.example.com/icon.png")
        XCTAssertEqual(preview.methods, [.bolt11, .bolt12, .onchain])
    }

    func testDiscoveryFailureStateCanReturnToRetryableRow() {
        let failed = MintDiscoveryAddState.failed("Couldn't connect")

        XCTAssertEqual(failed.failureMessage, "Couldn't connect")
        XCTAssertNotEqual(failed, .adding)
        XCTAssertNotEqual(failed, .added)
    }
}
