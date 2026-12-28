import Foundation

/// What a payment costs on top of its amount, as far as the wallet knows. A
/// fee known to be zero is nil: nothing is said about it
/// (`docs/product/copy-guidance.md`, Zero-fee wording).
enum DetailFee: Equatable {
    /// Still being worked out. Said out loud, so an unknown fee never reads
    /// as no fee.
    case checking
    /// What it costs, formatted with its unit. `isNetwork` when the money
    /// travels over Lightning or Bitcoin; a mint's own charge is just a fee.
    case amount(String, isNetwork: Bool)
    /// At most this much: the mint gives back what the network doesn't take.
    case upTo(String)
    /// There will be a network fee, known only once the money has moved.
    case toFollow
    case unavailable

    /// The fee inside a sentence: "₿2 network fee".
    var words: String {
        switch self {
        case .checking: "checking the fee…"
        case .amount(let fee, isNetwork: true): "\(fee) network fee"
        case .amount(let fee, isNetwork: false): "\(fee) fee"
        case .upTo(let fee): "up to \(fee) network fee"
        case .toFollow: "plus a network fee"
        case .unavailable: "fee unavailable"
        }
    }
}

/// The short sentences payment screens say their facts in (DESIGN.md, The
/// Said-in-Words Rule). They live in one place so a review, the status screen
/// and the receipt word a fact the same way. Android: `DetailWords`.
enum DetailWords {

    // MARK: Who, from where, at what cost

    /// Who got the money and which mint it came from, a line each, with the
    /// fee on the last one: "To Mia", then "From Demo mint, ₿2 network fee".
    /// Give `amount` when the screen doesn't already show it large; it then
    /// leads the first line: "₿2,100 to Mia".
    static func parties(
        amount: String? = nil,
        to: String? = nil,
        from: String? = nil,
        fee: DetailFee? = nil
    ) -> [String] {
        var lines: [String] = []
        if let to {
            lines.append(amount.map { "\($0) to \(to)" } ?? "To \(to)")
        }
        if let from {
            if let amount, lines.isEmpty {
                lines.append("\(amount) from \(from)")
            } else {
                lines.append("From \(from)")
            }
        }
        if lines.isEmpty, let amount { lines.append(amount) }
        guard let fee else { return lines }
        if let last = lines.popLast() {
            lines.append("\(last), \(fee.words)")
        } else {
            lines.append(sentence(fee.words))
        }
        return lines
    }

    /// What pressing the button will cost: "₿2 network fee, ₿2,102 in total".
    /// Nil when it costs nothing more than the amount above. A total that
    /// leaves out the mint's own fees says so, on a line of its own.
    static func cost(_ fee: DetailFee?, total: String? = nil, plusMintFees: Bool = false) -> String? {
        guard let fee else { return nil }
        guard let total else { return sentence(fee.words) }
        switch fee {
        case .amount, .upTo:
            return plusMintFees
                ? "\(sentence(fee.words))\n\(total) in total, plus mint fees"
                : "\(sentence(fee.words)), \(total) in total"
        case .checking, .toFollow, .unavailable:
            return sentence(fee.words)
        }
    }

    /// Why less arrives than was sent, above the button that takes it in:
    /// "₿5,001 minus a ₿1 fee".
    static func deducted(_ fee: String, from gross: String) -> String {
        "\(gross) minus a \(fee) fee"
    }

    // MARK: Paying a Cashu Request

    /// What a request's review says about the mint that pays it, when naming
    /// that mint isn't enough.
    struct RequestMint: Equatable {
        let text: String
        /// Nothing can be paid as it stands; the words take caution's ink.
        var isCaution = false
    }

    /// Nil when a held mint can pay. `target` is the mint to add or top up,
    /// by the name the pay button uses; `hasMint` whether a mint in the wallet
    /// is one the request accepts; `isMintChosen` whether one of several was
    /// picked to add.
    static func requestMint(
        route: CashuRequestRouteExplanation?,
        target: String?,
        hasMint: Bool,
        acceptedHosts: [String],
        isMintChosen: Bool
    ) -> RequestMint? {
        if case .addRequestedMint = route, acceptedHosts.count > 1, !isMintChosen {
            return RequestMint(text: "This request accepts \(acceptedHosts.count) mints. Choose one to add.")
        }
        if let route { return RequestMint(text: self.route(route, target: target)) }
        guard !hasMint else { return nil }
        switch acceptedHosts.count {
        case 0: return RequestMint(text: "Add a mint to pay.", isCaution: true)
        case 1: return RequestMint(text: "\(acceptedHosts[0]) isn't in your wallet.", isCaution: true)
        default: return RequestMint(text: "You hold none of the mints this request accepts.", isCaution: true)
        }
    }

    /// What paying does first, on the review.
    static func route(_ route: CashuRequestRouteExplanation, target: String? = nil) -> String {
        switch route {
        case .lightningFallback:
            "Paid over Lightning"
        case .addRequestedMint(let host):
            "\(target ?? host ?? "The mint") is added to your wallet and topped up first."
        case .topUpTargetMint(let host):
            "\(target ?? host ?? "The mint") holds too little, so it's topped up first."
        }
    }

