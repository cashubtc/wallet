import Foundation

struct MintQuoteInfo: Identifiable, Equatable {
    let id: String
    let request: String  // Payment request (BOLT11 invoice, BOLT12 offer, or on-chain address)
    let amount: UInt64?
    /// Whether the quote was created without an amount. This cannot be derived
    /// from `amount`: NUT-25 reports the cumulative paid amount after the first
    /// payment, but the underlying BOLT12 offer remains amountless and reusable.
    let isAmountless: Bool
    let paymentMethod: PaymentMethodKind
    var state: MintQuoteState
    let expiry: UInt64?
    /// First-seen timestamp for the offer. Set only for reusable (amountless
    /// BOLT12) offers, which carry no creation field in the CDK quote — see
    /// `MintQuoteCreatedAtStore`. nil for every other rail.
    let createdAt: Date?

    /// The unit the quote mints into ("sat", "eur", …). `amount` is denominated
    /// in this unit's base units. Defaults to "sat" for older/sat quotes.
    var unit: String = "sat"

    /// Mint wallet that owns the quote. Quote follow-up work must use this
    /// instead of mutable active-mint state.
    var mintURL: String? = nil

    /// NUT-25's durable settlement ledger. A reusable offer is fully caught up
    /// when these values are equal; their difference is the only amount the
    /// wallet is allowed to mint.
    var amountPaid: UInt64 = 0
    var amountIssued: UInt64 = 0

    /// CDK's last-update time; for an address nothing has reached yet, that is
    /// when it was created — the same date its History row carries.
    var updatedAt: Date? = nil

    var mintableAmount: UInt64 {
        amountPaid > amountIssued ? amountPaid - amountIssued : 0
    }

    var hasSettledPayment: Bool {
        amountPaid > 0 && amountIssued >= amountPaid
    }
    /// Payer-facing description embedded in a BOLT12 offer. CDK never returns
    /// it (write-only on `mintQuote`), so this is populated from the locally
    /// stored quote-intent memo (`CashuRequest.memo`) — nil everywhere else.
    var description: String? = nil

    var isExpired: Bool {
        guard let expiry = expiry, expiry > 0 else { return false }
        return Date().timeIntervalSince1970 > Double(expiry)
    }
}

/// Counter-verified result of reconciling one persisted mint quote. A
/// successful mint response is combined with a follow-up quote check so an
/// ambiguous network failure cannot lose a payment or mint it twice.
struct MintQuoteReconciliationResult {
    let quote: MintQuoteInfo
    let newlyIssued: UInt64
    let hadOutstandingPayment: Bool
    let retryStatus: MintQuoteRetryStatus
    /// False when `quote` is only the local copy, because the mint gave no
    /// answer or was not due to be asked.
    let wasChecked: Bool

    var remainingAmount: UInt64 { quote.mintableAmount }
    var hasSettledPayment: Bool { quote.hasSettledPayment }

    init(
        observed: MintQuoteInfo,
        mintedAmount: UInt64 = 0,
        verified: MintQuoteInfo? = nil,
        issuedBeforeCheck: UInt64? = nil,
        retryStatus: MintQuoteRetryStatus = MintQuoteRetryStatus(),
        wasChecked: Bool = true
    ) {
        var reconciled = verified ?? observed
        reconciled.amountPaid = max(reconciled.amountPaid, observed.amountPaid)

        let inferredIssued: UInt64
        let (sum, overflow) = observed.amountIssued.addingReportingOverflow(mintedAmount)
        inferredIssued = overflow ? UInt64.max : sum
        reconciled.amountIssued = max(reconciled.amountIssued, inferredIssued)

        if reconciled.amountPaid > 0,
           reconciled.amountIssued >= reconciled.amountPaid {
            reconciled.state = .issued
        } else if reconciled.amountPaid > reconciled.amountIssued {
            reconciled.state = .paid
        }

        // A quote status check may itself finish CDK's interrupted issue saga.
        let baseline = issuedBeforeCheck ?? observed.amountIssued
        let verifiedAdvance = reconciled.amountIssued > baseline
            ? reconciled.amountIssued - baseline
            : 0
        quote = reconciled
        newlyIssued = max(mintedAmount, verifiedAdvance)
        hadOutstandingPayment = observed.amountPaid > observed.amountIssued
        self.retryStatus = retryStatus
        self.wasChecked = wasChecked
    }
}

