import Foundation

/// The Nearby sheet's faces, in the order a payment moves through them.
enum NearbyFace: Equatable, Sendable {
    case setup
    case nearby
    /// "Check the emojis": a receiver this wallet has not remembered.
    case verify
    case pay
    case status
}

/// What sits under the radar on the discover face.
enum NearbyDiscoverLayout: Equatable, Sendable {
    /// Nobody nearby: the hint.
    case empty
    /// One phone: a prominent card with "Pay {name}".
    case single
    /// Several: the list, ordered as the session sorts them.
    case list
}

/// One emoji of the check, positioned for display.
struct NearbyEmojiSlot: Equatable, Sendable {
    /// 0...3, the emoji's place in the code (clockwise from the top).
    let position: Int
    let glyph: String
    let label: String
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
        case .verifying:
            return .verify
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

    /// A remembered receiver skips the emoji check; any other must pass it.
    static func requiresEmojiCheck(for trust: PeerTrustState) -> Bool {
        if case .remembered = trust { return false }
        return true
    }

    /// The trust word on the single-phone card: "New", "Remembered", or the
    /// caution in words.
    static func cardTrustWords(for trust: PeerTrustState) -> String {
        switch trust {
        case .new: return NearbyCopy.newReceiver
        case .remembered: return NearbyCopy.remembered
        case .possibleImpersonation(let label): return NearbyCopy.notTheSaved(label)
        }
    }

    static func discoverLayout(count: Int) -> NearbyDiscoverLayout {
        switch count {
        case 0: return .empty
        case 1: return .single
        default: return .list
        }
    }

    // MARK: - Emoji check

    /// One turn of the emoji orbit, in milliseconds (docs/product/nearby-pairing.md).
    static let emojiOrbitPeriodMs: Int64 = 240_000

    /// The four emojis for the session's indexes, in code order. Out-of-range
    /// or missing indexes yield fewer slots, never a crash.
    static func emojiSlots(for indexes: [Int]) -> [NearbyEmojiSlot] {
        indexes.prefix(4).enumerated().compactMap { position, index in
            guard NearbyEmojiCode.emojis.indices.contains(index) else { return nil }
            let emoji = NearbyEmojiCode.emojis[index]
            return NearbyEmojiSlot(position: position, glyph: emoji.glyph, label: emoji.label)
        }
    }

    /// The orbit's rotation, in degrees clockwise, from the wall clock alone:
    /// two phones side by side show the same positions.
    static func emojiOrbitDegrees(epochMillis: Int64) -> Double {
        let period = emojiOrbitPeriodMs
        let phase = ((epochMillis % period) + period) % period
        return Double(phase) / Double(period) * 360.0
    }

    /// Where an emoji sits, in degrees clockwise from the top, at `orbitDegrees`.
    static func emojiAngleDegrees(position: Int, orbitDegrees: Double) -> Double {
        let raw = Double(position) * 90.0 + orbitDegrees
        return (raw.truncatingRemainder(dividingBy: 360.0) + 360.0).truncatingRemainder(dividingBy: 360.0)
    }

    /// The four labels VoiceOver reads, in code order.
    static func emojiAccessibilityLabel(for indexes: [Int]) -> String {
        NearbyCopy.emojiSequence(emojiSlots(for: indexes).map(\.label))
    }

    /// How long the payer watches the emojis gather into the check before the
    /// amount takes the sheet, and the same under Reduce Motion (no gather).
    static let payerGatherHoldMs = 650
    static let payerReducedGatherHoldMs = 300
    /// How long the receiver shows "Matched" before its request comes back.
    static let receiverMatchedHoldMs = 1_400

    /// The emoji orbit's largest side; wider screens centre it.
    static let emojiOrbitMaxSide: Double = 360

    /// The smallest side on which four tiles of `tileExtent` (each tile's
    /// larger dimension, so a quarter turn never matters) clear each other at
    /// every angle. Neighbours sit a quarter turn apart, so their centres are
    /// radius × √2 apart, with radius = (side − extent) / 2.
    static func emojiOrbitMinimumSide(tileExtent: Double) -> Double {
        tileExtent * (1 + 2.0.squareRoot())
    }

    /// Whether the emojis may orbit on a `side` (already capped by the caller
    /// or not) with tiles of `tileExtent`. Never under Reduce Motion.
    static func emojiOrbitFits(side: Double, tileExtent: Double, reduceMotion: Bool) -> Bool {
        guard !reduceMotion, tileExtent > 0 else { return false }
        let usable = min(side, emojiOrbitMaxSide)
        let radius = max((usable - tileExtent) / 2, 0)
        return radius * 2.0.squareRoot() >= tileExtent - 0.001
    }

    /// Columns of the still grid: two when every tile, down to its label's
    /// longest word, fits half of `width` (less the gap), else one, so a word
    /// is never broken.
    static func emojiGridColumns(width: Double, tileMinimumWidth: Double, spacing: Double) -> Int {
        let half = (width - spacing) / 2
        return tileMinimumWidth <= half + 0.001 ? 2 : 1
    }

