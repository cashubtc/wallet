import SwiftUI

// MARK: - Rows

/// One fact on the Cashu Request page, as its grouped list shows it: the label
/// above the value, and a chevron when tapping it edits the request.
struct CashuRequestInspectorRow: Equatable, Identifiable {
    enum Field: String, Hashable {
        case amount, mint, unit, description, totalReceived
    }

    let id: Field
    let label: String
    let value: String
    /// The money behind a money row, so its digits roll when it changes. Zero
    /// stands for "Any amount", which keeps the row on the same text view.
    var amount: UInt64? = nil
    var isEditable = false

    var isMoney: Bool { amount != nil }

    /// What VoiceOver adds after the value on an editable row.
    var accessibilityHint: String? {
        isEditable ? "Edits the \(label.lowercased())" : nil
    }
}

/// The words on the Cashu Request page that aren't Nearby's (those live in
/// `NearbyCopy`).
enum CashuRequestInspectorCopy {
    static let amount = "Amount"
    static let anyAmount = "Any amount"
    static let mint = "Mint"
    static let anyMint = "Any mint"
    static let unit = "Unit"
    static let description = "Description"
    static let totalReceived = "Total received"
    static let requestDetails = "Request details"
    static let requestDetailsHint = "Shows quote, request and proof identifiers"
}

/// Which facts the request shows, in order, and which of them can be edited.
/// Pure, so the rules are tested without the screen.
enum CashuRequestInspectorRows {
    static func build(
        request: CashuRequest,
        mints: [MintInfo],
        transferActive: Bool,
        formatAmount: (UInt64, String) -> String
    ) -> [CashuRequestInspectorRow] {
        typealias Copy = CashuRequestInspectorCopy
        // Only the ecash NUT-18 request can rebuild its Mint / Amount / Unit
        // in place; other rails show the same rows read-only. Nothing is
        // editable while a Nearby payment is arriving.
        let editable = request.rail == .ecash && !transferActive
        let fixedAmount = request.amount.flatMap { $0 > 0 ? $0 : nil }
        var rows: [CashuRequestInspectorRow] = [
            .init(
                id: .amount,
                label: Copy.amount,
                value: fixedAmount.map { formatAmount($0, request.unit) } ?? Copy.anyAmount,
                amount: fixedAmount ?? 0,
                isEditable: editable
            ),
            .init(
                id: .mint,
                label: Copy.mint,
                value: mintName(for: request.mints.first, in: mints),
                isEditable: editable
            ),
        ]
        if request.rail == .ecash {
            let mint = request.mints.first.flatMap { url in mints.first { $0.url == url } }
            rows.append(.init(
                id: .unit,
                label: Copy.unit,
                value: request.unit.uppercased(),
                // A mint with one unit has nothing to choose between.
                isEditable: editable && (mint?.supportsMultipleUnits ?? false)
            ))
        }
        if let description = request.displayDescription {
            rows.append(.init(id: .description, label: Copy.description, value: description))
        }
        if request.totalReceived > 0 {
            rows.append(.init(
                id: .totalReceived,
                label: Copy.totalReceived,
                value: formatAmount(request.totalReceived, request.unit),
                amount: request.totalReceived
            ))
        }
        return rows
    }

    /// The request's mint by the name the wallet knows it by, else its host;
    /// "Any mint" for a request that takes any.
    static func mintName(for url: String?, in mints: [MintInfo]) -> String {
        guard let url else { return CashuRequestInspectorCopy.anyMint }
        if let mint = mints.first(where: { $0.url == url }) { return mint.name }
        return URL(string: url)?.host ?? url
    }
}

// MARK: - Nearby row

/// What the Nearby row says, from the receive session's state. Nil when the
/// request isn't offered nearby or this phone can't be seen (no Bluetooth LE,
/// not started), and then the row's section is absent.
struct NearbyReceiveRowModel: Equatable {
    enum Face: Equatable {
        /// Visible to payers: the breathing dot, "Visible nearby as", Edit.
        case visible
        /// A payer has connected: their name takes the overline, the dot
        /// holds still and the name can't be edited.
        case connected
        /// Bluetooth needs permission, or is off: the setup prompt.
        case needsPermission
        case bluetoothOff
    }

    let face: Face
    /// Your name as payers see it.
    let name: String
    /// The line above the name.
    let overline: String

    var isSetup: Bool { face == .needsPermission || face == .bluetoothOff }
    var breathes: Bool { face == .visible }
    var isEditable: Bool { face == .visible }

    var setupTitle: String {
        face == .bluetoothOff ? NearbyCopy.turnOnBluetooth : NearbyCopy.allowBluetooth
    }

