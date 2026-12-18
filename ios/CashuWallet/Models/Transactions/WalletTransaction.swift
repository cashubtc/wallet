import Foundation

struct WalletTransaction: Identifiable, Sendable {
    let id: String
    var amount: UInt64
    let type: TransactionType
    let kind: TransactionKind
    let date: Date
    var memo: String?

    var displayDescription: String? {
        if let memo, !memo.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return memo }
        return PaymentRequestDecoder.description(from: invoice)
    }

    /// The decoder can expose a hashed Lightning description as `Hash: <hex>`.
    /// Keep the stored description intact, but display this reference as a copyable row.
    var descriptionHash: String? {
        guard kind == .lightning,
              let description = displayDescription?.trimmingCharacters(in: .whitespacesAndNewlines),
              description.hasPrefix("Hash:") else { return nil }
        let hash = description.dropFirst(5).trimmingCharacters(in: .whitespacesAndNewlines)
        guard hash.utf8.count == 64,
              hash.utf8.allSatisfy({ (48...57).contains($0) || (65...70).contains($0) || (97...102).contains($0) })
        else { return nil }
        return hash
    }

    var status: TransactionStatus
    var statusNote: String? = nil
    
    /// Associated mint URL
    var mintUrl: String?
    
    /// Payment proof (preimage for Lightning, txid for on-chain when exposed)
    var preimage: String?
    
    /// Ecash token string (for outgoing pending transactions)
    var token: String?
    
    /// Payment request string (BOLT11 invoice, BOLT12 offer, or on-chain address)
    var invoice: String?
    
    /// Fee paid for the transaction (in sats)
    var fee: UInt64 = 0

    /// Mint account unit for `amount` ("sat", "usd", "eur", or custom).
    var unit: String = "sat"

    /// CDK wallet-saga (operation) id backing this transaction, when the row
    /// came from CDK. Pending sent tokens use it for `checkSendStatus` /
    /// `revokeSend`; nil for app-synthesized rows (quotes, held receives).
    var sagaId: String? = nil

    /// Explicit CDK method; do not infer one-time invoices from an amount.
    var paymentMethod: PaymentMethodKind? = nil

    var bitcoinChain: BitcoinWallet.Chain? = nil
    enum BitcoinSendAction { case retryBroadcast, releaseDeposit }
    var bitcoinSendAction: BitcoinSendAction? = nil
    var bitcoinDepositQuoteID: String? = nil
    var bitcoinPayoutQuoteID: String? = nil

    func blockExplorerURL(proof: String?) -> URL? {
        guard kind == .onchain else { return nil }
        if let bitcoinChain { return proof.flatMap { bitcoinChain.explorerURL(txid: $0) } }
        if let proof {
            return OnchainExplorer.transactionWebURL(for: proof, address: invoice, mintURL: mintUrl)
        }
        return invoice.flatMap { OnchainExplorer.addressWebURL(for: $0, mintURL: mintUrl) }
    }

    /// Incoming ecash the user hasn't claimed yet (a "Receive Later" token or
    /// a NUT-18 payment held for approval). Its receipt offers the claim flow.
    var isPendingReceiveToken: Bool = false

    /// Source Cashu Request id when this incoming ecash transaction was
    /// auto-claimed via NUT-18. History uses this to suppress the duplicate
    /// row in favor of the request row.
    var cashuRequestId: String? = nil

    /// Mint-quote id for Lightning / on-chain mints and melts. The join key
    /// used to attach this transaction to the receive-intent backing its quote
    /// (a reusable BOLT12 offer, a BOLT11 invoice, an on-chain address).
    var quoteId: String? = nil

    /// BOLT11 mint quote still awaiting payment — titles the row
    /// "Lightning invoice" until the invoice settles.
    var isUnpaidInvoice: Bool = false

    /// On-chain deposit address nothing has reached yet — titles the row
    /// "Bitcoin address" and carries no amount until a deposit is seen.
    var isUnfundedAddress: Bool = false

    /// Where an incoming deposit stands, for the receipt's progress block.
    /// `statusNote` carries the same stage as a row word.
    var onchainDeposit: OnchainDepositStatus? = nil

    /// Bitcoin has been seen at the address, but the ecash is not in the
    /// wallet yet. Never titled "received" until it is.
    var isPendingOnchainDeposit: Bool {
        kind == .onchain && type == .incoming && status == .pending && !isUnfundedAddress
    }

    /// Set when this row stands for a whole transfer between two held mints
    /// rather than for the Lightning payment that carried it.
    var transfer: MintTransferLeg? = nil

    /// The Quiet Pending treatment (bare, muted amount) covers expired too:
    /// an expired invoice never credited the balance.
    var isUnsettled: Bool {
        status == .pending || status == .expired
    }

    var detailQuoteID: String? { bitcoinDepositQuoteID ?? quoteId }
    var isMintQuote: Bool { bitcoinDepositQuoteID != nil || type == .incoming }

    /// Mint-quote id to re-check when opening this row's detail, if any.
    /// Incoming unsettled mint quotes and reusable offers (not ecash or melts).
    /// Expired unpaid invoices are included so a late-paid NUT-04
    /// quote can still mint after the invoice timer.
    var mintQuoteIdForStatusRefresh: String? {
        if let bitcoinDepositQuoteID { return bitcoinDepositQuoteID }
        // A transfer still arriving is waiting on its destination quote.
        if let transfer { return status == .pending ? transfer.destinationQuoteID : nil }
        guard type == .incoming else { return nil }
        guard kind == .lightning || kind == .onchain else { return nil }
        guard !isPendingReceiveToken else { return nil }
        guard invoice != nil else { return nil }
        let reusableOffer = kind == .lightning && status == .completed &&
            invoice?.lowercased().hasPrefix("lno") == true
        guard status == .pending || status == .expired || reusableOffer else { return nil }
        return quoteId ?? id
    }

    /// Only live incoming requests reopen the receive screen. Funded addresses,
    /// expired requests, outgoing payments, and transfers retain their receipt.
    var liveReceiveQuoteID: String? {
        guard transfer == nil, type == .incoming, kind != .ecash,
              hasActionablePaymentCode else { return nil }
        return quoteId ?? id
    }

    /// Payment receipts retire their QR after settlement. Reusable offers remain
    /// available from their dedicated request detail screen.
    var hasActionablePaymentCode: Bool {
        switch kind {
        case .ecash:
            return type == .outgoing && status == .pending && token?.isEmpty == false
        case .lightning:
            guard let invoice, !invoice.isEmpty else { return false }
            return status == .pending
        case .onchain:
            // A deposit address is a live request only until money is seen;
            // a funded address is not handed out again (DESIGN.md → On-chain
            // receive status), so its receipt retires the QR.
            guard bitcoinChain == nil, status == .pending, invoice?.isEmpty == false else { return false }
            return type == .outgoing || isUnfundedAddress
        }
    }

    /// Keep re-checking the quote while this receipt is open. Separate from the
    /// QR: a deposit in the mempool has no QR but is still on its way.
    var monitorsMintQuoteWhileOpen: Bool {
        bitcoinDepositQuoteID != nil || (mintQuoteIdForStatusRefresh != nil && status == .pending)
    }

    /// Sent ecash the user took back. CDK closes a reclaimed send as failed,
    /// but nothing failed: the ecash is back in the wallet, so it reads as
    /// reclaimed, the word the Pending Ecash screen uses, and shows no X.
    var isReclaimedEcash: Bool {
        transfer == nil && kind == .ecash && type == .outgoing && status == .failed
    }

    /// An outgoing Lightning payment the mint hasn't settled yet. It is not
    /// paid until it settles, so its title must not say so.
    var isPendingLightningPayment: Bool {
        transfer == nil && kind == .lightning && type == .outgoing && status == .pending
    }

    /// Failed in a way the user should see as a failure: the row's X and the
    /// receipt's red glyph. A reclaimed send is not one.
    var showsFailure: Bool {
        status == .failed && !isReclaimedEcash
    }

    var displayStatusText: String {
        if isReclaimedEcash { return "Reclaimed" }
        if status == .pending {
            return statusNote ?? status.displayText
        }

        return status.displayText
    }

    /// Canonical row/detail title — kind-first, capitalized kind, lowercase
    /// verb, parallel across all kinds (e.g. "Ecash received", "Lightning
    /// paid"). Single source of truth for the History/Home rows and the
    /// transaction detail nav title.
    var displayTitle: String {
        if bitcoinDepositQuoteID != nil { return "Bitcoin to ecash" }
        if bitcoinPayoutQuoteID != nil { return "Ecash to Bitcoin" }
        if transfer != nil { return "Transfer" }
        if isPendingReceiveToken { return "Ecash to claim" }
        // Nothing has been received while the invoice awaits payment.
        if isUnpaidInvoice { return "Lightning invoice" }
        if isUnfundedAddress { return "Bitcoin address" }
        if isPendingOnchainDeposit { return "Receiving Bitcoin" }
        // A failed Lightning or on-chain payment never left the wallet, so
        // its title says it failed rather than "paid" or "sent".
        if status == .failed, type == .outgoing, kind != .ecash { return "Payment failed" }
        if isReclaimedEcash { return "Ecash reclaimed" }
        // Still with the mint: "paid" would claim a settlement that hasn't
        // happened. It becomes "Lightning paid" or "Payment failed" once it
        // settles; the muted amount marks it pending, as for sent ecash.
        if isPendingLightningPayment { return "Lightning payment" }
        switch (kind, type) {
        case (.ecash,     .incoming): return "Ecash received"
        case (.ecash,     .outgoing): return "Ecash sent"
        case (.lightning, .incoming): return "Lightning received"
        case (.lightning, .outgoing): return "Lightning paid"
        case (.onchain,   .incoming): return "Bitcoin received"
        case (.onchain,   .outgoing): return "Bitcoin sent"
        }
    }

    /// `displayTitle` with a transfer's destination named, so transfers can be
    /// told apart in a list ("Transfer to macadamia Mint"). Naming a mint needs
    /// the wallet's mints; rows and the detail title both use this, so they
    /// still read identically.
    func displayTitle(mints: [MintInfo]) -> String {
        guard let transfer else { return displayTitle }
        return "Transfer to \(MintInfo.displayName(for: transfer.destinationMintURL, in: mints))"
    }

    enum TransactionType {
        case incoming   // Mint or receive
        case outgoing   // Send or melt
        
        var icon: String {
            switch self {
            case .incoming: return "arrow.down.circle.fill"
            case .outgoing: return "arrow.up.circle.fill"
            }
        }
    }
    
    /// Kind of transaction - distinguishes between Ecash and Lightning
    enum TransactionKind {
        case ecash      // Ecash token send/receive
        case lightning  // Lightning invoice mint/melt
        case onchain    // On-chain address mint/melt
        
        var displayName: String {
            switch self {
            case .ecash: return "Ecash"
            case .lightning: return "Lightning"
            case .onchain: return "On-chain"
            }
        }
    }
    
    enum TransactionStatus {
        case pending
        case completed
        case failed
        case expired

        var displayText: String {
            switch self {
            case .pending: return "Pending"
            case .completed: return "Completed"
            case .failed: return "Failed"
            case .expired: return "Expired"
            }
        }
    }
}

