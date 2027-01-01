import SwiftUI
import UIKit

extension BitchatReceivePhase {
    /// A payment is arriving: the request must hold still and the screen must not be left.
    var isNearbyTransferActive: Bool {
        switch self {
        case .receiving, .validating, .redeeming, .converting:
            return true
        default:
            return false
        }
    }

    /// Phases that raise the full-screen receive overlay. `.connected` and
    /// `.verifying` stay on the request screen: the emoji check has its own
    /// overlay (`raisesNearbyCheck`).
    var raisesNearbyOverlay: Bool {
        isNearbyTransferActive || self == .success || self == .failure
    }

    /// A payer is showing the emoji check: the receiver shows the same four.
    var raisesNearbyCheck: Bool {
        self == .verifying
    }
}

enum NearbyIndicatorKind: Equatable {
    case advertising
    case senderConnected
    case needsPermission
    case bluetoothOff
    case hidden
}

extension BitchatReceiveState {
    var indicatorKind: NearbyIndicatorKind {
        switch phase {
        case .broadcasting:
            return .advertising
        case .connected, .verifying:
            return .senderConnected
        case .receiving, .validating, .redeeming, .converting, .success, .failure:
            return .advertising
        case .permissionRequired:
            return .needsPermission
        case .bluetoothOff:
            return .bluetoothOff
        case .inactive, .unavailable:
            return .hidden
        }
    }
}

/// Nearby on the Cashu Request page, under the QR: one line saying whether
/// payers can see this phone, with the pay screen's radar before it at the
/// line's height (two hairline rings with you at the centre), so the big
/// picture never costs the QR its size. Visible, a ring leaves you every
/// 1.3 s; once a payer connects the rings rest, they show as a dot on the
/// outer ring, as the pay radar shows them, and their name takes the line.
/// While Bluetooth needs permission or is off the rings are dim and still, and
/// the rings and the line are one button that fixes it ("Nearby is off. Allow
/// Bluetooth"). It is the same view in every state, so a change happens in
/// place: the old words go out of focus as the new ones come into it.
struct NearbyReceiveRadar: View {
    let model: NearbyReceiveRowModel
    let permissionDenied: Bool
    let onPermissionAction: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// The rings: the footnote line's height, growing with the text.
    @ScaledMetric(relativeTo: .footnote) private var ringsSize: CGFloat = 18

    /// Room over and under the line. It is part of the button, and the room
    /// over it runs up into the page's gap under the QR, so the button is at
    /// least 44 pt tall and the page is laid out as if it weren't.
    private static let roomAbove: CGFloat = 18
    private static let roomBelow: CGFloat = 8
    /// How far the room above reaches into the gap: all of it, and enough more
    /// to keep the box where it was with 8 pt under the line.
    private static let overlapAbove: CGFloat = 24

    /// What tapping the off face does, said on the line.
    private var actionTitle: String {
        switch model.face {
        case .bluetoothOff: return NearbyCopy.turnOnBluetoothShort
        case .needsPermission where permissionDenied: return NearbyCopy.openSettingsShort
        default: return NearbyCopy.allowBluetoothShort
        }
    }

    /// The new words come into focus over the page's crossfade; the old ones
    /// are gone in half of it, so the two are never read at once.
    private var wordSwap: AnyTransition {
        .asymmetric(
            insertion: AnyTransition(.blurReplace).animation(CashuMotion.crossFade),
            removal: AnyTransition(.blurReplace).animation(.easeOut(duration: 0.1))
        )
    }

    var body: some View {
        // Always the button, taking taps only when there is something to fix:
        // trading a button for a plain view would swap the whole line.
        Button(action: handleSetupTap) { content }
            .buttonStyle(NearbyRadarButtonStyle())
            .allowsHitTesting(model.isSetup)
            .padding(.top, -Self.overlapAbove)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(model.isSetup ? NearbyCopy.nearbyOffAccessibility : lineText)
            .accessibilityHint(model.isSetup ? model.setupTitle : "")
            .accessibilityAddTraits(model.isSetup ? .isButton : [])
            .accessibilityRemoveTraits(model.isSetup ? [] : .isButton)
            .accessibilityInputLabels(
                model.isSetup ? [actionTitle, model.setupTitle, NearbyCopy.nearbyRowLabel] : []
            )
            .accessibilityIdentifier(model.isSetup ? "bitchatNearbySetup" : "bitchatReceiveIndicator")
    }

