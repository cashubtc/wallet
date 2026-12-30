import Foundation

// MARK: - Values

/// The on-chain wallet's balance, as the chain backend reports it.
struct OnchainBalance: Equatable, Sendable {
    var confirmed: UInt64
    /// Unconfirmed, from the wallet's own transactions (change). Spendable.
    var trustedPending: UInt64
    /// Unconfirmed, from someone else. Not in the balance until it confirms.
    var untrustedPending: UInt64
    var immature: UInt64
    var total: UInt64

    /// What counts toward the Home balance.
    var spendable: UInt64 { confirmed.saturatingAdd(trustedPending) }

    static let zero = OnchainBalance(confirmed: 0, trustedPending: 0, untrustedPending: 0, immature: 0, total: 0)
}

/// One wallet transaction, BDK-agnostic.
struct OnchainTransaction: Identifiable, Equatable, Sendable {
    let txid: String
    /// Sum of the wallet's own inputs it spends.
    let sent: UInt64
    /// Sum of its outputs paying the wallet.
    let received: UInt64
    let fee: UInt64?
    let vsize: UInt64
    let confirmationHeight: UInt32?
    let confirmationTime: Date?
    /// When an unconfirmed transaction was last seen in the mempool.
    let lastSeen: Date?
    /// First output paying someone else (the recipient of a send).
    let recipientAddress: String?
    /// First output paying the wallet's receive keychain.
    let ownAddress: String?
    /// Signals replace-by-fee (BIP125).
    let signalsRBF: Bool

    var id: String { txid }

    var isIncoming: Bool { received > sent }

    /// What arrived (incoming), or what left to others (outgoing, fee excluded).
    var amount: UInt64 {
        isIncoming
            ? received - sent
            : sent.saturatingSubtract(received).saturatingSubtract(fee ?? 0)
    }

    var feeRateSatPerVb: Double? {
        guard let fee, vsize > 0 else { return nil }
        return Double(fee) / Double(vsize)
    }

    func confirmations(tipHeight: UInt32?) -> Int {
        guard let confirmationHeight else { return 0 }
        guard let tipHeight, tipHeight >= confirmationHeight else { return 1 }
        return Int(tipHeight - confirmationHeight) + 1
    }
}

struct OnchainWalletSnapshot: Equatable, Sendable {
    var balance: OnchainBalance
    /// Newest first.
    var transactions: [OnchainTransaction]
    var tipHeight: UInt32?

    static let empty = OnchainWalletSnapshot(balance: .zero, transactions: [], tipHeight: nil)

    /// The wallet holds money or has ever moved any.
    var hasFundsOrHistory: Bool { balance.total > 0 || !transactions.isEmpty }
}

/// What a sync changed, for arrival feedback.
enum OnchainWalletEvent: Equatable, Sendable {
    /// First sighting of a transaction paying the wallet.
    case received(txid: String, amount: UInt64, confirmed: Bool)
    case confirmed(txid: String)
    case replaced(txid: String)
    case dropped(txid: String)
}

struct OnchainSyncOutcome: Sendable {
    let events: [OnchainWalletEvent]
    let wasFullScan: Bool
    let snapshot: OnchainWalletSnapshot
}

struct OnchainCoin: Identifiable, Equatable, Hashable, Sendable {
    /// "txid:vout"
    let outpoint: String
    let amount: UInt64
    let address: String?
    let confirmationHeight: UInt32?
    let isFrozen: Bool
    let isChange: Bool
    /// Unconfirmed and paid by someone else. It can't fund a payment until it
    /// confirms: the sender could still replace it.
    var isPendingIncoming: Bool = false

    var id: String { outpoint }

    /// Can fund a payment now.
    var isSpendable: Bool { !isFrozen && !isPendingIncoming }

    func confirmations(tipHeight: UInt32?) -> Int {
        guard let confirmationHeight else { return 0 }
        guard let tipHeight, tipHeight >= confirmationHeight else { return 1 }
        return Int(tipHeight - confirmationHeight) + 1
    }
}

/// An on-chain payment to build.
struct OnchainSendDraft: Equatable, Sendable {
    let address: String
    /// Ignored when `sendMax`.
    let amount: UInt64
    let sendMax: Bool
    let feeRateSatPerVb: UInt64
    /// Outpoints to spend; nil lets the wallet choose.
    let coins: [String]?
}

/// A built, unsigned payment.
struct OnchainSendPreview: Equatable, Sendable {
    /// What the recipient receives.
    let amount: UInt64
    let fee: UInt64
    let feeRateSatPerVb: UInt64
    /// The coins ("txid:vout") the previewed transaction spends. Sending pins
    /// exactly these, so the signed payment is the one reviewed.
    var inputs: [String] = []

    var total: UInt64 { amount.saturatingAdd(fee) }
}

