import Foundation

// MARK: - Balance

/// One rail's balance in sats. Only `spendableSat` counts toward the Home balance.
struct RailBalance: Equatable, Sendable {
    /// Money the user can spend now. For the on-chain rail this is
    /// `confirmed + trustedPending` (own unconfirmed change is spendable).
    var spendableSat: UInt64
    /// Incoming money not yet spendable (an unconfirmed on-chain receive).
    /// Shown as a pending row, never in the balance.
    var pendingIncomingSat: UInt64
    /// Outgoing money that has left but not settled.
    var pendingOutgoingSat: UInt64

    static let zero = RailBalance(spendableSat: 0, pendingIncomingSat: 0, pendingOutgoingSat: 0)
}

enum RailBalanceAggregation {
    /// Sum of every rail's balance, saturating rather than trapping.
    static func total(_ balances: [RailBalance]) -> RailBalance {
        balances.reduce(.zero) { sum, next in
            RailBalance(
                spendableSat: sum.spendableSat.saturatingAdd(next.spendableSat),
                pendingIncomingSat: sum.pendingIncomingSat.saturatingAdd(next.pendingIncomingSat),
                pendingOutgoingSat: sum.pendingOutgoingSat.saturatingAdd(next.pendingOutgoingSat)
            )
        }
    }

    /// The Home balance per unit: the ecash balances with the on-chain rail's
    /// spendable sats added to "sat". Without on-chain sats the map is returned
    /// untouched, so a Cashu-only wallet reads exactly as before.
    static func unifiedBalancesByUnit(
        cashu: [String: UInt64],
        onchainSpendableSat: UInt64
    ) -> [String: UInt64] {
        guard onchainSpendableSat > 0 else { return cashu }
        var result = cashu
        let satKey = result.keys.first { $0.lowercased() == "sat" } ?? "sat"
        result[satKey] = (result[satKey] ?? 0).saturatingAdd(onchainSpendableSat)
        return result
    }
}

extension UInt64 {
    func saturatingAdd(_ other: UInt64) -> UInt64 {
        let (sum, overflow) = addingReportingOverflow(other)
        return overflow ? .max : sum
    }

    func saturatingSubtract(_ other: UInt64) -> UInt64 {
        self > other ? self - other : 0
    }
}

// MARK: - Activity

/// A normalized history item from any rail.
struct RailActivity: Identifiable, Equatable, Sendable {
    enum Direction: Equatable, Sendable {
        case incoming
        case outgoing
    }

    /// Unique within its rail (the txid for the on-chain rail).
    let id: String
    let railID: PaymentRailID
    let direction: Direction
    /// What arrived (incoming) or what the recipient got (outgoing), in sats.
    let amountSat: UInt64
    let feeSat: UInt64?
    let feeRateSatPerVb: Double?
    let date: Date
    /// 0 while unconfirmed.
    let confirmations: Int
    let blockHeight: UInt32?
    /// The other side's address, when known (the recipient of a send).
    let counterparty: String?
    /// The wallet's own address involved (the receiving address of a receive).
    let ownAddress: String?
    /// Public reference (the on-chain transaction id).
    let reference: String?
    /// Unconfirmed outgoing transaction that signals replace-by-fee.
    let canSpeedUp: Bool

    var isPending: Bool { confirmations == 0 }
}

// MARK: - Send

/// How fast an on-chain payment should confirm.
enum FeeTier: String, CaseIterable, Identifiable, Hashable, Sendable {
    case slow
    case normal
    case fast

    var id: String { rawValue }

    var title: String {
        switch self {
        case .slow: return "Slow"
        case .normal: return "Normal"
        case .fast: return "Fast"
        }
    }

    /// When the payment is likely to confirm.
    var arrivalHint: String {
        switch self {
        case .slow: return "~1 day"
        case .normal: return "~1 hr"
        case .fast: return "~10 min"
        }
    }

    /// Spoken form of `arrivalHint`.
    var spokenArrivalHint: String {
        switch self {
        case .slow: return "about a day"
        case .normal: return "about an hour"
        case .fast: return "about 10 minutes"
        }
    }

