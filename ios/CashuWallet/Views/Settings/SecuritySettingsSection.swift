import LocalAuthentication
import SwiftUI

struct SecuritySettingsSection: View {
    @ObservedObject var settings = SettingsManager.shared

    @State private var biometryNoun = "Face ID"
    @State private var biometryAvailable = true
    @State private var authError: String?

    var body: some View {
        LazyVStack(spacing: 0) {
            SettingsSectionGroup(nil) {
                Toggle(isOn: appLockBinding) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Require \(biometryNoun)")
                        Text("Ask for \(biometryNoun) when opening the wallet.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 4)
                .padding(.vertical, 14)
            }

            SettingsSectionFooter {
                VStack(alignment: .leading, spacing: 8) {
                    if let authError {
                        InlineNotice(message: authError, severity: .error)
                    }
                    if !biometryAvailable {
                        Text("Set a device passcode in iOS Settings to use App Lock.")
                    }
                    Text("Your seed phrase always requires authentication to reveal, even when App Lock is off.")
                }
            }
        }
        .task { refreshBiometry() }
    }

    /// Enabling first confirms with a live auth and reverts to off on failure —
    /// you can't switch on a lock you can't satisfy.
    private var appLockBinding: Binding<Bool> {
        Binding(
            get: { settings.appLockEnabled },
            set: { newValue in
                authError = nil
                guard newValue else {
                    settings.appLockEnabled = false
                    return
                }
                Task {
                    let ok = await AppLockManager.shared.authenticateForAppLockEnablement()
                    settings.appLockEnabled = ok
                    if !ok {
                        authError = "Authentication failed. App Lock was not enabled. Try turning it on again."
                    }
                }
            }
        )
    }

    private func refreshBiometry() {
        let context = LAContext()
        let available = context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        biometryAvailable = available
        switch context.biometryType {
        case .faceID: biometryNoun = "Face ID"
        case .touchID: biometryNoun = "Touch ID"
        default: biometryNoun = available ? "your passcode" : "Face ID"
        }
    }
}
