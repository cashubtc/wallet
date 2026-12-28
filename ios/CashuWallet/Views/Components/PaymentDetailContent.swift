import SwiftUI

extension EnvironmentValues {
    @Entry var compactPaymentDetails = false
    /// Set by `DetailRowGroup`: the row is one of a screen's detail rows, so it
    /// fills their column and takes their type and measures.
    @Entry var inDetailRowGroup = false
}

enum PaymentDetailMetrics {
    /// The widest a group of rows, and the notes under it, run: iPad and
    /// landscape. On a phone it spans the screen's content width.
    static let maxWidth: CGFloat = 560
    /// How far a row's words sit in from the group's edges. On a page's own
    /// 16 pt margin that is 32 pt from the screen's edge, inside the round
    /// ends of the full-width buttons.
    static let horizontalPadding: CGFloat = 16
    static let verticalPadding: CGFloat = 12
    /// Every row of a group is at least this tall, whether or not it can be
    /// tapped: with no lines between them, an even step is what holds the
    /// rows together.
    static let minimumTouchHeight: CGFloat = 44
    /// A row outside a group (the keypad's fee line) is a caption to the
    /// amount: smaller type, a narrower column and tighter padding.
    static let looseMaxWidth: CGFloat = 320
    static let looseVerticalPadding: CGFloat = 8
}

extension View {
    /// Shared receipt typography and spacing. In a group every row has the
    /// same type, padding and height; outside one only a row that can be
    /// tapped keeps the touch height.
    func paymentDetailRow(isInteractive: Bool = false) -> some View {
        modifier(PaymentDetailRowModifier(isInteractive: isInteractive))
    }

    /// The detail rows' column: the group's width and centring, with the text
    /// inset so it starts where a row's label does. Words outside the rows
    /// that share their edge use it: the notes under them, Send's To line.
    func paymentDetailColumn() -> some View {
        self
            .padding(.horizontal, PaymentDetailMetrics.horizontalPadding)
            .frame(maxWidth: PaymentDetailMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }
}

private struct PaymentDetailRowModifier: ViewModifier {
    let isInteractive: Bool
    @Environment(\.inDetailRowGroup) private var inGroup

    func body(content: Content) -> some View {
        content
            .font(inGroup ? .body : .footnote)
            .padding(.vertical, inGroup ? PaymentDetailMetrics.verticalPadding : PaymentDetailMetrics.looseVerticalPadding)
            .frame(minHeight: inGroup || isInteractive ? PaymentDetailMetrics.minimumTouchHeight : nil)
            .padding(.horizontal, PaymentDetailMetrics.horizontalPadding)
            .frame(maxWidth: inGroup ? .infinity : PaymentDetailMetrics.looseMaxWidth)
            .frame(maxWidth: .infinity)
    }
}

/// A screen's detail rows: label and value set straight on the page, with no
/// box and no lines, as Settings and History set theirs. With no rows it
/// draws nothing.
///
/// Give it the screen's content width, the same side margin as the
/// full-width buttons; the rows inset their words from there. It stops at
/// 560 pt and centres on wider windows.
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
                    ForEach(rows) { row in
                        // A row that swaps its face (a chevron arriving) while
                        // the page moves: the new face rides with the row
                        // instead of landing where the row will end up.
                        row.geometryGroup()
                    }
                }
                // Likewise a row arriving rides with the group as it moves.
                .geometryGroup()
                // A row opening or closing never shows over what follows.
                .clipped()
                .frame(maxWidth: PaymentDetailMetrics.maxWidth)
                .frame(maxWidth: .infinity)
                .transition(.opacity)
            }
        }
        .environment(\.inDetailRowGroup, true)
    }
}

extension ButtonStyle where Self == MethodActionRowButtonStyle {
    /// A tappable detail row has no ground of its own, so it presses as the
    /// method rows do. The highlight's corners end where the words begin.
    static var detailRow: MethodActionRowButtonStyle { .init() }
}

