import SwiftUI

/// Opaque cover painted while the app is inactive/backgrounded, so balances
/// don't leak into the app-switcher snapshot.
struct PrivacyCoverView: View {
    var body: some View {
        ZStack {
            Color(.systemBackground).ignoresSafeArea()
            Image(systemName: "lock.fill")
                .font(.system(size: 40, weight: .regular))
                .foregroundStyle(.tertiary)
        }
        .accessibilityLabel("Wallet hidden")
    }
}