    private var content: some View {
        ZStack {
            HStack(spacing: 8) {
                NearbyReceiveRings(face: ringsFace, size: ringsSize)
                line
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .id(lineText)
                    .transition(wordSwap)
            }
            // Under Reduce Motion the rings don't slide to meet a new line:
            // the old line fades out, then the new one in, rings and all.
            .id(reduceMotion ? lineText : "")
            .transition(reduceMotion ? SharedAxis.fadeThrough : .identity)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, Self.roomAbove)
        .padding(.bottom, Self.roomBelow)
        .contentShape(Rectangle())
        // A shorter line recentres, and the rings move to meet it on the
        // words' own clock.
        .animation(reduceMotion ? nil : CashuMotion.crossFade, value: lineText)
    }

    private var ringsFace: NearbyReceiveRings.Face {
        switch model.face {
        case .visible: return .visible
        case .connected: return .connected
        case .needsPermission, .bluetoothOff: return .off
        }
    }

    private var lineText: String {
        switch model.face {
        case .visible: return NearbyCopy.visibleNearbyAs(model.name)
        case .connected: return model.overline
        case .needsPermission, .bluetoothOff: return "\(NearbyCopy.nearbyOff) \(actionTitle)"
        }
    }

    @ViewBuilder
    private var line: some View {
        switch model.face {
        case .visible:
            Text("\(NearbyCopy.visibleNearbyAsPrefix) \(Text(model.name).fontWeight(.semibold).foregroundStyle(.primary))")
        case .connected:
            Text(model.overline)
        case .needsPermission, .bluetoothOff:
            Text("\(NearbyCopy.nearbyOff) \(Text(actionTitle).fontWeight(.semibold).foregroundStyle(.primary).underline())")
        }
    }

    private func handleSetupTap() {
        guard model.isSetup else { return }
        HapticFeedback.selection()
        switch model.face {
        case .needsPermission:
            if permissionDenied {
                openSettings()
            } else {
                onPermissionAction()
            }
        case .bluetoothOff:
            openSettings()
        case .visible, .connected:
            break
        }
    }

    private func openSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}

/// The off face's press: the field and line dim together while held.
/// Opacity only, so it stays under Reduce Motion.
private struct NearbyRadarButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.6 : 1)
            .animation(CashuMotion.press(isPressed: configuration.isPressed), value: configuration.isPressed)
    }
}

/// The receive side's radar: the pay radar's two hairline rings, small, with
/// you as its ink dot at the centre. Off, the rings and you are dim and still.
/// Visible, a ring of ink leaves you and fades every 1.3 s (two rings, each
/// taking 2.6 s, half a period apart): the pay radar sweeps because the payer
/// is looking, these rings go out because you are being found. Connected, the
/// rings rest and the payer shows as a dot on the outer ring: movement is for
/// looking, stillness for found. Reduce Motion keeps every face and drops the
/// rings that leave you.
struct NearbyReceiveRings: View {
    enum Face: Equatable { case off, visible, connected }

    let face: Face
    let size: CGFloat

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// The rings, as fractions of the picture's width.
    static let ringFractions: [CGFloat] = [0.5, 0.95]
    static let ringWidth: CGFloat = 0.75
    static let ringOpacityOff: Double = 0.16
    static let ringOpacityLive: Double = 0.26
    /// You: the pay radar's 12 pt ink dot over a 28 pt halo of the same ink.
    static let youDotSize: CGFloat = 12
    static let youHaloSize: CGFloat = 28
    static let youHaloOpacity: Double = 0.12
    /// You and your halo, while payers can't see this phone.
    static let youOffOpacity: Double = 0.45
    static let pulsePeriod: Double = 2.6
    static let pulseStart: CGFloat = 10
    static let pulsePeak: Double = 0.55
    /// Each ring fades in over this share of its run, so it grows out of you
    /// rather than appearing at full strength.
    static let pulseFadeIn: Double = 0.08
    /// The payer, up and to the right on the outer ring.
    static let payerDegrees: Double = -35
    static let payerDotSize: CGFloat = 8
    /// A ground of the page's colour, so the outer ring stops short of the payer.
    static let payerGroundSize: CGFloat = 14

