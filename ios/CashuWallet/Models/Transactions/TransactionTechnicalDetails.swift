import Foundation
import Cdk

/// The identifiers behind one transaction — what a developer needs to trace a
/// payment through CDK and the mint (quote ID, request, proof, saga). Built
/// from the row plus local quote snapshots only, so opening it never touches
/// the network. It never carries a quote's NUT-20 secret key or a spendable
/// token, so Copy all is safe to paste into a bug report.
/// Android `TransactionTechnicalDetails` parity: same sections, labels and order.
struct TransactionTechnicalDetails: Equatable {
    struct Row: Equatable, Identifiable {
        let label: String
        /// Display form; opaque references use the decoder's 8…6 short form.
        let value: String
        /// Untruncated value for tap-to-copy and Copy all.
        let fullValue: String
        let isCopyable: Bool

        var id: String { label }
    }

    struct Section: Equatable, Identifiable {
        let title: String
        let rows: [Row]

        var id: String { title }
    }

    /// Display fields of a stored CDK mint quote. Deliberately has no
    /// `secretKey`: the NUT-20 signing key never leaves the database.
    struct MintQuoteSnapshot: Equatable {
        let request: String
        let state: String
        let paymentMethod: PaymentMethodKind?
        let amountPaid: UInt64
        let amountIssued: UInt64
        let expiry: UInt64
        let updatedAt: UInt64
    }

    struct MeltQuoteSnapshot: Equatable {
        let request: String
        let state: String
        let paymentMethod: PaymentMethodKind?
        let amount: UInt64
        let feeReserve: UInt64
        let expiry: UInt64
        let paymentProof: String?
    }

    /// Cache only local quote data; transaction rows are rebuilt from live inputs.
    struct QuoteSnapshot: Equatable {
        var mint: MintQuoteSnapshot? = nil
        var melt: MeltQuoteSnapshot? = nil

        func details(for transaction: WalletTransaction, useBitcoinSymbol: Bool) -> TransactionTechnicalDetails {
            TransactionTechnicalDetails(transaction: transaction, mintQuote: mint, meltQuote: melt, useBitcoinSymbol: useBitcoinSymbol)
        }
    }

    let sections: [Section]
    let explorerURL: URL?

    /// Plain-text dump for bug reports: each section title, then its
    /// `Label: value` lines, with untruncated values.
    var copyAllText: String {
        sections
            .map { section in
                ([section.title] + section.rows.map { "\($0.label): \($0.fullValue)" })
                    .joined(separator: "\n")
            }
            .joined(separator: "\n\n")
    }

