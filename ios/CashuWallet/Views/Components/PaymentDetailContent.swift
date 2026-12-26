import SwiftUI

extension EnvironmentValues {
    @Entry var compactPaymentDetails = false
}

// MARK: - Details pages

enum DetailRowMetrics {
    /// The widest the rows run: iPad and landscape.
    static let maxWidth: CGFloat = 560
    /// The rows' own side margin, inside the page's. A section's title takes
    /// it too, so the two line up.
    static let horizontalPadding: CGFloat = 4
    static let verticalPadding: CGFloat = 9
    static let minimumTouchHeight: CGFloat = 44
    /// Between two facts that share a line.
    static let columnGap: CGFloat = 16
}

/// The rows of a page of details: identifiers and plain facts kept for
/// support, each a small label over its value, on the bare page. Two short
/// facts share a line; one that can be copied or opened takes a line of its
/// own. Payment screens say their facts in words instead (`DetailLines`).
///
/// Each row must be its own subview here, and with no rows it draws nothing.
///
///     DetailRowGroup {
///         DetailFactRow(label: "Method", value: "Lightning (BOLT11)")
///         DetailFactRow(label: "Quote ID", value: shortID) { copy(id) }
///     }
struct DetailRowGroup<Content: View>: View {
    @ViewBuilder var content: Content
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        Group(subviews: content) { rows in
            if !rows.isEmpty {
                DetailFactsLayout(pairsShortFacts: !dynamicTypeSize.isAccessibilitySize) {
                    ForEach(rows) { row in row }
                }
                .detailRowColumn()
            }
        }
    }
}

extension View {
    /// The column a page's detail rows and their section titles sit in.
    func detailRowColumn() -> some View {
        self
            .padding(.horizontal, DetailRowMetrics.horizontalPadding)
            .frame(maxWidth: DetailRowMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }

    fileprivate func detailRowFace() -> some View {
        self
            .padding(.vertical, DetailRowMetrics.verticalPadding)
            .frame(minHeight: DetailRowMetrics.minimumTouchHeight)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A fact that always takes a line of its own.
struct DetailFactTakesLine: LayoutValueKey {
    static let defaultValue = false
}

/// Puts two neighbouring short facts on one line and gives anything longer
/// the whole width.
struct DetailFactsLayout: Layout {
    var pairsShortFacts = true
    var columnGap: CGFloat = DetailRowMetrics.columnGap

    /// Which facts share a line: neighbours that each fit in half the width.
    static func lines(isShort: [Bool]) -> [[Int]] {
        var lines: [[Int]] = []
        var index = 0
        while index < isShort.count {
            if index + 1 < isShort.count, isShort[index], isShort[index + 1] {
                lines.append([index, index + 1])
                index += 2
            } else {
                lines.append([index])
                index += 1
            }
        }
        return lines
    }

    private func columnWidth(_ width: CGFloat) -> CGFloat { max(0, (width - columnGap) / 2) }

    private func measured(_ subviews: Subviews, width: CGFloat) -> [(items: [Int], height: CGFloat)] {
        let column = columnWidth(width)
        let isShort = subviews.map { fact in
            pairsShortFacts && !fact[DetailFactTakesLine.self]
                && fact.sizeThatFits(.unspecified).width <= column
        }
        return Self.lines(isShort: isShort).map { items in
            let proposal = ProposedViewSize(width: items.count == 2 ? column : width, height: nil)
            return (items, items.map { subviews[$0].sizeThatFits(proposal).height }.max() ?? 0)
        }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width.flatMap { $0.isFinite ? $0 : nil } ?? DetailRowMetrics.maxWidth
        return CGSize(width: width, height: measured(subviews, width: width).reduce(0) { $0 + $1.height })
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let column = columnWidth(bounds.width)
        var y = bounds.minY
        for line in measured(subviews, width: bounds.width) {
            for (position, item) in line.items.enumerated() {
                subviews[item].place(
                    at: CGPoint(x: bounds.minX + CGFloat(position) * (column + columnGap), y: y),
                    anchor: .topLeading,
                    proposal: ProposedViewSize(width: line.items.count == 2 ? column : bounds.width,
                                               height: line.height)
                )
            }
            y += line.height
        }
    }
}

/// One fact on a page of details: its label over its value. With an `action`
/// the whole row is a button that copies the value, and a glyph at the
/// trailing edge says so.
struct DetailFactRow: View {
    let label: String
    let value: String
    var hint: String? = nil
    var valueLineLimit: Int? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        if let action {
            Button(action: action) { face.contentShape(Rectangle()) }
                .buttonStyle(.detailRow)
                .accessibilityLabel(label)
                .accessibilityValue(DetailWords.spoken(value))
                .accessibilityHint(hint ?? "Copies the \(label.lowercased()) to clipboard")
                .layoutValue(key: DetailFactTakesLine.self, value: true)
        } else {
            face
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(label)
                .accessibilityValue(DetailWords.spoken(value))
        }
    }

    private var face: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(label)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Text(value)
                    .font(.body)
                    .foregroundStyle(.primary)
                    .lineLimit(valueLineLimit)
                    .truncationMode(.middle)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .multilineTextAlignment(.leading)
            if action != nil {
                Spacer(minLength: 0)
                Image(systemName: "doc.on.doc")
                    .font(.footnote)
                    .foregroundStyle(.tertiary)
            }
        }
        .detailRowFace()
    }
}