    /// Confirmation target in blocks.
    var targetBlocks: UInt16 {
        switch self {
        case .slow: return 144
        case .normal: return 6
        case .fast: return 1
        }
    }
}

/// The fee the user picked: a tier, or a custom rate one tap deeper.
enum FeeSelection: Equatable, Hashable, Sendable {
    case tier(FeeTier)
    case custom(satPerVb: UInt64)

    static let `default` = FeeSelection.tier(.normal)
}

/// Fee rates (sat/vB) for the three tiers, always at least 1 and never
/// decreasing from Slow to Fast.
struct OnchainFeeEstimates: Equatable, Sendable {
    /// The highest rate the wallet uses or accepts, server estimate or custom.
    static let maximumRateSatPerVb: UInt64 = 10_000

    let slow: UInt64
    let normal: UInt64
    let fast: UInt64

    func rate(for tier: FeeTier) -> UInt64 {
        switch tier {
        case .slow: return slow
        case .normal: return normal
        case .fast: return fast
        }
    }

    func rate(for selection: FeeSelection) -> UInt64 {
        switch selection {
        case .tier(let tier): return rate(for: tier)
        case .custom(let satPerVb): return min(max(1, satPerVb), Self.maximumRateSatPerVb)
        }
    }

    /// Maps a server's `target blocks → sat/vB` table onto the tiers. A target
    /// the server doesn't list takes the nearest slower target it does list,
    /// else the nearest faster one. Returns nil for an empty table.
    static func from(targets: [UInt16: Double]) -> OnchainFeeEstimates? {
        // A server can send anything: drop what isn't a rate, and cap the
        // rest so converting to an integer can never trap.
        let usable = targets
            .filter { $0.value.isFinite && $0.value > 0 }
            .mapValues { min($0, Double(maximumRateSatPerVb)) }
        guard !usable.isEmpty else { return nil }
        let keys = usable.keys.sorted()

        func estimate(for target: UInt16) -> UInt64 {
            let key = keys.first { $0 >= target } ?? keys.last!
            return max(1, UInt64(usable[key]!.rounded(.up)))
        }

        // Fast aims for the next block or the one after.
        let fastTarget: UInt16 = usable[1] != nil ? 1 : 2
        let slow = estimate(for: FeeTier.slow.targetBlocks)
        let normal = max(slow, estimate(for: FeeTier.normal.targetBlocks))
        let fast = max(normal, estimate(for: fastTarget))
        return OnchainFeeEstimates(slow: slow, normal: normal, fast: fast)
    }
}

/// Fee rates for replacing an unconfirmed payment (RBF, BIP125). Every
/// option pays strictly more than the original: at least the original rate
/// plus the 1 sat/vB relay increment, rounded up, whatever the estimates say
/// (they can sit at or below the original when fees are flat).
struct OnchainSpeedUpRates: Equatable, Sendable {
    let minimum: UInt64
    let normal: UInt64
    let fast: UInt64

    static let incrementalRelaySatPerVb: Double = 1

    init(originalRate: Double?, estimates: OnchainFeeEstimates?) {
        let original = (originalRate ?? 0).isFinite ? max(0, originalRate ?? 0) : 0
        let floor = UInt64(min(
            (original + Self.incrementalRelaySatPerVb).rounded(.up),
            Double(OnchainFeeEstimates.maximumRateSatPerVb)
        ))
        minimum = max(1, floor)
        normal = max(minimum, estimates?.normal ?? minimum)
        // Two choices that cost the same are one choice.
        fast = min(max(normal + 1, estimates?.fast ?? 0), OnchainFeeEstimates.maximumRateSatPerVb)
    }

    func rate(for tier: FeeTier) -> UInt64 {
        switch tier {
        case .slow, .normal: return normal
        case .fast: return fast
        }
    }

    /// A custom rate the replacement can use, or nil when it's below the
    /// minimum or above the maximum.
    func accepts(_ rate: UInt64) -> Bool {
        (minimum...OnchainFeeEstimates.maximumRateSatPerVb).contains(rate)
    }
}