    /// `useBitcoinSymbol` is the user's ₿ or sat setting, so sat amounts read
    /// here as they do on the receipt and History row the sheet opens from.
    init(
        transaction: WalletTransaction,
        mintQuote: MintQuoteSnapshot? = nil,
        meltQuote: MeltQuoteSnapshot? = nil,
        useBitcoinSymbol: Bool = false
    ) {
        let unit = transaction.unit
        var sections = [Section(title: "Transaction", rows: Self.transactionRows(
            transaction,
            quoteMethod: mintQuote?.paymentMethod ?? meltQuote?.paymentMethod,
            useBitcoinSymbol: useBitcoinSymbol
        ))]

        if let quoteId = transaction.quoteId {
            var rows = [
                Self.reference("Quote ID", quoteId),
                Self.plain("Type", transaction.type == .incoming ? "Mint quote" : "Melt quote"),
            ]
            if let request = (mintQuote?.request ?? meltQuote?.request ?? transaction.invoice)
                .flatMap({ $0.isEmpty ? nil : $0 }) {
                rows.append(Self.reference(Self.requestLabel(transaction.kind), request))
            }
            if let mintQuote {
                rows += Self.mintQuoteRows(mintQuote, unit: unit, useBitcoinSymbol: useBitcoinSymbol)
            } else if let meltQuote {
                rows.append(Self.plain("State", meltQuote.state))
                rows.append(Self.plain("Quote amount", Self.nativeAmount(meltQuote.amount, unit: unit, useBitcoinSymbol: useBitcoinSymbol)))
                rows.append(Self.plain("Fee reserve", Self.nativeAmount(meltQuote.feeReserve, unit: unit, useBitcoinSymbol: useBitcoinSymbol)))
                rows.append(Self.expiryRow(meltQuote.expiry))
            }
            sections.append(Section(title: "Quote", rows: rows))
        }

        let proof = transaction.preimage.flatMap { $0.isEmpty ? nil : $0 }
            ?? meltQuote?.paymentProof.flatMap { $0.isEmpty ? nil : $0 }
        switch transaction.kind {
        case .lightning:
            if let proof {
                sections.append(Section(title: "Payment", rows: [Self.reference("Payment Proof", proof)]))
            }
        case .onchain:
            if let proof {
                sections.append(Section(title: "Payment", rows: [Self.reference("Transaction ID", proof)]))
            }
        case .ecash:
            break
        }

        self.sections = sections
        if transaction.kind == .onchain {
            if let proof, !proof.isEmpty {
                explorerURL = OnchainExplorer.transactionWebURL(
                    for: proof, address: transaction.invoice, mintURL: transaction.mintUrl
                )
            } else {
                explorerURL = transaction.invoice.flatMap {
                    OnchainExplorer.addressWebURL(for: $0, mintURL: transaction.mintUrl)
                }
            }
        } else {
            explorerURL = nil
        }
    }

    /// Receive artifacts have their own identity and lifecycle, not a synthetic
    /// completed transaction. Linked payments remain separate CDK transactions.
    init(request: CashuRequest, mintQuote: MintQuoteSnapshot? = nil, useBitcoinSymbol: Bool = false) {
        let method: String
        switch request.rail {
        case .ecash: method = "Ecash"
        case .bolt11: method = "Lightning (BOLT11)"
        case .bolt12: method = "Lightning (BOLT12)"
        case .onchain: method = "On-chain"
        }
        var rows = [
            Self.reference("ID", request.id), Self.plain("Method", method),
            Self.dateRow("Created", request.createdAt),
            Self.plain("Amount", request.amount.map { Self.nativeAmount($0, unit: request.unit, useBitcoinSymbol: useBitcoinSymbol) } ?? "Any"),
            Self.plain("Total received", Self.nativeAmount(request.totalReceived, unit: request.unit, useBitcoinSymbol: useBitcoinSymbol)),
        ]
        for (index, mint) in request.mints.enumerated() {
            rows.append(Row(label: request.mints.count == 1 ? "Mint" : "Mint \(index + 1)", value: mint, fullValue: mint, isCopyable: true))
        }
        let requestLabel = request.rail == .onchain ? "Address" : "Request"
        if request.quoteId == nil { rows.append(Self.reference(requestLabel, request.encoded)) }
        var sections = [Section(title: "Request", rows: rows)]
        if let quoteID = request.quoteId {
            var quoteRows = [Self.reference("Quote ID", quoteID), Self.plain("Type", "Mint quote"),
                             Self.reference(requestLabel, mintQuote?.request ?? request.encoded)]
            if let mintQuote { quoteRows += Self.mintQuoteRows(mintQuote, unit: request.unit, useBitcoinSymbol: useBitcoinSymbol) }
            sections.append(Section(title: "Quote", rows: quoteRows))
        }
        for (index, payment) in request.receivedPayments.enumerated() {
            sections.append(Section(title: "Payment \(index + 1)", rows: [
                Self.reference("Transaction ID", payment.transactionId),
                Self.plain("Amount", Self.nativeAmount(payment.amount, unit: request.unit, useBitcoinSymbol: useBitcoinSymbol)),
                Self.dateRow("Date", payment.receivedAt),
            ]))
        }
        self.sections = sections
        explorerURL = nil
    }

