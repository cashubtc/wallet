import Foundation

// Moving money between the wallet's own two places (onchain-wallet.md §10):
// Savings → Spending pays the mint's on-chain deposit address from the BDK
// wallet, and the mint issues ecash once it sees the payment; Spending →
// Savings melts ecash to one of Savings' own addresses. One move is one
// History row, not a "Bitcoin sent" and a "Bitcoin received".

/// Which way a move goes.
enum SavingsMoveDirection: String, Codable, Sendable, CaseIterable {
    /// Savings → Spending: an on-chain payment to a mint's deposit address.
    case toSpending
    /// Spending → Savings: an on-chain melt to Savings' own address.
    case toSavings

    /// The settings row and the screen's title.
    var actionTitle: String {
        switch self {
        case .toSpending: return "Move to Spending"
        case .toSavings: return "Move to Savings"
        }
    }

    /// The History title and the status screen's title once done.
    var doneTitle: String {
        switch self {
        case .toSpending: return "Moved to Spending"
        case .toSavings: return "Moved to Savings"
        }
    }

    /// The status screen's title while the money is on its way.
    var pendingTitle: String {
        switch self {
        case .toSpending: return "Moving to Spending"
        case .toSavings: return "Moving to Savings"
        }
    }

    /// The source whose balance a move spends.
    var source: PaymentPrivacy {
        switch self {
        case .toSpending: return .standard
        case .toSavings: return .private
        }
    }
}

/// The wallet's own record of one move, the link between its two legs. It is
/// written before any money leaves (`committed`), so a move that was cut off
/// by a crash or a relaunch is still known and never sent twice.
struct SavingsMoveRecord: Codable, Identifiable, Equatable, Sendable {
    enum State: String, Codable, Equatable, Sendable {
        /// Savings → Spending only: the mint's deposit quote exists and is on
        /// the review. Nothing was sent. The quote is kept out of History and
        /// out of Receive, and a later move at the same mint reuses it.
        case draft
        /// The payment was started. From here the record is never dropped.
        case committed
        /// The melt ended without paying (Spending → Savings).
        case failed
    }

    let id: String
    let direction: SavingsMoveDirection
    let mintURL: String
    /// Savings → Spending: the mint quote; Spending → Savings: the melt quote.
    var quoteID: String
    /// Savings → Spending: the mint's deposit address; Spending → Savings:
    /// Savings' own address the mint pays.
    var address: String
    /// What the move sends; 0 while a draft.
    var amount: UInt64 = 0
    var createdAt: Date
    var state: State = .draft
    /// The Savings transaction: set once signed (Savings → Spending) or once
    /// seen arriving (Spending → Savings).
    var txid: String?
}

extension Array where Element == SavingsMoveRecord {
    /// Records kept. Old finished moves fall back to reading as their two
    /// legs, which History still collapses by address.
    static var limit: Int { 500 }

    /// Mint quotes that belong to a move in any state. Receive never hands
    /// one out as its deposit address.
    var ownedMintQuoteIDs: Set<String> {
        Set(filter { $0.direction == .toSpending }.map(\.quoteID))
    }

    /// Whether a Savings receive is a move's payout (to Savings): the user's
    /// own money arriving, never a payment received. Found by its txid once
    /// the move knows it, else by Savings' address and the move's amount.
    func isPayout(txid: String, address: String?, amount: UInt64) -> Bool {
        contains { record in
            guard record.direction == .toSavings, record.state != .draft else { return false }
            if record.txid == txid { return true }
            return SavingsMoveProjection.sameAddress(address, record.address)
                && (record.amount == 0 || record.amount == amount)
        }
    }

    /// Insert or replace by id, newest first, dropping the oldest finished
    /// records past the limit. Committed ones are never dropped.
    func upserting(_ record: SavingsMoveRecord) -> [SavingsMoveRecord] {
        var records = filter { $0.id != record.id }
        records.insert(record, at: 0)
        while records.count > Self.limit,
              let index = records.lastIndex(where: { $0.state != .committed }) {
            records.remove(at: index)
        }
        return records
    }
}

/// What a History row for a move carries beyond the shared fields.
struct SavingsMoveDetails: Equatable, Sendable {
    let direction: SavingsMoveDirection
    let mintURL: String?
    /// The mint quote (to Spending) or melt quote (to Savings), when known.
    var quoteID: String? = nil
    /// The Savings transaction, once known.
    let txid: String?
    let network: OnchainNetwork?
    /// The Savings transaction's confirmations (0 while unconfirmed or unknown).
    let confirmations: Int
    /// The Savings transaction is known (sent, or seen arriving).
    let isTransactionKnown: Bool
    /// Savings → Spending: the Bitcoin network's fee for the Savings payment.
    /// Spending → Savings: the mint's fee for paying out (its network fee).
    let networkFee: UInt64
    /// What the mint kept when it issued less than arrived.
    let mintFee: UInt64
    /// The confirmations the move waits for: the mint's (to Spending), one
    /// (to Savings). Nil when the mint doesn't say.
    var requiredConfirmations: Int? = nil

