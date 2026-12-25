import SwiftUI

struct OnboardingSeedPhraseStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Binding var seedAcknowledged: Bool
    let onBack: () -> Void
    @State private var appeared = false
    @State private var seedRevealed = false
    // Snapshot of the seed words taken when the seed step appears, so wallet
    // manager publishes during the step can't rebuild (and re-animate) the grid.
    @State private var mnemonicWords: [String] = []

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
            OnboardingBackButton(action: onBack)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, OnboardingMetrics.gutter)
                .padding(.top, OnboardingMetrics.barTopInset)

            // Title + subhead only, like every sibling step. The "never share"
            // warning used to sit here; it now rides the chassis accessory
            // directly above the acknowledge row it argues for.
            OnboardingStagger(appeared: appeared, index: 0) {
                OnboardingStepHeader(
                    title: "Your seed phrase.",
                    subhead: "Write these 12 words down in order. This is the only way to recover your wallet."
                )
            }
            .padding(.top, OnboardingMetrics.titleGap)

            // The seed grid deliberately gets NO stagger entrance: any offset/
            // blur ramp on this block reads as a flicker on first paint, and
            // re-composition mid-entrance restarts it. The step crossfade owns
            // its appearance; the tap-to-reveal animation is untouched.
            ZStack {
                // While hidden, the real words are never put into the view at
                // all — masked strings stand in, exactly like Android's
                // "••••••" placeholders.
                //
                // `.redacted` stops the words being *drawn*, but a `Text` still
                // publishes its own string to the accessibility tree, and
                // `.accessibilityHidden` does not reliably reach the lazily
                // created children of a `LazyVGrid`. VoiceOver could therefore
                // read all 12 words aloud while they sat blurred on screen.
                // Substituting the content is the only version of "hidden" that
                // VoiceOver honours too. As a bonus the uniform mask width
                // stops the redaction bars leaking each word's length.
                mnemonicWordsGrid(
                    words: seedRevealed
                        ? mnemonicWords
                        : Array(repeating: "••••••", count: mnemonicWords.count)
                )
                    // A bare `.blur` is animatable, and on this screen's
                    // entrance transition SwiftUI ramps the radius up from its
                    // identity (0 = fully legible), briefly exposing the phrase
                    // before it settles at 9 — the "flicker" users reported.
                    // Redaction can't be defeated by an animation: while
                    // unrevealed the real characters are never drawn, so no
                    // animation timing can leak them. The blur stays purely for
                    // the reveal aesthetic and animates 9 → 0 on tap; the
                    // simultaneous un-redact is masked under that blur.
                    .redacted(reason: seedRevealed ? [] : .placeholder)
                    .blur(radius: seedRevealed ? 0 : 9)
                    .allowsHitTesting(seedRevealed)
                    // The hidden branch contains masks rather than secrets, so
                    // VoiceOver can verify that the phrase is concealed. The
                    // actual words enter the tree only after reveal.

                if !seedRevealed {
                    VStack(spacing: 6) {
                        Image(systemName: "eye")
                            .font(.title3)
                        Text("Tap to reveal")
                            .font(.subheadline)
                    }
                    .foregroundStyle(.secondary)
                    // Include the gap between the icon and caption in the tap target.
                    .contentShape(Rectangle())
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Reveal seed phrase")
                    .accessibilityHint("Shows your 12-word recovery phrase")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityAction(.default, toggleSeedReveal)
                }
            }
            // Tapping a revealed card hides it again — the phrase should be
            // easy to put away once it's been written down, not stuck on
            // screen for the rest of the step. The label tracks the state so
            // VoiceOver announces the action it will actually perform.
            .accessibilityAction(
                named: seedRevealed ? "Hide seed phrase" : "Reveal seed phrase",
                toggleSeedReveal
            )
            // The Seed Card Exception (DESIGN.md §5): the phrase is a single
            // object you act on, not screen content, so it earns a container.
            // The card is also what gives tap-to-reveal a visible edge — the
            // gesture used to target an invisible rectangle.
            .padding(20)
            .frame(maxWidth: .infinity)
            .liquidGlass(in: RoundedRectangle(cornerRadius: 14))
            // Must match the card's shape, not a bare rect, so the hit area is
            // exactly the surface the user can see.
            .contentShape(RoundedRectangle(cornerRadius: 14))
            .onTapGesture(perform: toggleSeedReveal)
            .padding(.horizontal, OnboardingMetrics.gutter)
            .padding(.top, 24)

            Button(action: copyMnemonic) {
                HStack(spacing: 6) {
                    Image(systemName: "doc.on.doc")
                    Text("Copy")
                }
                // Padding expands the hit area to 44pt; the negative padding
                // outside the button keeps the gap under the card as it was.
                .padding(12)
            }
            .textLinkButton()
            .padding(-12)
            .frame(maxWidth: .infinity)
            // The card edge already separates the link from the words, so this
            // is less than the 20 the bare grid needed.
            .padding(.top, 16)

            Spacer(minLength: 24)
            }
        }
        .onAppear {
            mnemonicWords = walletManager.getMnemonicWords()
            // Every entry to this step starts hidden and unacknowledged.
            // The acknowledgement lives on the root, because it arms the
            // chassis' CTA, so without this a back-out to Welcome and a second
            // Create Wallet would re-enter with the CTA already armed over
            // words the user hasn't looked at this time. Resetting here rather
            // than in `createWallet()` covers every entry path.
            //
            // Android gets the same reset for free: `seedAcknowledged` is
            // cleared in the Welcome chassis' onCreate, and `revealed` /
            // `copied` are `remember` state that dies with the stage
            // composable (OnboardingScreen.kt).
            seedRevealed = false
            seedAcknowledged = false
            appeared = true
        }
    }

    /// Tapping the card toggles the phrase. Hiding is safe in the same way
    /// revealing is: `.redacted` flips instantly so the real characters stop
    /// being drawn on the same frame, and only the blur ramps — there is no
    /// window where the words sit unblurred.
    private func toggleSeedReveal() {
        HapticFeedback.selection()
        withAnimation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip) {
            seedRevealed.toggle()
        }
    }

    private func copyMnemonic() {
        Clipboard.copySecret(mnemonicWords.joined(separator: " "), confirmation: "Copied recovery phrase")
    }

    private func mnemonicWordsGrid(words: [String]) -> some View {
        RecoveryWordGrid(words: words)
    }
}

