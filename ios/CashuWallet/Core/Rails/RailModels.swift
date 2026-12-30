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

extension FeeTier {
    /// The tier a mint's on-chain fee option belongs to, by its confirmation
    /// target: up to 2 blocks Fast, up to 12 Normal, else Slow
    /// (onchain-wallet.md §8).
    init(estimatedBlocks: UInt32) {
        switch estimatedBlocks {
        case ...2: self = .fast
        case ...12: self = .normal
        default: self = .slow
        }
    }
}

/// One of the fee options a mint offers for an on-chain melt.
struct OnchainMeltFeeOption: Equatable, Hashable, Sendable {
    let estimatedBlocks: UInt32
    /// The most the mint may charge for the transaction fee.
    let feeReserve: UInt64

    var tier: FeeTier { FeeTier(estimatedBlocks: estimatedBlocks) }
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

// MARK: - Routing quotes (onchain-wallet.md §7)

/// What the user asked to pay, as every rail is asked to price it.
struct RailQuoteRequest: Equatable {
    let destination: PaymentDestination
    /// 0 lets an invoice or offer that carries its own amount use it.
    var amountSat: UInt64
    /// The amount step's Max was filled from this rail: that rail spends
    /// everything it can (the on-chain wallet drains, the mint reuses the
    /// winning max quote). Every other rail pays `amountSat`.
    var sendMaxRailID: PaymentRailID? = nil
    /// Choices made on the review, each rail reading its own.
    var options = RailQuoteOptions()

    func sendsMax(on rail: PaymentRailID) -> Bool { sendMaxRailID == rail }
}

/// Rail-specific choices the review made. A rail ignores what isn't its own.
struct RailQuoteOptions: Equatable {
    /// Ecash: the mint to pay from; nil lets the wallet recommend one.
    var mintURL: String?
    /// On-chain: the fee speed or a custom rate.
    var fee: FeeSelection = .default
    /// On-chain: the coins to spend; nil is Automatic.
    var coins: [String]?
    /// Ecash: the speed of the mint's on-chain fee option; nil takes the
    /// mint's first option, as a melt always did.
    var mintFeeTier: FeeTier?
}

/// Whether a quoted fee is what will be paid, or a ceiling ("Up to").
enum RailFeeKind: Equatable {
    case exact
    case upTo
    /// Not priced yet: the rail's balance covers the amount, its fee is
    /// unknown until it's asked. Never paid as is.
    case unknown
}

/// What a rail needs back to pay the quote it gave. Opaque to the router;
/// the rail's own review view reads it for its rows.
enum RailQuotePayload: Equatable {
    /// The mint's melt quote.
    case ecashMelt(MeltQuoteInfo)
    /// The on-chain wallet's priced transaction: pinned inputs and fee rate.
    case onchain(RailSendQuote)
    /// Not a price: the balance covers the amount (the amount step's check,
    /// before any rail is asked). Never paid.
    case balanceEstimate
}

/// A priced payment one rail can make.
struct RailQuote: Equatable {
    let railID: PaymentRailID
    let privacy: PaymentPrivacy
    let request: RailQuoteRequest
    /// What the recipient receives.
    let amountSat: UInt64
    let feeSat: UInt64
    let feeKind: RailFeeKind
    let payload: RailQuotePayload

    var totalSat: UInt64 { amountSat.saturatingAdd(feeSat) }

    /// A balance check standing in for a price (§7 step 2).
    var isEstimate: Bool { feeKind == .unknown }
}

/// A rail's own words for why it can't price a payment.
struct RailQuoteFailure: Equatable {
    let message: String
    var severity: ErrorSeverity = .error

    init(message: String, severity: ErrorSeverity = .error) {
        self.message = message
        self.severity = severity
    }

    /// The wallet's message and severity for an error.
    init(error: Error) {
        let classified = error.walletMessage
        self.init(message: classified.text, severity: classified.severity)
    }
}

/// What a short rail knows beyond the numbers, for its own review face.
struct RailShortfallDetail: Equatable {
    /// The rail's words for it (a mint refusing the quote for balance).
    var message: String?
    /// What was priced, when the price landed but the balance can't cover it.
    var payload: RailQuotePayload?
}

enum RailQuoteResult: Equatable {
    case quoted(RailQuote)
    /// The rail could pay this kind of payment, but not this much.
    case unaffordable(availableSat: UInt64, neededSat: UInt64, detail: RailShortfallDetail? = nil)
    /// The rail couldn't price it (mint down, no fee rates, …).
    case failed(RailQuoteFailure)