    // MARK: - Radar sweep

    /// One turn of the discover radar's sweep, in seconds.
    static let radarSweepPeriodSeconds: Double = 6

    /// The sweep's leading edge, in the radar's angle space (degrees
    /// clockwise from the +x axis, the same space as `NearbyRadarPlacement`),
    /// starting at the top.
    static func radarSweepDegrees(seconds: Double) -> Double {
        let phase = seconds.truncatingRemainder(dividingBy: radarSweepPeriodSeconds) / radarSweepPeriodSeconds
        let raw = -90.0 + (phase < 0 ? phase + 1 : phase) * 360.0
        return (raw.truncatingRemainder(dividingBy: 360.0) + 360.0).truncatingRemainder(dividingBy: 360.0)
    }

    /// How far the sweep's edge has gone past a phone at `nodeDegrees`,
    /// clockwise, in [0, 360): 0 the moment it passes.
    static func radarDegreesBehind(sweepDegrees: Double, nodeDegrees: Double) -> Double {
        ((sweepDegrees - nodeDegrees).truncatingRemainder(dividingBy: 360.0) + 360.0)
            .truncatingRemainder(dividingBy: 360.0)
    }

    /// How long a ping lasts behind the sweep's edge, in degrees (about 1 s).
    static let radarPingWindowDegrees: Double = 64
    /// How long a ping takes to come up, in degrees (about 70 ms), so a phone
    /// grows into it instead of jumping in one frame.
    static let radarPingRiseDegrees: Double = 4