/// What a detail row's tap does, at its trailing end: a chevron opens
/// something, to read or to change; two sheets copy. Centre it on the line it
/// ends: on the words' baseline a smaller glyph sits low.
struct DetailRowGlyph: View {
    var symbol = "chevron.right"

    var body: some View {
        Image(systemName: symbol)
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.tertiary)
    }
}

/// The notes that follow a screen's detail rows: New mint, a failed payment, a
/// fee that changed. Each is an `InlineNotice` in the rows' column, its text
/// lined up with the rows', smaller than they are and with no glyph, like a
/// section footer in Settings. A note under a field or an amount keeps the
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

    /// Space above the note at `index`: under the rows, then between notes.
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

/// What a request doesn't have yet and can still be given, as a button that
/// says so ("Set an amount"): the page's own quiet capsule, small. Once it is
/// set the badge goes and the fact takes its row, so every row has a value.
///
/// Android draws the same (`DetailBadge`).
struct DetailBadge: View {
    let title: String
    let action: () -> Void

    init(_ title: String, action: @escaping () -> Void) {
        self.title = title
        self.action = action
    }

    var body: some View {
        Button(title, action: action)
            .flatSheetSecondaryButton(small: true)
            // One line at every text size, so it stays a capsule: at the
            // largest the longer words shrink a little instead of wrapping.
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }
}

/// The badges of one request, centred under its code and over its rows: side by
/// side while they fit, one under the other when they don't. The line is as
/// tall as a row, with room under it so it reads with the lines about the code
/// and not as a row.
///
///     DetailBadges {
///         if amount == nil { DetailBadge("Set an amount") { … } }
///     }
struct DetailBadges<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) { content }
            VStack(spacing: 6) { content }
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, PaymentDetailMetrics.verticalPadding)
    }
}

/// Preserve the compact two-column receipt at ordinary sizes; never truncate
/// payment facts to keep that shape when text or the value needs more space.
struct PaymentDetailPair<Value: View>: View {
    let label: String
    /// The glyph for a row that can be tapped (`DetailRowGlyph`), at the end of
    /// the line: the label's, once the value has gone under it.
    var symbol: String? = nil
    @ViewBuilder var value: () -> Value
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if dynamicTypeSize.isAccessibilitySize {
            stacked
        } else {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 0) {
                    HStack(alignment: .firstTextBaseline, spacing: 0) {
                        Text(label).foregroundStyle(.secondary)
                        Spacer(minLength: 16)
                        HStack(alignment: .firstTextBaseline) { value() }
                            .multilineTextAlignment(.trailing)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    glyph
                }
                stacked
            }
        }
    }

    private var stacked: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 0) {
                Text(label)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                glyph
            }
            HStack(alignment: .firstTextBaseline) { value() }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder
    private var glyph: some View {
        if let symbol {
            DetailRowGlyph(symbol: symbol).padding(.leading, 8)
        }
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
    /// What a tap does, on a row with an action.
    var symbol = "chevron.right"
    var hint: String? = nil
    /// The money behind a money row's value, so its digits roll when it
    /// changes (a request's amount, its total received).
    var amount: UInt64? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        if let action {
            Button(action: action) { row }
                .buttonStyle(.detailRow)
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
        PaymentDetailPair(label: label, symbol: action == nil ? nil : symbol) {
            Text(value).fontWeight(.regular).truncationMode(.middle)
                .textSelection(.enabled)
                .rollsDigits(of: amount.map(Double.init))
        }
        .paymentDetailRow(isInteractive: action != nil)
        .contentShape(Rectangle())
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
            HStack(spacing: 0) {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 16)
                DetailRowGlyph()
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
            HStack(spacing: 0) {
                Text(label).foregroundStyle(.secondary)
                Spacer(minLength: 16)
                DetailRowGlyph(symbol: "arrow.up.right")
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
