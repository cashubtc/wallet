import SwiftUI

struct OnboardingRestoreMethodStage: View {
    let onBack: () -> Void
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            OnboardingBackButton(action: onBack)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, OnboardingMetrics.gutter)
                .padding(.top, OnboardingMetrics.barTopInset)

            OnboardingStagger(appeared: appeared, index: 0) {
                OnboardingStepHeader(
                    title: "Restore wallet.",
                    subhead: "Choose how to restore your wallet."
                )
            }
            .padding(.top, OnboardingMetrics.titleGap)

            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity)
        .onAppear {
            appeared = true
        }
    }
}