    private var live: Bool { face != .off }

    /// When the rings began: the first leaves you the moment you turn visible,
    /// and the second follows half a period later.
    @State private var pulsesSince = Date()

    /// The drawing at 84 pt, scaled to `size`; the dots keep a floor so they
    /// still read at a line's height, and your halo stays inside the inner ring.
    private var scale: CGFloat { size / 84 }
    private var youDot: CGFloat { max(5, Self.youDotSize * scale) }
    private var youHalo: CGFloat {
        min(max(10, Self.youHaloSize * scale), size * (Self.ringFractions.first ?? 0.5) - 1.5)
    }
    private var pulseStartRadius: CGFloat { Self.pulseStart * scale }
    /// Smaller than you at every size, as on the pay radar's own scale.
    private var payerDot: CGFloat { max(4, Self.payerDotSize * scale) }
    private var payerGround: CGFloat { max(7, Self.payerGroundSize * scale) }

    var body: some View {
        ZStack {
            ForEach(Self.ringFractions, id: \.self) { fraction in
                Circle()
                    .stroke(Color.primary.opacity(live ? Self.ringOpacityLive : Self.ringOpacityOff), lineWidth: Self.ringWidth)
                    .frame(width: size * fraction, height: size * fraction)
            }

            // The rings and the payer stay in the picture and only change
            // strength, so they move with it when the line recentres.
            if !reduceMotion {
                pulses.opacity(face == .visible ? 1 : 0)
            }

            Circle()
                .fill(Color.primary.opacity(Self.youHaloOpacity))
                .frame(width: youHalo, height: youHalo)
                .opacity(live ? 1 : 0.4)
            Circle()
                .fill(Color.primary)
                .frame(width: youDot, height: youDot)
                .opacity(live ? 1 : Self.youOffOpacity)

            payer.opacity(face == .connected ? 1 : 0)
        }
        .frame(width: size, height: size)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: face)
        .onChange(of: face) { _, newFace in
            if newFace == .visible { pulsesSince = .now }
        }
        .accessibilityHidden(true)
    }

    /// A ring's strength at `phase` (0 as it leaves you, 1 at the outer ring):
    /// it fades in over the first 8% and is mostly gone by the time it slows.
    static func pulseOpacity(phase: Double) -> Double {
        let rise = min(max(phase / pulseFadeIn, 0), 1)
        let fadeIn = rise * rise * (3 - 2 * rise)
        return pulsePeak * fadeIn * (1 - phase) * (1 - phase)
    }

    /// How far out a ring is at `phase`: a cubic ease-out.
    static func pulseReach(phase: Double) -> Double {
        1 - pow(1 - phase, 3)
    }

    /// Two rings of ink leaving you, easing out as they spread to the outer ring.
    private var pulses: some View {
        TimelineView(.animation(paused: face != .visible)) { timeline in
            let laps = max(0, timeline.date.timeIntervalSince(pulsesSince)) / Self.pulsePeriod
            Canvas { context, canvasSize in
                let center = CGPoint(x: canvasSize.width / 2, y: canvasSize.height / 2)
                let outer = size * (Self.ringFractions.last ?? 0.95) / 2
                for index in 0..<2 {
                    // The second ring waits its half period before its first run.
                    let run = laps - Double(index) * 0.5
                    guard run >= 0 else { continue }
                    let phase = run.truncatingRemainder(dividingBy: 1)
                    let radius = pulseStartRadius + (outer - pulseStartRadius) * CGFloat(Self.pulseReach(phase: phase))
                    let ring = Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
                    context.stroke(ring, with: .color(Color.primary.opacity(Self.pulseOpacity(phase: phase))), lineWidth: 1)
                }
            }
        }
    }

    /// The payer's dot on the outer ring.
    private var payer: some View {
        let radians = Self.payerDegrees * .pi / 180
        let outer = size * (Self.ringFractions.last ?? 0.95) / 2
        return ZStack {
            Circle()
                .fill(Color(.systemBackground))
                .frame(width: payerGround, height: payerGround)
            Circle()
                .fill(Color.primary)
                .frame(width: payerDot, height: payerDot)
        }
        .offset(x: cos(radians) * outer, y: sin(radians) * outer)
    }
}

