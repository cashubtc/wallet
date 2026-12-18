import Foundation

/// The Nearby sheet's faces, in the order a payment moves through them.
enum NearbyFace: Equatable, Sendable {
    case setup
    case nearby
    case pay
    case status
}

/// How a receiver's trust is drawn: a check, nothing, or the caution glyph.
enum NearbyTrustMark: Equatable, Sendable {
    case remembered
    case new
    case caution
}

/// Why a connected receiver can't be paid from this wallet, shown in place of the amount.
enum NearbyPayBlock: Equatable, Sendable {
    case unsupportedUnit
    case noAcceptedMint
}

struct NearbyRadarPlacement: Equatable, Sendable {
    let requestId: String
    let ring: Int
    let angleDegrees: Double
}

/// Plain presentation rules for Nearby, kept free of SwiftUI so they can be
/// unit-tested and shared by the sheet, radar, and receiver pill.
enum NearbyPresentation {
    /// At or above this a receiver sits on the inner ring.
    static let strongRssiDbm = -65
    /// Number of rings the radar draws.
    static let ringCount = 2
    private static let minAngularGapDegrees: [Double] = [70, 42]

    static func isSat(_ unit: String) -> Bool {
        unit.caseInsensitiveCompare("sat") == .orderedSame
    }

    static func formatAmount(_ amount: Int64, unit: String, useBitcoinSymbol: Bool) -> String {
        let unsigned = UInt64(max(amount, 0))
        if isSat(unit) {
            return AmountFormatter.sats(unsigned, useBitcoinSymbol: useBitcoinSymbol)
        }
        return CurrencyAmount(
            value: unsigned,
            currency: CurrencyRegistry.currency(forMintUnit: unit)
        ).formatted()
    }

    static func amountLabel(for request: NearbyPaymentRequest, useBitcoinSymbol: Bool) -> String? {
        guard let amount = request.amount, amount > 0 else { return nil }
        return formatAmount(amount, unit: request.unit, useBitcoinSymbol: useBitcoinSymbol)
    }

    static func face(for phase: BitchatSendPhase, submitting: Bool = false) -> NearbyFace {
        switch phase {
        case .permissionRequired, .bluetoothOff, .unavailable:
            return .setup
        case .idle, .scanning, .handshaking:
            return .nearby
        case .readyToConfirm:
            return submitting ? .status : .pay
        case .sending, .waitingReceipt, .success, .failure:
            return .status
        }
    }

    static func trustMark(for trust: PeerTrustState) -> NearbyTrustMark {
        switch trust {
        case .remembered: return .remembered
        case .new: return .new
        case .possibleImpersonation: return .caution
        }
    }

    static func impersonatedName(for trust: PeerTrustState) -> String? {
        if case .possibleImpersonation(let label) = trust { return label }
        return nil
    }

    static func trustWords(for trust: PeerTrustState) -> String? {
        switch trust {
        case .remembered:
            return NearbyCopy.remembered
        case .new:
            return nil
        case .possibleImpersonation(let label):
            return "\(NearbyCopy.caution). \(NearbyCopy.notTheSaved(label))"
        }
    }

    /// The safety code is shown only while the key is unverified: a new
    /// receiver, or one that borrows a saved receiver's name.
    static func showsSafetyCode(for trust: PeerTrustState) -> Bool {
        if case .remembered = trust { return false }
        return true
    }

    static func offersRemember(for trust: PeerTrustState) -> Bool {
        if case .remembered = trust { return false }
        return true
    }

    /// Remembering defaults on for a new receiver and off for a suspected impersonator.
    static func rememberByDefault(for trust: PeerTrustState) -> Bool {
        trust == .new
    }

    static func summary(of offer: NearbyPaymentRequest) -> CashuPaymentRequestSummary {
        CashuPaymentRequestSummary(
            encoded: offer.encodedRequest,
            amount: offer.amount.flatMap { $0 > 0 ? UInt64($0) : nil },
            unit: offer.unit,
            description: offer.description,
            mints: offer.mints
        )
    }

    static func payBlock(for offer: NearbyPaymentRequest, compatibleMintCount: Int) -> NearbyPayBlock? {
        if !isSat(offer.unit) { return .unsupportedUnit }
        if compatibleMintCount == 0 { return .noAcceptedMint }
        return nil
    }

    static func locksDismissal(for phase: BitchatSendPhase) -> Bool {
        phase == .sending || phase == .waitingReceipt
    }

    static func usesCompactSheet(for phase: BitchatSendPhase) -> Bool {
        face(for: phase) == .setup
    }

