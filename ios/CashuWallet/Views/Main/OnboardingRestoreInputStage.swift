import SwiftUI

struct OnboardingRestoreInputStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Bindable var restore: RestoreFlowModel
    let onBack: () -> Void
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            OnboardingBackButton {
                // The same exit as every other step: the tap answers at once
                // with the 0.28s materialize cross-fade, and the keyboard
                // drops concurrently as its own system motion. Three earlier
                // passes tried to *sequence* keyboard-then-cross-fade and each
                // read as a dead wait followed by a lurch; the sequencing was
                // only ever needed because the terrain's layout used to move
                // with the keyboard's safe area. Now that the floor is
                // keyboard-blind (see `OnboardingView.asciiFieldLayer`), the dismissing
                // keyboard simply uncovers a stage that is already settling,
                // which is how every stock iOS pop-with-keyboard behaves.
                //
                // Back is one hop to the method chooser, not two to welcome
                // (product decision, reversing the restyle brief's rule).
                restore.isSeedFieldFocused = false
                onBack()
            }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, OnboardingMetrics.gutter)
                .padding(.top, OnboardingMetrics.barTopInset)

            OnboardingStagger(appeared: appeared, index: 0) {
                OnboardingStepHeader(
                    title: "Restore wallet.",
                    subhead: SeedEntryCopy.subhead
                )
            }
            .padding(.top, OnboardingMetrics.titleGap)

            // Scrolls because the keyboard is up for this whole step: on an SE
            // at a large Dynamic Type size the card, chips and helper line do
            // not fit the band above it, and clipping them would be worse than
            // a short scroll.
            ScrollView {
                OnboardingStagger(appeared: appeared, index: 1) {
                    SeedWordEntryField(
                        entry: $restore.seedEntry,
                        isFocused: $restore.isSeedFieldFocused,
                        notice: restore.seedNotice,
                        onOutcome: { restore.handleSeedOutcome($0, using: walletManager) },
                        onPaste: { restore.pasteSeed(UIPasteboard.general.string, using: walletManager) }
                    )
                }
                .padding(.top, 32)
                .padding(.bottom, ScrollFadeMetrics.band)
            }
            .scrollDismissesKeyboard(.never)
            .scrollBounceBehavior(.basedOnSize)
            .scrollEdgeFade(bottom: 0)
            .frame(maxHeight: .infinity)

            if let error = restore.errorMessage {
                ErrorBannerView(message: error, severity: .error)
                    .padding(.horizontal)
                    .padding(.top, 16)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }
        }
        .animation(CashuMotion.settle, value: restore.errorMessage)
        .onAppear {
            appeared = true
            // Word-by-word entry is keyboard-driven, so the field autofocuses —
            // a deliberate exception to the "land calm" rule that restoreMints
            // still keeps. Immediately, not after a settle delay: the keyboard
            // rises alongside the stage materialize the way it rides a stock
            // push (becomeFirstResponder in viewWillAppear). The "two fighting
            // motions" of the earlier device review were the terrain reacting
            // to the keyboard's safe area, fixed at the root; the delayed
            // variant answered the tap twice, seconds apart.
            restore.isSeedFieldFocused = true
        }
        .onDisappear { restore.isSeedFieldFocused = false }
        .onChange(of: restore.seedEntry.isReviewing) { _, reviewing in
            if !reviewing { restore.seedReviewEnded() }
        }
    }
}
