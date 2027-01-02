import SwiftUI

// MARK: - Rows

/// One fact on the Cashu Request page, in the app's shared detail rows:
/// the label on the left, the value on the right, and a chevron when tapping
/// it edits the request.
struct CashuRequestInspectorRow: Equatable, Identifiable {
    enum Field: String, Hashable {
        case amount, mint, unit, description, totalReceived
    }

    let id: Field
    let label: String
    let value: String
    /// The money behind a money row, so its digits roll when it changes
    /// (`PaymentMetadataRow.amount`). Zero stands for "Any amount", which keeps
    /// the row on the same text view.
    var amount: UInt64? = nil
    var isEditable = false
    /// Set while the fact can be added and isn't there yet ("Set an amount"):
    /// the page offers it as a badge with these words instead of a row.
    var badge: String? = nil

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
    static let setAmount = "Set an amount"
    static let mint = "Mint"
    static let anyMint = "Any mint"
    static let unit = "Unit"
    static let description = "Description"
    static let totalReceived = "Total received"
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
        // editable while a Nearby payment is arriving. An amount that can
        // still be added is a badge; one that can't reads "Any amount". A
        // request open to every mint says so in its row either way.
        let editable = request.rail == .ecash && !transferActive
        let fixedAmount = request.amount.flatMap { $0 > 0 ? $0 : nil }
        var rows: [CashuRequestInspectorRow] = [
            .init(
                id: .amount,
                label: Copy.amount,
                value: fixedAmount.map { formatAmount($0, request.unit) } ?? Copy.anyAmount,
                amount: fixedAmount ?? 0,
                isEditable: editable,
                badge: editable && fixedAmount == nil ? Copy.setAmount : nil
            ),
            .init(
                id: .mint,
                label: Copy.mint,
                value: mintName(for: request.mints.first, in: mints),
                isEditable: editable
            ),
        ]
        if request.rail == .ecash {
            // The amount already reads in its unit, so the row is there for the
            // choice: only with a mint that has several. A request in anything
            // but sat keeps it, so the unit is never left unsaid.
            let mint = request.mints.first.flatMap { url in mints.first { $0.url == url } }
            let hasChoice = mint?.supportsMultipleUnits ?? false
            if hasChoice || request.unit.lowercased() != "sat" {
                rows.append(.init(
                    id: .unit,
                    label: Copy.unit,
                    value: request.unit.uppercased(),
                    isEditable: editable && hasChoice
                ))
            }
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

// MARK: - Nearby

/// What Nearby says on the page, from the receive session's state. Nil when
/// the request isn't offered nearby or this phone can't be seen (no Bluetooth
/// LE, not started), and then the page shows nothing for Nearby.
struct NearbyReceiveRowModel: Equatable {
    enum Face: Equatable {
        /// Visible to payers: the radar's rings spread, and the line reads
        /// "Visible nearby as" your name, which tapping it edits.
        case visible
        /// A payer has connected: their name takes the line, the dots hold
        /// still and yours can't be edited.
        case connected
        /// Bluetooth needs permission, or is off: the radar is dim and asks
        /// for it.
        case needsPermission
        case bluetoothOff
    }

    let face: Face
    /// Your name as payers see it.
    let name: String
    /// Who connected, once a payer has; announced when it changes.
    let overline: String

    var isSetup: Bool { face == .needsPermission || face == .bluetoothOff }
    var breathes: Bool { face == .visible }
    var isEditable: Bool { face == .visible }

    var setupTitle: String {
        face == .bluetoothOff ? NearbyCopy.turnOnBluetooth : NearbyCopy.allowBluetooth
    }

    static func make(
        offered: Bool,
        state: BitchatReceiveState,
        fallbackName: String,
        previous: NearbyReceiveRowModel? = nil
    ) -> NearbyReceiveRowModel? {
        guard offered else { return nil }
        let live = state.localNickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = live.isEmpty ? fallbackName : live
        switch state.indicatorKind {
        case .advertising:
            return .init(face: .visible, name: name, overline: NearbyCopy.visibleNearby)
        case .senderConnected:
            return .init(
                face: .connected,
                name: name,
                overline: NearbyCopy.connected(senderName: state.senderNickname)
            )
        case .needsPermission:
            return .init(face: .needsPermission, name: name, overline: NearbyCopy.visibleNearby)
        case .bluetoothOff:
            return .init(face: .bluetoothOff, name: name, overline: NearbyCopy.visibleNearby)
        case .hidden:
            if state.phase == .inactive, let previous {
                return .init(face: previous.face, name: name, overline: previous.overline)
            }
            return nil
        }
    }
}

// MARK: - Motion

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
/// The view keeps its size, so its text never squashes. The room over
/// it is never covered: Nearby's line reaches up into the gap above its frame.
private struct InspectorRevealMask: ViewModifier, Animatable {
    var progress: CGFloat

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        content.mask(alignment: .top) {
            Rectangle()
                .scaleEffect(x: 1, y: max(progress, 0.0001), anchor: .top)
                .overlay(alignment: .top) {
                    Rectangle().frame(height: 44).offset(y: -44)
                }
        }
    }
}

// MARK: - The page's details

/// Everything under the QR: a delivery notice, Nearby, what can still be
/// added as badges, the request's facts and Details in the shared detail rows,
/// and a New Request error.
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

