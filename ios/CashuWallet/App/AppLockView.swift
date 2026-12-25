import LocalAuthentication
import SwiftUI

/// Full-screen gate shown while the wallet is locked. Auto-prompts once on
/// appear and offers a manual retry if the user cancels.
struct AppLockView: View {
    @EnvironmentObject private var appLock: AppLockManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var didPrompt = false

    var body: some View {
        ZStack {
            Color(.systemBackground).ignoresSafeArea()

            VStack(spacing: 16) {
                Spacer()

                Image(systemName: Self.biometryGlyph)
                    .font(.system(size: 44, weight: .regular))
                    .foregroundStyle(.secondary)
                    .symbolEffect(.pulse, options: .repeating, isActive: appLock.isAuthenticating && !reduceMotion)

                Text("Wallet Locked")
                    .font(.title3.weight(.semibold))

                Text("Authenticate to continue.")
                    .font(.callout)
                    .foregroundStyle(.secondary)

                Spacer()

                Button(action: { Task { await appLock.authenticate() } }) {
                    Text("Unlock")
                }
                .glassButton()
                .disabled(appLock.isAuthenticating)
                .opacity(appLock.isAuthenticating ? 0.5 : 1)
                .padding(.horizontal)
                .padding(.bottom, 32)
            }
        }
        .transition(.opacity)
        .task {
            guard !didPrompt else { return }
            didPrompt = true
            await appLock.authenticate()
        }
    }

    private static var biometryGlyph: String {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        switch context.biometryType {
        case .faceID: return "faceid"
        case .touchID: return "touchid"
        default: return "lock.fill"
        }
    }
}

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
