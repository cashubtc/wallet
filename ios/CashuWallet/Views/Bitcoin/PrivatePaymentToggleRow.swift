import SwiftUI

/// The single payment choice: Private on runs the payment through a mint as
/// ecash, off runs it on-chain from this wallet. Shown only when both rails
/// can handle the payment; it starts at the direction's remembered
/// preference, and a flip changes only the payment on screen.
/// Disabled (shown, not hidden) when the other side can't pay this amount,
/// with the reason as its supporting text.
/// See docs/product/onchain-wallet.md §1, §7 and DESIGN.md → Private switch.
struct PrivatePaymentToggleRow: View {
    enum Context {
        case send
        case receive
    }

    let context: Context
    @Binding var isPrivate: Bool
    /// Why the switch can't go the other way; non-nil disables it.
    var disabledReason: String? = nil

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
                    // Two lines held whatever it says, so a flip or a
                    // disabled reason never changes the row's height (§8).
                    ZStack(alignment: .topLeading) {
                        // Holds two caption lines however short the text.
                        Text(verbatim: "M\nM").font(.caption).hidden().accessibilityHidden(true)
                        Text(disabledReason ?? Self.supportingText(context: context, isPrivate: isPrivate))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                            .contentTransition(.opacity)
                    }
                }
            } icon: {
                Image(systemName: isPrivate ? "shield.lefthalf.filled" : "shield")
                    .foregroundStyle(.secondary)
                    .contentTransition(.symbolEffect(.replace))
                    .accessibilityHidden(true)
            }
        }
        .disabled(disabledReason != nil)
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
        PrivatePaymentToggleRow(
            context: .send,
            isPrivate: .constant(true),
            disabledReason: "Not enough on-chain balance. ₿4,000 available"
        )
    }
}
#endif