    /// What can still be added, and what is there.
    private var badges: [CashuRequestInspectorRow] { rows.filter { $0.badge != nil } }
    private var facts: [CashuRequestInspectorRow] { rows.filter { $0.badge == nil } }

    /// What changes the page's shape: a row, badge or note arriving or
    /// leaving, or a row's chevron.
    private struct Structure: Equatable {
        var nearby: Bool
        var nearbyFace: NearbyReceiveRowModel.Face?
        var notice: Bool
        var badges: [CashuRequestInspectorRow.Field]
        var facts: [CashuRequestInspectorRow.Field]
        var editable: [Bool]
        var error: Bool
    }

    private var structure: Structure {
        Structure(
            nearby: nearby != nil,
            nearbyFace: nearby?.face,
            notice: deliveryNotice != nil,
            badges: badges.map(\.id),
            facts: facts.map(\.id),
            editable: rows.map(\.isEditable),
            error: regenerationError != nil
        )
    }

    private var reveal: AnyTransition { .inspectorReveal(reduceMotion: reduceMotion) }

    var body: some View {
        VStack(spacing: 0) {
            // Whether this request can be paid at all: said first, under the
            // code it is about, where main's request page put its delivery status.
            if let deliveryNotice {
                InlineNotice(
                    message: deliveryNotice.message,
                    title: deliveryNotice.title,
                    severity: .caution
                )
                // The detail rows' note style: no glyph, the tier in the title's ink.
                .environment(\.noticeFollowsDetailRows, true)
                .paymentDetailColumn()
                .padding(.bottom, 12)
                .transition(reveal)
            }

            // Nearby's radar over the rows: whether payers can see this phone
            // and by what name, and the way to change either.
            if let nearby {
                NearbyReceiveRadar(
                    model: nearby,
                    permissionDenied: nearbyPermissionDenied,
                    onWillEditName: onWillEditNearbyName,
                    onRename: onRenameNearby,
                    onPermissionAction: onNearbyPermission
                )
                .transition(reveal)
            }

            // What the request can still be given, in the page's own centre
            // with the lines about its code; once set it is a row below.
            if !badges.isEmpty {
                DetailBadges {
                    ForEach(badges) { row in
                        DetailBadge(row.badge ?? row.label) { onEdit(row.id) }
                    }
                }
                .transition(reveal)
            }

            DetailRowGroup {
                ForEach(facts) { row in
                    if row.id == .description {
                        DescriptionDetailRow(description: row.value)
                            .transition(reveal)
                    } else {
                        PaymentMetadataRow(
                            label: row.label,
                            value: row.value,
                            hint: row.accessibilityHint,
                            amount: row.amount,
                            action: row.isEditable ? { onEdit(row.id) } : nil
                        )
                        .transition(reveal)
                    }
                }

                PaymentDetailsButton(action: onDetails)
                    .accessibilityHint(CashuRequestInspectorCopy.requestDetailsHint)
                    .accessibilityIdentifier("cashu.history.details")
            }

            // New Request failed: said after the rows, by the actions.
            DetailNotes {
                if let regenerationError {
                    InlineNotice(message: regenerationError, severity: .error)
                }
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
    @Environment(\.isActivityPage) private var isActivityPage
    @State private var detailsHeight: CGFloat = 0
    @State private var footerHeight: CGFloat = 0

    var body: some View {
        GeometryReader { geometry in
            // Pushed from History the QR keeps its full size and the rows
            // scroll; only Receive's own page gives up QR height.
            let size = isActivityPage
                ? min(CashuRequestPageMetrics.maxQR, geometry.size.width - 64)
                : CashuRequestPageMetrics.qrSize(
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