/// A payment that left the wallet: what was actually signed and broadcast.
struct OnchainSentTransaction: Equatable, Sendable {
    let txid: String
    /// What the recipient receives.
    let amount: UInt64
    let fee: UInt64
}

struct OnchainPublicDescriptors: Equatable, Sendable {
    let external: String
    let `internal`: String

    /// Both descriptors, one per line, for copy and share.
    var exportText: String { "\(external)\n\(`internal`)" }
}

// MARK: - Errors

/// Plain-language failures, safe to show. Never carries addresses or keys.
enum OnchainWalletError: LocalizedError, Equatable {
    case notLoaded
    case noServer
    case invalidAddress
    case wrongNetwork
    case insufficientFunds(available: UInt64)
    case amountTooSmall
    case feeChanged
    /// The network (or the payment being replaced) needs a higher fee rate.
    case feeTooLow
    /// The broadcast's outcome is unknown: the payment may be out. Its coins
    /// stay reserved and the same signed transaction is checked and sent
    /// again, never a new one.
    case possiblySent(txid: String)
    /// Fee rates couldn't be fetched; a tier can't be priced.
    case feeRatesUnavailable
    case serverUnreachable
    case wrongNetworkServer
    case pendingBroadcastsExist
    case broadcastRejected
    case cannotSpeedUp
    case signingFailed
    case storageFailed

    var errorDescription: String? {
        switch self {
        case .notLoaded:
            return "Savings isn't ready yet. Try again in a moment."
        case .noServer:
            return "Set a server in Settings → Savings to use Savings on this network."
        case .invalidAddress:
            return "That isn't a valid Bitcoin address."
        case .wrongNetwork:
            return "This address is for a different Bitcoin network."
        case .insufficientFunds(let available):
            return "Not enough in Savings. \(AmountFormatter.sats(available, useBitcoinSymbol: false)) available"
        case .amountTooSmall:
            return "This amount is too small to send on the Bitcoin network."
        case .feeChanged:
            return "The fee was updated. Check it and send again."
        case .feeTooLow:
            return "That fee rate is too low for the network. Pick a higher one."
        case .possiblySent:
            return "This payment may already be on its way. Checking the network before anything else is sent."
        case .feeRatesUnavailable:
            return "Couldn't get fee rates from the server. Set a custom fee rate or try again."
        case .serverUnreachable:
            return "Couldn't reach the Bitcoin server. Check your connection and try again."
        case .wrongNetworkServer:
            return "This server is for a different Bitcoin network."
        case .pendingBroadcastsExist:
            return "Finish checking your pending payments before rescanning the wallet."
        case .broadcastRejected:
            return "The network didn't accept this transaction. Nothing was sent."
        case .cannotSpeedUp:
            return "This payment can't be sped up."
        case .signingFailed:
            return "Couldn't sign this transaction. Nothing was sent."
        case .storageFailed:
            return "Couldn't save Savings on this device. Try again."
        }
    }
}

// MARK: - Broadcast outcome

/// What a failed broadcast means for the money. Only a definite answer from
/// the server (an Esplora 4xx, an Electrum protocol error) is a rejection;
/// anything else (timeout, dropped connection, a 5xx) may have reached the
/// network, so the payment is treated as possibly sent.
enum OnchainBroadcastFailure: Equatable, Sendable {
    /// The server already has the transaction: it was sent.
    case alreadyKnown
    /// The network refused it: nothing was sent.
    case rejected(OnchainWalletError)
    /// No definite answer: the payment may be out.
    case unknown

    /// `rejection` is the server's refusal message when it answered with
    /// one, nil when there was no definite answer.
    static func classify(rejection: String?) -> OnchainBroadcastFailure {
        guard let rejection else { return .unknown }
        let message = rejection.lowercased()
        // Only match explicit already-known codes; never match "inputs already spent".
        let alreadyKnownMarkers = [
            "txn-already-in-mempool",
            "txn-already-known",
            "transaction already in block chain",
            "already in block chain",
            "already in mempool",
            "outputs already in utxo set",
        ]
        if alreadyKnownMarkers.contains(where: message.contains) { return .alreadyKnown }
        let feeMarkers = ["insufficient fee", "min relay fee", "mempool min fee", "fee not met", "feerate", "fee rate"]
        if feeMarkers.contains(where: message.contains) { return .rejected(.feeTooLow) }
        return .rejected(.broadcastRejected)
    }

    /// HTTP 4xx statuses that definitely refused a broadcast (excluding
    /// transient timeout/rate-limit codes 408, 429, 499).
    static func isDefiniteHttpRejection(status: UInt16) -> Bool {
        (400..<500).contains(status) && status != 408 && status != 429 && status != 499
    }

