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

/// The Nearby row on a Cashu Request, in its own grouped section: a breathing
/// dot and "Visible nearby as" over your name, with Edit. Once a payer has
/// connected their name takes the overline and the dot holds still. When
/// Bluetooth needs permission or is off, the row is the prompt to fix it.
struct NearbyReceiveRow: View {
    let model: NearbyReceiveRowModel
    let permissionDenied: Bool
    let onWillEditName: () -> Void
    let onRename: (String) -> Void
    let onPermissionAction: () -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    /// Half the overline's x-height, so the dot sits on the lowercase letters.
    @ScaledMetric(relativeTo: .subheadline) private var dotLift: CGFloat = 4

    private var inPlace: Animation {
        reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade
    }

    var body: some View {
        // The identity and the setup prompt trade places in one spot; the
        // section eases to the new row's height.
        ZStack(alignment: .topLeading) {
            if model.isSetup {
                setupRow
                    .transition(.opacity)
            } else {
                identityRow
                    .transition(.opacity)
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: model.isSetup)
        .onChange(of: model.face) { oldFace, newFace in
            guard newFace == .connected, oldFace != .connected else { return }
            HapticFeedback.selection()
            AccessibilityNotification.Announcement(model.overline).post()
        }
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(name: model.name, onSave: onRename)
                .presentationDetents([.height(220)])
                .presentationDragIndicator(.visible)
        }
        .accessibilityIdentifier("bitchatReceiveIndicator")
    }

    private var identityRow: some View {
        Button {
            HapticFeedback.selection()
            onWillEditName()
            showNameSheet = true
        } label: {
            // At accessibility sizes Edit moves under the name, as a cell's
            // trailing text does, so neither is squeezed.
            let layout = dynamicTypeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
            layout {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        NearbyBreathingDot(breathes: model.breathes)
                            // Centred on the overline's first line, however
                            // large the text and however many lines it wraps to.
                            .alignmentGuide(.firstTextBaseline) { $0[VerticalAlignment.center] + dotLift }
                        Text(model.overline)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .contentTransition(.opacity)
                            .animation(inPlace, value: model.overline)
                    }
                    Text(model.name)
                        .cashuText(.title)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                        .contentTransition(.opacity)
                        .animation(inPlace, value: model.name)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .multilineTextAlignment(.leading)
                .accessibilityHidden(true)

                // Beside the name it is held in place while connected, so
                // nothing moves; stacked under it, it gives its line back.
                if model.isEditable || !dynamicTypeSize.isAccessibilitySize {
                    Text(NearbyCopy.edit)
                        .cashuText(.textLink)
                        .foregroundStyle(.secondary)
                        .opacity(model.isEditable ? 1 : 0)
                        .animation(inPlace, value: model.isEditable)
                        .transition(.opacity)
                        .accessibilityHidden(true)
                }
            }
            .padding(.horizontal, InsetGroupedMetrics.rowInset)
            .padding(.vertical, 14)
            .frame(minHeight: InsetGroupedMetrics.minimumRowHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(InsetGroupedRowButtonStyle())
        .allowsHitTesting(model.isEditable)
        .accessibilityLabel(model.accessibilityLabel)
        .accessibilityValue(model.accessibilityValue)
        .accessibilityHint(model.isEditable ? NearbyCopy.editNameHint : "")
        .accessibilityInputLabels(model.isEditable ? [NearbyCopy.edit, NearbyCopy.editName] : [model.accessibilityLabel])
        .accessibilityRemoveTraits(model.isEditable ? [] : .isButton)
    }

    private var setupRow: some View {
        Button(action: handleSetupTap) {
            HStack(spacing: 12) {
                Image(systemName: NearbyIcon.bluetoothOffSystemName)
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)

                Text(model.setupTitle)
                    .cashuText(.body)
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentTransition(.opacity)
                    .animation(inPlace, value: model.setupTitle)

                InsetGroupedChevron()
            }
            .padding(.horizontal, InsetGroupedMetrics.rowInset)
            .padding(.vertical, InsetGroupedMetrics.rowVerticalPadding)
            .frame(minHeight: InsetGroupedMetrics.minimumRowHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(InsetGroupedRowButtonStyle())
        .accessibilityLabel(model.setupTitle)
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

struct NearbyNameEditSheet: View {
    let name: String
    let onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                NearbyNameField(name: name) { saved in
                    onSave(saved)
                    dismiss()
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)

                Spacer(minLength: 0)
            }
            .navigationTitle(NearbyCopy.sheetTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton()
                }
            }
        }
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
