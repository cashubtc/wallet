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
            amt > 0 ? NearbyPresentation.formatAmount(amt, unit: state.paidUnit, useBitcoinSymbol: useBitcoinSymbol) : nil
        }
        let mintName = state.paidMintUrl.map { MintInfo.displayName(for: $0, in: mints) }
        let facts = state.phase == .success
            ? PaymentStatusView.Facts(amount: amountLabel, to: receiver?.displayName, from: mintName)
            : .none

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
            facts: facts,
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
