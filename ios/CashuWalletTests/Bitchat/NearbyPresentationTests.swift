import XCTest
@testable import CashuWallet

final class NearbyPresentationTests: XCTestCase {

    func testTrustRulesSafetyCodeAndRememberDefaults() {
        let peer = RememberedBitchatPeer(
            noisePublicKeyHex: String(repeating: "a", count: 64),
            signingPublicKeyHex: String(repeating: "b", count: 64),
            savedLabel: "Cafe",
            lastSeenNickname: "Cafe",
            createdAtEpochMs: 1_000,
            lastPaidAtEpochMs: nil
        )

        XCTAssertEqual(NearbyPresentation.trustMark(for: .new), .new)
        XCTAssertTrue(NearbyPresentation.showsSafetyCode(for: .new))
        XCTAssertTrue(NearbyPresentation.offersRemember(for: .new))
        XCTAssertTrue(NearbyPresentation.rememberByDefault(for: .new))

        XCTAssertEqual(NearbyPresentation.trustMark(for: .remembered(peer)), .remembered)
        XCTAssertFalse(NearbyPresentation.showsSafetyCode(for: .remembered(peer)))
        XCTAssertFalse(NearbyPresentation.offersRemember(for: .remembered(peer)))
        XCTAssertFalse(NearbyPresentation.rememberByDefault(for: .remembered(peer)))

        let imposter: PeerTrustState = .possibleImpersonation(conflictingLabel: "Cafe")
        XCTAssertEqual(NearbyPresentation.trustMark(for: imposter), .caution)
        XCTAssertTrue(NearbyPresentation.showsSafetyCode(for: imposter))
        XCTAssertTrue(NearbyPresentation.offersRemember(for: imposter))
        XCTAssertFalse(NearbyPresentation.rememberByDefault(for: imposter))
    }

    func testAllRejectionCodesRenderLocalWording() {
        for reason in PaymentReceiptReason.allCases {
            var state = BitchatSendState(phase: .failure)
            state.rejection = reason
            state.error = "Injected peer text"
            let detail = NearbyPresentation.statusDetail(for: state)
            XCTAssertEqual(detail, NearbyCopy.rejection(reason))
            XCTAssertNotEqual(detail, "Injected peer text")
        }
    }

    func testRadarPlacementIsDeterministicAndSpreadsOverlaps() {
        let requests = (0..<5).map { idx in
            NearbyPaymentRequest(
                requestId: "req-\(idx)",
                encodedRequest: "creqA...",
                peerId: "0011223344556677",
                noisePublicKeyHex: String(repeating: "1", count: 64),
                signingPublicKeyHex: String(repeating: "2", count: 64),
                advertisedNickname: "Peer \(idx)",
                safetyCode: "123 456",
                shortFingerprint: "111111…111111",
                amount: 100,
                unit: "sat",
                mints: [],
                description: nil,
                trustState: .new,
                rssi: -50,
                hops: 0,
                lastSeenMs: 1_000
            )
        }
        let placements = NearbyPresentation.radarPlacements(for: requests)
        XCTAssertEqual(placements.count, 5)
        XCTAssertEqual(placements, NearbyPresentation.radarPlacements(for: requests))
        XCTAssertTrue(placements.allSatisfy { $0.ring == 0 })

        // Check minimum angular separation around the circle
        let angles = placements.map(\.angleDegrees).sorted()
        for i in 1..<angles.count {
            XCTAssertGreaterThanOrEqual(angles[i] - angles[i - 1], 69.0)
        }
        let wrapGap = (angles[0] + 360.0) - angles[angles.count - 1]
        XCTAssertGreaterThanOrEqual(wrapGap, 69.0)
    }
}
