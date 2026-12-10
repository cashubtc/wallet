import Foundation

/// A rail's identity. An open, string-backed set: Lightning or another rail can
/// be added later by registering it, without changing screens.
struct PaymentRailID: RawRepresentable, Hashable, Sendable, Codable {
    let rawValue: String

    init(rawValue: String) {
        self.rawValue = rawValue
    }

    static let cashu = PaymentRailID(rawValue: "cashu")
    static let onchain = PaymentRailID(rawValue: "onchain")
}

/// Where a payment is going, reduced to what routing needs.
struct PaymentDestination: Equatable, Sendable {
    enum Kind: Equatable, Sendable {
        /// A Bitcoin address or BIP21 URI.
        case bitcoinAddress
        case lightningInvoice
        case lightningOffer
        case lightningAddress
        case cashuToken
        case cashuRequest
    }

    let kind: Kind
    /// The normalized payment target (address, invoice, …) when it matters for routing.
    let target: String?
    /// The send unit. Only sat payments can choose a rail.
    var unit: String = "sat"
    /// A BOLT11 invoice without an amount: only mints advertising NUT-05
    /// `amountless` can pay it.
    var isAmountless: Bool = false

    var isSatUnit: Bool { unit.lowercased() == "sat" }

    static func bitcoinAddress(_ address: String, unit: String = "sat") -> PaymentDestination {
        PaymentDestination(kind: .bitcoinAddress, target: address, unit: unit)
    }

    static func lightningInvoice(_ invoice: String? = nil, isAmountless: Bool = false) -> PaymentDestination {
        PaymentDestination(kind: .lightningInvoice, target: invoice, isAmountless: isAmountless)
    }

    static func lightningOffer(_ offer: String? = nil) -> PaymentDestination {
        PaymentDestination(kind: .lightningOffer, target: offer)
    }

    static func lightningAddress(_ address: String? = nil) -> PaymentDestination {
        PaymentDestination(kind: .lightningAddress, target: address)
    }

    static let cashuToken = PaymentDestination(kind: .cashuToken, target: nil)
    static let cashuRequest = PaymentDestination(kind: .cashuRequest, target: nil)
}

/// What the user wants to receive.
enum ReceiveKind: Equatable, Sendable {
    case onchainAddress
    case lightningInvoice
    case reusableOffer
    case ecash
}

/// One way money can move in and out of the wallet. The UI depends on rails
/// through this protocol; only the BDK adapter imports BDK.
@MainActor
protocol PaymentRail: AnyObject {
    var id: PaymentRailID { get }
    var privacy: PaymentPrivacy { get }
    var isAvailable: Bool { get }
    var balance: RailBalance { get }
    /// Normalized history items.
    var activity: [RailActivity] { get }
    func canPay(_ destination: PaymentDestination) -> Bool
    func canReceive(_ kind: ReceiveKind) -> Bool
    func refresh() async
}

/// A rail that can pay. Screens never call these directly: they ask
/// `PaymentRouter.plan(...)` for a quote, render it and hand it back to
/// `PaymentRouter.pay(_:)` (docs/product/onchain-wallet.md §7).
@MainActor
protocol SendingRail: PaymentRail {
    /// Asking this rail for a quote shows the destination to a third party
    /// (a mint learns the address it would pay). Such a rail is judged by
    /// its balance until it is selected (onchain-wallet.md §7 step 2).
    var revealsDestination: Bool { get }
    /// What this rail can spend toward `destination` before any fee: the
    /// amount step's balance line, and a first cut at affordability.
    func spendableSat(for destination: PaymentDestination, options: RailQuoteOptions) -> UInt64
    /// Prices the payment. Never throws: a rail that can't pay says so in the result.
    func quote(_ request: RailQuoteRequest) async -> RailQuoteResult
    /// The most this rail can send to the destination, its fee included.
    func maxSendable(_ request: RailQuoteRequest) async -> RailMaxResult
    /// Pays exactly the quote the user reviewed.
    func pay(_ quote: RailQuote) async throws -> RailPaymentResult
    /// Asks again about a payment whose outcome wasn't known yet.
    func recheck(_ pending: RailPendingPayment) async -> RailPaymentResult
}

extension SendingRail {
    var revealsDestination: Bool { false }
}

@MainActor
protocol ReceivingRail: PaymentRail {
    func receiveRequest(amountSat: UInt64?) async throws -> RailReceiveRequest
}