/// What the user asked a sending rail to do.
struct RailSendRequest: Equatable, Sendable {
    let destination: PaymentDestination
    /// Ignored when `sendMax` is set.
    let amountSat: UInt64
    /// Spend everything the selected coins (or the whole rail) hold, less the fee.
    var sendMax: Bool = false
    var fee: FeeSelection = .default
    /// Outpoints to spend; nil lets the rail choose.
    var coins: [String]? = nil
}

/// A priced, not-yet-signed payment.
struct RailSendQuote: Equatable, Sendable {
    let request: RailSendRequest
    /// What the recipient receives.
    let amountSat: UInt64
    let feeSat: UInt64
    let feeRateSatPerVb: UInt64
    /// The coins the priced transaction spends ("txid:vout"); sending
    /// pins them so what's signed is what was reviewed.
    var inputs: [String] = []

    var totalSat: UInt64 { amountSat.saturatingAdd(feeSat) }
}

/// What actually went out: the broadcast transaction's amount and fee.
struct RailSendResult: Equatable, Sendable {
    /// The on-chain transaction id.
    let reference: String
    let amountSat: UInt64
    let feeSat: UInt64

    var totalSat: UInt64 { amountSat.saturatingAdd(feeSat) }
}

// MARK: - Receive

struct RailReceiveRequest: Equatable, Sendable {
    /// The bare address.
    let address: String
    /// What the QR, Copy and Share carry: a BIP21 URI when an amount was
    /// given, else the address.
    let paymentURI: String
    let amountSat: UInt64?
}

/// BIP21 `bitcoin:` URIs.
enum OnchainBIP21 {
    /// `bitcoin:<address>?amount=<btc>` when `amountSat` is positive, else the
    /// bare address. The amount is decimal BTC with a "." separator in every
    /// locale and no trailing zeros.
    static func uri(address: String, amountSat: UInt64?) -> String {
        guard let amountSat, amountSat > 0 else { return address }
        return "bitcoin:\(address)?amount=\(btcString(sats: amountSat))"
    }

    static func btcString(sats: UInt64) -> String {
        let whole = sats / 100_000_000
        let fraction = sats % 100_000_000
        guard fraction > 0 else { return String(whole) }
        var digits = String(fraction)
        digits = String(repeating: "0", count: 8 - digits.count) + digits
        while digits.hasSuffix("0") { digits.removeLast() }
        return "\(whole).\(digits)"
    }

    /// The `amount` parameter of a BIP21 URI, in sats, when present and valid.
    static func amountSat(in uri: String) -> UInt64? {
        guard let query = uri.split(separator: "?", maxSplits: 1).dropFirst().first else { return nil }
        for pair in query.split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1)
            guard parts.count == 2, parts[0].lowercased() == "amount" else { continue }
            return sats(fromBTC: String(parts[1]))
        }
        return nil
    }

    static func sats(fromBTC value: String) -> UInt64? {
        let pieces = value.split(separator: ".", omittingEmptySubsequences: false)
        guard (1...2).contains(pieces.count),
              pieces.allSatisfy({ $0.allSatisfy(\.isASCII) && $0.allSatisfy(\.isNumber) }),
              let whole = UInt64(pieces[0].isEmpty ? "0" : String(pieces[0])) else { return nil }
        var fractionDigits = pieces.count == 2 ? String(pieces[1]) : ""
        guard fractionDigits.count <= 8 else { return nil }
        fractionDigits += String(repeating: "0", count: 8 - fractionDigits.count)
        guard let fraction = UInt64(fractionDigits) else { return nil }
        let (scaled, overflow) = whole.multipliedReportingOverflow(by: 100_000_000)
        guard !overflow else { return nil }
        let total = scaled.saturatingAdd(fraction)
        return total > 0 ? total : nil
    }
}

// MARK: - History

enum RailHistoryMerge {
    /// One list, newest first. Entries with the same date keep their order
    /// from the inputs, earlier lists first.
    static func merge(_ lists: [[WalletTransaction]]) -> [WalletTransaction] {
        lists.joined().enumerated()
            .sorted { lhs, rhs in
                lhs.element.date == rhs.element.date
                    ? lhs.offset < rhs.offset
                    : lhs.element.date > rhs.element.date
            }
            .map(\.element)
    }
}
