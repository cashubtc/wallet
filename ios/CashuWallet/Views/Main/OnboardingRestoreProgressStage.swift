import SwiftUI

/// Per-mint progress and results. Forward-only.
struct OnboardingRestoreProgressStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    let restore: RestoreFlowModel
    @State private var appeared = false

    private var restoreSubhead: String {
        if !restore.allSettled { return "Checking your mints…" }
        if restore.totalRecovered > 0 { return "Here's what we restored." }
        // Zero back is the outcome the user fears most. Name the one cause
        // they can still act on instead of leaving them to guess.
        return "No funds on these mints. If you used others, continue and restore them in Settings."
    }

    var body: some View {
        VStack(spacing: 0) {
            // Restoring the seed that is already installed keeps a failed launch's
            // reason until the restore is finished.
            if let error = restore.errorMessage ?? walletManager.startupFailureMessage {
                InlineNotice(message: error, severity: .error)
                    .padding(.horizontal)
            }
            Text("If you restored a different seed, continuing replaces your previous wallet. Its backup is kept until you continue.")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(.horizontal)
            OnboardingStagger(appeared: appeared, index: 0) {
                OnboardingStepHeader(
                    title: "Restoring wallet.",
                    subhead: restoreSubhead
                )
            }
            .padding(.top, OnboardingMetrics.titleTopInset)
            .padding(.bottom, 12)

            // The recovered total is a money value — it keeps its monospaced
            // digits and numeric content transition (Numbers Are Sacred).
            if restore.totalRecovered > 0 {
                Label("Recovered: \(AmountFormatter.grouped(restore.totalRecovered)) sats", systemImage: "checkmark.circle.fill")
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(.green)
                    .contentTransition(.numericText(value: Double(restore.totalRecovered)))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal)
                    .padding(.top, 8)
                    .padding(.bottom, 12)
            }

            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(restore.restoringMints, id: \.self) { url in
                            restoreProgressRow(url: url, phase: restore.restorePhases[url] ?? .pending)
                                .id(url)
                        }
                    }
                    .padding(.horizontal)
                    // Clearance equal to the fade band at both ends. A static
                    // edge mask can't tell "scrolled past" from "this is the
                    // end", so without this the first and last rows sit inside
                    // the gradient and render dimmed at rest — which is a
                    // defect, not a hint. Padded, the extremes park clear of
                    // the band and only genuinely-clipped rows dissolve.
                    .padding(.vertical, ScrollFadeMetrics.band)
                }
                .onChange(of: restore.currentlyRestoring) { _, active in
                    guard let active else { return }
                    withAnimation(CashuMotion.settle) { proxy.scrollTo(active, anchor: .center) }
                }
                // Both edges here, unlike the staging step: this list
                // auto-scrolls to whichever mint is working, so rows cross both
                // boundaries unattended. The recovered-total line is pinned
                // above and the chassis below, and rows were cutting dead
                // against each.
                .scrollEdgeFade(top: 0, bottom: 0)
            }
        }
        .padding(.top, 8)
        .animation(CashuMotion.settle, value: restore.totalRecovered)
        .animation(CashuMotion.settle, value: restore.allSettled)
        .onAppear {
            appeared = true
        }
    }

    private func restoreProgressRow(url: String, phase: MintRestorePhase) -> some View {
        RestoreMintProgressRow(url: url, phase: phase, iconUrl: restore.stagedMintIconUrls[url], name: restore.stagedMintName(for: url)) { restore.retry(url, using: walletManager) }
    }
}
