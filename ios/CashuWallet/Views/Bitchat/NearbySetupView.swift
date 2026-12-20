import SwiftUI

/// What Nearby needs before it can look: Bluetooth permission, Bluetooth
/// switched on, or a device that has Bluetooth LE at all. One glyph, one title,
/// one line, one way forward.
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
                    Text(permissionDenied ? NearbyCopy.openAppSettings : NearbyCopy.permissionAction)
                }
                .glassButton()
                .padding(.top, 8)
            } else if phase == .bluetoothOff {
                Button(action: onOpenAppSettings) {
                    Text(NearbyCopy.bluetoothOffAction)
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

    private var iconName: String {
        switch phase {
        case .permissionRequired: return NearbyIcon.bluetoothPromptSystemName
        default: return NearbyIcon.bluetoothOffSystemName
        }
    }

    private var title: String {
        switch phase {
        case .permissionRequired: return NearbyCopy.permissionTitle
        case .bluetoothOff: return NearbyCopy.bluetoothOffTitle
        default: return NearbyCopy.unavailableTitle
        }
    }

    private var supporting: String {
        switch phase {
        case .permissionRequired: return NearbyCopy.permissionBody
        case .bluetoothOff: return NearbyCopy.bluetoothOffBody
        default: return walletStarting ? NearbyCopy.walletStarting : NearbyCopy.unavailableBody
        }
    }
}
