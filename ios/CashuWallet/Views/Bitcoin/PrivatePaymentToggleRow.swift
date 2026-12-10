import SwiftUI

/// The single payment choice: Private on runs the payment through a mint as
/// ecash, off runs it on-chain from this wallet. Shown only when both rails
/// can handle the payment (`PrivacyChoice.choosable`); its position is the
/// remembered default the next payment starts with.
/// See docs/product/onchain-wallet.md §1 and DESIGN.md → Private switch.
struct PrivatePaymentToggleRow: View {
    enum Context {
        case send
        case receive
    }

    let context: Context
    @Binding var isPrivate: Bool

    static func supportingText(context: Context, isPrivate: Bool) -> String {
        switch (context, isPrivate) {
        case (.send, true): return "Paid through your mint as ecash"
        case (.send, false): return "Sent on-chain. Visible on the blockchain"
        case (.receive, true): return "Received as ecash at your mint"
        case (.receive, false): return "Your own address. Visible on the blockchain"
        }
    }

    var body: some View {
        Toggle(isOn: Binding(
            get: { isPrivate },
            set: { newValue in
                guard newValue != isPrivate else { return }
                HapticFeedback.selection()
                withAnimation(CashuMotion.reflow) { isPrivate = newValue }
            }
        )) {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Private")
                        .font(.subheadline)
                        .foregroundStyle(.primary)
                    Text(Self.supportingText(context: context, isPrivate: isPrivate))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .contentTransition(.opacity)
                }
            } icon: {
                Image(systemName: isPrivate ? "shield.lefthalf.filled" : "shield")
                    .foregroundStyle(.secondary)
                    .contentTransition(.symbolEffect(.replace))
                    .accessibilityHidden(true)
            }
        }
        .padding(.vertical, PaymentDetailMetrics.verticalPadding)
        .frame(minHeight: PaymentDetailMetrics.minimumTouchHeight)
        .paymentDetailColumn()
        // Voice Control matches the visible title.
        .accessibilityInputLabels(["Private"])
        .accessibilityIdentifier("cashu.payment.private-toggle")
    }
}

#if DEBUG
#Preview("Private row") {
    @Previewable @State var isPrivate = true
    VStack {
        PrivatePaymentToggleRow(context: .send, isPrivate: $isPrivate)
        PrivatePaymentToggleRow(context: .receive, isPrivate: $isPrivate)
    }
}
#endif
