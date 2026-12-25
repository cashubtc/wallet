import SwiftUI

extension EnvironmentValues {
    @Entry var compactPaymentDetails = false
    /// Set by `DetailRowGroup`: the row sits in the grouped box, so it fills
    /// the box and takes the box's row measures.
    @Entry var inDetailRowGroup = false
}

/// The type of a detail row.
enum PaymentDetailLayout {
    case flow
    // The status screen's rows, in the body style of its message. A review
    // whose rows the status screen takes over in place (Transfer) uses it too.
    case status

    fileprivate var font: Font { self == .status ? .body : .footnote }
    // A body line and 11 pt of padding make a 44 pt row.
    fileprivate var groupedVerticalPadding: CGFloat {
        self == .status ? 11 : PaymentDetailMetrics.verticalPadding
    }
}

enum PaymentDetailMetrics {
    /// The widest the box of rows, and the notes under it, run: iPad and
    /// landscape. On a phone the box spans the screen's content width.
    static let maxWidth: CGFloat = 560
    /// Where a row's text starts and ends inside the box, and where the
    /// hairline between two rows starts.
    static let horizontalPadding: CGFloat = 16
    static let verticalPadding: CGFloat = 12
    static let minimumTouchHeight: CGFloat = 44
    /// A row outside the box (the keypad's fee line) keeps the narrower
    /// column and tighter padding it had before the box.
    static let looseMaxWidth: CGFloat = 320
    static let looseVerticalPadding: CGFloat = 8

    /// The system's grouped-section corner: rounder from iOS 26.
    static var cornerRadius: CGFloat {
        if #available(iOS 26, *) { return 26 }
        return 10
    }

    static var groupShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
    }
}

extension View {
    /// Shared receipt typography and spacing. In the box every row has the
    /// same padding and a native touch height; outside it only a row that
    /// can be tapped keeps the touch height.
    func paymentDetailRow(layout: PaymentDetailLayout = .flow, isInteractive: Bool = false) -> some View {
        modifier(PaymentDetailRowModifier(layout: layout, isInteractive: isInteractive))
    }

    /// The detail rows' column: the box's width and centring, with the text
    /// inset so it starts where a row's label does. Notes under the box use
    /// it, so their words line up with the rows'.
    func paymentDetailColumn() -> some View {
        self
            .padding(.horizontal, PaymentDetailMetrics.horizontalPadding)
            .frame(maxWidth: PaymentDetailMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }
}

private struct PaymentDetailRowModifier: ViewModifier {
    let layout: PaymentDetailLayout
    let isInteractive: Bool
    @Environment(\.inDetailRowGroup) private var inGroup

    func body(content: Content) -> some View {
        content
            .font(layout.font)
            .padding(.vertical, inGroup ? layout.groupedVerticalPadding : PaymentDetailMetrics.looseVerticalPadding)
            .frame(minHeight: inGroup || isInteractive ? PaymentDetailMetrics.minimumTouchHeight : nil)
            .padding(.horizontal, PaymentDetailMetrics.horizontalPadding)
            .frame(maxWidth: inGroup ? .infinity : PaymentDetailMetrics.looseMaxWidth)
            .frame(maxWidth: .infinity)
    }
}

/// A screen's detail rows in one rounded box on a system fill, the way
/// Settings groups its rows, with a hairline between rows. Each row must be
/// its own subview here (a row built inside a helper `VStack` would get no
/// hairlines), and with no rows it draws nothing.
///
/// Give it the screen's content width, the same side margin as the
/// full-width buttons; it stops at 560 pt and centres on wider windows.
///
///     DetailRowGroup {
///         PaymentDetailTextRow(label: "Network fee", value: fee)
///         PaymentDetailTextRow(label: "Total", value: total)
///     }
struct DetailRowGroup<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        Group(subviews: content) { rows in
            if !rows.isEmpty {
                VStack(spacing: 0) {
                    ForEach(Array(rows.enumerated()), id: \.element.id) { index, row in
                        // The hairline rides on the row below it, so a row
                        // that comes or goes carries its own.
                        row.overlay(alignment: .top) {
                            DetailRowSeparator().opacity(index == 0 ? 0 : 1)
                        }
                        // A row that swaps its face (a pencil arriving) while
                        // the page moves: the new face rides with the row
                        // instead of landing where the row will end up.
                        .geometryGroup()
                    }
                }
                // Likewise a row arriving rides with the box as it moves.
                .geometryGroup()
                .frame(maxWidth: .infinity)
                // A translucent fill, so the box reads on the canvas and on
                // the compact sheet's tinted surface alike.
                .background(Color(.tertiarySystemFill), in: PaymentDetailMetrics.groupShape)
                // A row's pressed grey, and a row opening or closing, stop at
                // the box's edge.
                .clipShape(PaymentDetailMetrics.groupShape)
                .frame(maxWidth: PaymentDetailMetrics.maxWidth)
                .frame(maxWidth: .infinity)
                .transition(.opacity)
            }
        }
        .environment(\.inDetailRowGroup, true)
    }
}

