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

    var indicatorAccessibilityLabel: String {
        switch indicatorKind {
        case .advertising:
            return NearbyCopy.visibleAs(localNickname)
        case .senderConnected:
            return "\(NearbyCopy.visibleAs(localNickname)). \(NearbyCopy.connected(senderName: senderNickname))"
        case .needsPermission:
            return NearbyCopy.allowBluetooth
        case .bluetoothOff:
            return NearbyCopy.turnOnBluetooth
        case .hidden:
            return ""
        }
    }
}

/// The card under a Cashu Request's QR: "Visible nearby as" over your name in a
/// large style, with Edit, and a breathing dot while visible; once a payer has
/// connected, who it is under the name. Setup states (permission, Bluetooth
/// off) keep the compact prompt and its wording. Hidden on hardware without BLE.
struct NearbyReceiveCard: View {
    let state: BitchatReceiveState
    /// Your saved name, for when the session hasn't announced one yet.
    let fallbackName: String
    let permissionDenied: Bool
    let onWillEditName: () -> Void
    let onRename: (String) -> Void
    let onPermissionAction: () -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var kind: NearbyIndicatorKind { state.indicatorKind }

    var body: some View {
        Group {
            switch kind {
            case .advertising, .senderConnected:
                identityCard
                    .transition(.opacity)
            case .needsPermission, .bluetoothOff:
                setupPrompt
                    .transition(.opacity)
            case .hidden:
                EmptyView()
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: kind)
        .onChange(of: kind) { _, newKind in
            if newKind == .senderConnected {
                HapticFeedback.selection()
            }
        }
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(name: displayName, onSave: onRename)
            .presentationDetents([.height(220)])
            .presentationDragIndicator(.visible)
        }
    }

    private var displayName: String {
        let live = state.localNickname.trimmingCharacters(in: .whitespacesAndNewlines)
        return live.isEmpty ? fallbackName : live
    }

    private var identityCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            NearbyIdentityHeader(
                caption: NearbyCopy.visibleNearbyAs,
                name: displayName,
                accessibilityLabel: state.indicatorAccessibilityLabel,
                onEdit: kind == .advertising ? {
                    HapticFeedback.selection()
                    onWillEditName()
                    showNameSheet = true
                } : nil
            ) {
                NearbyBreathingDot(breathes: kind == .advertising)
            }

            if kind == .senderConnected {
                Text(NearbyCopy.connected(senderName: state.senderNickname))
                    .cashuText(.metadata)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .accessibilityHidden(true)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(Color(.secondarySystemFill).opacity(0.5))
        )
        .accessibilityIdentifier("bitchatReceiveIndicator")
    }

    private var setupPrompt: some View {
        Button(action: handleSetupTap) {
            HStack(spacing: 8) {
                Image(systemName: NearbyIcon.bluetoothOffSystemName)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)

                Text(kind == .needsPermission ? NearbyCopy.allowBluetooth : NearbyCopy.turnOnBluetooth)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.tail)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(Capsule().fill(Color(.secondarySystemFill)))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(state.indicatorAccessibilityLabel)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("bitchatReceiveIndicator")
    }

    private func handleSetupTap() {
        HapticFeedback.selection()
        switch kind {
        case .needsPermission:
            if permissionDenied {
                openSettings()
            } else {
                onPermissionAction()
            }
        case .bluetoothOff:
            openSettings()
        case .advertising, .senderConnected, .hidden:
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
        withAnimation(.easeInOut(duration: 1.4).repeatForever(autoreverses: true)) {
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