    static func failed(message: String) -> RailQuoteResult {
        .failed(RailQuoteFailure(message: message))
    }

    var quote: RailQuote? {
        if case .quoted(let quote) = self { return quote }
        return nil
    }

    /// Only a quote can be paid.
    var isAffordable: Bool { quote != nil }

    /// What the rail can't cover, when it's short.
    var shortfall: (availableSat: UInt64, neededSat: UInt64, detail: RailShortfallDetail?)? {
        if case .unaffordable(let available, let needed, let detail) = self { return (available, needed, detail) }
        return nil
    }

    var failure: RailQuoteFailure? {
        if case .failed(let failure) = self { return failure }
        return nil
    }
}

/// The amount step's Max on one rail.
enum RailMaxResult: Equatable {
    /// The largest amount that pays, fee included. `adjustedForFee` when it
    /// is less than the rail's balance.
    case amount(UInt64, adjustedForFee: Bool)
    /// The balance can't cover any payment once the fee is added.
    case unaffordable(message: String)
    case failed(RailQuoteFailure)
    /// Nothing to compute from (no mint to pay from).
    case unavailable
}

/// What a rail reports about a payment that went out.
enum RailPaymentPayload {
    case ecashMelt(MeltPaymentResult)
    case onchain(RailSendResult)
}

struct RailPaymentReceipt {
    let railID: PaymentRailID
    /// Public reference: the on-chain transaction id, or the Lightning preimage.
    let reference: String?
    let amountSat: UInt64
    let feeSat: UInt64?
    /// Where the payment can be looked up, when the rail has an explorer.
    let explorerURL: URL?
    let payload: RailPaymentPayload
    /// The melt quote paid (ecash rail), so Send can follow a settling melt
    /// to its end.
    var meltQuoteID: String? = nil

    /// The same payment once its melt settled: the final amount and fee.
    func settled(amount: UInt64, fee: UInt64?) -> RailPaymentReceipt {
        var payload = self.payload
        if case .ecashMelt(let result) = payload {
            payload = .ecashMelt(MeltPaymentResult(
                preimage: result.preimage,
                amount: amount > 0 ? amount : result.amount,
                feePaid: fee,
                mintUrl: result.mintUrl,
                settlement: .settled
            ))
        }
        return RailPaymentReceipt(
            railID: railID,
            reference: reference,
            amountSat: amount > 0 ? amount : amountSat,
            feeSat: fee ?? feeSat,
            explorerURL: explorerURL,
            payload: payload,
            meltQuoteID: meltQuoteID
        )
    }
}

/// A payment that left but isn't settled.
struct RailPendingPayment {
    enum Kind: Equatable {
        /// The mint accepted it and pays out in the background (NUT-05 async).
        case processing
        /// The broadcast had no definite answer: it may be out. Check it by
        /// its reference, never pay again.
        case possiblySent
    }

    let kind: Kind
    let railID: PaymentRailID
    let reference: String?
    /// What's known so far (the mint's accepted melt).
    var receipt: RailPaymentReceipt?
    /// The rail's words for the state, when it has its own.
    var message: String?
}

/// Why a payment didn't go out, in the words and tiers the screen shows.
struct RailPaymentFailure {
    let error: Error
    let message: String
    var severity: ErrorSeverity = .error
    /// Retrying can't help (a permanent fact).
    var isTerminal = false
    /// The source didn't hold enough: the screen can offer another mint.
    var isInsufficientBalance = false
    /// The payment left; the mint hasn't confirmed it yet.
    var awaitsConfirmation = false
    /// Paying again needs a new quote (the old one is spent or stale).
    var requiresFreshQuote = false
}

enum RailPaymentResult {
    case settled(RailPaymentReceipt)
    case pending(RailPendingPayment)
    case failed(RailPaymentFailure)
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

/// What Receive's copy actions say they copied: the address row copies the
/// bare address; the button and QR copy a BIP21 request once it has an amount.
enum OnchainReceiveCopy {
    static func isPaymentRequest(_ copied: String) -> Bool {
        copied.lowercased().hasPrefix("bitcoin:")
    }

    static func toast(for copied: String) -> String {
        isPaymentRequest(copied) ? "Copied payment request" : "Copied Bitcoin address"
    }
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