/// The two ends of a transfer between held mints, carried by the one row that
/// represents it.
struct MintTransferLeg: Equatable {
    let recordID: String
    let sourceMintURL: String
    let destinationMintURL: String
    /// Re-checked from the row's detail while the transfer is still arriving.
    let destinationQuoteID: String
}

extension Array where Element == WalletTransaction {
    /// Resolve the live row for a detail screen opened with `openId` (and the
    /// open-time `openQuoteId`). Pending quote rows use `id == quoteId`; once
    /// minting starts CDK replaces them with a saga-derived transaction id that
    /// still carries `quoteId`, so fall back to the quoteId to keep following
    /// the row as it flips Pending → Completed in place. Rows are newest-first,
    /// so a reusable offer resolves to its latest payment.
    func liveDetail(openId: String, openQuoteId: String? = nil) -> WalletTransaction? {
        first(where: { $0.id == openId })
            ?? first(where: { $0.quoteId != nil && $0.quoteId == openQuoteId })
    }
}

/// Recent includes completed payments and funds awaiting settlement or reclaim.
enum HomeActivity {
    static func recentTransactions(
        from transactions: [WalletTransaction],
        limit: Int
    ) -> [WalletTransaction] {
        transactions
            // An in-flight deposit is money moving; an address nothing has
            // reached yet is only a request, like an unpaid invoice.
            .filter {
                $0.status == .completed
                    || ($0.kind == .ecash && $0.type == .outgoing && $0.status == .pending)
                    || ($0.kind == .onchain && $0.status == .pending && !$0.isUnfundedAddress)
            }
            .sorted { $0.date > $1.date }
            .prefix(max(0, limit))
            .map { $0 }
    }
}