    /// The same on the status screen, after the line that names the mint.
    static func routeTaken(_ route: CashuRequestRouteExplanation) -> String {
        switch route {
        case .lightningFallback: "Paid over Lightning"
        case .addRequestedMint: "Added to your wallet first"
        case .topUpTargetMint: "Topped up first"
        }
    }

    // MARK: A mint

    /// Whether a mint answers, then how money gets in and out of it:
    /// "Online. Pays and receives over Lightning."
    static func mint(_ connection: String, receives: [PaymentMethodKind], pays: [PaymentMethodKind]) -> String {
        let receives = rails(receives), pays = rails(pays)
        var sentences = [connection]
        if let receives, receives == pays {
            sentences.append("Pays and receives over \(receives).")
        } else {
            if let receives { sentences.append("Receives over \(receives).") }
            if let pays { sentences.append("Pays over \(pays).") }
        }
        return sentences.joined(separator: " ")
    }

    /// Both kinds of Lightning request are Lightning to the person paying.
    private static func rails(_ methods: [PaymentMethodKind]) -> String? {
        var names: [String] = []
        if methods.contains(where: { $0 != .onchain }) { names.append("Lightning") }
        if methods.contains(.onchain) { names.append("Bitcoin") }
        return names.isEmpty ? nil : names.joined(separator: " and ")
    }

    // MARK: What somebody wrote

    /// A person's or a mint's own words, set apart from what the wallet says.
    static func quoted(_ text: String) -> String { "“\(text)”" }

    // MARK: What happened, and when

    /// A receipt's first line. Its date is when the payment was made, so a
    /// state reached later follows the date instead of claiming it: ecash
    /// sent on Friday and claimed on Sunday reads "Sent Dec 25 at 6:04 PM,
    /// claimed".
    static func receipt(_ transaction: WalletTransaction, on date: String) -> String {
        switch transaction.status {
        case .pending:
            // A deposit that has been seen says its stage under its amount.
            if transaction.isPendingOnchainDeposit, transaction.onchainDeposit?.isSeen == true {
                return date
            }
            return "\(pendingState(transaction)) since \(date)"
        case .completed:
            if transaction.transfer != nil { return "Completed \(date)" }
            switch (transaction.kind, transaction.type) {
            case (.ecash, .outgoing): return "Sent \(date), claimed"
            case (.ecash, .incoming): return "Claimed \(date)"
            case (.lightning, _): return "Paid \(date)"
            case (.onchain, .outgoing): return "Sent \(date), confirmed"
            case (.onchain, .incoming): return "Confirmed \(date)"
            }
        case .failed:
            return transaction.isReclaimedEcash ? "Sent \(date), reclaimed" : "Failed \(date)"
        case .expired:
            return "Created \(date), expired"
        }
    }

    /// A transfer says which leg is outstanding and an address what it waits
    /// for, in the words of their History row.
    private static func pendingState(_ transaction: WalletTransaction) -> String {
        let namesStage = transaction.transfer != nil
            || (transaction.kind == .onchain && transaction.type == .incoming)
        return (namesStage ? transaction.statusNote : nil) ?? "Pending"
    }

    /// The day and time, with the year only when it isn't this one. Details
    /// has the full date.
    static func date(_ date: Date, now: Date = Date()) -> String {
        Calendar.current.isDate(date, equalTo: now, toGranularity: .year)
            ? date.formatted(.dateTime.month(.abbreviated).day().hour().minute())
            : date.formatted(date: .abbreviated, time: .shortened)
    }

    // MARK: Out loud

    /// The words as VoiceOver should say them. It reads a bare ₿ as nothing
    /// useful, so "₿2 network fee" is spoken "2 sats network fee".
    static func spoken(_ text: String) -> String {
        text.replacing(#/₿(\d+(?:[^\p{L}\d]\d+)*)/#) { "\($0.1) \($0.1 == "1" ? "sat" : "sats")" }
            .replacing("\n", with: ", ")
    }

    private static func sentence(_ words: String) -> String {
        words.prefix(1).uppercased() + words.dropFirst()
    }
}

// MARK: - What the wallet knows, as a fee to say

extension MeltPaymentSummary {
    /// The fee in words, nil once it is known that there was none. A quote's
    /// reserve and a payment the mint is still settling are bounds, and a
    /// bound of zero is still said.
    func detailFee(format: (UInt64) -> String) -> DetailFee? {
        guard let fee else { return .unavailable }
        if isUpperBound { return .upTo(format(fee)) }
        return isFree ? nil : .amount(format(fee), isNetwork: true)
    }

    /// The review's line above Pay. A quote's total leaves out what the mint
    /// charges for the ecash it takes in, and says so.
    func cost(format: (UInt64) -> String) -> String? {
        DetailWords.cost(detailFee(format: format), total: total.map(format), plusMintFees: excludesMintFees)
    }
}

extension CashuRequestFundingFee {
    /// The fee of the transfer that funded the mint, worded as a melt's.
    func detailFee(format: (UInt64) -> String) -> DetailFee? {
        switch self {
        case .awaiting:
            return .checking
        case .finished(let result):
            guard let result, let fee = result.feePaid else { return .unavailable }
            if result.settlement == .pending { return .upTo(format(fee)) }
            return fee == 0 ? nil : .amount(format(fee), isNetwork: true)
        }
    }
}
