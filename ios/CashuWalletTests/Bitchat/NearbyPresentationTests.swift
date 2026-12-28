import XCTest
@testable import CashuWallet

final class NearbyPresentationTests: XCTestCase {

    func testTrustRulesAndWhoNeedsTheEmojiCheck() {
        let peer = RememberedBitchatPeer(
            noisePublicKeyHex: String(repeating: "a", count: 64),
            signingPublicKeyHex: String(repeating: "b", count: 64),
            savedLabel: "Cafe",
            lastSeenNickname: "Cafe",
            createdAtEpochMs: 1_000,
            lastPaidAtEpochMs: nil
        )
        let imposter: PeerTrustState = .possibleImpersonation(conflictingLabel: "Cafe")

        XCTAssertEqual(NearbyPresentation.trustMark(for: .new), .new)
        XCTAssertEqual(NearbyPresentation.trustMark(for: .remembered(peer)), .remembered)
        XCTAssertEqual(NearbyPresentation.trustMark(for: imposter), .caution)

        XCTAssertTrue(NearbyPresentation.requiresEmojiCheck(for: .new))
        XCTAssertTrue(NearbyPresentation.requiresEmojiCheck(for: imposter))
        XCTAssertFalse(NearbyPresentation.requiresEmojiCheck(for: .remembered(peer)))

        XCTAssertEqual(NearbyPresentation.cardTrustWords(for: .new), "New")
        XCTAssertEqual(NearbyPresentation.cardTrustWords(for: .remembered(peer)), "Remembered")
        XCTAssertEqual(NearbyPresentation.cardTrustWords(for: imposter), "Not the Cafe you saved")
    }

    func testFacesIncludeTheEmojiCheck() {
        XCTAssertEqual(NearbyPresentation.face(for: .handshaking), .nearby)
        XCTAssertEqual(NearbyPresentation.face(for: .verifying), .verify)
        XCTAssertEqual(NearbyPresentation.face(for: .readyToConfirm), .pay)
        XCTAssertFalse(NearbyPresentation.locksDismissal(for: .verifying))
        XCTAssertTrue(NearbyPresentation.releasesInBackground(for: .verifying))
        XCTAssertFalse(NearbyPresentation.usesCompactSheet(for: .verifying))
    }

    func testDiscoverLayoutByCount() {
        XCTAssertEqual(NearbyPresentation.discoverLayout(count: 0), .empty)
        XCTAssertEqual(NearbyPresentation.discoverLayout(count: 1), .single)
        XCTAssertEqual(NearbyPresentation.discoverLayout(count: 2), .list)
        XCTAssertEqual(NearbyPresentation.discoverLayout(count: 9), .list)
    }

    func testStoppedStatusWordsForEachSide() {
        var local = BitchatSendState(phase: .failure)
        local.verificationStop = .local
        local.error = "ignored"
        XCTAssertEqual(NearbyPresentation.statusTitle(for: local), "Stopped")
        XCTAssertEqual(NearbyPresentation.statusDetail(for: local), "Nothing was sent.")
        XCTAssertTrue(NearbyPresentation.failureIsCaution(local))

        var peer = BitchatSendState(phase: .failure)
        peer.verificationStop = .peer
        XCTAssertEqual(NearbyPresentation.statusTitle(for: peer), "Stopped")
        XCTAssertEqual(
            NearbyPresentation.statusDetail(for: peer),
            "They said the emojis didn't match. Nothing was sent."
        )

        // Without a stop the old words still apply.
        let plain = BitchatSendState(phase: .failure)
        XCTAssertEqual(NearbyPresentation.statusTitle(for: plain), NearbyCopy.couldNotConnect)

        // The receiver was reached and withdrew: nothing was sent, but this is no connection problem.
        var withdrawn = BitchatSendState(phase: .failure)
        withdrawn.rejection = .requestInactive
        XCTAssertEqual(NearbyPresentation.statusTitle(for: withdrawn), NearbyCopy.paymentFailed)
        XCTAssertTrue(NearbyPresentation.failureIsCaution(withdrawn))
    }

