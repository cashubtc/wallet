import Foundation

/// Verified Cashu payment request currently visible in the nearby bitchat mesh.
struct NearbyPaymentRequest: Equatable, Identifiable, Sendable {
    let requestId: String
    let encodedRequest: String
    let peerId: String
    let noisePublicKeyHex: String
    let signingPublicKeyHex: String
    let advertisedNickname: String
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
    /// A payer that has not remembered this phone is showing the emoji check.
    case verifying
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
    /// The four `NearbyEmojiCode` indexes, in display order, while `.verifying`
    /// (and on the matched `.connected` right after it).
    var emojiIndexes: [Int] = []
    /// The payer confirmed the emojis match (or paid while they showed). Set on
    /// the `.connected` that follows `.verifying`, so the screen can say "Matched".
    var verificationMatched: Bool = false
}

/// Who stopped an emoji check, for the payer's status words.
enum BitchatVerificationStop: Equatable, Sendable {
    /// This phone said the emojis don't match.
    case local
    /// The receiver said the emojis don't match.
    case peer
}

enum BitchatSendPhase: Equatable, Sendable {
    case idle
    case unavailable
    case permissionRequired
    case bluetoothOff
    case scanning
    case handshaking
    /// The receiver is not remembered: both phones show four emojis and the
    /// payer confirms they match before anything can be paid.
    case verifying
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
    /// Set when the receiver rejected the payment and funds were reclaimed; the UI renders its own words for it.
    var rejection: PaymentReceiptReason? = nil
    /// True once wallet revocation confirmed the sent proofs were returned to this wallet.
    var fundsReclaimed: Bool = false
    /// True when revocation failed because the mint confirmed the proofs were already claimed.
    var fundsAlreadyClaimed: Bool = false
    /// True when revocation could not be confirmed (e.g. mint unreachable); user should check History.
    var reclaimUnconfirmed: Bool = false
    var paidAmount: Int64? = nil
    var paidUnit: String = "sat"
    var paidMintUrl: String? = nil
    var receiptAcknowledged: Bool = false
    /// The four `NearbyEmojiCode` indexes, in display order, while `.verifying`.
    var emojiIndexes: [Int] = []
    /// Set on the `.failure` an emoji check ended in.
    var verificationStop: BitchatVerificationStop? = nil
}

/// Outcome of attempting to revoke/reclaim a sent token after delivery rejection or failure.
enum DeliveryReclaimOutcome: Equatable, Sendable {
    case reclaimed
    case alreadyClaimed
    case unconfirmed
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
    /// Fast local syntax check for inbound tokens.
    func isPlausibleToken(_ token: String) -> Bool

    /// Fast local validation (syntax, request terms, mint policy) executed before disarming
    /// the receiver or raising the full-screen overlay. Returns `nil` when valid to proceed
    /// with settlement, or a `PaymentReceiptReason` to reject immediately while staying armed.
    func prevalidateToken(requestId: String, token: String) -> PaymentReceiptReason?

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

    func prevalidateToken(requestId: String, token: String) -> PaymentReceiptReason? {
        isPlausibleToken(token) ? nil : .invalidToken
    }
}