/// What the wallet can honestly promise after a paid quote fails to issue.
enum MintQuoteRetryState: String, Codable, Equatable {
    case none
    case retryScheduled
    case needsAttention
}

struct MintQuoteRetryStatus: Equatable {
    var state: MintQuoteRetryState = .none
    var nextRetryAt: Date?
    var failureCount = 0
}

/// Durable maintenance metadata. CDK's paid/issued counters remain the money
/// ledger; this record only bounds when the app checks again and preserves the
/// truthful retry state across process restarts.
struct MintQuoteScheduleRecord: Codable, Equatable {
    var firstObservedAt: TimeInterval
    var lastAttemptAt: TimeInterval?
    var nextAttemptAt: TimeInterval = 0
    var consecutiveFailures = 0
    var hadOutstandingPayment = false
    var isReusable = false
    var isComplete = false
}

enum MintQuoteSchedulePolicy {
    static let passiveBatchLimit = 2
    static let forcedBatchLimit = 20
    private static let recentQuoteWindow: TimeInterval = 2 * 60
    private static let recentQuoteInterval: TimeInterval = 10
    private static let idleQuoteInterval: TimeInterval = 60
    private static let needsAttentionFailureCount = 4
    private static let failureDelays: [TimeInterval] = [5, 15, 30, 60, 5 * 60]

    struct Selection {
        let quoteIDs: [String]
        let records: [String: MintQuoteScheduleRecord]
    }

    /// Paid and issued, and not a reusable offer that someone can pay again.
    static func isSettled(_ quote: MintQuoteInfo) -> Bool {
        quote.paymentMethod != .bolt12 && quote.mintableAmount == 0
            && (quote.state == .issued || quote.hasSettledPayment)
    }

    /// Whether nothing more can happen to a quote the mint reported on after
    /// `now`: it is settled, or a Lightning invoice ran out unpaid. An invoice
    /// that was paid in time stays open until its ecash is issued, and deposits
    /// seen before an on-chain quote expires can confirm later.
    static func isComplete(_ quote: MintQuoteInfo, now: Date) -> Bool {
        let expired = quote.expiry.map { $0 > 0 && UInt64(now.timeIntervalSince1970) >= $0 } ?? false
        return isSettled(quote) || (quote.paymentMethod == .bolt11 && quote.mintableAmount == 0 && expired)
    }

    /// `watchedQuoteIDs` keep their records but are not selected: their screen
    /// checks them.
    static func select(
        quoteIDs: Set<String>,
        existing: [String: MintQuoteScheduleRecord],
        now: Date,
        force: Bool,
        reopenedQuoteIDs: Set<String> = [],
        watchedQuoteIDs: Set<String> = []
    ) -> Selection {
        let nowValue = now.timeIntervalSince1970
        var records = existing.filter { quoteIDs.contains($0.key) }
        for quoteID in quoteIDs where !quoteID.isEmpty && records[quoteID] == nil {
            records[quoteID] = MintQuoteScheduleRecord(firstObservedAt: nowValue)
        }
        // Expiry is not always terminal: an on-chain deposit can still be
        // waiting for confirmations, and a transfer's Lightning payment can
        // settle after its invoice expired. The durable quote reopens those.
        for quoteID in reopenedQuoteIDs where records[quoteID]?.isComplete == true {
            records[quoteID]?.isComplete = false
            records[quoteID]?.nextAttemptAt = 0
        }

        let limit = force ? forcedBatchLimit : passiveBatchLimit
        let selected = quoteIDs
            .filter { quoteID in
                guard let record = records[quoteID], !watchedQuoteIDs.contains(quoteID) else { return false }
                return !record.isComplete && (force || record.nextAttemptAt <= nowValue)
            }
            .sorted { lhs, rhs in
                guard let left = records[lhs], let right = records[rhs] else {
                    return lhs < rhs
                }
                let leftAttempt = left.lastAttemptAt ?? -TimeInterval.greatestFiniteMagnitude
                let rightAttempt = right.lastAttemptAt ?? -TimeInterval.greatestFiniteMagnitude
                if leftAttempt != rightAttempt { return leftAttempt < rightAttempt }
                if left.nextAttemptAt != right.nextAttemptAt {
                    return left.nextAttemptAt < right.nextAttemptAt
                }
                return lhs < rhs
            }
            .prefix(limit)

        for quoteID in selected {
            guard var record = records[quoteID] else { continue }
            record.lastAttemptAt = nowValue
            if record.consecutiveFailures == 0 {
                record.nextAttemptAt = nowValue + (failureDelays.first ?? 5)
            }
            records[quoteID] = record
        }
        return Selection(quoteIDs: Array(selected), records: records)
    }