    func testEmojiCheckCopy() {
        XCTAssertEqual(NearbyCopy.checkTitle, "Check the emojis")
        XCTAssertEqual(NearbyCopy.checkPayerBody("Cafe"), "Cafe should show the same four.")
        XCTAssertEqual(NearbyCopy.checkReceiverBody("Alice"), "Alice wants to pay you. They should see the same four.")
        XCTAssertEqual(NearbyCopy.checkReceiverBody(nil), "Someone wants to pay you. They should see the same four.")
        XCTAssertEqual(NearbyCopy.checkReceiverBody("   "), "Someone wants to pay you. They should see the same four.")
        XCTAssertEqual(NearbyCopy.connected(senderName: "   "), "Sender connected")
        XCTAssertEqual(NearbyCopy.theyMatch, "They match")
        XCTAssertEqual(NearbyCopy.theyDontMatch, "They don't match")
        XCTAssertEqual(NearbyCopy.matched, "Matched")
        XCTAssertEqual(NearbyCopy.payName("Cafe"), "Pay Cafe")
        XCTAssertEqual(NearbyCopy.youAppearAs, "You appear as")
        XCTAssertEqual(NearbyCopy.visibleNearby, "Visible nearby")
        XCTAssertEqual(NearbyCopy.paymentSent, "Payment sent")
        XCTAssertEqual(NearbyCopy.edit, "Edit")
    }

    func testEmojiSlotsAndScreenReaderOrder() {
        let slots = NearbyPresentation.emojiSlots(for: [0x90, 0x44, 0x7C, 0x70])
        XCTAssertEqual(slots.map(\.position), [0, 1, 2, 3])
        XCTAssertEqual(slots.map(\.glyph), ["🎾", "🍍", "⛄", "🍺"])
        XCTAssertEqual(
            NearbyPresentation.emojiAccessibilityLabel(for: [0x90, 0x44, 0x7C, 0x70]),
            "Tennis, Pineapple, Snowman, Beer"
        )
        // Bad input never crashes the screen.
        XCTAssertEqual(NearbyPresentation.emojiSlots(for: [-1, 256, 3]).map(\.label), ["Hamster"])
        XCTAssertTrue(NearbyPresentation.emojiSlots(for: []).isEmpty)
    }

    func testOrbitAngleComesFromTheWallClock() {
        XCTAssertEqual(NearbyPresentation.emojiOrbitPeriodMs, 240_000)
        XCTAssertEqual(NearbyPresentation.emojiOrbitDegrees(epochMillis: 0), 0, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiOrbitDegrees(epochMillis: 60_000), 90, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiOrbitDegrees(epochMillis: 240_000), 0, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiOrbitDegrees(epochMillis: 1_800_000_120_000), 180, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiOrbitDegrees(epochMillis: -60_000), 270, accuracy: 1e-9)

        // Clockwise from the top, a quarter turn apart.
        XCTAssertEqual(NearbyPresentation.emojiAngleDegrees(position: 0, orbitDegrees: 0), 0, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiAngleDegrees(position: 1, orbitDegrees: 0), 90, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.emojiAngleDegrees(position: 3, orbitDegrees: 100), 10, accuracy: 1e-9)
    }

    func testRadarSweepTurnsEverySixSecondsAndMeasuresWhatItPassed() {
        XCTAssertEqual(NearbyPresentation.radarSweepPeriodSeconds, 6)
        XCTAssertEqual(NearbyPresentation.radarSweepDegrees(seconds: 0), 270, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarSweepDegrees(seconds: 1.5), 0, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarSweepDegrees(seconds: 6), 270, accuracy: 1e-9)

        XCTAssertEqual(NearbyPresentation.radarDegreesBehind(sweepDegrees: 90, nodeDegrees: 90), 0, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarDegreesBehind(sweepDegrees: 120, nodeDegrees: 90), 30, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarDegreesBehind(sweepDegrees: 80, nodeDegrees: 90), 350, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarDegreesBehind(sweepDegrees: 10, nodeDegrees: 340), 30, accuracy: 1e-9)
    }