/// Nearby's row on the Cashu Request page, the first in the page's box: the
/// name payers see, which opens the name sheet. Shown only while payers can
/// see this phone; without Bluetooth the radar above asks for it instead.
struct NearbyReceiveRow: View {
    let model: NearbyReceiveRowModel
    let onWillEditName: () -> Void
    let onRename: (String) -> Void

    @State private var showNameSheet = false

    var body: some View {
        PaymentMetadataRow(
            label: NearbyCopy.nearbyName,
            value: model.name,
            hint: NearbyCopy.editNameHint,
            action: model.isEditable ? editName : nil
        )
        // Voice Control: "Tap Edit" works as it did beside the name.
        .accessibilityInputLabels(
            model.isEditable
                ? [NearbyCopy.edit, NearbyCopy.editName, NearbyCopy.nearbyName]
                : [NearbyCopy.nearbyName]
        )
        .accessibilityIdentifier("bitchatEditName")
        .onChange(of: model.face) { oldFace, newFace in
            guard newFace == .connected, oldFace != .connected else { return }
            HapticFeedback.selection()
            AccessibilityNotification.Announcement(model.overline).post()
        }
        .onChange(of: model.isEditable) { _, editable in
            if !editable { showNameSheet = false }
        }
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(name: model.name, onSave: onRename)
        }
    }

    private func editName() {
        HapticFeedback.selection()
        onWillEditName()
        showNameSheet = true
    }
}

/// Edits the name payers see: one field at the top of a full-height sheet, with
/// the keyboard up as it opens. Done or Save keeps the name and closes the
/// sheet; X or swiping it down leaves the name as it was. Full height because
/// the request page is a full-screen cover, and on a device iOS leaves a
/// shorter sheet over one out of the accessibility tree.
struct NearbyNameEditSheet: View {
    let name: String
    let onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                NearbyNameField(name: name, focusesOnAppear: true) { saved in
                    onSave(saved)
                    dismiss()
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle(NearbyCopy.nearbyName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .walletSheetSurface(fillsScreen: true)
        .accessibilityIdentifier("bitchatNameSheet")
    }
}

/// Full-screen receive status for a Nearby payment, raised over `CashuRequestDetailView`
/// only once ecash is actually arriving.
struct NearbyReceiveOverlayView: View {
    let state: BitchatReceiveState
    let successAmountLabel: String?
    let successMintName: String?
    let onSuccessDone: () -> Void
    let onRetry: () -> Void

    var body: some View {
        let phase: PaymentStatusView.Phase = {
            switch state.phase {
            case .success:
                return .success
            case .failure:
                return .failure(
                    message: state.message ?? NearbyCopy.receiveFailedFallback,
                    isCaution: false,
                    isTerminal: false
                )
            default:
                return .processing
            }
        }()

        let processingTitle: String = {
            switch state.phase {
            case .receiving: return NearbyCopy.receiving
            case .validating: return NearbyCopy.checking
            case .redeeming: return NearbyCopy.securing
            case .converting: return NearbyCopy.moving
            default: return NearbyCopy.processing
            }
        }()

        var rows: [PaymentStatusView.DetailRow] = []
        if state.phase == .success {
            if let successAmountLabel {
                rows.append(.init(label: NearbyCopy.amount, isAmount: true, value: successAmountLabel))
            }
            if let successMintName {
                rows.append(.init(label: NearbyCopy.mint, value: successMintName))
            }
        }

        return PaymentStatusView(
            details: rows,
            phase: phase,
            processingTitle: processingTitle,
            successTitle: NearbyCopy.received,
            failureTitle: NearbyCopy.paymentFailed,
            onDone: onSuccessDone,
            onRetry: onRetry
        )
        .background(Color(.systemBackground).ignoresSafeArea())
        .accessibilityIdentifier("bitchatReceiveOverlay")
    }
}