    static func releasesInBackground(for phase: BitchatSendPhase) -> Bool {
        !locksDismissal(for: phase)
    }

    static func failedBeforeOffer(_ state: BitchatSendState) -> Bool {
        state.phase == .failure && state.confirmedOffer == nil
    }

    static func statusTitle(for state: BitchatSendState) -> String {
        switch state.phase {
        case .success:
            return NearbyCopy.paymentSent
        case .failure:
            return failedBeforeOffer(state) ? NearbyCopy.couldNotConnect : NearbyCopy.paymentFailed
        default:
            return NearbyCopy.processing
        }
    }

    static func statusDetail(for state: BitchatSendState) -> String? {
        switch state.phase {
        case .success:
            return state.receiptAcknowledged ? nil : NearbyCopy.notConfirmed
        case .failure:
            if let rejection = state.rejection {
                return NearbyCopy.rejection(rejection)
            }
            return state.error ?? NearbyCopy.paymentFailedFallback
        default:
            return nil
        }
    }

    static func settlementPending(for state: BitchatSendState) -> Bool {
        state.phase == .success && !state.receiptAcknowledged
    }

    /// The radar ring a receiver sits on, from signal strength alone: 0 for a
    /// strong link, 1 for anything weaker or unknown.
    static func ring(for request: NearbyPaymentRequest) -> Int {
        (request.rssi ?? Int.min) >= strongRssiDbm ? 0 : 1
    }

    /// Places every receiver on its ring at an angle derived from its peer, so a
    /// node never jumps when the list refreshes. Nodes that would overlap on the
    /// same ring are spread apart deterministically.
    static func radarPlacements(for requests: [NearbyPaymentRequest]) -> [NearbyRadarPlacement] {
        let grouped = Dictionary(grouping: requests, by: ring(for:))
        var result: [NearbyRadarPlacement] = []
        for ringIndex in grouped.keys.sorted() {
            guard let onRing = grouped[ringIndex], !onRing.isEmpty else { continue }
            let clampedRing = min(max(ringIndex, 0), minAngularGapDegrees.count - 1)
            let minGap = min(minAngularGapDegrees[clampedRing], 360.0 / Double(onRing.count))
            let sorted = onRing
                .map { ($0, baseAngleDegrees(peerId: $0.peerId, requestId: $0.requestId)) }
                .sorted { lhs, rhs in
                    if lhs.1 != rhs.1 { return lhs.1 < rhs.1 }
                    return lhs.0.requestId < rhs.0.requestId
                }
            var angles = sorted.map(\.1)
            for i in 1..<angles.count {
                if angles[i] - angles[i - 1] < minGap {
                    angles[i] = angles[i - 1] + minGap
                }
            }
            if angles.count > 1 {
                let wrapGap = (angles[0] + 360.0) - angles[angles.count - 1]
                if wrapGap < minGap {
                    let shift = (minGap - wrapGap) / 2.0
                    angles[0] += shift
                    angles[angles.count - 1] -= shift
                    if angles.count > 2 {
                        for i in 1..<(angles.count - 1) {
                            if angles[i] - angles[i - 1] < minGap {
                                angles[i] = angles[i - 1] + minGap
                            }
                        }
                        for i in stride(from: angles.count - 2, through: 1, by: -1) {
                            if angles[i + 1] - angles[i] < minGap {
                                angles[i] = angles[i + 1] - minGap
                            }
                        }
                    }
                }
            }
            for (idx, (request, _)) in sorted.enumerated() {
                let normalized = (angles[idx].truncatingRemainder(dividingBy: 360.0) + 360.0)
                    .truncatingRemainder(dividingBy: 360.0)
                result.append(NearbyRadarPlacement(requestId: request.requestId, ring: ringIndex, angleDegrees: normalized))
            }
        }
        return result
    }

    /// A stable angle from the peer (and request, for two requests from one peer).
    static func baseAngleDegrees(peerId: String, requestId: String) -> Double {
        // FNV-1a over the peer id: identical on every run and every device.
        var hash: UInt32 = 0x811C9DC5
        for scalar in peerId.unicodeScalars {
            hash ^= UInt32(truncatingIfNeeded: scalar.value)
            hash = hash &* 0x01000193
        }
        let peerAngle = Int(hash % 360)

        var reqHash: UInt32 = 0x811C9DC5
        for scalar in requestId.unicodeScalars {
            reqHash ^= UInt32(truncatingIfNeeded: scalar.value)
            reqHash = reqHash &* 0x01000193
        }
        let requestNudge = Int((reqHash & 0xFF) % 24)
        return Double((peerAngle + requestNudge) % 360)
    }
}