    private static func mintQuoteRows(_ quote: MintQuoteSnapshot, unit: String, useBitcoinSymbol: Bool) -> [Row] {
        var rows = [plain("State", quote.state),
                    plain("Amount paid", nativeAmount(quote.amountPaid, unit: unit, useBitcoinSymbol: useBitcoinSymbol)),
                    plain("Amount issued", nativeAmount(quote.amountIssued, unit: unit, useBitcoinSymbol: useBitcoinSymbol)),
                    expiryRow(quote.expiry)]
        if quote.updatedAt > 0 { rows.append(dateRow("Last updated", Date(timeIntervalSince1970: TimeInterval(quote.updatedAt)))) }
        return rows
    }

    /// The tap-to-copy toast for a row (Copy all reads "Copied details").
    static func copyConfirmation(for label: String) -> String {
        switch label {
        case "ID": return "Copied ID"
        case "Address": return "Copied Bitcoin address"
        case "Hash": return "Copied description hash"
        case "Mint": return "Copied mint URL"
        case "Payment Proof": return "Copied payment proof"
        default: return "Copied \(label.prefix(1).lowercased())\(label.dropFirst())"
        }
    }

    // MARK: - Rows

    private static func transactionRows(
        _ transaction: WalletTransaction,
        quoteMethod: PaymentMethodKind?,
        useBitcoinSymbol: Bool
    ) -> [Row] {
        var rows: [Row] = []
        // App-synthesized rows (a quote awaiting payment, a held token) have no
        // CDK transaction yet; their id is the quote/token id shown elsewhere.
        if !transaction.isPendingReceiveToken, transaction.id != transaction.quoteId {
            rows.append(reference("ID", transaction.id))
        }
        rows.append(plain("Method", methodLabel(transaction, quoteMethod: quoteMethod)))
        rows.append(plain("Direction", transaction.type == .incoming ? "Incoming" : "Outgoing"))
        rows.append(plain("Status", transaction.isReclaimedEcash ? "Reclaimed" : transaction.status.displayText))
        if transaction.status == .pending, let note = transaction.statusNote, !note.isEmpty {
            rows.append(plain("Status detail", note))
        }
        rows.append(dateRow("Date", transaction.date))
        rows.append(plain("Amount", nativeAmount(transaction.amount, unit: transaction.unit, useBitcoinSymbol: useBitcoinSymbol)))
        rows.append(plain("Fee", nativeAmount(transaction.fee, unit: transaction.unit, useBitcoinSymbol: useBitcoinSymbol)))
        if let mintUrl = transaction.mintUrl, !mintUrl.isEmpty {
            // A URL stays legible; the row wraps instead of cutting it 8…6.
            rows.append(Row(label: "Mint", value: mintUrl, fullValue: mintUrl, isCopyable: true))
        }
        // Older rows have no quote to carry what was paid. Ecash's token is
        // money, so it never shows here.
        if transaction.quoteId == nil, transaction.kind != .ecash,
           let request = transaction.invoice, !request.isEmpty {
            rows.append(reference(requestLabel(transaction.kind), request))
        }
        if let hash = transaction.descriptionHash {
            rows.append(reference("Hash", hash))
        }
        if let sagaId = transaction.sagaId, !sagaId.isEmpty {
            rows.append(reference("Saga ID", sagaId))
        }
        return rows
    }

    /// What was paid: an address reads as one, anything else is a request.
    private static func requestLabel(_ kind: WalletTransaction.TransactionKind) -> String {
        kind == .onchain ? "Address" : "Request"
    }

