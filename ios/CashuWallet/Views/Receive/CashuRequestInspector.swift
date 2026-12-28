import SwiftUI

// MARK: - Facts

/// Something the request asks for that can be changed: a chip with a pencil,
/// showing what is chosen, or what tapping it does while nothing is.
struct CashuRequestChoice: Equatable, Identifiable {
    enum Field: String, Hashable {
        case amount, mint, unit
    }

    let id: Field
    /// The fact's name, for VoiceOver.
    let label: String
    let title: String
    /// The money behind the title, so its digits roll when it changes. Zero
    /// stands for no amount, which keeps the chip on the same text view.
    var amount: UInt64? = nil
    /// Nothing is chosen, so the title is an action ("Set an amount").
    var isPrompt = false
    /// False while a payment is arriving: the chip stays, and can't be tapped.
    var isEnabled = true

    var accessibilityHint: String { "Edits the \(label.lowercased())" }
}

/// What the request page says about a request, apart from Nearby.
struct CashuRequestFacts: Equatable {
    /// Drawn as chips, before Details.
    var choices: [CashuRequestChoice] = []
    /// Drawn as centred lines under the chips.
    var lines: [String] = []
    var description: String? = nil
    /// The last line, which arrives with the first payment.
    var received: String? = nil
}

/// The words on the Cashu Request page that aren't Nearby's (those live in
/// `NearbyCopy`).
enum CashuRequestInspectorCopy {
    static let amount = "Amount"
    static let anyAmount = "Any amount"
    static let setAmount = "Set an amount"
    static let mint = "Mint"
    static let chooseMint = "Choose a mint"
    static let unit = "Unit"
    static func paidIn(_ unit: String) -> String { "Paid in \(unit)" }
    static func received(_ amount: String) -> String { "\(amount) received" }
}

/// What the request shows, and which of it can be changed. Pure, so the rules
/// are tested without the screen.
enum CashuRequestInspector {
    static func facts(
        request: CashuRequest,
        mints: [MintInfo],
        transferActive: Bool,
        formatAmount: (UInt64, String) -> String
    ) -> CashuRequestFacts {
        typealias Copy = CashuRequestInspectorCopy
        let amount = request.amount.flatMap { $0 > 0 ? $0 : nil }
        let mintUrl = request.mints.first
        let mint = mintUrl.flatMap { url in mints.first { $0.url == url } }
        let unit = request.unit.uppercased()
        var facts = CashuRequestFacts(
            description: request.displayDescription,
            received: request.totalReceived > 0
                ? Copy.received(formatAmount(request.totalReceived, request.unit))
                : nil
        )

        // Only the ecash NUT-18 request can rebuild itself in place; the
        // other rails say the same facts in lines.
        guard request.rail == .ecash else {
            let asked = amount.map { formatAmount($0, request.unit) } ?? Copy.anyAmount
            facts.lines = DetailWords.parties(amount: asked, to: mintUrl.map { mintName(for: $0, in: mints) })
            return facts
        }

        facts.choices = [
            .init(
                id: .amount,
                label: Copy.amount,
                title: amount.map { formatAmount($0, request.unit) } ?? Copy.setAmount,
                amount: amount ?? 0,
                isPrompt: amount == nil,
                isEnabled: !transferActive
            ),
            .init(
                id: .mint,
                label: Copy.mint,
                title: mintUrl.map { mintName(for: $0, in: mints) } ?? Copy.chooseMint,
                isPrompt: mintUrl == nil,
                isEnabled: !transferActive
            ),
        ]
        // A mint with one unit has nothing to choose between. Sats go without
        // saying; any other unit is worth a line.
        if mint?.supportsMultipleUnits == true {
            facts.choices.append(.init(id: .unit, label: Copy.unit, title: unit, isEnabled: !transferActive))
        } else if request.unit.lowercased() != "sat" {
            facts.lines = [Copy.paidIn(unit)]
        }
        return facts
    }

    /// The request's mint by the name the wallet knows it by, else its host.
    static func mintName(for url: String, in mints: [MintInfo]) -> String {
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
        /// Visible to payers: the radar's rings spread, "Visible nearby as"
        /// your name, and a name that can be edited.
        case visible
        /// A payer has connected: their name takes the radar's line, the
        /// dots hold still and the name can't be edited.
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

/// How a line or section arrives and leaves: it fades while the space it takes
/// opens or closes, uncovered from its top edge in step with what's below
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

/// Everything under the QR: a delivery notice, Nearby's line, what can be
/// changed or opened on chips, what there is to know in lines, and a New
/// Request error.
struct CashuRequestInspectorDetails: View {
    let nearby: NearbyReceiveRowModel?
    var nearbyPermissionDenied = false
    var onWillEditNearbyName: () -> Void = {}
    var onRenameNearby: (String) -> Void = { _ in }
    var onNearbyPermission: () -> Void = {}
    let deliveryNotice: CashuRequestNostrReadiness.DeliveryNotice?
    let facts: CashuRequestFacts
    let regenerationError: String?
    let onEdit: (CashuRequestChoice.Field) -> Void
    let onDetails: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The page appears in place: changes are animated only once it is up,
    /// so a Nearby line that arrives as the session starts doesn't play an
    /// entrance.
    @State private var animatesChanges = false

    /// What changes the page's shape: a line, chip or note arriving or
    /// leaving, or a chip changing width with its words.
    private struct Structure: Equatable {
        var nearbyFace: NearbyReceiveRowModel.Face?
        var notice: Bool
        var facts: CashuRequestFacts
        var error: Bool
    }

    private var structure: Structure {
        Structure(
            nearbyFace: nearby?.face,
            notice: deliveryNotice != nil,
            facts: facts,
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
                // The note style of the lines: centred, no glyph, the tier in
                // the title's ink.
                .environment(\.noticeFollowsDetailLines, true)
                .detailLineColumn()
                .padding(.bottom, 12)
                .transition(reveal)
            }

            // Nearby's line: whether payers can see this phone and under what
            // name, and the way to fix it when they can't.
            if let nearby {
                NearbyReceiveRadar(
                    model: nearby,
                    permissionDenied: nearbyPermissionDenied,
                    onPermissionAction: onNearbyPermission,
                    onWillEditName: onWillEditNearbyName,
                    onRename: onRenameNearby
                )
                .transition(reveal)
            }

            DetailChips {
                ForEach(facts.choices) { choice in
                    DetailChip(
                        title: choice.title,
                        symbol: "pencil",
                        label: choice.isPrompt ? nil : choice.label,
                        hint: choice.accessibilityHint,
                        amount: choice.amount
                    ) {
                        onEdit(choice.id)
                    }
                    .disabled(!choice.isEnabled)
                }
                DetailChip.details(action: onDetails)
            }

            DetailLines {
                ForEach(facts.lines, id: \.self) { line in
                    DetailLine(line).transition(reveal)
                }
                if let description = facts.description {
                    DetailQuote(description).transition(reveal)
                }
                if let received = facts.received {
                    DetailLine(received).transition(reveal)
                }
            }
            .padding(.top, CashuRequestPageMetrics.chipsLinesGap)

            // New Request failed: said last, by the actions.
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
    /// From the chips' faces to the first line under them, with the touch
    /// room below each face.
    static let chipsLinesGap: CGFloat = 12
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
            // Pushed from History the QR keeps its full size and the details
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
                    .safeAreaBar(edge: .bottom, spacing: 0) { measuredFooter.canvasFooter() }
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
                        // The first measure sets the QR; later ones (a line
                        // arriving) ease it to its new size with the page.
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
