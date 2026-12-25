import SwiftUI

/// The iCloud restore step's state and actions. The onboarding root holds it,
/// because the chassis offers the actions.
@MainActor
@Observable
final class OnboardingICloudRestoreModel {
    enum Phase { case preview, restoring, success }

    enum PreviewState {
        case detecting
        case found(ICloudBackupInfo)
        case notFound
    }

    private(set) var phase = Phase.preview
    private(set) var detectedBackup: ICloudBackupInfo?
    private(set) var isDetecting = true
    private(set) var errorMessage: String?
    // Staged exit on the success screen: chrome recedes while the balance hero
    // holds, then the ASCII handoff curtain sweeps down over what remains.
    private(set) var isCompleting = false

    var previewState: PreviewState {
        if isDetecting { return .detecting }
        if let backup = detectedBackup { return .found(backup) }
        return .notFound
    }

    /// Back to looking for a backup, before the step is shown.
    func reset() {
        phase = .preview
        detectedBackup = nil
        isDetecting = true
    }

    func detectBackup(reduceMotion: Bool) async {
        // Detection blocks on a keychain query + KV-store flush. Run it off
        // the main actor so it can't hitch the crossfade into this screen.
        let info = await WalletManager.detectICloudBackupOffMain()
        withAnimation(reduceMotion ? nil : CashuMotion.settle) {
            detectedBackup = info
            isDetecting = false
        }
    }

    func restore(using walletManager: WalletManager, reduceMotion: Bool) {
        guard detectedBackup != nil else { return }
        // This is the one place chassis *occupancy* changes without a step
        // change — `.restoring` empties the stack entirely. It has to ride the
        // same transaction `advance`/`retreat` use, or the slot's transition has
        // nothing to animate against and the button snaps away.
        withAnimation(CashuMotion.stepSwap) {
            phase = .restoring
        }
        errorMessage = nil
        Task { @MainActor in
            do {
                try await walletManager.restoreFromICloudBackup()
                withAnimation(reduceMotion ? .easeOut(duration: 0.25) : .spring(response: 0.45, dampingFraction: 0.85)) {
                    phase = .success
                }
                HapticFeedback.notification(.success)
            } catch {
                withAnimation(CashuMotion.stepSwap) {
                    phase = .preview
                }
                errorMessage = error.userFacingWalletMessage
            }
        }
    }

    func openRestoredWallet(using walletManager: WalletManager, handoff: OnboardingHandoffCoordinator, reduceMotion: Bool) {
        guard !isCompleting else { return }
        HapticFeedback.selection()

        // Reduce Motion: skip the staged exit entirely; the coordinator also
        // skips the curtain, so ContentView's plain crossfade is the whole
        // transition (opacity is vestibular-safe).
        if reduceMotion {
            handoff.begin(reduceMotion: true) { [self] in
                do {
                    try await walletManager.completeRestore()
                } catch {
                    errorMessage = error.userFacingWalletMessage
                    isCompleting = false
                }
            }
            return
        }

        // Chrome recedes while the balance hero holds; the curtain sweeps down
        // over both and the handoff flips `needsOnboarding` at full cover.
        withAnimation(.easeOut(duration: 0.22)) { isCompleting = true }
        handoff.begin(reduceMotion: false) { [self] in
            do {
                try await walletManager.completeRestore()
            } catch {
                errorMessage = error.userFacingWalletMessage
                isCompleting = false
            }
        }
    }
}

struct OnboardingICloudRestoreStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let iCloud: OnboardingICloudRestoreModel
    let onBack: () -> Void
    @State private var appeared = false

    var body: some View {
        Group {
            switch iCloud.phase {
            case .preview:
                previewStage
            case .restoring:
                restoringStage
            case .success:
                successStage
            }
        }
        .animation(.easeInOut(duration: 0.3), value: iCloud.phase)
        .task {
            await iCloud.detectBackup(reduceMotion: reduceMotion)
        }
    }

    private var previewIcon: String {
        switch iCloud.previewState {
        case .detecting: return "icloud"
        case .found: return "icloud.and.arrow.down"
        case .notFound: return "exclamationmark.icloud"
        }
    }

    private var previewTitle: String {
        switch iCloud.previewState {
        case .detecting: return "Checking iCloud…"
        case .found: return "Wallet found in iCloud."
        case .notFound: return "No backup in iCloud."
        }
    }

    private var previewStage: some View {
        VStack(spacing: 0) {
            OnboardingBackButton(action: onBack)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, OnboardingMetrics.gutter)
                .padding(.top, OnboardingMetrics.barTopInset)

            OnboardingStagger(appeared: appeared, index: 0) {
                VStack(alignment: .leading, spacing: 14) {
                    // Header reflects detection state — no longer a hardcoded
                    // "Wallet found" that contradicts a "no backup" body.
                    OnboardingStepHeader(title: previewTitle)

                    Image(systemName: previewIcon)
                        .font(.largeTitle)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 28)
                        .padding(.top, 10)
                        .contentTransition(.symbolEffect(.replace))

                    Group {
                        switch iCloud.previewState {
                        case .detecting:
                            HStack(spacing: 8) {
                                ProgressView().scaleEffect(0.75)
                                Text("Checking iCloud…")
                            }
                        case .found(let backup):
                            VStack(alignment: .leading, spacing: 4) {
                                Text(backup.timestamp.formatted(date: .abbreviated, time: .shortened))
                                // A backup written before any mint was added
                                // carries the seed alone. Say so plainly — the
                                // wallet lands empty and Settings is the only
                                // place to add mints afterwards.
                                Text(backup.mintURLs.isEmpty
                                     ? "Seed only. No mints saved."
                                     : "\(backup.mintURLs.count) mint\(backup.mintURLs.count == 1 ? "" : "s")")
                            }
                        case .notFound:
                            Text("Make sure you're signed in to the same Apple ID with iCloud Keychain enabled. Otherwise, restore with your seed phrase.")
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 28)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.top, OnboardingMetrics.titleGap)

            Spacer()

            if let error = iCloud.errorMessage {
                ErrorBannerView(message: error, severity: .error)
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }
        }
        .frame(maxWidth: .infinity)
        .animation(CashuMotion.settle, value: iCloud.errorMessage)
        .onAppear {
            appeared = true
        }
    }

    private var restoringStage: some View {
        let mintCount = iCloud.detectedBackup?.mintURLs.count ?? 0
        return VStack(spacing: 0) {
            OnboardingStepHeader(
                title: "Restoring wallet.",
                // A seed-only backup has no mints to scan, so naming a count
                // of zero here would read as a failure mid-flight.
                subhead: mintCount == 0
                    ? "Restoring your seed…"
                    : "Restoring your funds from \(mintCount) mint\(mintCount == 1 ? "" : "s")…"
            )
            .padding(.top, OnboardingMetrics.titleTopInset)

            Spacer()
            ProgressView()
                .scaleEffect(1.5)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }

    /// Three genuinely different outcomes hide behind one success screen, and
    /// only one of them is "your money is back". A seed-only backup lands in an
    /// empty wallet with no mints, and a mint-carrying backup can still restore
    /// to zero — neither may claim the funds are ready.
    private func successSubhead(mintCount: Int) -> String {
        if mintCount == 0 {
            return "Add your mints in Settings to recover any funds."
        }
        if !ICloudRestoreState.pendingMintURLs().isEmpty {
            return "Your wallet is ready. Some funds may still need to be recovered."
        }
        if walletManager.balance > 0 {
            return "Across \(mintCount) mint\(mintCount == 1 ? "" : "s")."
        }
        return "No funds on your \(mintCount) mint\(mintCount == 1 ? "" : "s")."
    }

    private var successStage: some View {
        // A centered terminal "done" moment: the recovered balance is the hero,
        // rendered identically to the wallet's balance. Everything else recedes
        // on exit; the ASCII handoff curtain then sweeps down over what's left.
        let count = iCloud.detectedBackup?.mintURLs.count ?? 0
        return VStack(spacing: 16) {
            OnboardingStepHeader(
                title: "Wallet restored.",
                subhead: successSubhead(mintCount: count)
            )
            .padding(.top, OnboardingMetrics.titleTopInset)
            .opacity(iCloud.isCompleting ? 0 : 1)

            Text("If you restored a different seed, continuing replaces your previous wallet. Its backup is kept until you continue.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(.horizontal)
            if let error = iCloud.errorMessage {
                InlineNotice(message: error, severity: .error)
                    .padding(.horizontal)
            }

            Spacer()

            // Hero — echoes MainWalletView's balance treatment exactly; the
            // one element held at full opacity while the chrome recedes,
            // until the curtain covers it.
            Text(SettingsManager.shared.formatBalanceWithUnit(walletManager.balance))
                .font(.system(size: 44, weight: .bold))
                .monospacedDigit()
                .minimumScaleFactor(0.5)
                .lineLimit(1)
                .contentTransition(.numericText(value: Double(walletManager.balance)))
                .foregroundStyle(.primary)
                // Gutter belongs to the elements that need it — the header
                // carries its own, and stacking a second one indented the
                // title to 56 pt.
                .padding(.horizontal, OnboardingMetrics.gutter)

            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 56))
                .foregroundStyle(.green)
                // One hero gesture: the symbol bounce. Scale floor raised to
                // 0.85 (Emil's "never below 0.9-ish") so it settles rather
                // than pops. Reduce Motion gets a plain fade, no bounce.
                .symbolEffect(.bounce, value: reduceMotion ? false : iCloud.phase == .success)
                .transition(reduceMotion ? .opacity : .scale(scale: 0.85).combined(with: .opacity))
                .opacity(iCloud.isCompleting ? 0 : 1)

            Spacer()
        }
        .frame(maxWidth: .infinity)
    }
}