/// CDK derives the transaction id of a saga-managed operation from the
/// operation (UUID) id: the id's dash-free ASCII form becomes the 32 id bytes,
/// which the FFI then hex-encodes. Reproduced locally because the FFI helper
/// (`TransactionId.from_saga_id`) is not exported to the bindings.
enum SagaTransactionId {
    /// Operation (saga) UUID string → CDK transaction id hex.
    static func transactionIdHex(operationId: String) -> String? {
        let simple = operationId.lowercased().replacingOccurrences(of: "-", with: "")
        guard simple.count == 32, simple.allSatisfy({ $0.isHexDigit }) else { return nil }
        return Data(simple.utf8).hexEncodedString
    }

    /// CDK transaction id hex → operation (saga) UUID string, as accepted by
    /// `checkSendStatus` / `revokeSend` (UUID parsing tolerates the simple form).
    static func operationId(fromTransactionIdHex txId: String) -> String? {
        guard let bytes = Data(hexString: txId), bytes.count == 32 else { return nil }
        let simple = String(decoding: bytes, as: UTF8.self)
        guard simple.count == 32, simple.allSatisfy({ $0.isHexDigit }) else { return nil }
        return simple
    }
}


extension WalletTransaction {
    /// CDK may omit a mint transaction's memo and request after settlement.
    func restoringDescription(from requests: [CashuRequest]) -> WalletTransaction {
        let request = requests.first { request in
            type == .incoming && unit.lowercased() == request.unit.lowercased() &&
                (request.receivedPayments.contains { $0.transactionId == id } || cashuRequestId == request.id ||
                    (quoteId != nil && quoteId == request.quoteId &&
                        request.mints.contains { MintURLIdentity.normalized($0) == mintUrl.map(MintURLIdentity.normalized) }))
        }
        var transaction = self
        transaction.memo = displayDescription ?? request?.displayDescription
        return transaction
    }
}

