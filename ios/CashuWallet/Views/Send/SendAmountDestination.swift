import Foundation

/// A destination that needs an amount before it can be paid. Keeping this as
/// route data lets the compact destination sheet dismiss completely before the
/// large amount sheet appears, matching the native Send Ecash handoff.
enum SendAmountDestination: Equatable {
    case melt(request: String, mode: MeltMode, decoded: PaymentRequestDecodeResult)
    /// `fromScan` changes only the chrome (Android `LockedRail.Creq` parity):
    /// a request scanned from home names itself in the title and has no "To"
    /// row, since nobody typed a recipient to show or edit.
    case cashuRequest(CashuPaymentRequestSummary, fromScan: Bool = false)

    var rawInput: String {
        switch self {
        case .melt(let request, _, _): request
        case .cashuRequest(let summary, _): summary.encoded
        }
    }

    /// A Bitcoin address or BIP21 URI. The address is what gets paid; the
    /// decoded value keeps the URI as given, so its `amount` can fill the
    /// keypad (`bip21AmountSat`).
    static func bitcoin(_ raw: String) -> SendAmountDestination {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return .melt(
            request: PaymentRequestParser.normalizeBitcoinRequest(trimmed),
            mode: .onchain,
            decoded: .onchain(trimmed)
        )
    }

    /// The BIP21 `amount` of a pasted or scanned `bitcoin:` URI, in sats. It
    /// pre-fills the amount step and stays editable.
    var bip21AmountSat: UInt64? {
        guard case .melt(_, .onchain, .onchain(let uri)) = self else { return nil }
        return OnchainBIP21.amountSat(in: uri)
    }

    /// True when the destination itself fixes the amount (an amount-carrying
    /// invoice/offer or Cashu request). The routed payment sheet then opens
    /// straight on confirm, with no amount step behind it — its leading control
    /// is a close, not a back.
    var carriesAmount: Bool {
        switch self {
        case .melt(_, _, let decoded):
            switch decoded {
            case .bolt11(let amount, _), .bolt12(let amount, _): return amount != nil
            default: return false
            }
        case .cashuRequest(let summary, _):
            return summary.amount != nil
        }
    }
}