    var explorerURL: URL? { txid.flatMap { network?.explorerTransactionURL(txid: $0) } }
}

// MARK: - Limits

/// The mint's own limits on an on-chain deposit or payout.
struct SavingsMoveLimits: Equatable, Sendable {
    var minimum: UInt64?
    var maximum: UInt64?

    static func of(_ mint: MintInfo, direction: SavingsMoveDirection) -> SavingsMoveLimits {
        let limits = mint.onchainSat
        switch direction {
        case .toSpending: return SavingsMoveLimits(minimum: limits?.mintMin, maximum: limits?.mintMax)
        case .toSavings: return SavingsMoveLimits(minimum: limits?.meltMin, maximum: limits?.meltMax)
        }
    }

    /// The short inline message for an amount outside the limits, else nil.
    func problem(for amount: UInt64, format: (UInt64) -> String) -> String? {
        guard amount > 0 else { return nil }
        if let minimum, minimum > 0, amount < minimum {
            return "Less than this mint's minimum of \(format(minimum))."
        }
        if let maximum, maximum > 0, amount > maximum {
            return "More than this mint's maximum of \(format(maximum))."
        }
        return nil
    }
}

// MARK: - History

/// One History row per move. A move is two payments to the rails: a Savings
/// transaction and a mint's on-chain deposit (to Spending), or a mint's
/// on-chain melt and a Savings receive (to Savings). With the wallet's record
/// of the move, its legs are found by quote and transaction id; without one
/// (an older move, or Bitcoin sent by hand between the wallet's own two
/// places) by the address both legs name.
///
/// Done rule: a move is done when the money can be spent where it went.
/// To Spending: when the mint has issued the ecash. To Savings: when the
/// Savings transaction has its first confirmation (an unconfirmed receive is
/// not in the Savings balance). Until then the row is pending.
enum SavingsMoveProjection {
    static func rowID(_ key: String) -> String { "move-\(key)" }