    /// A phone's ping as the sweep passes it. `envelope` (0 to 1) drives the
    /// swell and the ripple's strength: it comes up over the rise with an
    /// ease-out, then settles fast and slows as it ends. `ring` (0 to 1) is
    /// how far the ripple has spread, easing out. Android's
    /// `BitchatPresentation.radarPing` is the same curve.
    static func radarPing(behindDegrees behind: Double) -> (envelope: Double, ring: Double) {
        guard behind >= 0, behind < radarPingWindowDegrees else { return (0, 0) }
        let riseProgress = behind / radarPingRiseDegrees
        let rise = riseProgress < 1 ? 1 - (1 - riseProgress) * (1 - riseProgress) : 1
        let progress = behind / radarPingWindowDegrees
        let remaining = 1 - progress
        return (envelope: rise * remaining * remaining, ring: 1 - remaining * remaining)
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
            if state.verificationStop != nil { return NearbyCopy.stopped }
            if state.fundsAlreadyClaimed { return NearbyCopy.alreadyClaimed }
            // A receiver that said why it is not taking the payment was reached.
            return failedBeforeOffer(state) && state.rejection == nil
                ? NearbyCopy.couldNotConnect
                : NearbyCopy.paymentFailed
        default:
            return NearbyCopy.processing
        }
    }

    static func statusDetail(for state: BitchatSendState) -> String? {
        switch state.phase {
        case .success:
            return state.receiptAcknowledged ? nil : NearbyCopy.notConfirmed
        case .failure:
            switch state.verificationStop {
            case .local: return NearbyCopy.stoppedLocally
            case .peer: return NearbyCopy.stoppedByReceiver
            case nil: break
            }
            if state.fundsAlreadyClaimed {
                return NearbyCopy.alreadyClaimedDetail
            }
            if state.reclaimUnconfirmed {
                return NearbyCopy.reclaimUnconfirmedDetail
            }
            if let rejection = state.rejection {
                return NearbyCopy.rejection(rejection)
            }
            return state.error ?? NearbyCopy.paymentFailedFallback
        default:
            return nil
        }
    }

    /// True when the failure should show Done instead of Try Again to avoid duplicate payment.
    static func isTerminalFailure(_ state: BitchatSendState) -> Bool {
        state.phase == .failure && (state.fundsAlreadyClaimed || state.reclaimUnconfirmed)
    }

    /// A stopped check and a connection that never came up are cautions, not
    /// failures: nothing left the wallet.
    static func failureIsCaution(_ state: BitchatSendState) -> Bool {
        state.verificationStop != nil || failedBeforeOffer(state)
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
    /// same ring are spread apart deterministically (ordered by key), and an
    /// outer node keeps `crossRingGapDegrees` clear of every inner node so a
    /// monogram never lands on the name under another. The whole layout is a
    /// pure function of the set of receivers.
    static func radarPlacements(for requests: [NearbyPaymentRequest]) -> [NearbyRadarPlacement] {
        let inner = placeRing(0, requests.filter { ring(for: $0) == 0 }, blocked: [])
        let outer = placeRing(1, requests.filter { ring(for: $0) != 0 }, blocked: inner.map(\.angleDegrees))
        return inner + outer
    }

    /// How far round an outer node stays from an inner one. With the rings at
    /// half and nine tenths of the radius this keeps an outer node's name clear
    /// of an inner monogram, down to the smallest radar on a compact phone.
    static let crossRingGapDegrees: Double = 48

    /// Past this many phones the radar drops the names and draws smaller
    /// monograms; the rows below carry every name.
    static let radarNamedNodeLimit = 4

    static func radarShowsNames(count: Int) -> Bool {
        count <= radarNamedNodeLimit
    }

    private static let placementEpsilon = 0.001

    private static func placeRing(_ ringIndex: Int, _ onRing: [NearbyPaymentRequest], blocked: [Double]) -> [NearbyRadarPlacement] {
        guard !onRing.isEmpty else { return [] }
        let clampedRing = min(max(ringIndex, 0), minAngularGapDegrees.count - 1)
        let minGap = min(minAngularGapDegrees[clampedRing], 360.0 / Double(onRing.count))
        let sorted = onRing
            .map { ($0, baseAngleDegrees(peerId: $0.peerId, requestId: $0.requestId)) }
            .sorted { lhs, rhs in
                if lhs.1 != rhs.1 { return lhs.1 < rhs.1 }
                return lhs.0.requestId < rhs.0.requestId
            }
        let bases = sorted.map(\.1)
        let angles = clearOf(bases, minGap: minGap, blocked: blocked) ?? spreadOnRing(bases, minGap: minGap)
        return sorted.enumerated().map { idx, entry in
            let normalized = (angles[idx].truncatingRemainder(dividingBy: 360.0) + 360.0)
                .truncatingRemainder(dividingBy: 360.0)
            return NearbyRadarPlacement(requestId: entry.0.requestId, ring: ringIndex, angleDegrees: normalized)
        }
    }

    /// Spaces sorted angles at least `minGap` apart, across 360°/0° too.
    private static func spreadOnRing(_ bases: [Double], minGap: Double) -> [Double] {
        var angles = bases
        for i in angles.indices.dropFirst() where angles[i] - angles[i - 1] < minGap {
            angles[i] = angles[i - 1] + minGap
        }
        if angles.count > 1 {
            let last = angles.count - 1
            let wrapGap = (angles[0] + 360.0) - angles[last]
            if wrapGap < minGap {
                let shift = (minGap - wrapGap) / 2.0
                angles[0] += shift
                angles[last] -= shift
                if angles.count > 2 {
                    for i in 1..<last where angles[i] - angles[i - 1] < minGap {
                        angles[i] = angles[i - 1] + minGap
                    }
                    for i in stride(from: last - 1, through: 1, by: -1) where angles[i + 1] - angles[i] < minGap {
                        angles[i] = angles[i + 1] - minGap
                    }
                }
            }
        }
        return angles
    }

    /// Like `spreadOnRing`, and also keeps every angle `crossRingGapDegrees`
    /// from each of `blocked` (the inner ring). Walks round once from each node
    /// in turn, stepping a node to the near side of a blocked angle when that
    /// spot is clear and there is room behind it, else past it, and keeps the
    /// walk that fits with the least movement (the earliest start on a tie).
    /// Returns nil when the ring is too crowded for both rules, and the caller
    /// falls back to same-ring spacing alone.
    private static func clearOf(_ bases: [Double], minGap: Double, blocked: [Double]) -> [Double]? {
        guard !blocked.isEmpty else { return nil }
        let n = bases.count
        let gap = crossRingGapDegrees
        let eps = placementEpsilon
        var best: [Double]?
        var bestMovement = Double.greatestFiniteMagnitude
        for start in 0..<n {
            var walked = [Double](repeating: 0, count: n)
            for step in 0..<n {
                let base = bases[(start + step) % n] + (start + step >= n ? 360.0 : 0)
                let earliest = step == 0 ? -Double.infinity : walked[step - 1] + minGap
                var angle = max(base, earliest)
                for _ in 0...blocked.count {
                    guard let hit = blocked.first(where: { angularDistance(angle, $0) < gap - eps }) else { break }
                    let offset = signedDelta(angle, hit)
                    let before = angle - offset - gap
                    let beforeIsClear = before >= earliest && blocked.allSatisfy { angularDistance(before, $0) >= gap - eps }
                    angle = (offset < 0 && beforeIsClear) ? before : angle - offset + gap
                }
                walked[step] = angle
            }
            let fits = walked[n - 1] - walked[0] <= 360.0 - minGap + eps
                && walked.allSatisfy { a in blocked.allSatisfy { angularDistance(a, $0) >= gap - eps } }
            guard fits else { continue }
            let angles = (0..<n).map { walked[($0 - start + n) % n] }
            let movement = (0..<n).reduce(0.0) { $0 + angularDistance(angles[$1], bases[$1]) }
            if movement < bestMovement - eps {
                best = angles
                bestMovement = movement
            }
        }
        return best
    }

    /// `a` minus `b`, wrapped into -180°..180°.
    private static func signedDelta(_ a: Double, _ b: Double) -> Double {
        let raw = (a - b).truncatingRemainder(dividingBy: 360.0) + 540.0
        return raw.truncatingRemainder(dividingBy: 360.0) - 180.0
    }

    static func angularDistance(_ a: Double, _ b: Double) -> Double {
        abs(signedDelta(a, b))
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
