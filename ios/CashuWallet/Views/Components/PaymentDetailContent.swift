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
    // The status screen's rows, in the body style of its message, in the flow
    // column. A review whose rows the status screen takes over in place
    // (Transfer) uses it too.
    case status
}

extension PaymentDetailLayout {
    fileprivate var rowVerticalPadding: CGFloat {
        switch self {
        case .flow: return PaymentDetailMetrics.verticalPadding
        case .history: return 12
        // A body line and this padding make a 44pt row.
        case .status: return 11
        }
    }
}

extension View {
    /// Shared receipt typography and spacing; interactive rows keep native touch targets.
    func paymentDetailRow(layout: PaymentDetailLayout = .flow, isInteractive: Bool = false) -> some View {
        self
            .font(layout == .status ? .body : .footnote)
            .padding(.vertical, layout.rowVerticalPadding)
            .frame(minHeight: isInteractive || layout == .history ? PaymentDetailMetrics.minimumTouchHeight : nil)
            .paymentDetailColumn(layout: layout)
    }

    /// The detail rows' column: their width and centring, with the text inset
    /// so it starts where a row's label does.
    func paymentDetailColumn(layout: PaymentDetailLayout = .flow) -> some View {
        self
            .padding(.horizontal, layout == .history ? 4 : PaymentDetailMetrics.horizontalPadding)
            .frame(maxWidth: layout == .history ? .infinity : PaymentDetailMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }
}

/// The notes that follow a screen's detail rows: New mint, a failed payment, a
/// fee that changed. Each is an `InlineNotice` in the rows' column and type,
/// its text lined up with the row labels, with no glyph, under one hairline.
/// A note under a field or an amount keeps the notice's own look.
///
/// Place it right after the rows, with the same outer inset as them. With no
/// notes it draws nothing, hairline included.
///
///     DetailNotes {
///         if isNewMint { InlineNotice(message: …, title: "New mint", severity: .caution) }
///         if let error { InlineNotice(message: error, severity: .error) }
///     }
struct DetailNotes<Content: View>: View {
    var layout: PaymentDetailLayout = .flow
    @ViewBuilder var content: Content

    /// Above the hairline: with the last row's own padding, the gap a row
    /// group leaves.
    static var ruleTopGap: CGFloat { 8 }

    /// Space above the note at `index`: under the hairline, then between notes.
    static func gap(beforeNoteAt index: Int) -> CGFloat {
        index == 0 ? 10 : 12
    }

    var body: some View {
        Group(subviews: content) { notes in
            if !notes.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    Rectangle()
                        .fill(Color(.separator))
                        .frame(height: 0.5)
                        .accessibilityHidden(true)
                    ForEach(Array(notes.enumerated()), id: \.element.id) { index, note in
                        note.padding(.top, Self.gap(beforeNoteAt: index))
                    }
                }
                .paymentDetailColumn(layout: layout)
                .padding(.top, Self.ruleTopGap)
                .transition(.opacity)
            }
        }
        .environment(\.noticeFollowsDetailRows, true)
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
    var layout: PaymentDetailLayout = .flow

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
        .paymentDetailRow(layout: layout)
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


/// Native activity presentation shared by transactions and stored requests.
/// Each body retains its adaptive QR, status cues and pinned actions.
struct ActivityDetailSheet<Content: View>: View {
    let title: String
    var contentHeight: CGFloat = 0
    var openingEstimate: CGFloat? = nil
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
        .contentFitDetent(
            contentHeight, enabled: fitsContent, estimate: openingEstimate ?? 500,
            navigationBar: true, stabilizeOpening: openingEstimate != nil
        )
        .presentationDragIndicator(.visible)
        .accessibilityAction(.escape) { dismiss() }
    }
}
