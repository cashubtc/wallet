import SwiftUI

struct ContentView: View {
    @EnvironmentObject var walletManager: WalletManager
    @EnvironmentObject var navigationManager: NavigationManager
    @ObservedObject private var cashuRequestListener = CashuRequestListener.shared
    @ObservedObject private var appLock = AppLockManager.shared
    /// The flow cover on screen as of the last change, so a held-approval
    /// page closed without a decision can drop the prompt.
    @State private var lastPresentedCover: FlowCover?
    /// The onboarding→wallet ASCII handoff. Owned here — above the root gate —
    /// so the curtain survives the onboarding teardown it conceals.
    @StateObject private var handoff = OnboardingHandoffCoordinator()

    var body: some View {
        // ZStack (not Group) so the outgoing and incoming roots overlap and truly
        // cross-dissolve. The animation is value-scoped to `needsOnboarding` only,
        // so finishing onboarding/restore fades into the wallet, while the
        // cold-launch LoadingView → root swap stays instant for returning users.
        ZStack {
            if walletManager.isInitialized {
                // The root on its way out stops taking touches, so a tap in the
                // fade cannot open a sheet on a wallet that was just deleted.
                if walletManager.needsOnboarding {
                    OnboardingView()
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else {
                    MainTabView()
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                }
            } else {
                LoadingView()
                    .transition(.opacity)
            }

            // The ASCII handoff curtain — onboarding's closing beat. While it
            // covers the screen the gate flips beneath it unseen.
            if let session = handoff.session {
                OnboardingHandoffOverlay(session: session, coordinator: handoff)
                    .zIndex(2)
            }
        }
        // Suppressed while a handoff session runs: the curtain is the
        // transition, and the root swap must be instant under its cover.
        // (`completeOnboarding` flips the flag with no `withAnimation`, so
        // this value-scoped modifier is the only animator of the swap.)
        .animation(
            handoff.session == nil ? .easeInOut(duration: 0.35) : nil,
            value: walletManager.needsOnboarding
        )
        // The one full-screen flow-page slot: token claims (scan, deep link,
        // paste-into-flow), scan-routed melts, held NUT-18 approvals.
        // `onDismiss` promotes any surface parked by `NavigationManager.present`.
        .fullScreenCover(
            item: $navigationManager.activeFlowCover,
            onDismiss: { navigationManager.coverDidDismiss() }
        ) { cover in
            coverView(for: cover)
        }
        .onChange(of: navigationManager.activeFlowCover?.id) { presentedCoverChanged() }
        .onChange(of: navigationManager.heldDeepLinks) { presentInterruptsIfIdle() }
        .onChange(of: navigationManager.isFlowSurfaceOpen) { presentInterruptsIfIdle() }
        .onChange(of: walletManager.isRuntimeReady, initial: true) { presentInterruptsIfIdle() }
        .onChange(of: cashuRequestListener.heldForApproval) { presentInterruptsIfIdle() }
        .onChange(of: appLock.isLocked) { presentInterruptsIfIdle() }
        // A token deep-linked during onboarding waits for the wallet, and for
        // the handoff curtain to clear, rather than covering it mid-play.
        .onChange(of: walletManager.needsOnboarding) { presentInterruptsIfIdle() }
        .onChange(of: handoff.session == nil) { presentInterruptsIfIdle() }
        .onAppear { presentInterruptsIfIdle() }
        .environmentObject(handoff)
    }

    @ViewBuilder
    private func coverView(for cover: FlowCover) -> some View {
        switch cover {
        case .receiveToken(let token):
            // Full-screen page (not a sheet) so the confirm + success read as
            // a brand-new screen with nothing visible behind.
            ReceiveTokenDetailView(
                tokenString: token,
                onComplete: { navigationManager.activeFlowCover = nil }
            )
            .wallet(walletManager)
            .canvasSheetBackground()
        case .heldApproval(let pending):
            // Incoming NUT-18 payment that needs an explicit user decision (mint
            // not tracked yet, or auto-claim disabled) — presented on the standard
            // receive screen, whose built-in "New mint" caution notice covers the
            // trust warning when it applies. The prompt is one-shot: closing it
            // without deciding keeps the payment claimable from its History row.
            ReceiveTokenDetailView(
                tokenString: pending.token,
                onComplete: { navigationManager.activeFlowCover = nil },
                claim: { try await cashuRequestListener.claimHeldPayment(pending) },
                secondaryActionTitle: "Decline",
                onSecondaryAction: {
                    cashuRequestListener.declineHeldPayment(pending)
                    navigationManager.activeFlowCover = nil
                }
            )
            .wallet(walletManager)
            .canvasSheetBackground()
        }
    }

    private func presentedCoverChanged() {
        let current = navigationManager.activeFlowCover
        if case .heldApproval = lastPresentedCover, current == nil {
            // Screen closed without a decision ("not now"): drop the prompt.
            // The payment stays in the pending-receive store and History.
            cashuRequestListener.dismissHeldPayment()
        }
        lastPresentedCover = current
    }

    /// Present the next queued unprompted surface (deep-linked payload, incoming
    /// NUT-18 approval) once every flow surface is idle — the iOS mirror of
    /// Android's shell idle gate. Nothing is dropped: skipped items re-present
    /// on the next idle transition, and a NUT-18 payment additionally stays
    /// claimable from History.
    private func presentInterruptsIfIdle() {
        guard walletManager.isRuntimeReady,
              !walletManager.needsOnboarding,
              handoff.session == nil,
              !appLock.isLocked,
              !navigationManager.isFlowSurfaceOpen else { return }
        if let deepLink = navigationManager.consumeHeldDeepLink() {
            navigationManager.present(NavigationManager.surface(for: deepLink))
        } else if let held = cashuRequestListener.heldForApproval {
            navigationManager.present(.cover(.heldApproval(held)))
        }
    }
}

struct LoadingView: View {
    var body: some View {
        VStack(spacing: 20) {
            ProgressView()
                .scaleEffect(1.5)
            Text("Loading Wallet…")
                .font(.headline)
                .foregroundStyle(.secondary)
        }
    }
}

#if DEBUG
#Preview {
    ContentView()
        .wallet(WalletManager())
        .environmentObject(PaymentRailRegistry.preview())
        .environmentObject(NavigationManager())
}
#endif
