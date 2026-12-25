import SwiftUI

/// The payer's status: Send's processing, sent, and failed screens via the
/// shared `PaymentStatusView`.
struct NearbyStatusView: View {
    let state: BitchatSendState
    let mints: [MintInfo]
    let useBitcoinSymbol: Bool
    let onDone: () -> Void
    let onRetry: () -> Void

    var body: some View {
        let receiver = state.confirmedOffer ?? state.selectedRequest
        let amountLabel: String? = state.paidAmount.flatMap { amt in
            amt > 0
                ? AmountFormatter.mintUnitText(UInt64(amt), unit: state.paidUnit, useBitcoinSymbol: useBitcoinSymbol)
                : nil
        }
        let mintName = state.paidMintUrl.map { MintInfo.displayName(for: $0, in: mints) }

        var rows: [PaymentStatusView.DetailRow] = []
        if state.phase == .success {
            if let amountLabel {
                rows.append(.init(label: NearbyCopy.amount, isAmount: true, value: amountLabel))
            }
            if let receiver {
                rows.append(.init(label: NearbyCopy.to, value: receiver.displayName))
            }
            if let mintName {
                rows.append(.init(label: NearbyCopy.mint, value: mintName))
            }
        }

        let phase: PaymentStatusView.Phase = {
            switch state.phase {
            case .success:
                return .success
            case .failure:
                return .failure(
                    message: NearbyPresentation.statusDetail(for: state) ?? NearbyCopy.paymentFailedFallback,
                    isCaution: NearbyPresentation.failureIsCaution(state),
                    isTerminal: NearbyPresentation.isTerminalFailure(state)
                )
            default:
                return .processing
            }
        }()

        return PaymentStatusView(
            details: rows,
            phase: phase,
            processingTitle: NearbyCopy.processing,
            successTitle: NearbyCopy.paymentSent,
            failureTitle: NearbyPresentation.statusTitle(for: state),
            settlementPending: NearbyPresentation.settlementPending(for: state),
            settlementMessage: NearbyPresentation.settlementPending(for: state) ? NearbyCopy.notConfirmed : nil,
            fundsReturned: state.fundsReclaimed || NearbyPresentation.failureIsCaution(state),
            onDone: onDone,
            onRetry: onRetry
        )
        .accessibilityIdentifier("bitchatStatus")
    }
}
