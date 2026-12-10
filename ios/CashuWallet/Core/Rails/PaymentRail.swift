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

    var isSatUnit: Bool { unit.lowercased() == "sat" }

    static func bitcoinAddress(_ address: String, unit: String = "sat") -> PaymentDestination {
        PaymentDestination(kind: .bitcoinAddress, target: address, unit: unit)
    }

    static func lightningInvoice(_ invoice: String? = nil) -> PaymentDestination {
        PaymentDestination(kind: .lightningInvoice, target: invoice)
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

@MainActor
protocol SendingRail: PaymentRail {
    func prepareSend(_ request: RailSendRequest) async throws -> RailSendQuote
    func send(_ quote: RailSendQuote) async throws -> RailSendResult
}

@MainActor
protocol ReceivingRail: PaymentRail {
    func receiveRequest(amountSat: UInt64?) async throws -> RailReceiveRequest
}