    var accessibilityLabel: String {
        isSetup ? setupTitle : NearbyCopy.visibleAsLabel(name)
    }

    /// Who connected, read after the name.
    var accessibilityValue: String {
        face == .connected ? overline : ""
    }

    static func make(
        offered: Bool,
        state: BitchatReceiveState,
        fallbackName: String
    ) -> NearbyReceiveRowModel? {
        guard offered else { return nil }
        let live = state.localNickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = live.isEmpty ? fallbackName : live
        switch state.indicatorKind {
        case .advertising:
            return .init(face: .visible, name: name, overline: NearbyCopy.visibleNearbyAs)
        case .senderConnected:
            return .init(
                face: .connected,
                name: name,
                overline: NearbyCopy.connected(senderName: state.senderNickname)
            )
        case .needsPermission:
            return .init(face: .needsPermission, name: name, overline: NearbyCopy.visibleNearbyAs)
        case .bluetoothOff:
            return .init(face: .bluetoothOff, name: name, overline: NearbyCopy.visibleNearbyAs)
        case .hidden:
            return nil
        }
    }
}

// MARK: - Grouped list

/// The measures of iOS's inset-grouped list (Settings), drawn by hand so the
/// sections sit in the same scroll view as the QR and keep this screen's
/// motion.
enum InsetGroupedMetrics {
    /// The system's grouped-section corner: rounder from iOS 26.
    static var cornerRadius: CGFloat {
        if #available(iOS 26, *) { return 26 }
        return 10
    }

    /// Where a row's text starts, and where its separator starts.
    static var rowInset: CGFloat { 16 }
    static var rowVerticalPadding: CGFloat { 11 }
    static var minimumRowHeight: CGFloat { 52 }
    /// Between two sections, or a section and a note.
    static var sectionGap: CGFloat { 20 }
    /// The widest a section runs, for iPad and landscape.
    static var maxWidth: CGFloat { 560 }

    static var shape: RoundedRectangle {
        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
    }
}

/// One rounded section of rows on the secondary background. The rows draw
/// their own separators so an inserted or removed row carries its hairline.
struct InsetGroupedSection<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        VStack(spacing: 0) {
            content
        }
        .frame(maxWidth: .infinity)
        .background(Color(.secondarySystemBackground), in: InsetGroupedMetrics.shape)
        // A row being revealed or collapsed is cut at the section's edge as
        // the section grows or shrinks with it.
        .clipShape(InsetGroupedMetrics.shape)
        .frame(maxWidth: InsetGroupedMetrics.maxWidth)
        .frame(maxWidth: .infinity)
    }
}

/// The hairline between two rows of a section, inset to the text.
struct InsetGroupedSeparator: View {
    @Environment(\.displayScale) private var displayScale

    var body: some View {
        Rectangle()
            .fill(Color(.separator))
            .frame(height: 1 / displayScale)
            .padding(.horizontal, InsetGroupedMetrics.rowInset)
            .accessibilityHidden(true)
    }
}

/// The row's native pressed highlight, the cell selection grey.
struct InsetGroupedRowButtonStyle: ButtonStyle {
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

/// The trailing disclosure chevron of an editable row.
struct InsetGroupedChevron: View {
    var body: some View {
        Image(systemName: "chevron.right")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.tertiary)
            .accessibilityHidden(true)
    }
}

/// How a row or section arrives and leaves: it fades while the space it takes
/// opens or closes, uncovered from its top edge in step with the rows below
/// moving. Under Reduce Motion it only fades.
extension AnyTransition {
    static func inspectorReveal(reduceMotion: Bool) -> AnyTransition {
        reduceMotion
            ? .opacity
            : AnyTransition.opacity.combined(with: .modifier(
                active: InspectorRevealMask(progress: 0),
                identity: InspectorRevealMask(progress: 1)
            ))
    }
}

/// Covers a view from its bottom edge up: at 0 nothing shows, at 1 all of it.
/// The view keeps its size, so its text never squashes.
private struct InspectorRevealMask: ViewModifier, Animatable {
    var progress: CGFloat

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        content.mask(alignment: .top) {
            Rectangle().scaleEffect(x: 1, y: max(progress, 0.0001), anchor: .top)
        }
    }
}