/// A BOLT11 receipt represents one quote, while CDK stores every mint attempt.
/// Project retries only; the database and recovery operations remain untouched.
enum MintReceiptProjection {
    private struct Key: Hashable {
        let mint: String
        let unit: String
        let quote: String
    }

    static func project(_ transactions: [WalletTransaction]) -> [WalletTransaction] {
        var groups: [Key: [Int]] = [:]
        for (index, tx) in transactions.enumerated() {
            guard tx.type == .incoming, tx.kind == .lightning,
                  tx.paymentMethod == .bolt11, tx.sagaId != nil,
                  let mint = tx.mintUrl, !mint.isEmpty,
                  let quote = tx.quoteId, !quote.isEmpty else { continue }
            groups[Key(mint: mint, unit: tx.unit.lowercased(), quote: quote), default: []].append(index)
        }
        var hidden = Set<Int>()
        for indices in groups.values where indices.count > 1 {
            let completed = indices.filter { transactions[$0].status == .completed }
            // Conflicting settlements or payloads need investigation, not concealment.
            let invoices = Set(indices.compactMap { transactions[$0].invoice?.lowercased() })
            guard completed.count <= 1, invoices.count <= 1,
                  Set(indices.map { transactions[$0].amount }).count == 1 else { continue }
            let pending = indices.filter { transactions[$0].status == .pending }
            let candidates = !completed.isEmpty ? completed : (!pending.isEmpty ? pending : indices)
            let winner = candidates.max {
                let lhs = transactions[$0], rhs = transactions[$1]
                return lhs.date == rhs.date ? lhs.id < rhs.id : lhs.date < rhs.date
            }!
            hidden.formUnion(indices.filter { $0 != winner })
        }
        return transactions.enumerated().filter { !hidden.contains($0.offset) }.map(\.element)
    }
}

