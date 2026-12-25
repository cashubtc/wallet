import SwiftUI

/// Reveals a key's nsec behind authentication, matching `BackupView` (the
/// seed-phrase reveal) beat for beat: in-content title, warning copy, and one
/// CTA that flips from Reveal to Copy once the key is showing, on a
/// content-fit sheet dismissed by drag. Shared by the Locked Ecash hub and the
/// Nostr settings hub — the caveat line is caller-supplied so each reads
/// accurately (ecash-claim vs. Lightning-address control).
struct PrivateKeyRevealSheet: View {
    let title: String
    let nsec: String
    var warning: String = "Anyone with this key can claim ecash locked to it. Never share it."

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var revealed = false
    @State private var contentHeight: CGFloat = 0

    var body: some View {
        VStack(spacing: 24) {
            Text(title)
                .font(.title2.weight(.semibold))

            Text(warning)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)

            if revealed {
                Text(nsec)
                    .font(.system(.footnote, design: .monospaced).weight(.medium))
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(12)
                    .background(.quaternary.opacity(0.55), in: RoundedRectangle(cornerRadius: 12))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12)
                            .stroke(Color(uiColor: .separator), lineWidth: 0.5)
                    )
                    .transition(.opacity.combined(with: .move(edge: .bottom)))
                    .accessibilityLabel("Private key, \(nsec)")
            }

            // Reveal is the sheet's one primary action; once the key is showing,
            // Copy is a quieter follow-up and drops to the secondary style.
            if revealed {
                // Arrives where Reveal was: the second tap of a double tap
                // must not copy the key.
                Button("Copy Private Key") { copyKey() }
                    .flatSheetSecondaryButton()
                    .settlesBeforeTaps()
            } else {
                // Copy takes this spot once the key shows; the leaving Reveal
                // stops taking touches, so a tap meant for Copy is not taken
                // as a second Reveal.
                Button("Reveal Private Key") { revealKey() }
                    .glassButton()
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .contentFitMeasured { contentHeight = $0 }
        .contentFitDetent(
            contentHeight,
            estimate: revealed ? 340 : 250,
            navigationBar: false,
            step: revealed,
            stepResize: .milliseconds(300)
        )
        .presentationDragIndicator(.visible)
        .flatBottomSheetSurface()
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: revealed)
    }

    /// Revealing always requires authentication, regardless of the App Lock setting.
    private func revealKey() {
        Task {
            if await AppLockManager.shared.authenticate(reason: "Reveal this private key") {
                revealed = true
            }
        }
    }

    private func copyKey() {
        Task {
            guard await AppLockManager.shared.authenticate(reason: "Copy this private key") else { return }
            Clipboard.copySecret(nsec, confirmation: "Copied private key")
        }
    }
}
