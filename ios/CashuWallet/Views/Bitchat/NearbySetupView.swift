import SwiftUI

/// What Nearby needs before it can look: Bluetooth permission, Bluetooth
/// switched on, or a device that has Bluetooth LE at all. One glyph (radio
/// waves, struck through once Nearby can't look without a trip to Settings),
/// one title that says what Nearby does or what is missing, one line, one way
/// forward.
struct NearbySetupView: View {
    let phase: BitchatSendPhase
    let permissionDenied: Bool
    let walletStarting: Bool
    let onAllowBluetooth: () -> Void
    let onOpenAppSettings: () -> Void
    let onCheckAgain: () -> Void

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: iconName)
                .font(.largeTitle)
                .imageScale(.large)
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)

            VStack(spacing: 6) {
                Text(title)
                    .cashuText(.title3)
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)

                Text(supporting)
                    .cashuText(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 12)

            if phase == .permissionRequired {
                Button(action: permissionDenied ? onOpenAppSettings : onAllowBluetooth) {
                    Text(permissionDenied ? NearbyCopy.openSettings : NearbyCopy.permissionAction)
                }
                .glassButton()
                .padding(.top, 8)
            } else if phase == .bluetoothOff {
                Button(action: onOpenAppSettings) {
                    Text(NearbyCopy.openSettings)
                }
                .glassButton()
                .padding(.top, 8)

                Button(NearbyCopy.checkAgain, action: onCheckAgain)
                    .textLinkButton()
            } else if walletStarting {
                Button(action: onCheckAgain) {
                    Text(NearbyCopy.tryAgain)
                }
                .glassButton()
                .padding(.top, 8)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 16)
        .padding(.bottom, 28)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier("bitchatSetup")
    }

    /// Waves while Nearby only needs allowing; struck through once it can't
    /// look without a trip to Settings (refused, Bluetooth off, no LE).
    private var iconName: String {
        phase == .permissionRequired && !permissionDenied
            ? NearbyIcon.bluetoothPromptSystemName
            : NearbyIcon.bluetoothOffSystemName
    }

    private var title: String {
        switch phase {
        case .permissionRequired: return permissionDenied ? NearbyCopy.permissionDeniedTitle : NearbyCopy.permissionTitle
        case .bluetoothOff: return NearbyCopy.bluetoothOffTitle
        default: return NearbyCopy.unavailableTitle
        }
    }

    private var supporting: String {
        switch phase {
        case .permissionRequired: return permissionDenied ? NearbyCopy.permissionDeniedBody : NearbyCopy.permissionBody
        case .bluetoothOff: return NearbyCopy.bluetoothOffBody
        default: return walletStarting ? NearbyCopy.walletStarting : NearbyCopy.unavailableBody
        }
    }
}