/// A transfer between two held mints is one event to the user, but CDK records
/// it as a Lightning payment at the source and a Lightning receipt at the
/// destination, with nothing connecting them. Given the wallet's own record of
/// the pair, show one row: the source payment, retitled, with the destination
/// receipt folded into its status. Without a record, or without the source
/// payment to anchor on, the CDK rows are left exactly as they are.
enum MintTransferProjection {
    static func project(
        _ transactions: [WalletTransaction],
        records: [MintTransferRecord],
        mintName: (String) -> String
    ) -> [WalletTransaction] {
        guard !records.isEmpty else { return transactions }
        var rows = transactions
        var hidden = Set<Int>()

        for record in records where record.state != .draft {
            guard let meltQuoteID = record.meltQuoteID,
                  let anchor = rows.firstIndex(where: {
                      $0.type == .outgoing && $0.quoteId == meltQuoteID
                          && sameMint($0.mintUrl, record.sourceMintURL)
                  }) else { continue }
            // A row retained from a failed read was folded on an earlier load.
            // Its status is already the transfer's, not the payment's, so it
            // is only ever moved forward to completed.
            let alreadyFolded = rows[anchor].transfer != nil
            let arrivals = rows.indices.filter {
                rows[$0].type == .incoming && rows[$0].quoteId == record.mintQuoteID
                    && sameMint(rows[$0].mintUrl, record.destinationMintURL)
            }
            let issued = record.state == .completed || arrivals.contains { rows[$0].status == .completed }

            var row = rows[anchor]
            row.transfer = MintTransferLeg(
                recordID: record.id,
                sourceMintURL: record.sourceMintURL,
                destinationMintURL: record.destinationMintURL,
                destinationQuoteID: record.mintQuoteID
            )
            // The invoice was the wallet's own: not a code to show or pay, and
            // its description is the destination mint's boilerplate.
            row.invoice = nil
            row.memo = nil
            if issued {
                row.status = .completed
                row.statusNote = nil
            } else if !alreadyFolded {
                row.statusNote = nil
                if row.status == .completed {
                    // Paid at the source, not yet issued at the destination.
                    row.status = .pending
                    row.statusNote = "Arriving at \(mintName(record.destinationMintURL))"
                } else if row.status == .pending {
                    row.statusNote = "Payment in progress"
                }
            }
            rows[anchor] = row
            hidden.formUnion(arrivals)
        }
        return rows.enumerated().filter { !hidden.contains($0.offset) }.map(\.element)
    }

    private static func sameMint(_ url: String?, _ other: String) -> Bool {
        url.map(MintURLIdentity.normalized) == MintURLIdentity.normalized(other)
    }
}