/// A fact on the request: its label above its value, with a chevron and the
/// whole row as the tap target when it can be edited.
struct CashuRequestInspectorValueRow: View {
    let row: CashuRequestInspectorRow
    let showsSeparator: Bool
    let onTap: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Button {
            HapticFeedback.selection()
            onTap()
        } label: {
            content
        }
        .buttonStyle(InsetGroupedRowButtonStyle())
        .allowsHitTesting(row.isEditable)
        .overlay(alignment: .top) {
            InsetGroupedSeparator().opacity(showsSeparator ? 1 : 0)
        }
        // One element per row: the button carries the label, value and hint,
        // and stops being a button when the row can't be edited.
        .accessibilityLabel(row.label)
        .accessibilityValue(row.value)
        .accessibilityHint(row.accessibilityHint ?? "")
        .accessibilityRemoveTraits(row.isEditable ? [] : .isButton)
    }

    private var content: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(row.label)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                value
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .multilineTextAlignment(.leading)
            // Read through the row's own label and value.
            .accessibilityHidden(true)

            if row.isEditable {
                InsetGroupedChevron()
                    .transition(.opacity)
            }
        }
        .padding(.horizontal, InsetGroupedMetrics.rowInset)
        .padding(.vertical, InsetGroupedMetrics.rowVerticalPadding)
        .frame(minHeight: InsetGroupedMetrics.minimumRowHeight)
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var value: some View {
        if let amount = row.amount {
            if dynamicTypeSize.isAccessibilitySize {
                // A long amount scales down on its own line rather than being
                // cut short; the scaling rung goes without the digit roll.
                Text(row.value)
                    .cashuText(.amountRowFitted)
                    .foregroundStyle(.primary)
                    .contentTransition(.opacity)
                    .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: row.value)
            } else {
                Text(row.value)
                    .cashuAmount(.amountRow, value: Double(amount))
                    // "Any amount" is words, set like the other values; the
                    // digits keep the amount row's weight.
                    .fontWeight(amount == 0 ? .regular : nil)
                    .foregroundStyle(.primary)
            }
        } else {
            Text(row.value)
                .cashuText(.body)
                .foregroundStyle(.primary)
                .fixedSize(horizontal: false, vertical: true)
                .contentTransition(.opacity)
                .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: row.value)
        }
    }
}

// MARK: - The page's details

/// Everything under the QR: how to pay you (Nearby), a delivery notice, what
/// you're asking for, the details link and a New Request error.
struct CashuRequestInspectorDetails: View {
    let nearby: NearbyReceiveRowModel?
    var nearbyPermissionDenied = false
    var onWillEditNearbyName: () -> Void = {}
    var onRenameNearby: (String) -> Void = { _ in }
    var onNearbyPermission: () -> Void = {}
    let deliveryNotice: CashuRequestNostrReadiness.DeliveryNotice?
    let rows: [CashuRequestInspectorRow]
    let regenerationError: String?
    let onEdit: (CashuRequestInspectorRow.Field) -> Void
    let onDetails: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The page appears in place: changes are animated only once it is up,
    /// so a Nearby row that arrives as the session starts doesn't play an
    /// entrance.
    @State private var animatesChanges = false

    /// What changes the page's shape: a section, row, note or chevron
    /// arriving or leaving.
    private struct Structure: Equatable {
        var nearby: Bool
        var nearbyFace: NearbyReceiveRowModel.Face?
        var notice: Bool
        var rows: [CashuRequestInspectorRow.Field]
        var editable: [Bool]
        var error: Bool
    }

    private var structure: Structure {
        Structure(
            nearby: nearby != nil,
            nearbyFace: nearby?.face,
            notice: deliveryNotice != nil,
            rows: rows.map(\.id),
            editable: rows.map(\.isEditable),
            error: regenerationError != nil
        )
    }

    private var reveal: AnyTransition { .inspectorReveal(reduceMotion: reduceMotion) }

    var body: some View {
        VStack(spacing: 0) {
            if let nearby {
                InsetGroupedSection {
                    NearbyReceiveRow(
                        model: nearby,
                        permissionDenied: nearbyPermissionDenied,
                        onWillEditName: onWillEditNearbyName,
                        onRename: onRenameNearby,
                        onPermissionAction: onNearbyPermission
                    )
                }
                .padding(.bottom, InsetGroupedMetrics.sectionGap)
                .transition(reveal)
            }

            if let deliveryNotice {
                InlineNotice(
                    message: deliveryNotice.message,
                    title: deliveryNotice.title,
                    severity: .caution
                )
                .padding(.horizontal, InsetGroupedMetrics.rowInset)
                .frame(maxWidth: InsetGroupedMetrics.maxWidth)
                .padding(.bottom, InsetGroupedMetrics.sectionGap)
                .transition(reveal)
            }

            InsetGroupedSection {
                ForEach(Array(rows.enumerated()), id: \.element.id) { index, row in
                    CashuRequestInspectorValueRow(row: row, showsSeparator: index > 0) {
                        onEdit(row.id)
                    }
                    .transition(reveal)
                }
            }

            requestDetailsLink
                .padding(.top, 12)

            if let regenerationError {
                // Said under the rows, by the actions, in the rows' note style;
                // the section's edge stands in for the notes' hairline.
                InlineNotice(message: regenerationError, severity: .error)
                    .environment(\.noticeFollowsDetailRows, true)
                    .padding(.horizontal, InsetGroupedMetrics.rowInset)
                    .frame(maxWidth: InsetGroupedMetrics.maxWidth)
                    .padding(.top, 4)
                    .transition(reveal)
            }
        }
        .animation(
            animatesChanges ? (reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow) : nil,
            value: structure
        )
        .task {
            // One turn of the run loop: the session's first state lands with
            // the page, not after it.
            await Task.yield()
            animatesChanges = true
        }
    }

