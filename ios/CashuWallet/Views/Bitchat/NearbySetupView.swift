import SwiftUI

/// What Nearby needs before it can look: Bluetooth permission, Bluetooth
/// switched on, or a device that has Bluetooth LE at all. The Cashu Request's
/// field of dots, still and dim, with the radio-waves glyph at its centre:
/// plain while Nearby is waiting to be allowed, struck through while
/// Bluetooth is off or was refused; one title that says what Nearby does or
/// what is missing; one line; one way forward, in the pay screens' quiet
/// button.
struct NearbySetupView: View {
    let phase: BitchatSendPhase
    let permissionDenied: Bool
    let walletStarting: Bool
    let onAllowBluetooth: () -> Void
    let onOpenAppSettings: () -> Void
    let onCheckAgain: () -> Void

    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        VStack(spacing: 16) {
            ZStack {
                NearbyDotField(face: .off)
                Image(systemName: iconName)
                    .font(.title)
                    .foregroundStyle(.secondary)
                    .frame(width: 56, height: 56)
                    // The sheet's own surface, so the dots stop short of the symbol.
                    .background(Circle().fill(CompactSheetPalette.sheet(for: colorScheme)))
            }
            .frame(height: NearbyReceiveRadar.fieldHeight)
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
                .flatSheetSecondaryButton()
                .padding(.top, 8)
            } else if phase == .bluetoothOff {
                Button(action: onOpenAppSettings) {
                    Text(NearbyCopy.openSettings)
                }
                .flatSheetSecondaryButton()
                .padding(.top, 8)

                Button(NearbyCopy.checkAgain, action: onCheckAgain)
                    .textLinkButton()
            } else if walletStarting {
                Button(action: onCheckAgain) {
                    Text(NearbyCopy.tryAgain)
                }
                .flatSheetSecondaryButton()
                .padding(.top, 8)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 8)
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

