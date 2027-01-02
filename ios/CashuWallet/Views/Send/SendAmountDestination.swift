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