    /// Whether an Electrum protocol error on transaction lookup specifically
    /// reports the transaction is missing (not rate-limited or busy).
    static func isElectrumTransactionNotFound(_ message: String) -> Bool {
        let lower = message.lowercased()
        let markers = ["no such mempool", "no such blockchain", "not found", "missing transaction"]
        return markers.contains(where: lower.contains)
    }
}

// MARK: - Service

/// BDK-agnostic on-chain wallet API (docs/product/onchain-wallet.md §4). The
/// rail and the UI only see this; `BdkOnchainWalletService` is the one
/// implementation that touches BDK. Implementations serialize wallet access,
/// keep every blocking call off the main thread, and persist after every
/// mutation.
protocol OnchainWalletService: AnyObject, Sendable {
    /// Opens (or creates) the wallet for `network` from the seed. The phrase is
    /// used to derive descriptors and is not kept or written anywhere.
    /// Returns true when the wallet database was just created (restore or a
    /// first activation), which calls for a full scan.
    func load(network: OnchainNetwork, mnemonic: String) async throws -> Bool
    /// The server future syncs, fee lookups and broadcasts use.
    func setServer(_ server: OnchainChainServer?) async
    func unload() async
    /// Local state only; no network.
    func snapshot() async throws -> OnchainWalletSnapshot
    /// Full scan (first load, restore, rescan) up to `stopGap` unused
    /// addresses, or incremental sync of revealed scripts. Applies the
    /// update, persists, and reports what changed.
    func sync(fullScan: Bool, stopGap: UInt32) async throws -> OnchainSyncOutcome
    /// The lowest unused receive address (revealed and persisted).
    func nextReceiveAddress() async throws -> String
    func isValidAddress(_ address: String, network: OnchainNetwork) async -> Bool
    /// Server fee table: confirmation target in blocks → sat/vB.
    func feeEstimates() async throws -> [UInt16: Double]
    func previewSend(_ draft: OnchainSendDraft) async throws -> OnchainSendPreview
    /// Rebuilds the reviewed payment from exactly `reviewed.inputs`, signs it
    /// and broadcasts it. Refuses (`feeChanged`) when the rebuilt amount or
    /// fee differs from what was reviewed. The coins are reserved before the
    /// broadcast; an unknown outcome throws `possiblySent` and keeps them
    /// reserved, a definite rejection releases them.
    func send(_ draft: OnchainSendDraft, reviewed: OnchainSendPreview) async throws -> OnchainSentTransaction
    /// Resolves a `possiblySent` payment: done when the server knows the
    /// transaction, else the same signed transaction is broadcast again.
    /// Throws `possiblySent` while it still can't tell, or the rejection
    /// (coins released) when the network refuses it.
    func confirmBroadcast(txid: String) async throws -> OnchainSentTransaction
    func previewSpeedUp(txid: String, feeRateSatPerVb: UInt64) async throws -> OnchainSendPreview
    func speedUp(txid: String, feeRateSatPerVb: UInt64, maxFeeSat: UInt64?) async throws -> String
    func coins() async throws -> [OnchainCoin]
    func setFrozen(_ frozen: Bool, outpoint: String) async throws
    func publicDescriptors() async throws -> OnchainPublicDescriptors
    /// Tip height reported by `server`; verifies genesis hash when `expectedNetwork` is set.
    func testConnection(_ server: OnchainChainServer, expectedNetwork: OnchainNetwork?) async throws -> UInt32
    /// Optional hook invoked right after a signed transaction is reserved and
    /// persisted, before broadcast starts.
    func setOnBroadcastReserved(_ listener: (@Sendable (String) -> Void)?) async
    /// Closes the wallet if it is open on `network` and deletes its database.
    func deleteDatabase(network: OnchainNetwork) async throws
    /// Closes the wallet and deletes every network's database (wallet reset).
    func deleteAllDatabases() async throws
}

/// How far a full scan looks past the last used address on each keychain
/// before it stops: the standard gap, or a deep rescan's wider one for
/// wallets that skipped many addresses.
enum OnchainStopGap {
    static let standard: UInt32 = 20
    static let deep: UInt32 = 100
}

extension OnchainWalletService {
    func sync(fullScan: Bool) async throws -> OnchainSyncOutcome {
        try await sync(fullScan: fullScan, stopGap: OnchainStopGap.standard)
    }

    func speedUp(txid: String, feeRateSatPerVb: UInt64) async throws -> String {
        try await speedUp(txid: txid, feeRateSatPerVb: feeRateSatPerVb, maxFeeSat: nil)
    }

    func testConnection(_ server: OnchainChainServer) async throws -> UInt32 {
        try await testConnection(server, expectedNetwork: nil)
    }

    func setOnBroadcastReserved(_ listener: (@Sendable (String) -> Void)?) async {}
}
