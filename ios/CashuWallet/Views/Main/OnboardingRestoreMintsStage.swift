import SwiftUI

struct OnboardingRestoreMintsStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ObservedObject private var nostrBackupService = NostrMintBackupService.shared
    @Bindable var restore: RestoreFlowModel
    /// Held by the root, because starting the restore from the chassis drops
    /// the keyboard.
    @FocusState.Binding var mintFieldFocused: Bool
    let onInfo: () -> Void
    let onBack: () -> Void
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            // Both bar-band slots are occupied here: Back leading, and help
            // trailing because "Find my mints" is the way through this step for
            // most people and nothing else on screen says what it does.
            HStack(spacing: 0) {
                OnboardingBackButton {
                    restore.leaveMints()
                    onBack()
                }

                Spacer(minLength: 0)

                OnboardingInfoButton(
                    accessibilityLabel: "What does Find my mints do?",
                    accessibilityIdentifier: "onboarding-mint-backup-info"
                ) {
                    HapticFeedback.selection()
                    onInfo()
                }
            }
            .padding(.horizontal, OnboardingMetrics.gutter)
            .padding(.top, OnboardingMetrics.barTopInset)

            OnboardingStagger(appeared: appeared, index: 0) {
                OnboardingStepHeader(
                    title: "Add your mints.",
                    // Name the reason this step exists at all. Without it the
                    // screen reads as busywork, and the user has no way to know
                    // the seed alone can't find their money. The second
                    // sentence names both routes forward, because the backup
                    // lookup no longer runs itself.
                    subhead: "Your seed phrase doesn't record which mints you used. Find them from a backup, or add them yourself."
                )
            }
            .padding(.top, OnboardingMetrics.titleGap)

            restoreMintsList
                .padding(.top, 16)
        }
        .animation(CashuMotion.settle, value: restore.mintNotice?.message)
        .animation(CashuMotion.settle, value: restore.mintsToRestore.isEmpty)
        .onAppear {
            // Land calm — don't pop the keyboard on arrival (it can carry over
            // from the seed screen's crossfade).
            mintFieldFocused = false
            appeared = true
        }
    }

    private var restoreMintsList: some View {
        // Scrollable body — input + the staged mints the user has added.
        ScrollView {
            VStack(spacing: 20) {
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
                    .padding(.horizontal)

                HStack(spacing: 8) {
                    Button(action: addMintUrl) {
                        restoreCapsuleChip("Add", systemImage: "plus")
                    }
                    .buttonStyle(.plain)
                    .disabled(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .opacity(restore.mintUrlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.4 : 1)

                    Button(action: { restore.pasteMints(UIPasteboard.general.string, using: walletManager) }) {
                        restoreCapsuleChip("Paste", systemImage: "doc.on.clipboard")
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Paste mint URLs from clipboard")

                }
                .padding(.horizontal)

                // "Nostr" named the transport, not the outcome. The user
                // doesn't need to know where their mint list is kept — only
                // that we can go and look for it. It gets its own row because
                // it is the way through this step for anyone who can't recite
                // their mint URLs, which is most people; third-of-a-row next
                // to Add and Paste both buried it and truncated it.
                Button(action: { restore.searchMintBackup(using: walletManager) }) {
                    mintLookupChip
                }
                .buttonStyle(.plain)
                // Hit testing, not `.disabled`: a disabled plain Button dims its
                // whole label, glass included, so the pill washed out from
                // 221 to 237 and the spinner sat in a greyed-out capsule looking
                // broken rather than busy. The spinner is the busy signal; the
                // chip should stay at full strength behind it. Re-entry is
                // refused in `RestoreFlowModel` itself, so this is presentation
                // only.
                .allowsHitTesting(!nostrBackupService.isSearching)
                // No `accessibilityLabel` override — it used to read "Check for
                // a backup of your mint list", which is not what the button
                // says. Voice Control matches spoken words against the label,
                // so "tap Find my mints" missed the one control that is now the
                // way through this step. The visible text is the label; the
                // explanation belongs in the hint.
                .accessibilityHint("Checks your relays for a backup of your mint list")
                .padding(.horizontal)

                // Staged mints — the list that gets restored. Each shows its host.
                if !restore.mintsToRestore.isEmpty {
                    VStack(spacing: 0) {
                        ForEach(Array(restore.mintsToRestore.enumerated()), id: \.element) { index, url in
                            stagedMintRow(url: url)
                        }
                    }
                    .padding(.horizontal)
                } else {
                    // The list is empty far more often than not, and the
                    // disabled primary never says why. This is the only place
                    // that explains the wait and the way out.
                    Text(emptyMintListNotice)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 32)
                        .padding(.top, 8)
                        .transition(.opacity)
                }

                // Mint-list notice (success / advisory / error)
                if let notice = restore.mintNotice {
                    InlineNotice(message: notice.message, severity: notice.severity)
                        .padding(.horizontal)
                        .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
                }
            }
            .padding(.top, 8)
            // Bottom clearance equal to the fade band, so scrolling to the end
            // parks the last row clear of the gradient instead of leaving it
            // permanently dimmed.
            .padding(.bottom, ScrollFadeMetrics.band)
        }
        .scrollDismissesKeyboard(.interactively)
        // Zero inset, not a chassis-height one: `safeAreaInset` on the root
        // *reduces* the region the stage lays out in, so this ScrollView's own
        // bottom edge already sits at the chassis top and nothing runs
        // underneath. Insetting by the chassis floated the band a chassis-height
        // up the screen, which is what shipped and looked broken. No top fade:
        // the whole stage scrolls as one unit, so the first thing in the
        // container is the URL field, and a top mask would dim it at rest.
        .scrollEdgeFade(bottom: 0)
        // Tap anywhere off the field dismisses the keyboard. Guarded so the
        // first tap that focuses the field isn't immediately revoked.
        .simultaneousGesture(
            TapGesture().onEnded {
                if mintFieldFocused { mintFieldFocused = false }
            }
        )
    }

    /// Inline Liquid-Glass capsule chip (Add / Paste) for the restore flow.
    /// Non-interactive glass so taps land on the plain Button label; falls back
    /// to `.quaternary` below iOS 26.
    private func restoreCapsuleChip(_ title: String, systemImage: String) -> some View {
        restoreChipLabel(title) { Image(systemName: systemImage) }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .liquidGlass(in: Capsule())
            .contentShape(Capsule())
    }

    /// A chip's inner label, without the glass. Kept as a `Label` (rather than a
    /// hand-rolled HStack) so a chip with a custom glyph lays out identically to
    /// the plain `systemImage` ones — same icon/title spacing, same Dynamic Type
    /// behaviour. The glyph box is fixed so swapping the symbol for a spinner
    /// can't change the chip's height.
    private func restoreChipLabel<Glyph: View>(
        _ title: String,
        @ViewBuilder glyph: () -> Glyph
    ) -> some View {
        Label {
            Text(title)
        } icon: {
            glyph().frame(width: 16, height: 16)
        }
        .font(.subheadline.weight(.semibold))
        .foregroundStyle(.primary)
    }

    /// The backup-lookup chip, which is the way through this step and therefore
    /// the one chip that has a working state.
    ///
    /// Both states are always mounted and cross-faded, rather than one `Label`
    /// whose title and icon change. That is not a stylistic choice: the stage
    /// carries `.animation(.snappy, value: restore.mintsToRestore.isEmpty)`, so the
    /// moment a lookup stages its mints the whole subtree animates — and a
    /// single `Label` reverting to a shorter title re-centres its row, which
    /// dragged the magnifying glass across the chip. With both states resident
    /// the chip's geometry is constant, so that blanket animation has nothing
    /// to slide and only the opacity moves.
    private var mintLookupChip: some View {
        let searching = nostrBackupService.isSearching
        return ZStack {
            restoreChipLabel("Find my mints") {
                Image(systemName: "magnifyingglass")
            }
            .opacity(searching ? 0 : 1)

            restoreChipLabel("Checking for your mints…") {
                // The system spinner, at the size Apple uses inline in a
                // control. No dimming behind it — a button showing a spinner is
                // already saying it is busy, and a 40% spinner just looks broken.
                ProgressView().controlSize(.small)
            }
            .opacity(searching ? 1 : 0)
        }
        .animation(.smooth(duration: 0.2), value: searching)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .liquidGlass(in: Capsule())
        .contentShape(Capsule())
        // One glass capsule around both states. Two stacked chips would double
        // the glass wherever they overlap mid-fade.
        .accessibilityElement(children: .combine)
        .accessibilityLabel(searching ? "Checking for your mints" : "Find my mints")
    }

    // MARK: - Staged Mint Row (add screen)

    private func stagedMintRow(url: String) -> some View {
        RestoreStagedMintRow(url: url, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintName(for: url)) { restore.removeStagedMint(url) }
    }

    /// Fills the blank where the staged list will go. It has three jobs: say
    /// the wallet is looking, say what turned up, and name the manual route
    /// when nothing did.
    ///
    /// The landing line carries the most weight now that the lookup is manual:
    /// it is where everyone arrives, so it names the button rather than
    /// describing the situation. Android twin: `RestoreMintsEmpty*` in
    /// `RestoreWalletFlow.kt`.
    private var emptyMintListNotice: String {
        if nostrBackupService.isSearching {
            return "Checking for a backup of your mint list…"
        }
        if restore.mintBackupSearchCompleted {
            return "No backup found. Add the mints you used before, then restore."
        }
        return "Tap Find my mints to look for a backup of your mint list, or add them above."
    }

    private func addMintUrl() {
        if restore.addTypedMint(using: walletManager) { mintFieldFocused = false }
    }
}