    static func project(
        cashu: [WalletTransaction],
        onchain: [WalletTransaction],
        records: [SavingsMoveRecord],
        network: OnchainNetwork?,
        mintConfirmations: (String) -> Int? = { _ in nil }
    ) -> [WalletTransaction] {
        var cashuRows = cashu
        var onchainRows = onchain
        var hiddenCashu = Set<Int>()
        var hiddenOnchain = Set<Int>()
        var moves: [WalletTransaction] = []

        // Lookups, built once: History is rebuilt on every change.
        var cashuByQuote: [String: [Int]] = [:]
        var depositsByAddress: [String: [Int]] = [:]
        var meltsByAddress: [String: [Int]] = [:]
        for (index, row) in cashuRows.enumerated() {
            if let quote = row.quoteId { cashuByQuote[quote, default: []].append(index) }
            guard row.kind == .onchain, row.transfer == nil, let address = addressKey(row.invoice) else { continue }
            if row.type == .incoming {
                depositsByAddress[address, default: []].append(index)
            } else {
                meltsByAddress[address, default: []].append(index)
            }
        }
        var onchainByTxid: [String: Int] = [:]
        var sendsByAddress: [String: [Int]] = [:]
        var receivesByAddress: [String: [Int]] = [:]
        for (index, row) in onchainRows.enumerated() {
            guard let rail = row.onchainRail else { continue }
            onchainByTxid[rail.txid] = index
            if row.type == .outgoing, let address = addressKey(rail.counterpartyAddress) {
                sendsByAddress[address, default: []].append(index)
            } else if row.type == .incoming, let address = addressKey(rail.ownAddress) {
                receivesByAddress[address, default: []].append(index)
            }
        }
        func visibleCashu(_ indices: [Int]?, _ predicate: (WalletTransaction) -> Bool) -> [Int] {
            (indices ?? []).filter { !hiddenCashu.contains($0) && predicate(cashuRows[$0]) }
        }
        func visibleOnchain(_ indices: [Int]?, _ predicate: (WalletTransaction) -> Bool) -> Int? {
            (indices ?? []).first { !hiddenOnchain.contains($0) && predicate(onchainRows[$0]) }
        }

        for record in records {
            let address = addressKey(record.address)
            switch record.direction {
            case .toSpending:
                let deposits = visibleCashu(cashuByQuote[record.quoteID]) { $0.type == .incoming }
                let payment: Int? = {
                    if let txid = record.txid {
                        return onchainByTxid[txid].flatMap { hiddenOnchain.contains($0) ? nil : $0 }
                    }
                    guard record.state == .committed, let address else { return nil }
                    return visibleOnchain(sendsByAddress[address]) { _ in true }
                }()
                guard record.state != .draft || payment != nil else {
                    // A quote under review, or one a review left behind: its
                    // address was never shown. Money that reaches it anyway
                    // is a deposit like any other and keeps its row.
                    hiddenCashu.formUnion(deposits.filter { cashuRows[$0].isUnfundedAddress })
                    continue
                }
                guard payment != nil || !deposits.isEmpty else { continue }
                moves.append(toSpendingRow(
                    key: record.id,
                    date: record.createdAt,
                    mintURL: record.mintURL,
                    payment: payment.map { onchainRows[$0] },
                    deposits: deposits.map { cashuRows[$0] },
                    fallbackAmount: record.amount,
                    fallbackTxid: record.txid,
                    network: network,
                    mintConfirmations: mintConfirmations(record.mintURL),
                    quoteID: record.quoteID
                ))
                hiddenCashu.formUnion(deposits)
                if let payment { hiddenOnchain.insert(payment) }
            case .toSavings:
                let byQuote = visibleCashu(cashuByQuote[record.quoteID]) { $0.type == .outgoing && $0.kind == .onchain }
                let byAddress = visibleCashu(address.flatMap { meltsByAddress[$0] }) { sameMint($0.mintUrl, record.mintURL) }
                let melt = byQuote.first ?? byAddress.first
                let amount = melt.map { cashuRows[$0].amount } ?? record.amount
                let receive: Int? = {
                    if let txid = record.txid {
                        return onchainByTxid[txid].flatMap { hiddenOnchain.contains($0) ? nil : $0 }
                    }
                    return visibleOnchain(address.flatMap { receivesByAddress[$0] }) { $0.amount == amount }
                }()
                guard melt != nil || receive != nil else { continue }
                moves.append(toSavingsRow(
                    key: record.id,
                    date: record.createdAt,
                    mintURL: record.mintURL,
                    melt: melt.map { cashuRows[$0] },
                    receive: receive.map { onchainRows[$0] },
                    fallbackAmount: record.amount,
                    recordFailed: record.state == .failed,
                    network: network
                ))
                if let melt { hiddenCashu.insert(melt) }
                if let receive { hiddenOnchain.insert(receive) }
            }
        }

        // Without a record: Bitcoin sent from Savings to the deposit address
        // of one of the wallet's own mint quotes, or a melt paying one of
        // Savings' own addresses.
        for (address, sends) in sendsByAddress {
            guard let deposits = depositsByAddress[address] else { continue }
            for index in sends where !hiddenOnchain.contains(index) {
                let legs = visibleCashu(deposits) { _ in true }
                guard !legs.isEmpty else { break }
                let row = onchainRows[index]
                let mintURL = legs.compactMap { cashuRows[$0].mintUrl }.first
                moves.append(toSpendingRow(
                    key: row.onchainRail?.txid ?? row.id,
                    date: row.date,
                    mintURL: mintURL ?? "",
                    payment: row,
                    deposits: legs.map { cashuRows[$0] },
                    fallbackAmount: row.amount,
                    fallbackTxid: nil,
                    network: network,
                    mintConfirmations: mintURL.flatMap(mintConfirmations)
                ))
                hiddenOnchain.insert(index)
                hiddenCashu.formUnion(legs)
            }
        }
        for (address, melts) in meltsByAddress {
            guard let receives = receivesByAddress[address] else { continue }
            for index in melts where !hiddenCashu.contains(index) {
                let row = cashuRows[index]
                guard let receive = visibleOnchain(receives, { $0.amount == row.amount }) else { continue }
                moves.append(toSavingsRow(
                    key: row.id,
                    date: row.date,
                    mintURL: row.mintUrl ?? "",
                    melt: row,
                    receive: onchainRows[receive],
                    fallbackAmount: row.amount,
                    recordFailed: false,
                    network: network
                ))
                hiddenCashu.insert(index)
                hiddenOnchain.insert(receive)
            }
        }

        cashuRows = cashuRows.enumerated().filter { !hiddenCashu.contains($0.offset) }.map(\.element)
        onchainRows = onchainRows.enumerated().filter { !hiddenOnchain.contains($0.offset) }.map(\.element)
        return RailHistoryMerge.merge([cashuRows, onchainRows + moves])
    }

