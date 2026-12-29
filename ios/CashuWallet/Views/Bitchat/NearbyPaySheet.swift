import SwiftUI
import UIKit

/// Pay a phone close by (Send's "Nearby" method), over the Bitchat BLE mesh.
/// Hosted in the shell's flow sheet as `WalletSheet.nearbyPay`.
struct NearbyPaySheet: View {
    let onClose: () -> Void

    @EnvironmentObject private var walletManager: WalletManager
    @ObservedObject private var coordinator = BitchatPaymentCoordinator.shared
    @ObservedObject private var settings = SettingsManager.shared
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// A receipt or failure outlives the BLE session it came from.
    @State private var terminalState: BitchatSendState?
    @State private var lastOffer: NearbyPaymentRequest?

    // Per-offer pay draft
    @State private var payStep: NearbyPayStep = .confirm
    @State private var typedAmount = AmountEntry()
    @State private var selectedMint: MintInfo?
    @State private var draftOfferKey: String?

    @State private var compactHeight: CGFloat = 320

    private var effectiveState: BitchatSendState {
        let live = coordinator.sendState
        if live.phase == .success || live.phase == .failure {
            return live
        }
        return terminalState ?? live
    }

    private var face: NearbyFace {
        NearbyPresentation.face(for: effectiveState.phase, submitting: coordinator.isSending)
    }

    private var isCompact: Bool {
        NearbyPresentation.usesCompactSheet(for: effectiveState.phase)
    }

    private var isDismissLocked: Bool {
        NearbyPresentation.locksDismissal(for: effectiveState.phase) || coordinator.isSending
    }

    private var currentOffer: NearbyPaymentRequest? {
        effectiveState.confirmedOffer ?? lastOffer
    }

