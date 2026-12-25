import SwiftUI

// MARK: - Concept Sheet

struct OnboardingConceptSheet: View {
    @Binding var isPresented: Bool
    /// Kept by the root, so a second opening starts at the measured height.
    @Binding var height: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Ecash is bearer cash for Bitcoin.")
                .font(.title.weight(.heavy))
                .tracking(-0.3)
                .lineSpacing(-1)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 8)

            VStack(alignment: .leading, spacing: 16) {
                Text("Whoever holds it, owns it. Your balance stays on this device, hidden from everyone else.")
                Text("Mints hold the Bitcoin behind your ecash. You can use several at once.")
                Text("Send instantly. Cash out to Lightning anytime.")
            }
            .font(.callout)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)

            Button(action: {
                HapticFeedback.selection()
                isPresented = false
            }) {
                Text("Got it")
            }
            // Dismissal only, so the quiet second-choice style, like the
            // Locked Ecash explainer's Got it.
            .flatSheetSecondaryButton()
            .padding(.top, 4)
        }
        .padding(28)
        // Size the sheet to its content. A `.medium` detent is a fraction of the
        // screen, not of the copy, so a `Spacer()` above the button used to
        // absorb the leftover — leaving a gap that grew with device height
        // (~107pt on iPhone 17e, ~134pt on iPhone 11) rather than a designed
        // value. Measuring keeps the copy-to-button gap a constant 20pt and
        // matches Android, whose sheet already hugs its content.
        .contentFitMeasured { height = $0 }
        // No `NavigationStack` here, so the detent must not reserve nav-bar
        // chrome. Very large accessibility text scrolls inside the clamped
        // sheet — the same contract as every other content-fit sheet.
        .contentFitDetent(height, estimate: 360, navigationBar: false)
        .presentationDragIndicator(.visible)
    }
}

// MARK: - Mint Backup Sheet

/// What "Find my mints" actually does. The chip deliberately names the
/// outcome rather than the transport, but this sheet is the one place the
/// user has explicitly asked how it works, and withholding the mechanism
/// there is the same opacity that made the old automatic lookup feel like
/// the wallet knew too much. Beat one matches the Settings copy almost word
/// for word (`NostrMintBackupSettingsSection`), so the two surfaces corroborate each
/// other and a curious user can find the toggle. Beat two is why the button
/// is safe to press. Beat three pre-answers the empty-handed outcome.
struct OnboardingMintBackupSheet: View {
    @Binding var isPresented: Bool
    /// Kept by the root, so a second opening starts at the measured height.
    @Binding var height: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Your mint list can be backed up.")
                .font(.title.weight(.heavy))
                .tracking(-0.3)
                .lineSpacing(-1)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 8)

            VStack(alignment: .leading, spacing: 16) {
                Text("Your wallet publishes an encrypted list of the mints you use to your Nostr relays. Only your seed phrase can open it.")
                Text("Find my mints looks that list up and stages every mint in it. Nothing is restored until you tap Restore.")
                Text("If you never published a list, nothing turns up. Add your mints by hand instead.")
            }
            .font(.callout)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)

            Button(action: {
                HapticFeedback.selection()
                isPresented = false
            }) {
                Text("Got it")
            }
            // Dismissal only, so the quiet second-choice style, like the
            // Locked Ecash explainer's Got it.
            .flatSheetSecondaryButton()
            .padding(.top, 4)
        }
        .padding(28)
        .contentFitMeasured { height = $0 }
        .contentFitDetent(height, estimate: 360, navigationBar: false)
        .presentationDragIndicator(.visible)
    }
}
