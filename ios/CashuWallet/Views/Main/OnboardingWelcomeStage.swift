import SwiftUI

struct OnboardingWelcomeStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let createError: String?
    let onInfo: () -> Void
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            // "What is ecash?" lives here rather than in the chassis: as a
            // tertiary text link it made welcome the only 3-slot step, so the
            // button stack changed height the moment you left it. It sits in
            // the bar band's trailing slot — opposite where other steps put
            // Back — so the band reads the same everywhere and the chassis
            // holds a steady two buttons.
            OnboardingInfoButton {
                HapticFeedback.selection()
                onInfo()
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
            .padding(.horizontal, OnboardingMetrics.gutter)
            .padding(.top, OnboardingMetrics.barTopInset)

            OnboardingStagger(appeared: appeared, index: 0) {
                // The only title that keeps a hardcoded break. Left to wrap
                // naturally it wraps after "In" — "Private cash. In" / "your
                // pocket." — splitting the second sentence. Breaking at the
                // sentence boundary is the deliberate exception.
                OnboardingStepHeader(
                    title: "Private cash.\nIn your pocket.",
                    subhead: "An ecash wallet for Bitcoin and Lightning."
                )
            }
            // Welcome now draws a bar button like every other step, so it uses
            // the same barTopInset + barHeight + titleGap stack instead of
            // titleTopInset — the title lands on the identical line either way.
            .padding(.top, OnboardingMetrics.titleGap)

            Spacer(minLength: 0)

            if let error = walletManager.startupFailureMessage {
                ErrorBannerView(message: "Couldn't start the wallet. \(error)", severity: .error)
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }

            if let error = createError {
                InlineNotice(message: error, severity: .error)
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }
        }
        .frame(maxWidth: .infinity)
        .animation(CashuMotion.settle, value: createError)
        .animation(CashuMotion.settle, value: walletManager.startupFailureMessage)
        .onAppear {
            appeared = true
        }
    }
}