    var body: some View {
        NavigationStack {
            ZStack {
                switch face {
                case .setup:
                    NearbySetupView(
                        phase: effectiveState.phase,
                        permissionDenied: coordinator.permissionDenied,
                        walletStarting: effectiveState.error == NearbyCopy.walletStarting,
                        onAllowBluetooth: {
                            coordinator.requestBluetoothAuthorization()
                        },
                        onOpenAppSettings: openAppSettings,
                        onCheckAgain: {
                            coordinator.startScanning()
                        }
                    )
                    .contentFitMeasured { compactHeight = $0 }
                    .transition(.opacity)

                case .nearby:
                    NearbyListView(
                        state: effectiveState,
                        localName: localName,
                        useBitcoinSymbol: settings.useBitcoinSymbol,
                        onSelect: { coordinator.selectReceiver(requestId: $0) },
                        onCancelConnect: { coordinator.returnToNearbyList() },
                        onRename: { coordinator.updateLocalNickname($0) }
                    )
                    .transition(.opacity)

                case .verify:
                    if let offer = effectiveState.selectedRequest {
                        NearbyPayerEmojiCheckView(
                            offer: offer,
                            indexes: effectiveState.emojiIndexes,
                            onMatch: { coordinator.confirmEmojiMatch() },
                            onStop: { coordinator.stopEmojiCheck() }
                        )
                        // One check per offer and session: a new code mounts fresh.
                        .id(effectiveState.emojiIndexes)
                        .transition(.opacity)
                    }

                case .pay:
                    if let offer = currentOffer {
                        NearbyPayView(
                            offer: offer,
                            step: $payStep,
                            typedAmount: $typedAmount,
                            selectedMint: $selectedMint,
                            submitting: coordinator.isSending,
                            onPay: { amountSats, mintUrl in
                                coordinator.submitSend(
                                    amountSats: amountSats,
                                    mintUrl: mintUrl
                                )
                            }
                        )
                        .transition(.opacity)
                    }

                case .status:
                    NearbyStatusView(
                        state: effectiveState,
                        mints: walletManager.mints,
                        useBitcoinSymbol: settings.useBitcoinSymbol,
                        onDone: onClose,
                        onRetry: {
                            terminalState = nil
                            draftOfferKey = nil
                            lastOffer = nil
                            if coordinator.sendState.phase == .failure {
                                coordinator.returnToNearbyList()
                            } else {
                                coordinator.startScanning()
                            }
                        }
                    )
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
                }
            }
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: face)
            .navigationTitle(NearbyCopy.sheetTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                if face != .status {
                    ToolbarItem(placement: .topBarLeading) {
                        Button(action: handleLeadingAction) {
                            // X turns into the back arrow while a phone connects.
                            Image(systemName: leadingIconName)
                                .contentTransition(.symbolEffect(.replace))
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel(leadingAccessibilityLabel)
                        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: leadingIconName)
                    }
                }
            }
        }
        .interactiveDismissDisabled(isDismissLocked)
        .presentationDetents(isCompact ? [.height(max(compactHeight + 56, 260))] : [.large])
        .presentationDragIndicator(.visible)
        .walletSheetSurface(fillsScreen: !isCompact)
        .accessibilityIdentifier("bitchatSheet")
        .onAppear {
            if terminalState == nil && !coordinator.isSending {
                coordinator.startScanning()
            }
        }
        .onDisappear {
            let phase = coordinator.sendState.phase
            if !coordinator.isSending && NearbyPresentation.releasesInBackground(for: phase) {
                coordinator.stopScanning()
            }
        }
        .onChange(of: scenePhase) { _, newPhase in
            switch newPhase {
            case .active:
                if terminalState == nil && !coordinator.isSending {
                    coordinator.startScanning()
                }
            case .background:
                let phase = coordinator.sendState.phase
                if !coordinator.isSending && NearbyPresentation.releasesInBackground(for: phase) {
                    coordinator.stopScanning()
                }
            default:
                break
            }
        }
        .onChange(of: coordinator.sendState) { _, newState in
            if newState.phase == .success || newState.phase == .failure {
                terminalState = newState
            }
            if let offer = newState.confirmedOffer {
                lastOffer = offer
                let key = "\(offer.requestId):\(offer.noisePublicKeyHex)"
                if draftOfferKey != key {
                    draftOfferKey = key
                    payStep = offer.isAmountless ? .amount : .confirm
                    typedAmount.raw = ""
                    selectedMint = nil
                }
            }
        }
    }

    /// The name other phones see, as the session announces it.
    private var localName: String {
        let live = effectiveState.localNickname.trimmingCharacters(in: .whitespacesAndNewlines)
        return live.isEmpty ? coordinator.localNickname : live
    }

    /// The sheet's first faces close it: it took the Send sheet's place, so
    /// there is nothing to go back to, and X closes like Send Ecash's. The
    /// steps inside it (connecting, the check, paying) go back a step.
    private var closesSheet: Bool {
        switch face {
        case .setup: return true
        case .nearby: return effectiveState.phase != .handshaking
        case .verify, .pay, .status: return false
        }
    }

    private var leadingIconName: String {
        closesSheet ? "xmark" : "chevron.left"
    }

    private var leadingAccessibilityLabel: String {
        closesSheet ? NearbyCopy.close : NearbyCopy.back
    }

    private func handleLeadingAction() {
        HapticFeedback.selection()
        switch face {
        case .setup:
            onClose()
        case .nearby:
            if effectiveState.phase == .handshaking {
                coordinator.returnToNearbyList()
            } else {
                onClose()
            }
        case .verify:
            // Leaving the check is not a match: the receiver is told, nothing is saved.
            coordinator.returnToNearbyList()
        case .pay:
            if payStep == .confirm, let offer = currentOffer, offer.isAmountless, NearbyPresentation.isSat(offer.unit) {
                payStep = .amount
            } else {
                draftOfferKey = nil
                lastOffer = nil
                coordinator.returnToNearbyList()
            }
        case .status:
            onClose()
        }
    }

    private func openAppSettings() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}
