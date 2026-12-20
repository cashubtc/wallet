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

/// Nearby on the Cashu Request page, under the QR: a field of dots with you
/// at the centre, and one line under it saying whether payers can see this
/// phone. Visible, rings of light spread out from you every 1.3 s; once a
/// payer connects the field holds still and their name takes the line. While
/// Bluetooth needs permission or is off the field is still and dim, and the
/// field and the line are one button that fixes it ("Nearby is off. Allow
/// Bluetooth"). The face changes in place, so the page never jumps.
struct NearbyReceiveRadar: View {
    let model: NearbyReceiveRowModel
    let permissionDenied: Bool
    let onPermissionAction: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    static let fieldHeight: CGFloat = 84
    static let avatarSize: CGFloat = 44
    /// The canvas ring around you, so the dots stop short of the monogram.
    static let avatarRing: CGFloat = 4
    /// You, while payers can't see this phone.
    static let offOpacity: Double = 0.45

    private var inPlace: Animation {
        reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade
    }

    /// What tapping the off face does, said on the line.
    private var actionTitle: String {
        switch model.face {
        case .bluetoothOff: return NearbyCopy.turnOnBluetoothShort
        case .needsPermission where permissionDenied: return NearbyCopy.openSettingsShort
        default: return NearbyCopy.allowBluetoothShort
        }
    }

    var body: some View {
        if model.isSetup {
            Button(action: handleSetupTap) { content }
                .buttonStyle(NearbyRadarButtonStyle())
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(NearbyCopy.nearbyOffAccessibility)
                .accessibilityHint(model.setupTitle)
                .accessibilityAddTraits(.isButton)
                .accessibilityInputLabels([actionTitle, model.setupTitle, NearbyCopy.nearbyRowLabel])
                .accessibilityIdentifier("bitchatNearbySetup")
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(lineText)
                .accessibilityIdentifier("bitchatReceiveIndicator")
        }
    }

    private var content: some View {
        VStack(spacing: 8) {
            ZStack {
                NearbyDotField(face: fieldFace)
                MintAvatarView(iconUrl: nil, name: model.name, size: Self.avatarSize)
                    .padding(Self.avatarRing)
                    .background(Circle().fill(Color(.systemBackground)))
                    .opacity(model.isSetup ? Self.offOpacity : 1)
                    .animation(inPlace, value: model.isSetup)
            }
            .frame(height: Self.fieldHeight)

            line
                .font(.footnote)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .contentTransition(.opacity)
                .animation(inPlace, value: model.face)
                .animation(inPlace, value: actionTitle)
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
    }

    private var fieldFace: NearbyDotField.Face {
        switch model.face {
        case .visible: return .ripples
        case .connected: return .still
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
private struct NearbyRadarButtonStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.6 : 1)
            .animation(reduceMotion ? nil : CashuMotion.press(isPressed: configuration.isPressed), value: configuration.isPressed)
    }
}

/// The dots behind you, 11 pt apart, fading out towards the field's edges.
/// Off, they are dim and still. Visible, two rings of full ink spread from
/// the centre and fade, each taking 2.6 s, half a period apart. Connected,
/// they hold still at the visible strength. Reduce Motion keeps the visible
/// strength and drops the rings.
struct NearbyDotField: View {
    enum Face: Equatable { case off, ripples, still }

    let face: Face

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    static let spacing: CGFloat = 11
    static let dotRadius: CGFloat = 1.3
    /// Dot ink when off, and when payers can see this phone.
    static let offOpacity: Double = 0.2
    static let liveOpacity: Double = 0.4
    /// Each ring: from 20 pt out by 180 pt, its light 22 pt either side.
    static let period: Double = 2.6
    static let ringStart: CGFloat = 20
    static let ringTravel: CGFloat = 180
    static let ringBand: CGFloat = 22
    static let ringPeak: Double = 0.9

    private var ripples: Bool { face == .ripples && !reduceMotion }

    var body: some View {
        TimelineView(.animation(paused: !ripples)) { timeline in
            let seconds = timeline.date.timeIntervalSinceReferenceDate
            Canvas { context, size in
                draw(in: &context, size: size, seconds: ripples ? seconds : nil)
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: face)
        .accessibilityHidden(true)
    }

    private func draw(in context: inout GraphicsContext, size: CGSize, seconds: Double?) {
        let columns = Int(size.width / Self.spacing)
        let rows = Int(size.height / Self.spacing)
        guard columns > 0, rows > 0 else { return }
        let origin = CGPoint(
            x: (size.width - CGFloat(columns - 1) * Self.spacing) / 2,
            y: (size.height - CGFloat(rows - 1) * Self.spacing) / 2
        )
        let center = CGPoint(x: size.width / 2, y: size.height / 2)
        let base = face == .off ? Self.offOpacity : Self.liveOpacity
        // Two rings, half a period apart, each easing out as it spreads.
        let rings: [(radius: CGFloat, strength: Double)] = seconds.map { seconds in
            (0..<2).map { index in
                let phase = (seconds / Self.period + Double(index) * 0.5).truncatingRemainder(dividingBy: 1)
                let eased = 1 - pow(1 - phase, 4)
                return (Self.ringStart + Self.ringTravel * CGFloat(eased), Self.ringPeak * (1 - eased))
            }
        } ?? []

        for row in 0..<rows {
            for column in 0..<columns {
                let point = CGPoint(
                    x: origin.x + CGFloat(column) * Self.spacing,
                    y: origin.y + CGFloat(row) * Self.spacing
                )
                let dx = point.x - center.x
                let dy = point.y - center.y
                // Full strength in the middle, gone by the field's edge.
                let reach = sqrt(pow(dx / (size.width * 0.6), 2) + pow(dy / (size.height * 0.7), 2))
                let edgeFade = reach < 0.3 ? 1 : max(0, 1 - (reach - 0.3) / 0.7)
                var opacity = base * Double(edgeFade)
                let distance = sqrt(dx * dx + dy * dy)
                for ring in rings {
                    let light = max(0, 1 - abs(distance - ring.radius) / Self.ringBand)
                    opacity += (1 - opacity) * Double(light) * ring.strength
                }
                guard opacity > 0.01 else { continue }
                let dot = CGRect(
                    x: point.x - Self.dotRadius,
                    y: point.y - Self.dotRadius,
                    width: Self.dotRadius * 2,
                    height: Self.dotRadius * 2
                )
                context.fill(Path(ellipseIn: dot), with: .color(Color.primary.opacity(opacity)))
            }
        }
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

/// Edits the name payers see: one field, fitted to its height on the app's
/// solid compact surface (as the mint and unit pickers), with the keyboard up
/// as it opens. Done or Save keeps the name and closes the sheet; like the
/// app's other small sheets it has no X, and swiping it down leaves the name
/// as it was.
struct NearbyNameEditSheet: View {
    let name: String
    let onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        NavigationStack {
            NearbyNameField(name: name, focusesOnAppear: true) { saved in
                onSave(saved)
                dismiss()
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .contentFitMeasured { contentHeight = $0 }
            .navigationTitle(NearbyCopy.nearbyName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
        }
        .contentFitDetent(contentHeight, estimate: 96)
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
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