    static func observed(
        previous: MintQuoteScheduleRecord?,
        quote: MintQuoteInfo,
        now: Date
    ) -> MintQuoteScheduleRecord {
        let nowValue = now.timeIntervalSince1970
        var record = previous ?? MintQuoteScheduleRecord(firstObservedAt: nowValue)
        let complete = isComplete(quote, now: now)
        let age = max(0, nowValue - record.firstObservedAt)
        let interval = age < recentQuoteWindow ? recentQuoteInterval : idleQuoteInterval

        record.lastAttemptAt = nowValue
        record.nextAttemptAt = complete ? .greatestFiniteMagnitude : nowValue + interval
        record.consecutiveFailures = 0
        record.hadOutstandingPayment = false
        record.isReusable = quote.paymentMethod == .bolt12
        record.isComplete = complete
        return record
    }

    static func failed(
        previous: MintQuoteScheduleRecord?,
        now: Date,
        hadOutstandingPayment: Bool,
        isReusable: Bool
    ) -> MintQuoteScheduleRecord {
        let nowValue = now.timeIntervalSince1970
        var record = previous ?? MintQuoteScheduleRecord(firstObservedAt: nowValue)
        let failures = record.consecutiveFailures == Int.max
            ? Int.max
            : record.consecutiveFailures + 1
        let delayIndex = min(max(0, failures - 1), failureDelays.count - 1)

        record.lastAttemptAt = nowValue
        record.nextAttemptAt = nowValue + failureDelays[delayIndex]
        record.consecutiveFailures = failures
        record.hadOutstandingPayment = hadOutstandingPayment || record.hadOutstandingPayment
        record.isReusable = isReusable || record.isReusable
        record.isComplete = false
        return record
    }

    /// Receive polling can run more often than maintenance, but shares its
    /// failure backoff. Explicit retry and refresh actions bypass the deadline.
    static func shouldAttempt(
        record: MintQuoteScheduleRecord?,
        now: Date,
        force: Bool
    ) -> Bool {
        guard !force, let record, record.consecutiveFailures > 0 else { return true }
        return record.nextAttemptAt <= now.timeIntervalSince1970
    }

    static func retryStatus(for record: MintQuoteScheduleRecord) -> MintQuoteRetryStatus {
        guard record.hadOutstandingPayment, record.consecutiveFailures > 0 else {
            return MintQuoteRetryStatus()
        }
        return MintQuoteRetryStatus(
            state: record.consecutiveFailures >= needsAttentionFailureCount
                ? .needsAttention
                : .retryScheduled,
            nextRetryAt: Date(timeIntervalSince1970: record.nextAttemptAt),
            failureCount: record.consecutiveFailures
        )
    }
}

/// Remembers when each reusable (amountless BOLT12) offer was first materialized.
/// The CDK `MintQuote` has no creation timestamp, and the same offer is reused
/// across opens via `LightningService.existingAmountlessOffer(mintURL:unit:)`.
/// Without a stable record, the "Created" row would drift to "now" on every
/// visit. Keyed by quote id; stamped once, read back forever after.
enum MintQuoteCreatedAtStore {
    private static let storageKey = "mintQuoteCreatedAt.v1"

    /// Returns the stored date for `quoteId`, stamping `date` first if absent.
    @discardableResult
    static func recordIfAbsent(quoteId: String, date: Date) -> Date {
        var map = load()
        if let existing = map[quoteId] { return existing }
        map[quoteId] = date
        save(map)
        return date
    }

    private static func load() -> [String: Date] {
        guard let data = UserDefaults.standard.data(forKey: storageKey),
              let map = try? JSONDecoder().decode([String: Date].self, from: data)
        else { return [:] }
        return map
    }

    private static func save(_ map: [String: Date]) {
        guard let data = try? JSONEncoder().encode(map) else { return }
        UserDefaults.standard.set(data, forKey: storageKey)
    }
}

/// Melt quote information
struct MeltQuoteInfo: Identifiable, Equatable {