    private var requestDetailsLink: some View {
        Button(action: onDetails) {
            HStack(spacing: 4) {
                Text(CashuRequestInspectorCopy.requestDetails)
                Image(systemName: "chevron.right")
                    .font(.caption.weight(.semibold))
                    .accessibilityHidden(true)
            }
            .frame(minHeight: PaymentDetailMetrics.minimumTouchHeight)
            .padding(.horizontal, 12)
            .contentShape(Rectangle())
        }
        .textLinkButton()
        .accessibilityLabel(CashuRequestInspectorCopy.requestDetails)
        .accessibilityHint(CashuRequestInspectorCopy.requestDetailsHint)
        .accessibilityIdentifier("cashu.history.details")
    }
}

// MARK: - The page

/// The Cashu Request page's measures, and how big its QR can be.
enum CashuRequestPageMetrics {
    static let maxQR: CGFloat = 280
    /// The QR stops shrinking here and the page scrolls instead.
    static let minQR: CGFloat = 200
    /// The white card's padding around the code, both sides.
    static let cardPadding: CGFloat = 32
    static let topPadding: CGFloat = 8
    static let qrDetailsGap: CGFloat = 20
    /// After the last line, short of the buttons (`PayFlowScaffold.endRoom`).
    static let endRoom: CGFloat = 24

    /// The QR's side: as large as fits above the details, between the floor
    /// and the usual 280, and never wider than the window allows.
    static func qrSize(width: CGFloat, height: CGFloat, detailsHeight: CGFloat) -> CGFloat {
        let widest = min(maxQR, width - 64)
        let room = height - detailsHeight - cardPadding - topPadding - qrDetailsGap - endRoom
        return max(min(widest, minQR), min(widest, room))
    }
}

/// The Cashu Request page's frame: the QR and the details scroll under the
/// pinned Copy / New Request, behind iOS's soft scroll edge, and end 24 pt
/// short of them. The QR gives up some height so the usual page fits.
struct CashuRequestInspectorLayout<QR: View, Details: View, Footer: View>: View {
    @ViewBuilder let qr: (CGFloat) -> QR
    @ViewBuilder let details: () -> Details
    @ViewBuilder let footer: () -> Footer

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var detailsHeight: CGFloat = 0
    @State private var footerHeight: CGFloat = 0

    var body: some View {
        GeometryReader { geometry in
            let size = CashuRequestPageMetrics.qrSize(
                width: geometry.size.width,
                height: geometry.size.height - footerHeight,
                detailsHeight: detailsHeight
            )
            if #available(iOS 26, *) {
                scroll(qrSize: size)
                    .scrollEdgeEffectStyle(.soft, for: .bottom)
                    .safeAreaBar(edge: .bottom, spacing: 0) { measuredFooter }
            } else {
                VStack(spacing: 0) {
                    scroll(qrSize: size)
                        .modifier(PayFlowBottomScrollFade())
                    measuredFooter
                }
            }
        }
    }

    private var measuredFooter: some View {
        footer()
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { footerHeight = $0 }
    }

    private func scroll(qrSize: CGFloat) -> some View {
        ScrollView {
            VStack(spacing: CashuRequestPageMetrics.qrDetailsGap) {
                qr(qrSize)
                details()
                    .fixedSize(horizontal: false, vertical: true)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                        // The first measure sets the QR; later ones (a row
                        // arriving) ease it to its new size with the rows.
                        if detailsHeight == 0 {
                            detailsHeight = height
                        } else {
                            withAnimation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow) {
                                detailsHeight = height
                            }
                        }
                    }
            }
            .padding(.horizontal, 16)
            .padding(.top, CashuRequestPageMetrics.topPadding)
            .padding(.bottom, CashuRequestPageMetrics.endRoom)
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}