    static func methodLabel(_ transaction: WalletTransaction, quoteMethod: PaymentMethodKind? = nil) -> String {
        switch transaction.kind {
        case .ecash:
            return "Ecash"
        case .onchain:
            return "On-chain"
        case .lightning:
            let request = transaction.invoice?.lowercased() ?? ""
            let inferred: PaymentMethodKind? = request.hasPrefix("lno") ? .bolt12
                : request.hasPrefix("ln") ? .bolt11
                : nil
            switch transaction.paymentMethod ?? quoteMethod ?? inferred {
            case .bolt11: return "Lightning (BOLT11)"
            case .bolt12: return "Lightning (BOLT12)"
            case .onchain, nil: return "Lightning"
            }
        }
    }

    private static func plain(_ label: String, _ value: String) -> Row {
        Row(label: label, value: value, fullValue: value, isCopyable: false)
    }

    private static func reference(_ label: String, _ value: String) -> Row {
        Row(
            label: label,
            value: PaymentRequestDecoder.middleTruncated(value),
            fullValue: value,
            isCopyable: true
        )
    }

    /// Localized with seconds on screen; ISO 8601 UTC in Copy all, so a pasted
    /// report lines up with mint and CDK logs regardless of the reader's locale.
    private static func dateRow(_ label: String, _ date: Date) -> Row {
        Row(
            label: label,
            value: date.formatted(date: .abbreviated, time: .standard),
            fullValue: ISO8601DateFormatter().string(from: date),
            isCopyable: false
        )
    }

    /// 0 is CDK's "no expiry"; the app stores reusable BOLT12 offers with a
    /// far-future sentinel (9999-12-31) for the same meaning.
    private static func expiryRow(_ expiry: UInt64) -> Row {
        guard expiry > 0, expiry < 253_402_300_799 else { return plain("Expiry", "Never") }
        return dateRow("Expiry", Date(timeIntervalSince1970: TimeInterval(expiry)))
    }

    private static func nativeAmount(_ amount: UInt64, unit: String, useBitcoinSymbol: Bool) -> String {
        // Grouped, and with the ₿ or sat the user chose, like every other sat
        // amount in the app, so a deposit reads the same here as on its History row.
        if CurrencyRegistry.isSatoshiUnit(unit) { return AmountFormatter.sats(amount, useBitcoinSymbol: useBitcoinSymbol) }
        return CurrencyAmount(
            value: amount,
            currency: CurrencyRegistry.currency(forMintUnit: unit)
        ).formatted()
    }
}

extension TransactionTechnicalDetails.MintQuoteSnapshot {
    /// Copies display fields only — `quote.secretKey` is intentionally dropped.
    init(_ quote: MintQuote) {
        self.init(
            request: quote.request,
            state: Self.stateLabel(quote),
            paymentMethod: PaymentMethodKind.from(quote.paymentMethod),
            amountPaid: quote.amountPaid.value,
            amountIssued: quote.amountIssued.value,
            expiry: quote.expiry,
            updatedAt: quote.updatedAt
        )
    }

    private static func stateLabel(_ quote: MintQuote) -> String {
        if quote.amountPaid.value > 0, quote.amountIssued.value >= quote.amountPaid.value { return "Issued" }
        if quote.amountPaid.value > quote.amountIssued.value { return "Paid" }
        if PaymentMethodKind.from(quote.paymentMethod) != .bolt11 { return "Pending" }
        return quote.state.technicalLabel
    }
}

extension TransactionTechnicalDetails.MeltQuoteSnapshot {
    init(_ quote: MeltQuote) {
        self.init(
            request: quote.request,
            state: quote.state.technicalLabel,
            paymentMethod: PaymentMethodKind.from(quote.paymentMethod),
            amount: quote.amount.value,
            feeReserve: quote.feeReserve.value,
            expiry: quote.expiry,
            paymentProof: quote.paymentProof
        )
    }
}

private extension QuoteState {
    var technicalLabel: String {
        switch self {
        case .unpaid: return "Unpaid"
        case .paid: return "Paid"
        case .pending: return "Pending"
        case .issued: return "Issued"
        }
    }
}
