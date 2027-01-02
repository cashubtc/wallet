import SwiftUI

struct RestoreWalletView: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var nostrBackupService = NostrMintBackupService.shared

    /// The restore itself, shared with onboarding. This view adds the steps'
    /// layout and the navigation between them.
    @State private var restore = RestoreFlowModel(wording: .settings)
    @State private var step: RestoreStep = .seed
    /// Back's job changes with the step in the same spot; see StepTapGate.
    @State private var backGate = StepTapGate()
    @FocusState private var mintFieldFocused: Bool

    private enum RestoreStep {
        case seed
        case mints
        case progress
    }

    var body: some View {
        ZStack {
            // Quiet cross-fade between restore steps — no lateral slide. This mirrors
            // OnboardingView's restore twin (which documents the horizontal push as
            // "jarring here"), and honors DESIGN.md rule #6: an in-place flow swap
            // cross-fades; only cross-screen pushes slide. The outgoing step
            // stops taking touches as it starts to go, so a quick tap cannot
            // focus its field and raise the keyboard over the arriving step.
            switch step {
            case .seed:
                seedStep
                    .transition(stepTransition)
            case .mints:
                mintStep
                    .transition(stepTransition)
            case .progress:
                progressStep
                    .transition(stepTransition)
            }
        }
        .animation(CashuMotion.stepSwap, value: step)
        .backdropSheet(isPresented: $restore.isConfirmingReplacement) {
            ActionConfirmationSheet(
                title: "Replace your wallet?",
                message: "This seed phrase belongs to a different wallet. Restoring it removes the wallet on this device, including its ecash. Make sure you have backed up its seed phrase before continuing.",
                actionLabel: "Replace",
                destructive: true,
                action: replaceAndProceed
            )
        }
        .navigationTitle("Restore")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        // On the seed step Back simply leaves Restore, so the edge swipe that
        // leaves a page works there too. The later steps go back a step, not
        // out, so they take no swipe.
        .edgeSwipeBack(enabled: step == .seed && !restore.isInstalling)
        .toolbarBackground(.hidden, for: .navigationBar)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .navigationBarLeading) {
                // Forward-only on the restore/results screen — no back chevron there.
                if step != .progress {
                    Button(action: handleBackNavigation) {
                        Image(systemName: "chevron.left")
                            .toolbarIconTapTarget()
                    }
                    .disabled(restore.isInstalling)
                    .accessibilityLabel(step == .seed ? "Back" : "Back to seed phrase")
                    // Back from the mints becomes the leave on the seed step,
                    // in the same spot; a double tap goes back one step only.
                    .settlesBeforeTaps(after: step)
                }
            }
        }
    }

    private var stepTransition: AnyTransition {
        AnyTransition.opacity.combined(with: .leavesInert)
    }

    private var seedStep: some View {
        let canContinue = restore.seedEntry.isComplete && !restore.seedEntry.isReviewing && !restore.isInstalling

        // The same word-by-word field the onboarding step uses. This screen and
        // that one ask for the identical thing, so they ask for it the same way.
        return VStack(spacing: 16) {
            VStack(spacing: 6) {
                Text("Restore Wallet")
                    .font(.title.weight(.semibold))

                Text(SeedEntryCopy.subhead)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.top, 12)

            ScrollView {
                SeedWordEntryField(
                    entry: $restore.seedEntry,
                    isFocused: $restore.isSeedFieldFocused,
                    notice: restore.seedNotice,
                    onOutcome: { restore.handleSeedOutcome($0, using: walletManager) },
                    onPaste: { restore.pasteSeed(UIPasteboard.general.string, using: walletManager) }
                )
                .padding(.top, 24)
                .padding(.bottom, ScrollFadeMetrics.band)
            }
            .scrollDismissesKeyboard(.never)
            .scrollBounceBehavior(.basedOnSize)
            .scrollEdgeFade(bottom: 0)
            .frame(maxHeight: .infinity)

            if let error = restore.errorMessage {
                ErrorBannerView(message: error, severity: .error)
                    .padding(.horizontal)
            }

            Button(action: initializeAndProceed) {
                LoadingButtonLabel(title: "Next", isLoading: restore.isInstalling)
            }
            .glassButton()
            .disabled(!canContinue)
            .accessibilityLabel("Next")
            .accessibilityValue(restore.isInstalling ? "In progress" : "")
            .padding(.horizontal)
            .padding(.bottom, 32)
        }
        .padding(.top)
        .onAppear { restore.isSeedFieldFocused = true }
        .onDisappear { restore.isSeedFieldFocused = false }
        .onChange(of: restore.seedEntry.isReviewing) { _, reviewing in
            if !reviewing { restore.seedReviewEnded() }
        }
    }

    private var mintStep: some View {
        VStack(spacing: 0) {
            // Fixed header — stays put below the nav bar / top safe area.
            VStack(spacing: 6) {
                Text("Restore Funds")
                    .font(.title2.weight(.semibold))

                Text("Add the mints you used before to recover funds from this seed.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 12)
            .padding(.bottom, 16)

            // Scrollable body — input + the staged mints the user has added.
            ScrollView {
                VStack(spacing: 20) {
                    VStack(spacing: 12) {
                        TextField("mint.example.com", text: $restore.mintUrlInput)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .textContentType(.URL)
                            .focused($mintFieldFocused)
                            .submitLabel(.done)
                            .onSubmit(addMintUrl)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 14)
                            .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 14))

                        HStack(spacing: 8) {
                            Button(action: addMintUrl) {
                                capsuleChipLabel("Add", systemImage: "plus")
                            }
                            .buttonStyle(.plain)
                            .disabled(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            .opacity(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.4 : 1)

                            Button(action: { restore.pasteMints(UIPasteboard.general.string, using: walletManager) }) {
                                capsuleChipLabel("Paste", systemImage: "doc.on.clipboard")
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Paste mint URLs from clipboard")

                            Button(action: { restore.searchMintBackup(using: walletManager) }) {
                                capsuleChipLabel(
                                    nostrBackupService.isSearching ? "Searching…" : "Nostr",
                                    systemImage: "antenna.radiowaves.left.and.right"
                                )
                            }
                            .buttonStyle(.plain)
                            .disabled(nostrBackupService.isSearching)
                            .opacity(nostrBackupService.isSearching ? 0.4 : 1)
                            .accessibilityLabel("Find mints from your Nostr backup")
                        }
                    }
                    .padding(.horizontal)

                    restoreMintList

                    if let notice = restore.mintNotice {
                        InlineNotice(message: notice.message, severity: notice.severity)
                            .padding(.horizontal)
                    }
                }
                .padding(.bottom, 8)
            }
            .scrollDismissesKeyboard(.interactively)
            // Tap anywhere off the field dismisses the keyboard. Guarded so the
            // first tap that focuses the field isn't immediately revoked.
            .simultaneousGesture(
                TapGesture().onEnded {
                    if mintFieldFocused { mintFieldFocused = false }
                }
            )
        }
        // Pinned footer — one Restore CTA, enabled once a mint is staged. Back is
        // the nav-bar chevron.
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 12) {
                Button(action: startRestoreFlow) {
                    Text(restore.mintsToRestore.isEmpty
                         ? "Restore"
                         : "Restore from \(restore.mintsToRestore.count) mint\(restore.mintsToRestore.count == 1 ? "" : "s")")
                }
                .glassButton()
                .disabled(restore.mintsToRestore.isEmpty)
                // Each step's CTA sits where the last step's was, so it waits
                // out the step swap, as onboarding's restore does.
                .settlesBeforeTaps()
                .padding(.horizontal)
            }
            .padding(.horizontal)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .background(.background)
        }
        .animation(CashuMotion.settle, value: restore.mintNotice?.message)
        .onAppear { mintFieldFocused = false }
    }

    /// Inline Liquid-Glass capsule chip (Add / Paste). Non-interactive glass so
    /// taps land reliably on the plain Button label; falls back to `.quaternary`
    /// below iOS 26. The leading SF Symbol is the affordance — inline chips are
    /// the documented exception to the iconless-CTA rule.
    private func capsuleChipLabel(_ title: String, systemImage: String) -> some View {
        Label(title, systemImage: systemImage)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.primary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .liquidGlass(in: Capsule())
            .contentShape(Capsule())
    }

    @ViewBuilder
    private var restoreMintList: some View {
        if !restore.mintsToRestore.isEmpty {
            VStack(spacing: 0) {
                ForEach(Array(restore.mintsToRestore.enumerated()), id: \.element) { index, url in
                    stagedMintRow(url: url)
                }
            }
            .padding(.horizontal)
        }
    }

    private func stagedMintRow(url: String) -> some View {
        RestoreStagedMintRow(url: url, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintName(for: url)) { restore.removeStagedMint(url) }
    }

    // MARK: - Restore Progress / Results (forward-only)

    private var restoreSubhead: String {
        if !restore.allSettled { return "Recovering funds from your mints…" }
        return restore.totalRecovered > 0
            ? "Here's what we recovered."
            : "No funds found on these mints."
    }

    private var progressStep: some View {
        VStack(spacing: 0) {
            if let error = restore.errorMessage {
                InlineNotice(message: error, severity: .error)
                    .padding(.horizontal)
            }
            VStack(spacing: 6) {
                Text(restore.allSettled ? "Restore Complete" : "Restoring…")
                    .font(.title2.weight(.semibold))
                    .contentTransition(.opacity)

                Text(restoreSubhead)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)

                if restore.totalRecovered > 0 {
                    Label("Recovered: \(AmountFormatter.grouped(restore.totalRecovered)) sats", systemImage: "checkmark.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(.green)
                        .contentTransition(.numericText(value: Double(restore.totalRecovered)))
                        .padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 12)
            .padding(.bottom, 16)
            .animation(CashuMotion.settle, value: restore.totalRecovered)
            .animation(CashuMotion.settle, value: restore.allSettled)

            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(restore.restoringMints, id: \.self) { url in
                            restoreProgressRow(url: url, phase: restore.restorePhases[url] ?? .pending)
                                .id(url)
                        }
                    }
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                }
                .onChange(of: restore.currentlyRestoring) { _, active in
                    guard let active else { return }
                    withAnimation(CashuMotion.settle) { proxy.scrollTo(active, anchor: .center) }
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            // Forward-only — Continue enables once every mint has settled.
            VStack(spacing: 12) {
                Text("If you restored a different seed, continuing replaces your previous wallet. Its backup is kept until you continue.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button(action: finishRestore) {
                    Text("Continue")
                }
                .glassButton()
                .disabled(!restore.allSettled)
                .settlesBeforeTaps()
                .padding(.horizontal)
            }
            .padding(.horizontal)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .background(.background)
        }
    }

    private func restoreProgressRow(url: String, phase: MintRestorePhase) -> some View {
        RestoreMintProgressRow(url: url, phase: phase, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintName(for: url)) { restore.retry(url, using: walletManager) }
    }

    private func initializeAndProceed() {
        restore.installUnlessReplacing(using: walletManager, onInstalled: showMints)
    }

    private func replaceAndProceed() {
        restore.install(using: walletManager, onInstalled: showMints)
    }

    private func showMints() {
        backGate.stepChanged()
        step = .mints
    }

    private func addMintUrl() {
        if restore.addTypedMint(using: walletManager) { mintFieldFocused = false }
    }

    /// Move to the dedicated restore screen, which shows per-mint progress +
    /// results.
    private func startRestoreFlow() {
        mintFieldFocused = false
        restore.startRestore(using: walletManager)
        step = .progress
    }

    private func finishRestore() {
        Task { @MainActor in
            if await restore.finish(using: walletManager) { dismiss() }
        }
    }

    private func handleBackNavigation() {
        guard backGate.isSettled else { return }
        HapticFeedback.selection()
        if step == .seed {
            dismiss()
        } else {
            goBackToSeed()
        }
    }

    private func goBackToSeed() {
        restore.leaveMints()
        backGate.stepChanged()
        step = .seed
    }
}
