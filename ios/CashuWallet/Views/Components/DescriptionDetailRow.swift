import SwiftUI

/// Prose belongs to the inspector, with a native reader for longer descriptions.
/// A short one ("Coffee") sits beside its label like any other row; one that
/// doesn't fit on that line goes under the label, with Read more when cut.
struct DescriptionDetailRow: View {
    let description: String
    @Environment(\.compactPaymentDetails) private var compactPaymentDetails
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var fullHeight: CGFloat = 0
    @State private var previewHeight: CGFloat = 0
    @State private var showFullDescription = false
    @Environment(\.isActivityPage) private var isActivityPage

    private var previewLines: Int {
        compactPaymentDetails || verticalSizeClass == .compact || dynamicTypeSize.isAccessibilitySize ? 1 : 3
    }

    var body: some View {
        content
            .paymentDetailRow()
            .activityNestedSurface(isPresented: $showFullDescription, pushes: isActivityPage) {
                PaymentDescriptionView(description: description)
            }
    }

    /// Beside the label when the whole description fits there on one line,
    /// as `PaymentDetailPair` places other values; stacked at accessibility
    /// sizes and for text that breaks lines of its own.
    @ViewBuilder
    private var content: some View {
        if dynamicTypeSize.isAccessibilitySize || description.contains(where: \.isNewline) {
            stacked
        } else {
            ViewThatFits(in: .horizontal) {
                inline
                stacked
            }
        }
    }

    private var inline: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Description")
                .foregroundStyle(.secondary)
            Spacer(minLength: 16)
            Text(description)
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .textSelection(.enabled)
                .accessibilityIdentifier("payment-description-preview")
        }
    }

    private var stacked: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Description")
                    .foregroundStyle(.secondary)
                Spacer()
                if fullHeight > previewHeight + 1 {
                    Button { showFullDescription = true } label: {
                        Text("Read more")
                            .fontWeight(.medium)
                            .frame(minHeight: 44)
                    }
                    .accessibilityHint("Opens the full description")
                }
            }
            Text(description)
                .lineLimit(previewLines)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
                .textSelection(.enabled)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { previewHeight = $0 }
                .background {
                    Text(description)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                        .hidden()
                        .accessibilityHidden(true)
                }
                .accessibilityIdentifier("payment-description-preview")
        }
    }
}

private struct PaymentDescriptionView: View {
    let description: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.isActivityPage) private var isActivityPage

    var body: some View {
        if isActivityPage {
            // Pushed from a receipt page: Back is the way out.
            reader.activityPageChrome(title: "Description")
        } else {
            NavigationStack {
                reader
                    .navigationTitle("Description")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { dismiss() }
                        }
                    }
            }
        }
    }

    private var reader: some View {
        ScrollView {
            Text(description)
                .frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
                .padding()
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}