/// A row on a page of details that opens something: its name, and a glyph for
/// another page (`chevron.right`) or the browser (`arrow.up.right`).
struct DetailOpenRow: View {
    let label: String
    var symbol = "chevron.right"

    var body: some View {
        HStack(spacing: 12) {
            Text(label)
                .font(.body)
                .foregroundStyle(.primary)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            Image(systemName: symbol)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
        }
        .detailRowFace()
        .contentShape(Rectangle())
    }
}

/// The block explorer's page for an on-chain payment, as a detail row.
struct DetailExplorerRow: View {
    let url: URL

    var body: some View {
        Link(destination: url) { DetailOpenRow(label: "View in block explorer", symbol: "arrow.up.right") }
            .buttonStyle(.detailRow)
            .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
            .accessibilityHint("Opens the block explorer in your browser")
            .layoutValue(key: DetailFactTakesLine.self, value: true)
    }
}

/// A tappable detail row dims while it is pressed, as a text link does: with
/// no box there is no cell to fill.
struct DetailRowButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.6 : 1)
            .animation(
                reduceMotion ? nil : CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}

extension ButtonStyle where Self == DetailRowButtonStyle {
    static var detailRow: DetailRowButtonStyle { .init() }
}

// MARK: - Request and receipt pages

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


/// A receipt or stored request pushed on Home's or History's stack. Each body
/// keeps its adaptive QR, status cues and pinned actions; the page adds the
/// title, the one trailing Share control and the canvas.
struct ActivityDetailPage<Content: View>: View {
    let title: String
    var onShare: (() -> Void)?
    @ViewBuilder var content: () -> Content

    var body: some View {
        content()
            .activityPageChrome(title: title)
            .toolbar {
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
}

extension EnvironmentValues {
    /// True inside a receipt pushed on Home's or History's stack. Its nested
    /// surfaces (Details, Read more, a request's payments) then push onto the
    /// same stack; from Receive's flow they still rise as sheets.
    @Entry var isActivityPage = false
}

extension View {
    /// Chrome for a page pushed from a receipt row: an inline centred title,
    /// the native back chevron and edge swipe, and the same flat canvas as
    /// Home and History.
    func activityPageChrome(title: String) -> some View {
        self
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(uiColor: .systemBackground).ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            // The buttons keep the fills they had on the sheet.
            .environment(\.bottomSheetSurfaceStyle, .compact)
            .environment(\.isActivityPage, true)
    }

    /// A receipt's nested surface: pushed onto the receipt's stack when the
    /// receipt is a page, a full-height sheet otherwise (Receive's own flow).
    @ViewBuilder
    func activityNestedSurface<Destination: View>(
        isPresented: Binding<Bool>,
        pushes: Bool,
        @ViewBuilder destination: @escaping () -> Destination
    ) -> some View {
        if pushes {
            navigationDestination(isPresented: isPresented) {
                destination().environment(\.isActivityPage, true)
            }
        } else {
            sheet(isPresented: isPresented) {
                destination().presentationDetents([.large])
            }
        }
    }
}

extension View {
    /// Pins a receipt page's actions under its scrolling content, on a canvas
    /// footer: the quiet buttons are see-through, so text passing under them
    /// would show. Earlier systems fade the content out above the actions.
    @ViewBuilder
    func activityPageFooter<Footer: View>(isPresent: Bool, @ViewBuilder footer: () -> Footer) -> some View {
        if !isPresent {
            self
        } else if #available(iOS 26, *) {
            self
                .scrollEdgeEffectStyle(.soft, for: .bottom)
                .safeAreaBar(edge: .bottom, spacing: 0) {
                    footer().background(Color(uiColor: .systemBackground))
                }
        } else {
            VStack(spacing: 0) {
                self.modifier(PayFlowBottomScrollFade())
                footer()
            }
        }
    }
}

/// `navigationDestination(item:)` needs a Hashable item, and the wallet's rows
/// are not. Two of these are the same page when their ids match: the page
/// follows the live row, so a status change never reads as a new page.
struct PushedItem<Value: Identifiable>: Hashable where Value.ID: Hashable {
    let value: Value
    static func == (lhs: Self, rhs: Self) -> Bool { lhs.value.id == rhs.value.id }
    func hash(into hasher: inout Hasher) { hasher.combine(value.id) }
}

extension Binding {
    /// Drives a push from a plain optional selection.
    func pushed<Item: Identifiable>() -> Binding<PushedItem<Item>?> where Value == Item?, Item.ID: Hashable {
        Binding<PushedItem<Item>?>(
            get: { wrappedValue.map(PushedItem.init) },
            set: { wrappedValue = $0?.value }
        )
    }
}
