import SwiftUI

/// The on-chain sheet's Status row: always mounted, one line, and only its
/// value changes — so a deposit's progress never moves the rows below it or
/// resizes the QR. Each change is announced once (DESIGN.md → On-chain
/// receive status).
struct OnchainDepositStatusRow: View {
    let status: OnchainDepositStatus
    let useBitcoinSymbol: Bool
    /// Offered only once retries need attention: the row gains a trailing
    /// retry glyph and becomes the button, like the Address row's copy glyph.
    var onRetry: (() -> Void)?
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private func value(for status: OnchainDepositStatus) -> (text: String, spoken: String) {
        status.sheetValue { AmountFormatter.satsParts($0, useBitcoinSymbol: useBitcoinSymbol) }
    }

    private var retry: (() -> Void)? {
        status.needsAttention ? onRetry : nil
    }

    /// Inline, so when the value wraps at accessibility sizes the glyph ends
    /// the sentence instead of sitting beside its first line.
    private var retryGlyph: Text {
        Text(Image(systemName: "arrow.clockwise")).font(.footnote).foregroundStyle(.tertiary)
    }

    var body: some View {
        let current = value(for: status)
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 16))
        let row = layout {
            Text("Status")
                .foregroundStyle(.secondary)
            if !stacked {
                Spacer(minLength: 0)
            }
            (retry == nil ? Text(current.text) : Text("\(current.text) ") + retryGlyph)
                .fontWeight(.regular)
                .lineLimit(stacked ? nil : 1)
                .truncationMode(.tail)
                .contentTransition(.opacity)
                .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: current.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Always the interactive height, so becoming a button never moves a row.
        .paymentDetailRow(isInteractive: true)
        .contentShape(Rectangle())

        Group {
            if let retry {
                Button(action: retry) { row }
                    .buttonStyle(.detailRow)
                    .accessibilityHint("Tries to add the payment to your wallet again")
            } else {
                row.accessibilityElement(children: .ignore)
            }
        }
        .accessibilityLabel("Status")
        .accessibilityValue(current.spoken)
        .accessibilityIdentifier("cashu.receive.onchain-status")
        .onChange(of: status) { _, newStatus in
            AccessibilityNotification.Announcement(value(for: newStatus).spoken).post()
        }
    }
}

/// What a seen deposit is waiting on, under its amount: a spinning "Pending"
/// and, on its own line, the confirmation count against what the mint asks
/// for. Shared by the Receive sheet and the receipt (see On-chain
/// receive status in DESIGN.md). The count's line keeps its height while empty, so
/// nothing moves when it arrives.
struct OnchainDepositProgress: View {
    let status: OnchainDepositStatus
    let requiredConfirmations: Int?
    private static let spinnerSize: CGFloat = 18
    private static let spinnerGap: CGFloat = 7
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var spoken: String {
        [status.progressLine, status.confirmationLine(required: requiredConfirmations)]
            .compactMap { $0 }
            .joined(separator: ", ")
    }

    var body: some View {
        let line = status.progressLine ?? ""
        let count = status.confirmationLine(required: requiredConfirmations)
        VStack(spacing: 2) {
            Text(line)
                .contentTransition(.opacity)
                // The spinner hangs left of the word, so both lines share one
                // centre. An offset, not an alignment guide: the guide was
                // ignored and the spinner sat on the first letter.
                .overlay(alignment: .leading) {
                    if status.showsProgress {
                        ProgressView()
                            .controlSize(.small)
                            .frame(width: Self.spinnerSize, height: Self.spinnerSize)
                            .offset(x: -(Self.spinnerSize + Self.spinnerGap))
                            .transition(.opacity)
                    }
                }
            Text(count ?? " ")
                .contentTransition(.opacity)
                .opacity(count == nil ? 0 : 1)
        }
        .font(.body)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: line)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: count)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
        .onChange(of: spoken) { _, newValue in
            AccessibilityNotification.Announcement(newValue).post()
        }
    }
}