    let id: String
    let mintUrl: String
    let amount: UInt64
    let feeReserve: UInt64
    let paymentMethod: PaymentMethodKind
    var state: MeltQuoteState
    let expiry: UInt64?
    /// On-chain melts: the mint's confirmation target for this quote.
    var estimatedBlocks: UInt32? = nil
    /// On-chain melts: every fee option the mint offered, one per
    /// confirmation target (NUT-05 on-chain `fee_options`).
    var onchainFeeOptions: [OnchainMeltFeeOption] = []
    /// The input and swap fees this wallet's proofs add to the melt, learned
    /// when the quote was reviewed; nil when the melt wasn't prepared for review.
    var preparationFees: MeltPreparationFees? = nil
    
    var totalAmount: UInt64 {
        let total = amount.addingReportingOverflow(feeReserve)
        return total.overflow ? UInt64.max : total.partialValue
    }

    /// The most the melt can cost on top of `amount`: the fee reserve plus
    /// any reviewed preparation fees.
    var maximumFee: UInt64 {
        let fee = feeReserve.addingReportingOverflow(preparationFees?.total ?? 0)
        return fee.overflow ? UInt64.max : fee.partialValue
    }
}

/// The fees a prepared melt charges on top of its quote: the mint's input fee
/// on the proofs it spends, and the fee of a swap that makes exact change first.
/// Android `MeltPreparationFees` parity.
struct MeltPreparationFees: Equatable, Hashable, Sendable {
    let input: UInt64
    let swap: UInt64

    var total: UInt64 {
        let total = input.addingReportingOverflow(swap)
        return total.overflow ? UInt64.max : total.partialValue
    }
}

/// Result for a settled or asynchronously accepted melt payment.
struct MeltPaymentResult: Equatable {
    /// How the mint answered the melt confirmation. `.settled` is final; the fee
    /// can be unavailable after recovery. `.pending` means the mint accepted
    /// asynchronous NUT-05 processing — common for on-chain melts — so `preimage`
    /// is nil and `feePaid` is an upper bound including input and preparatory swap fees.
    enum Settlement {
        case settled
        case pending
    }

    let preimage: String?
    let amount: UInt64
    /// All payment fees, including a preparatory swap. Upper bound when pending; nil if unknown.
    let feePaid: UInt64?
    let mintUrl: String
    var settlement: Settlement = .settled
}

/// Payment facts used by confirmation and receipt rows. A missing settled fee
/// must not fall back to the quote reserve or imply a zero-cost payment.
struct MeltPaymentSummary {
    let amount: UInt64
    let fee: UInt64?
    let isUpperBound: Bool
    let excludesMintFees: Bool

    init(quote: MeltQuoteInfo, result: MeltPaymentResult? = nil) {
        amount = result?.amount ?? quote.amount
        // A quote bounds the network fee; proof selection determines mint fees.
        excludesMintFees = result == nil
        if let result {
            fee = result.feePaid
        } else {
            fee = quote.feeReserve
        }
        isUpperBound = result.map { $0.settlement == .pending } ?? true
    }

    var total: UInt64? {
        guard let fee else { return nil }
        let sum = amount.addingReportingOverflow(fee)
        return sum.overflow ? nil : sum.partialValue
    }

    var totalLabel: String { excludesMintFees ? "Amount + fee reserve" : "Total" }

    /// The payment cost nothing, exactly: its fee row is left out. An upper
    /// bound is never free, even a bound of zero.
    var isFree: Bool { !isUpperBound && fee == 0 }

    /// The fee row's value: "Up to" a bound, the fee paid, or "Unavailable"
    /// when it is not known. Callers leave the row out when `isFree`.
    func feeText(format: (UInt64) -> String) -> String {
        guard let fee else { return "Unavailable" }
        if isUpperBound { return "Up to \(format(fee))" }
        return format(fee)
    }

    func totalText(format: (UInt64) -> String) -> String {
        guard let total else { return "Unavailable" }
        if excludesMintFees { return "\(format(total)) + mint fees" }
        return isUpperBound ? "Up to \(format(total))" : format(total)
    }
}

/// CDK's finalized melt fee excludes the input fee of its preparatory swap.
/// Unknown components stay unknown; overflow must never wrap a displayed debit.
enum MeltFeeAccounting {
    static func adding(_ fee: UInt64?, _ additionalFee: UInt64?) -> UInt64? {
        guard let fee, let additionalFee else { return nil }
        let sum = fee.addingReportingOverflow(additionalFee)
        return sum.overflow ? nil : sum.partialValue
    }
}