/// The seed-acknowledge row is the one control that must sit adjacent to
/// the primary it gates — it rides the chassis accessory slot, above the
/// primary so it can never move the button. The "never share" warning sits
/// with it for the same reason: pinned here it argues for the checkbox
/// directly below it and can never push the CTA around.
struct OnboardingSeedAccessory: View {
    @Binding var seedAcknowledged: Bool

    var body: some View {
        VStack(spacing: 20) {
            seedWarningNotice
            seedAcknowledgeRow
        }
    }

    /// Mirrors the acknowledge row's geometry — icon column, gap, and text
    /// style all match — so the two read as one aligned block. Deliberately a
    /// triangle, not a check-shield: a shield reads as "you're protected",
    /// which is the opposite of what this sentence says.
    private var seedWarningNotice: some View {
        HStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.title3)
            Text("Never share these words with anyone.")
                .font(.subheadline)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .foregroundStyle(.orange)
        .accessibilityElement(children: .combine)
    }

    private var seedAcknowledgeRow: some View {
        Button(action: {
            HapticFeedback.selection()
            withAnimation(CashuMotion.settle) { seedAcknowledged.toggle() }
        }) {
            HStack(spacing: 12) {
                Image(systemName: seedAcknowledged ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(seedAcknowledged ? Color.primary : Color.secondary)
                    .contentTransition(.symbolEffect(.replace))
                    // Value-scoped so the checkbox flip stays animated
                    // under the chassis' step-change shield.
                    .animation(CashuMotion.settle, value: seedAcknowledged)
                Text("I've written down my seed phrase and stored it safely.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("onboarding-ack-seed")
    }
}
