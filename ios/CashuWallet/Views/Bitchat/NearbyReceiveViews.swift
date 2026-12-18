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

    /// Phases that raise the full-screen receive overlay. `.connected` stays on the
    /// request screen so the receiver can read the safety code aloud from the pill.
    var raisesNearbyOverlay: Bool {
        isNearbyTransferActive || self == .success || self == .failure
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
        case .connected:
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
            let base = NearbyCopy.connected(senderName: senderNickname)
            if !safetyCode.isEmpty {
                return "\(base). \(NearbyCopy.safetyCode) \(NearbyCopy.spokenCode(safetyCode))"
            }
            return base
        case .needsPermission:
            return NearbyCopy.allowBluetooth
        case .bluetoothOff:
            return NearbyCopy.turnOnBluetooth
        case .hidden:
            return ""
        }
    }
}

/// The calm pill under a Cashu Request's QR: shows your nearby name (tappable to edit),
/// switches to a warm tint with "<Sender> connected · 243 593" while a payer is connected,
/// or asks to allow/enable Bluetooth when needed. Hidden on hardware without BLE.
struct NearbyReceivePill: View {
    @ObservedObject var coordinator: BitchatPaymentCoordinator
    let onPermissionAction: () -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var state: BitchatReceiveState { coordinator.receiveState }
    private var kind: NearbyIndicatorKind { state.indicatorKind }

    var body: some View {
        Group {
            if kind != .hidden {
                pillButton
                    .transition(.opacity)
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: kind)
        .onChange(of: kind) { _, newKind in
            if newKind == .senderConnected {
                HapticFeedback.selection()
            }
        }
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(
                name: coordinator.localNickname,
                onSave: { coordinator.updateLocalNickname($0) }
            )
            .presentationDetents([.height(220)])
            .presentationDragIndicator(.visible)
        }
    }

    @ViewBuilder
    private var pillButton: some View {
        let isActive = kind == .senderConnected
        let isTappable = kind == .advertising || kind == .needsPermission || kind == .bluetoothOff

        let content = HStack(spacing: 8) {
            Image(systemName: iconName)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(isActive ? Color.orange : Color.secondary)
                .accessibilityHidden(true)

            pillText
                .lineLimit(1)
                .truncationMode(.tail)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(
            Capsule()
                .fill(isActive ? Color.orange.opacity(0.12) : Color(.secondarySystemFill))
        )

        if isTappable {
            Button(action: handleTap) { content }
                .buttonStyle(.plain)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(state.indicatorAccessibilityLabel)
                .accessibilityIdentifier("bitchatReceiveIndicator")
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(state.indicatorAccessibilityLabel)
                .accessibilityIdentifier("bitchatReceiveIndicator")
        }
    }

    private var iconName: String {
        switch kind {
        case .needsPermission, .bluetoothOff:
            return NearbyIcon.bluetoothOffSystemName
        default:
            return NearbyIcon.systemName
        }
    }

    @ViewBuilder
    private var pillText: some View {
        switch kind {
        case .advertising:
            Text(state.localNickname)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
        case .senderConnected:
            HStack(spacing: 4) {
                Text(NearbyCopy.connected(senderName: state.senderNickname))
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.primary)
                if !state.safetyCode.isEmpty {
                    Text("·")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Text(state.safetyCode)
                        .font(.system(.footnote, design: .monospaced).weight(.semibold))
                        .foregroundStyle(.primary)
                }
            }
        case .needsPermission:
            Text(NearbyCopy.allowBluetooth)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
        case .bluetoothOff:
            Text(NearbyCopy.turnOnBluetooth)
                .font(.footnote.weight(.medium))
                .foregroundStyle(.secondary)
        case .hidden:
            EmptyView()
        }
    }

    private func handleTap() {
        HapticFeedback.selection()
        switch kind {
        case .advertising:
            coordinator.refreshIdentityMetadata()
            showNameSheet = true
        case .needsPermission:
            if coordinator.permissionDenied {
                openSettings()
            } else {
                onPermissionAction()
            }
        case .bluetoothOff:
            openSettings()
        case .senderConnected, .hidden:
            break
        }
    }

    private func openSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}

private struct NearbyNameEditSheet: View {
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
