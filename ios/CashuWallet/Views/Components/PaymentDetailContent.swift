import SwiftUI

extension EnvironmentValues {
    @Entry var compactPaymentDetails = false
}

enum PaymentDetailMetrics {
    static let maxWidth: CGFloat = 320
    static let horizontalPadding: CGFloat = 16
    static let verticalPadding: CGFloat = 8
    static let minimumTouchHeight: CGFloat = 44
}

enum PaymentDetailLayout {
    case flow
    // Compact History sheets use their full width and roomier receipt rows.
    case history
}

extension View {
    /// Shared receipt typography and spacing; interactive rows keep native touch targets.
    func paymentDetailRow(layout: PaymentDetailLayout = .flow, isInteractive: Bool = false) -> some View {
        self
            .font(.footnote)
            .padding(.horizontal, layout == .history ? 4 : PaymentDetailMetrics.horizontalPadding)
            .padding(.vertical, layout == .history ? 12 : PaymentDetailMetrics.verticalPadding)
            .frame(minHeight: isInteractive || layout == .history ? PaymentDetailMetrics.minimumTouchHeight : nil)
            .frame(maxWidth: layout == .history ? .infinity : PaymentDetailMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }
}

/// Preserve the compact two-column receipt at ordinary sizes; never truncate
/// payment facts to keep that shape when text or the value needs more space.
struct PaymentDetailPair<Value: View>: View {
    let label: String
    @ViewBuilder var value: () -> Value
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if dynamicTypeSize.isAccessibilitySize {
            stacked
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline) {
                    Text(label).foregroundStyle(.secondary)
                    Spacer(minLength: 16)
                    HStack(alignment: .firstTextBaseline) { value() }
                        .multilineTextAlignment(.trailing)
                        .fixedSize(horizontal: true, vertical: false)
                }
                stacked
            }
        }
    }

    private var stacked: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).foregroundStyle(.secondary)
            HStack(alignment: .firstTextBaseline) { value() }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// One plain label and value on a confirm screen: a fee, a total, a memo.
struct PaymentDetailTextRow: View {
    let label: String
    let value: String
    /// The value is being worked out again. The last one keeps its width,
    /// unseen, under the status screen's mini spinner, so the row holds still
    /// and the new value replaces it in place.
    var isPending = false

    var body: some View {
        PaymentDetailPair(label: label) {
            Text(value)
                .fontWeight(.regular)
                .truncationMode(.tail)
                .opacity(isPending ? 0 : 1)
                .accessibilityHidden(isPending)
                .overlay(alignment: .trailing) {
                    if isPending {
                        ProgressView().controlSize(.mini)
                    }
                }
        }
        .paymentDetailRow()
        .accessibilityElement(children: .combine)
    }
}

/// Request metadata shared by Lightning, on-chain and Cashu requests.
struct PaymentMetadataRow: View {
    let label: String
    let value: String
    var layout: PaymentDetailLayout = .flow
    var symbol = "pencil"
    var hint: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        if let action {
            Button(action: action) { row }
                .buttonStyle(.plain)
                .accessibilityLabel(label)
                .accessibilityValue(value)
                .accessibilityHint(hint ?? "Edits the \(label.lowercased())")
        } else {
            row
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(label)
                .accessibilityValue(value)
        }
    }

    private var row: some View {
        PaymentDetailPair(label: label) {
            Text(value).fontWeight(.regular).truncationMode(.middle)
                .textSelection(.enabled)
            if action != nil {
                Image(systemName: symbol)
                    .font(.footnote).foregroundStyle(.tertiary).padding(.leading, 4)
            }
        }
        .paymentDetailRow(layout: layout, isInteractive: action != nil)
        .contentShape(Rectangle())
    }
}

