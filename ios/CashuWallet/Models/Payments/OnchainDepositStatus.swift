import Foundation

/// Where an on-chain deposit address stands, from waiting through the ecash
/// landing. The receive sheet, the History row and the receipt all read it,
/// so a deposit says the same thing everywhere (DESIGN.md → On-chain receive
/// status). The mint's counters outrank the block explorer, and a sighting
/// outranks the quote's expiry: a late deposit is still a deposit.
enum OnchainDepositStatus: Equatable {
    case waiting
    case expired
    case inMempool(amount: UInt64)
    case confirming(amount: UInt64, confirmations: Int)
    case adding(amount: UInt64)
    case retrying(amount: UInt64, needsAttention: Bool)
    case received(amount: UInt64)

    static func resolve(
        amountPaid: UInt64,
        amountIssued: UInt64,
        observation: OnchainPaymentObservation?,
        retryState: MintQuoteRetryState,
        isPastExpiry: Bool
    ) -> OnchainDepositStatus {
        if amountPaid > 0, amountIssued >= amountPaid {
            return .received(amount: amountPaid)
        }
        if amountPaid > amountIssued {
            let outstanding = amountPaid - amountIssued
            switch retryState {
            case .none: return .adding(amount: outstanding)
            case .retryScheduled: return .retrying(amount: outstanding, needsAttention: false)
            case .needsAttention: return .retrying(amount: outstanding, needsAttention: true)
            }
        }
        if let observation {
            if let confirmations = observation.confirmations, confirmations > 0 {
                return .confirming(amount: observation.amount, confirmations: confirmations)
            }
            return observation.confirmed
                ? .confirming(amount: observation.amount, confirmations: 1)
                : .inMempool(amount: observation.amount)
        }
        return isPastExpiry ? .expired : .waiting
    }

    /// The receive sheet's Status value. The amount rides inside it once it is
    /// known, so nothing above or below the row appears with the deposit.
    func sheetValue(amount format: (UInt64) -> AmountParts) -> (text: String, spoken: String) {
        switch self {
        case .waiting:
            return ("Waiting for deposit", "Waiting for deposit")
        case .expired:
            return ("Expired", "Expired")
        case .inMempool(let amount):
            let parts = format(amount)
            return ("\(parts.joined), in mempool", "\(parts.spoken), in mempool")
        case .confirming(let amount, let confirmations):
            let parts = format(amount)
            let count = Self.confirmationText(confirmations)
            return ("\(parts.joined), \(count)", "\(parts.spoken), \(count)")
        case .adding(let amount):
            let parts = format(amount)
            return ("Adding \(parts.joined) to wallet…", "Adding \(parts.spoken) to wallet")
        case .retrying(let amount, false):
            let parts = format(amount)
            return ("\(parts.joined), retrying", "\(parts.spoken), retrying")
        case .retrying(let amount, true):
            // Repeated failures: say where the money is, not that we're stuck.
            // The reassurance is spoken; on screen the row's retry glyph carries it.
            let parts = format(amount)
            return ("\(parts.joined), not added yet",
                    "\(parts.spoken), not added to your wallet yet. It's safe and we'll keep trying.")
        case .received(let amount):
            let parts = format(amount)
            return ("\(parts.joined) received", "\(parts.spoken) received")
        }
    }

    /// The Home and History row note, where the time usually sits. Until the
    /// ecash is in the wallet a seen deposit is only "Pending": a block
    /// confirmation is not the mint's acceptance. nil leaves the row's own
    /// lifecycle word (Expired, Confirmed) in place.
    var historyText: String? {
        switch self {
        case .waiting: return "Waiting for deposit"
        case .inMempool, .confirming, .adding, .retrying(_, false): return "Pending"
        case .retrying(_, true): return "Couldn’t add it yet"
        case .expired, .received: return nil
        }
    }

    /// A deposit has been seen, so the sheet and the receipt show its amount
    /// instead of the address's QR.
    var isSeen: Bool {
        switch self {
        case .waiting, .expired: return false
        default: return true
        }
    }

    /// The line under the amount once a deposit is seen.
    var progressLine: String? {
        switch self {
        case .waiting, .expired: return nil
        case .inMempool, .confirming: return "Pending"
        case .adding: return "Adding to wallet…"
        case .retrying(_, false): return "Retrying"
        case .retrying(_, true): return "Couldn’t add it yet"
        case .received: return "Received"
        }
    }

    /// Spins while the wallet is waiting on something; still once the person
    /// has to act.
    var showsProgress: Bool {
        switch self {
        case .inMempool, .confirming, .adding, .retrying(_, false): return true
        default: return false
        }
    }

    /// The count under the progress line, measured against what the mint
    /// asks for when the mint publishes it (NUT-04 on-chain `confirmations`).
    /// The explorer's count alone never says when the ecash will arrive.
    func confirmationLine(required: Int?) -> String? {
        let required = required.flatMap { $0 > 0 ? $0 : nil }
        switch self {
        case .inMempool:
            return required.map { Self.confirmationText(0, of: $0) }
        case .confirming(_, let confirmations):
            return required.map { Self.confirmationText(min(confirmations, $0), of: $0) }
                ?? Self.confirmationText(confirmations)
        default:
            return nil
        }
    }

    var depositAmount: UInt64? {
        switch self {
        case .waiting, .expired: return nil
        case .inMempool(let amount), .confirming(let amount, _), .adding(let amount),
             .retrying(let amount, _), .received(let amount):
            return amount
        }
    }

    var needsAttention: Bool {
        if case .retrying(_, true) = self { return true }
        return false
    }

    private static func confirmationText(_ confirmations: Int) -> String {
        confirmations == 1 ? "1 confirmation" : "\(confirmations) confirmations"
    }

    private static func confirmationText(_ confirmations: Int, of required: Int) -> String {
        "\(confirmations) of \(required) \(required == 1 ? "confirmation" : "confirmations")"
    }
}