    func testRadarPingGrowsInThenSettles() {
        // Nothing the moment the edge arrives, so a phone never jumps in one frame.
        let start = NearbyPresentation.radarPing(behindDegrees: 0)
        XCTAssertEqual(start.envelope, 0, accuracy: 1e-9)
        XCTAssertEqual(start.ring, 0, accuracy: 1e-9)

        // Fully up once the rise is over, less what it has already settled.
        let risen = NearbyPresentation.radarPing(behindDegrees: 4)
        XCTAssertEqual(risen.envelope, (1 - 4.0 / 64) * (1 - 4.0 / 64), accuracy: 1e-9)

        // Halfway through the rise it is past halfway up (ease-out).
        XCTAssertGreaterThan(NearbyPresentation.radarPing(behindDegrees: 2).envelope, 0.5 * risen.envelope)

        // Settling is fast first, slow last: a quarter of the way it has lost
        // more than a quarter.
        XCTAssertLessThan(NearbyPresentation.radarPing(behindDegrees: 16).envelope, 0.75)

        // The ripple spreads with an ease-out and is gone at the window.
        XCTAssertEqual(NearbyPresentation.radarPing(behindDegrees: 32).ring, 0.75, accuracy: 1e-9)
        XCTAssertEqual(NearbyPresentation.radarPing(behindDegrees: 64).envelope, 0)
        XCTAssertEqual(NearbyPresentation.radarPing(behindDegrees: 200).envelope, 0)

        for degrees in stride(from: 0.0, to: 360.0, by: 0.5) {
            let ping = NearbyPresentation.radarPing(behindDegrees: degrees)
            XCTAssertLessThanOrEqual(ping.envelope, 1)
            XCTAssertGreaterThanOrEqual(ping.envelope, 0)
        }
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

    private func radarRequest(_ id: String, peer: String? = nil, rssi: Int?) -> NearbyPaymentRequest {
        NearbyPaymentRequest(
            requestId: id,
            encodedRequest: "creqA\(id)",
            peerId: peer ?? "peer-\(id)",
            noisePublicKeyHex: String(repeating: "1", count: 64),
            signingPublicKeyHex: String(repeating: "2", count: 64),
            advertisedNickname: "Peer \(id)",
            shortFingerprint: "111111…111111",
            amount: 21,
            unit: "sat",
            mints: [],
            description: nil,
            trustState: .new,
            rssi: rssi,
            hops: 0,
            lastSeenMs: 1_000
        )
    }

    func testOuterRadarNodesKeepClearOfInnerNodesAndIgnoreListOrder() {
        let gap = NearbyPresentation.crossRingGapDegrees - 0.001
        // Same peer on both rings: the base angles nearly coincide.
        let crossing = [radarRequest("a", peer: "same", rssi: -50), radarRequest("b", peer: "same", rssi: -90)]
        let placed = Dictionary(uniqueKeysWithValues: NearbyPresentation.radarPlacements(for: crossing).map { ($0.requestId, $0) })
        XCTAssertEqual(placed["a"]?.ring, 0)
        XCTAssertEqual(placed["b"]?.ring, 1)
        XCTAssertGreaterThanOrEqual(
            NearbyPresentation.angularDistance(placed["a"]!.angleDegrees, placed["b"]!.angleDegrees), gap
        )

        // Every room the radar still names (up to four phones, any split
        // between the rings): each outer node clears each inner node, outer
        // nodes clear each other, and the layout ignores list order.
        for seed in 0..<60 {
            for innerCount in 1...3 {
                let outerCount = min(4 - innerCount, 2)
                let requests = (0..<innerCount).map { radarRequest("in\(seed)-\($0)", rssi: -50) }
                    + (0..<outerCount).map { radarRequest("out\(seed)-\($0)", rssi: -90) }
                let all = NearbyPresentation.radarPlacements(for: requests)
                XCTAssertEqual(all.count, requests.count)
                XCTAssertEqual(all, NearbyPresentation.radarPlacements(for: requests.reversed()))
                XCTAssertEqual(all, NearbyPresentation.radarPlacements(for: requests.shuffled()))
                let inner = all.filter { $0.ring == 0 }.map(\.angleDegrees)
                let outer = all.filter { $0.ring == 1 }.map(\.angleDegrees)
                for o in outer {
                    for i in inner {
                        XCTAssertGreaterThanOrEqual(NearbyPresentation.angularDistance(o, i), gap, "seed \(seed)")
                    }
                }
                for (x, a) in outer.enumerated() {
                    for (y, b) in outer.enumerated() where x != y {
                        XCTAssertGreaterThanOrEqual(NearbyPresentation.angularDistance(a, b), 42 - 0.001)
                    }
                }
            }
        }
    }

    func testRadarDropsNamesPastFourPhones() {
        XCTAssertTrue(NearbyPresentation.radarShowsNames(count: 1))
        XCTAssertTrue(NearbyPresentation.radarShowsNames(count: 4))
        XCTAssertFalse(NearbyPresentation.radarShowsNames(count: 5))
        XCTAssertFalse(NearbyPresentation.radarShowsNames(count: 12))
    }

    func testEmojiCheckOrbitsOnlyWhenTilesClearAndFallsBackToAGrid() {
        // Tiles clear each other once radius × √2 reaches the tile's extent.
        let extent = 135.0
        let minimum = NearbyPresentation.emojiOrbitMinimumSide(tileExtent: extent)
        XCTAssertEqual(minimum, extent * (1 + 2.0.squareRoot()), accuracy: 0.0001)
        XCTAssertTrue(NearbyPresentation.emojiOrbitFits(side: minimum, tileExtent: extent, reduceMotion: false))
        XCTAssertFalse(NearbyPresentation.emojiOrbitFits(side: minimum - 1, tileExtent: extent, reduceMotion: false))
        // Reduce Motion never orbits.
        XCTAssertFalse(NearbyPresentation.emojiOrbitFits(side: 360, tileExtent: extent, reduceMotion: true))
        // Past the orbit's largest side a wider screen doesn't help: large text grids.
        let tall = 160.0
        XCTAssertGreaterThan(NearbyPresentation.emojiOrbitMinimumSide(tileExtent: tall), NearbyPresentation.emojiOrbitMaxSide)
        XCTAssertFalse(NearbyPresentation.emojiOrbitFits(side: 1_000, tileExtent: tall, reduceMotion: false))

        // Two columns while each tile, down to its longest word, fits half the width.
        XCTAssertEqual(NearbyPresentation.emojiGridColumns(width: 343, tileMinimumWidth: 118, spacing: 16), 2)
        XCTAssertEqual(NearbyPresentation.emojiGridColumns(width: 343, tileMinimumWidth: 163.5, spacing: 16), 2)
        XCTAssertEqual(NearbyPresentation.emojiGridColumns(width: 343, tileMinimumWidth: 164, spacing: 16), 1)
        XCTAssertEqual(NearbyPresentation.emojiGridColumns(width: 288, tileMinimumWidth: 190, spacing: 16), 1)
    }

    func testEmojiCheckHoldsMatchAndroid() {
        XCTAssertEqual(NearbyPresentation.payerGatherHoldMs, 650)
        XCTAssertEqual(NearbyPresentation.payerReducedGatherHoldMs, 300)
        XCTAssertEqual(NearbyPresentation.receiverMatchedHoldMs, 1_400)
    }

    func testAlreadyClaimedAndUnconfirmedReclaimRenderTerminalStates() {
        var claimed = BitchatSendState(phase: .failure)
        claimed.confirmedOffer = radarRequest("r-claimed", rssi: -50)
        claimed.fundsAlreadyClaimed = true
        claimed.rejection = .notClaimed
        XCTAssertEqual(NearbyPresentation.statusTitle(for: claimed), NearbyCopy.alreadyClaimed)
        XCTAssertEqual(NearbyPresentation.statusDetail(for: claimed), NearbyCopy.alreadyClaimedDetail)
        XCTAssertTrue(NearbyPresentation.isTerminalFailure(claimed))

        var unconfirmed = BitchatSendState(phase: .failure)
        unconfirmed.confirmedOffer = radarRequest("r-unconfirmed", rssi: -50)
        unconfirmed.reclaimUnconfirmed = true
        unconfirmed.rejection = .notClaimed
        XCTAssertEqual(NearbyPresentation.statusTitle(for: unconfirmed), NearbyCopy.paymentFailed)
        XCTAssertEqual(NearbyPresentation.statusDetail(for: unconfirmed), NearbyCopy.reclaimUnconfirmedDetail)
        XCTAssertTrue(NearbyPresentation.isTerminalFailure(unconfirmed))

        var reclaimed = BitchatSendState(phase: .failure)
        reclaimed.confirmedOffer = radarRequest("r-reclaimed", rssi: -50)
        reclaimed.fundsReclaimed = true
        reclaimed.rejection = .termsNotMet
        XCTAssertEqual(NearbyPresentation.statusTitle(for: reclaimed), NearbyCopy.paymentFailed)
        XCTAssertEqual(NearbyPresentation.statusDetail(for: reclaimed), NearbyCopy.rejection(.termsNotMet))
        XCTAssertFalse(NearbyPresentation.isTerminalFailure(reclaimed))
    }
}