struct PaymentDetailsButton: View {
    var layout: PaymentDetailLayout = .flow
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                Text("Details").foregroundStyle(.secondary)
                Spacer(minLength: 16)
                Image(systemName: "chevron.right").foregroundStyle(.tertiary)
            }
            .paymentDetailRow(layout: layout, isInteractive: true)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Shows quote, request and proof identifiers")
        .accessibilityIdentifier("cashu.history.details")
    }
}

struct PaymentExplorerLink: View {
    let label: String
    let url: URL
    var layout: PaymentDetailLayout = .flow

    var body: some View {
        Link(destination: url) {
            HStack {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 16)
                Image(systemName: "arrow.up.right")
                    .font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .paymentDetailRow(layout: layout, isInteractive: true)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
        .accessibilityHint("Opens the block explorer in your browser")
    }
}

/// Fits the QR around the receipt's actual text, keeping related details together.
/// Scrolling remains available when accessibility text needs more than one screen.
struct PaymentDetailContent<Hero: View, Details: View>: View {
    /// Content-fit sheets measure the natural QR and rows instead of filling the viewport.
    var fitsContent = false
    @ViewBuilder let hero: (CGFloat) -> Hero
    @ViewBuilder let details: () -> Details
    @State private var detailsHeight: CGFloat = 0
    var body: some View {
        if fitsContent {
            VStack(spacing: 16) {
                ViewThatFits(in: .horizontal) {
                    hero(280)
                    hero(240)
                    hero(200)
                }
                details()
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        } else {
            adaptiveContent
        }
    }

    private var adaptiveContent: some View {
        GeometryReader { geometry in
            let qrSize = max(120, min(280, geometry.size.width - 64,
                                      geometry.size.height - detailsHeight - 64))
            ScrollView {
                VStack(spacing: 16) {
                    hero(qrSize)
                    details()
                        .environment(\.compactPaymentDetails, geometry.size.height < 600)
                        .fixedSize(horizontal: false, vertical: true)
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                            detailsHeight = height
                        }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
    }
}

/// The full quote ID is the interoperable counter reference; its suffix is a visual aid.
struct QuoteReferenceDetails: View {
    let quoteID: String
    var request: String = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button {
                UIPasteboard.general.string = quoteID
                ConfirmationToast.show("Copied quote ID")
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Quote ID").font(.caption).foregroundStyle(.secondary)
                    Text("\(Text(String(quoteID.dropLast(6))).foregroundStyle(.secondary))\(Text(String(quoteID.suffix(6))).bold())")
                        .font(.footnote.monospaced())
                        .multilineTextAlignment(.leading)
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Quote ID: \(quoteID)")
            .accessibilityHint("Copy the full quote ID")
            if !request.isEmpty && request != quoteID {
                Button {
                    UIPasteboard.general.string = request
                    ConfirmationToast.show("Copied payment request")
                } label: {
                    Text(verbatim: request).font(.body).multilineTextAlignment(.leading)
                }
                .buttonStyle(.plain)
                .accessibilityHint("Copy the payment request")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}


/// Native activity presentation shared by transactions and stored requests.
/// Each body retains its adaptive QR, status cues and pinned actions.
struct ActivityDetailSheet<Content: View>: View {
    let title: String
    var contentHeight: CGFloat = 0
    var fitsContent = false
    var onShare: (() -> Void)?
    @ViewBuilder var content: () -> Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            content()
                .navigationBarTitleDisplayMode(.inline)
                .toolbarBackground(.hidden, for: .navigationBar)
                .toolbar {
                    ToolbarItem(placement: .principal) {
                        Text(title).font(.headline)
                    }
                    if let onShare {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button(action: onShare) {
                                Image(systemName: "square.and.arrow.up")
                                    .toolbarIconTapTarget()
                            }
                            .accessibilityLabel("Share")
                        }
                    }
                }
        }
        .walletSheetSurface(fillsScreen: !fitsContent)
        .contentFitDetent(contentHeight, enabled: fitsContent, estimate: 500, navigationBar: true)
        .presentationDragIndicator(.visible)
        .accessibilityAction(.escape) { dismiss() }
    }
}
