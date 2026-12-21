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

/// Nearby's status line on the Cashu Request page: "Visible nearby", or who
/// connected, beside the breathing dot, centred over the page's box of rows.
/// Absent while Bluetooth needs permission or is off.
struct NearbyReceiveStatusLine: View {
    let model: NearbyReceiveRowModel

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Half the status line's x-height, so the dot sits on the lowercase letters.
    @ScaledMetric(relativeTo: .footnote) private var dotLift: CGFloat = 3.5

    private var inPlace: Animation {
        reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            NearbyBreathingDot(breathes: model.breathes)
                .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + dotLift }
            Text(model.face == .connected ? model.overline : NearbyCopy.visibleNearby)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .contentTransition(.opacity)
                .animation(inPlace, value: model.face)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("bitchatReceiveIndicator")
    }
}

/// Nearby's row on the Cashu Request page, the first in the page's box: the
/// name payers see, which opens the name sheet. While Bluetooth needs
/// permission or is off, the row asks for it instead.
struct NearbyReceiveRow: View {
    let model: NearbyReceiveRowModel
    let permissionDenied: Bool
    let onWillEditName: () -> Void
    let onRename: (String) -> Void
    let onPermissionAction: () -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        // One view for both faces, so the box sees a single row that changes
        // its words in place.
        ZStack {
            if model.isSetup {
                PaymentMetadataRow(
                    label: NearbyCopy.nearbyRowLabel,
                    value: model.face == .bluetoothOff ? NearbyCopy.turnOnBluetoothShort : NearbyCopy.allowBluetoothShort,
                    symbol: "chevron.right",
                    hint: model.setupTitle,
                    action: handleSetupTap
                )
                .accessibilityInputLabels([model.setupTitle, NearbyCopy.nearbyRowLabel])
                .accessibilityIdentifier("bitchatNearbySetup")
                .transition(.opacity)
            } else {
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
                .transition(.opacity)
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: model.isSetup)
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

/// A small ink dot that breathes while this phone is visible nearby, and holds
/// still once a payer has connected or under Reduce Motion.
struct NearbyBreathingDot: View {
    let breathes: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dim = false

    var body: some View {
        Circle()
            .fill(Color.primary)
            .frame(width: 8, height: 8)
            .opacity(breathes && !reduceMotion && dim ? 0.3 : 1)
            .accessibilityHidden(true)
            .onAppear { restart() }
            .onChange(of: breathes) { _, _ in restart() }
            .onChange(of: reduceMotion) { _, _ in restart() }
    }

    private func restart() {
        guard breathes && !reduceMotion else {
            dim = false
            return
        }
        withAnimation(CashuMotion.waitingPulse) {
            dim = true
        }
    }
}

/// Edits your Nearby name. Sized to its field, on the same compact surface as
/// the request's Mint and Unit sheets, with the keyboard up from the start.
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
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .contentFitMeasured { contentHeight = $0 }
            .navigationTitle(NearbyCopy.sheetTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
        }
        .contentFitDetent(contentHeight, estimate: 110)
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