    private static func toSpendingRow(
        key: String,
        date: Date,
        mintURL: String,
        payment: WalletTransaction?,
        deposits: [WalletTransaction],
        fallbackAmount: UInt64,
        fallbackTxid: String?,
        network: OnchainNetwork?,
        mintConfirmations: Int?,
        quoteID: String? = nil
    ) -> WalletTransaction {
        let rail = payment?.onchainRail
        let amount = payment?.amount ?? (fallbackAmount > 0 ? fallbackAmount : deposits.map(\.amount).max() ?? 0)
        let issued = deposits.filter { $0.status == .completed }
        let isDone = !issued.isEmpty
        let issuedAmount = issued.map(\.amount).reduce(0, +)
        let mintFee = isDone && issuedAmount < amount ? amount - issuedAmount : 0
        let networkFee = payment?.fee ?? 0
        return row(
            key: key,
            amount: amount,
            date: date,
            status: isDone ? .completed : .pending,
            mintURL: mintURL.isEmpty ? deposits.first?.mintUrl : mintURL,
            details: SavingsMoveDetails(
                direction: .toSpending,
                mintURL: mintURL.isEmpty ? deposits.first?.mintUrl : mintURL,
                quoteID: quoteID ?? deposits.compactMap(\.quoteId).first,
                txid: rail?.txid ?? fallbackTxid,
                network: rail?.network ?? network,
                confirmations: rail?.confirmations ?? 0,
                isTransactionKnown: rail != nil,
                networkFee: networkFee,
                mintFee: mintFee,
                requiredConfirmations: mintConfirmations
            )
        )
    }

    private static func toSavingsRow(
        key: String,
        date: Date,
        mintURL: String,
        melt: WalletTransaction?,
        receive: WalletTransaction?,
        fallbackAmount: UInt64,
        recordFailed: Bool,
        network: OnchainNetwork?
    ) -> WalletTransaction {
        let rail = receive?.onchainRail
        let confirmations = rail?.confirmations ?? 0
        let failed = recordFailed || melt?.status == .failed || melt?.status == .expired
        let status: WalletTransaction.TransactionStatus = failed && rail == nil
            ? .failed
            : (confirmations > 0 ? .completed : .pending)
        // An on-chain melt's payment proof is the payout's transaction id.
        let proof = melt?.preimage.flatMap { OnchainTxid.isValid($0) ? $0 : nil }
        return row(
            key: key,
            amount: melt?.amount ?? receive?.amount ?? fallbackAmount,
            date: date,
            status: status,
            mintURL: mintURL.isEmpty ? melt?.mintUrl : mintURL,
            details: SavingsMoveDetails(
                direction: .toSavings,
                mintURL: mintURL.isEmpty ? melt?.mintUrl : mintURL,
                quoteID: melt?.quoteId,
                txid: rail?.txid ?? proof,
                network: rail?.network ?? network,
                confirmations: confirmations,
                isTransactionKnown: rail != nil,
                networkFee: melt?.fee ?? 0,
                mintFee: 0,
                requiredConfirmations: 1
            )
        )
    }

    private static func row(
        key: String,
        amount: UInt64,
        date: Date,
        status: WalletTransaction.TransactionStatus,
        mintURL: String?,
        details: SavingsMoveDetails
    ) -> WalletTransaction {
        var row = WalletTransaction(
            id: rowID(key),
            amount: amount,
            type: .outgoing,
            kind: .onchain,
            date: date,
            memo: nil,
            status: status,
            mintUrl: mintURL
        )
        row.fee = details.networkFee.saturatingAdd(details.mintFee)
        row.unit = "sat"
        row.statusNote = status == .pending ? "Pending" : nil
        row.preimage = details.txid
        row.savingsMove = details
        return row
    }

    /// An address as both legs name it: no `bitcoin:` scheme or query,
    /// lowercased (bech32 is case-insensitive). Nil for nothing.
    static func addressKey(_ value: String?) -> String? {
        guard let value else { return nil }
        let key = PaymentRequestParser.normalizeBitcoinRequest(value).lowercased()
        return key.isEmpty ? nil : key
    }

    static func sameAddress(_ lhs: String?, _ rhs: String?) -> Bool {
        guard let left = addressKey(lhs) else { return false }
        return left == addressKey(rhs)
    }

    private static func sameMint(_ url: String?, _ other: String) -> Bool {
        url.map(MintURLIdentity.normalized) == MintURLIdentity.normalized(other)
    }
}

/// A Bitcoin transaction id: 64 hex characters.
enum OnchainTxid {
    static func isValid(_ value: String) -> Bool {
        value.utf8.count == 64 && value.utf8.allSatisfy {
            (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0)
        }
    }
}
