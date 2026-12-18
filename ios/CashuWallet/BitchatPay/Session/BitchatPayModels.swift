import Foundation

/// Verified Cashu payment request currently visible in the nearby bitchat mesh.
struct NearbyPaymentRequest: Equatable, Identifiable, Sendable {
    let requestId: String
    let encodedRequest: String
    let peerId: String
    let noisePublicKeyHex: String
    let signingPublicKeyHex: String
    let advertisedNickname: String
    let safetyCode: String
    let shortFingerprint: String
    let amount: Int64?
    let unit: String
    let mints: [String]
    let description: String?
    var trustState: PeerTrustState
    let rssi: Int?
    let hops: Int
    let lastSeenMs: Int64

    var id: String { requestId }

    var displayName: String {
        switch trustState {
        case .remembered(let peer): return peer.savedLabel
        case .new, .possibleImpersonation: return advertisedNickname
        }
    }

    var isAmountless: Bool {
        guard let amount else { return true }
        return amount <= 0
    }
}

enum BitchatReceivePhase: Equatable, Sendable {
    case inactive
    case unavailable
    case permissionRequired
    case bluetoothOff
    case broadcasting
    case connected
    case receiving
    case validating
    case redeeming
    case converting
    case success
    case failure
}

struct BitchatReceiveState: Equatable, Sendable {
    var phase: BitchatReceivePhase = .inactive
    var message: String? = nil
    var localNickname: String = ""
    var safetyCode: String = ""
    var shortFingerprint: String = ""
    var connectedPeers: Int = 0
    var amountReceived: Int64? = nil
    var unit: String = "sat"
    var sourceMint: String? = nil
    var settlementMint: String? = nil
    var transactionId: String? = nil
    var senderPeerId: String? = nil
    var senderNoisePublicKeyHex: String? = nil
    /// The name the connected sender's phone announced itself with, once its
    /// signed announcement for the same key has arrived; nil until then.
    var senderNickname: String? = nil
}

enum BitchatSendPhase: Equatable, Sendable {
    case idle
    case unavailable
    case permissionRequired
    case bluetoothOff
    case scanning
    case handshaking
    case readyToConfirm
    case sending
    case waitingReceipt
    case success
    case failure
}

struct BitchatSendState: Equatable, Sendable {
    var phase: BitchatSendPhase = .idle
    var localNickname: String = ""
    var nearbyRequests: [NearbyPaymentRequest] = []
    var selectedRequest: NearbyPaymentRequest? = nil
    var confirmedOffer: NearbyPaymentRequest? = nil
    var message: String? = nil
    var error: String? = nil
    /// Set when the receiver rejected the payment; the UI renders its own words for it.
    var rejection: PaymentReceiptReason? = nil
    var paidAmount: Int64? = nil
    var paidUnit: String = "sat"
    var paidMintUrl: String? = nil
    var receiptAcknowledged: Bool = false
}

/// Settlement outcome returned by the wallet integration layer when a receiver
/// redeems or converts an inbound Cashu token.
enum TokenSettlementResult: Sendable {
    case accepted(
        amountReceived: Int64,
        unit: String,
        sourceMint: String?,
        settlementMint: String?,
        transactionId: String?
    )
    /// `message` is shown on this device only; `reason` is all the sender learns.
    case rejected(
        message: String,
        reason: PaymentReceiptReason = .unspecified
    )
}

/// Callback protocol bridging `BitchatReceiveSession` to wallet redemption logic.
protocol BitchatTokenSettlementHandler: Sendable {
    /// Fast pre-check before disarming the receiver or raising the full-screen overlay.
    /// Prevents unauthenticated peers from DoS'ing a broadcasting receiver with junk text.
    func isPlausibleToken(_ token: String) -> Bool

    func settleToken(
        requestId: String,
        token: String,
        onStage: @escaping @Sendable (BitchatReceivePhase, String) -> Void
    ) async -> TokenSettlementResult
}

extension BitchatTokenSettlementHandler {
    func isPlausibleToken(_ token: String) -> Bool {
        token.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("cashu")
    }
}