/// The hairline between two rows of the box: from the text's leading edge
/// to the box's trailing edge, as Settings draws it.
private struct DetailRowSeparator: View {
    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Rectangle()
            .fill(Color(.separator))
            .frame(height: 1 / displayScale)
            .padding(.leading, PaymentDetailMetrics.horizontalPadding)
            .accessibilityHidden(true)
    }
}

/// A tappable detail row's native cell highlight: the row turns the cell
/// selection grey while pressed.
struct DetailRowButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(Color(.systemGray4).opacity(configuration.isPressed ? 1 : 0))
            .animation(
                reduceMotion ? nil : CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}

extension ButtonStyle where Self == DetailRowButtonStyle {
    static var detailRow: DetailRowButtonStyle { .init() }
}

/// The notes that follow a screen's detail rows: New mint, a failed payment, a
/// fee that changed. Each is an `InlineNotice` in the rows' column and type,
/// its text lined up with the row text inside the box, with no glyph, under
/// the box like a section footer. A note under a field or an amount keeps the
/// notice's own look.
///
/// Place it right after the `DetailRowGroup`, with the same outer inset as it.
/// With no notes it draws nothing.
///
///     DetailNotes {
///         if isNewMint { InlineNotice(message: …, title: "New mint", severity: .caution) }
///         if let error { InlineNotice(message: error, severity: .error) }
///     }
struct DetailNotes<Content: View>: View {
    @ViewBuilder var content: Content

    /// Space above the note at `index`: under the box, then between notes.
    static func gap(beforeNoteAt index: Int) -> CGFloat {
        index == 0 ? 8 : 12
    }

    var body: some View {
        Group(subviews: content) { notes in
            if !notes.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(notes.enumerated()), id: \.element.id) { index, note in
                        note.padding(.top, Self.gap(beforeNoteAt: index))
                    }
                }
                .paymentDetailColumn()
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
    var symbol = "pencil"
    var hint: String? = nil
    /// What an editable row with nothing set says instead of its label and
    /// value ("Set an amount"): one line where the label sits, in the primary
    /// colour, so the row reads as something to do. Ignored on a row with no
    /// action, which keeps its label and value.
    var actionLabel: String? = nil
    /// The money behind a money row's value, so its digits roll when it
    /// changes (a request's amount, its total received).
    var amount: UInt64? = nil
    var action: (() -> Void)? = nil
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    /// The action label, on a row that can be tapped.
    private var prompt: String? { action == nil ? nil : actionLabel }

    var body: some View {
        if let action {
            Button(action: action) { row }
                .buttonStyle(.detailRow)
                // A prompt is the button's whole name: there is no value to read.
                .accessibilityLabel(prompt ?? label)
                .accessibilityValue(prompt == nil ? value : "")
                .accessibilityHint(hint ?? "Edits the \(label.lowercased())")
        } else {
            row
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(label)
                .accessibilityValue(value)
        }
    }

    private var row: some View {
        Group {
            if let prompt {
                // The pencil trails the row as it trails a value, and at
                // accessibility sizes follows the words, as it follows a value
                // stacked under its label.
                HStack(alignment: .firstTextBaseline) {
                    Text(prompt).foregroundStyle(.primary)
                    if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 16) }
                    glyph
                    if dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 0) }
                }
            } else {
                PaymentDetailPair(label: label) {
                    Text(value).fontWeight(.regular).truncationMode(.middle)
                        .textSelection(.enabled)
                        .rollsDigits(of: amount.map(Double.init))
                    if action != nil {
                        glyph
                    }
                }
            }
        }
        .paymentDetailRow(isInteractive: action != nil)
        .contentShape(Rectangle())
    }

    private var glyph: some View {
        Image(systemName: symbol)
            .font(.footnote).foregroundStyle(.tertiary).padding(.leading, 4)
    }
}

struct PaymentDetailsButton: View {
    let action: () -> Void

    var body: some View {
        PaymentDisclosureRow(label: "Details", hint: "Shows quote, request and proof identifiers",
                             action: action)
            .accessibilityIdentifier("cashu.history.details")
    }
}

/// A quiet row that opens another page: secondary label, trailing chevron,
/// no value. Details and Manage pending ecash share it.
struct PaymentDisclosureRow: View {
    let label: String
    let hint: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 16)
                Image(systemName: "chevron.right").foregroundStyle(.tertiary)
            }
            .paymentDetailRow(isInteractive: true)
            .contentShape(Rectangle())
        }
        .buttonStyle(.detailRow)
        .accessibilityLabel(label)
        .accessibilityHint(hint)
    }
}

struct PaymentExplorerLink: View {
    let label: String
    let url: URL

    var body: some View {
        Link(destination: url) {
            HStack {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 16)
                Image(systemName: "arrow.up.right")
                    .font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .paymentDetailRow(isInteractive: true)
            .contentShape(Rectangle())
        }
        .buttonStyle(.detailRow)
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
    /// Pins a receipt page's actions under its scrolling rows, on a canvas
    /// footer: the quiet buttons are see-through, so rows passing under them
    /// would show. Earlier systems fade the rows out above the actions.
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
