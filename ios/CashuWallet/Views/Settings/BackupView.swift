import SwiftUI

struct BackupView: View {
    @EnvironmentObject var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showWords = false
    @State private var contentHeight: CGFloat = 0


    var body: some View {
        let words = walletManager.getMnemonicWords()

        VStack(spacing: 24) {
            Text("Backup Wallet")
                .font(.title2.weight(.semibold))

            Text(showWords
                 ? "Write down these words in order and store them somewhere safe. Do not share them with anyone."
                 : "Your recovery phrase is the only way to restore your wallet. Keep it private and stored somewhere safe. Never share it with anyone.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            if showWords {
                ScrollView {
                    RecoveryWordGrid(words: words, boxed: true)
                }
                .frame(maxHeight: 260)
                // Reduce Motion keeps the fade and drops the rise.
                .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .bottom)))
            }

            // Reveal is the sheet's one primary action; once the words are
            // showing, Copy is a quieter follow-up and drops to the secondary
            // style, as on the private-key sheet.
            if showWords {
                // Arrives where Reveal was: the second tap of a double tap
                // must not copy the phrase.
                Button("Copy Recovery Phrase") { copyToClipboard() }
                    .flatSheetSecondaryButton()
                    .settlesBeforeTaps()
            } else {
                // Copy takes this spot once the words show; the leaving Reveal
                // stops taking touches, so a tap meant for Copy is not taken
                // as a second Reveal.
                Button("Reveal Recovery Phrase") { revealWords() }
                    .glassButton()
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .contentFitMeasured { contentHeight = $0 }
        .contentFitDetent(
            contentHeight,
            estimate: showWords ? 460 : 250,
            navigationBar: false,
            step: showWords,
            stepResize: .milliseconds(300)
        )
        .presentationDragIndicator(.visible)
        .flatBottomSheetSurface()
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: showWords)
    }

    /// Revealing always requires authentication, regardless of the App Lock setting.
    private func revealWords() {
        Task {
            if await AppLockManager.shared.authenticate(reason: "Reveal your seed phrase") {
                showWords = true
            }
        }
    }

    private func copyToClipboard() {
        Task {
            guard await AppLockManager.shared.authenticate(reason: "Copy your seed phrase") else { return }
            let words = walletManager.getMnemonicWords().joined(separator: " ")
            Clipboard.copySecret(words, confirmation: "Copied recovery phrase")
        }
    }
}
