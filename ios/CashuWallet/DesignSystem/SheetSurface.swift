import SwiftUI
import UIKit

extension EnvironmentValues {
    /// Identifies the presentation surface shared controls are rendered on.
    /// Compact sheets use an explicit tonal hierarchy; large flat sheets retain
    /// their existing semantic fills, and the wallet canvas keeps Liquid Glass.
    @Entry var bottomSheetSurfaceStyle: BottomSheetSurfaceStyle = .glass
}

enum BottomSheetSurfaceStyle {
    case glass
    case flat
    case compact
}

enum CompactSheetPalette {
    static func sheet(for colorScheme: ColorScheme) -> Color {
        colorScheme == .dark
            ? Color(red: 20 / 255, green: 20 / 255, blue: 20 / 255)
            : Color(red: 247 / 255, green: 247 / 255, blue: 247 / 255)
    }

    static func control(for colorScheme: ColorScheme) -> Color {
        colorScheme == .dark
            ? Color(red: 28 / 255, green: 28 / 255, blue: 28 / 255)
            : Color(red: 237 / 255, green: 237 / 255, blue: 237 / 255)
    }
}

extension View {
    /// Make a presented sheet/cover read as the same flat canvas as the home
    /// screen — base `systemBackground` (pure black in dark, white in light) —
    /// instead of iOS's default elevated-gray modal background. Apply to the
    /// content of every `.sheet`/`.fullScreenCover` (frosted HUDs excluded).
    func canvasSheetBackground() -> some View {
        modifier(CanvasSheetBackground())
    }

    /// Gives an app-designed bottom sheet the same opaque, adaptive surface as
    /// the mint selector. The environment flag also converts shared glass
    /// controls contained by this presentation into quiet semantic fills.
    func flatBottomSheetSurface() -> some View {
        self
            .environment(\.bottomSheetSurfaceStyle, .flat)
            .presentationBackground(Color(uiColor: .systemBackground))
    }

    /// Opaque, elevated surface for content-fit and fixed-height sheets. The
    /// perimeter catches a restrained amount of light without replacing the
    /// native sheet's shape, detents, dimming, or gesture behavior.
    func compactBottomSheetSurface() -> some View {
        walletSheetSurface(fillsScreen: false)
    }

    /// Full-height flows share Home's canvas; compact sheets retain their
    /// elevated surface. Controls and native presentation behavior stay the same.
    func walletSheetSurface(fillsScreen: Bool) -> some View {
        self
            .environment(\.bottomSheetSurfaceStyle, .compact)
            .presentationBackground {
                if fillsScreen {
                    WalletCanvasBackground()
                } else {
                    CompactSheetBackground()
                }
            }
    }
}

struct CompactSheetBackground: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.colorSchemeContrast) private var colorSchemeContrast

    private var rimMultiplier: Double {
        colorSchemeContrast == .increased ? 1.35 : 1
    }

    private var rimColor: Color {
        colorScheme == .dark ? .white : .black
    }

    private var rimOpacities: (top: Double, middle: Double, bottom: Double) {
        colorScheme == .dark ? (0.24, 0.10, 0.04) : (0.16, 0.07, 0.03)
    }

    var body: some View {
        CompactSheetPalette.sheet(for: colorScheme)
            .overlay {
                ContainerRelativeShape()
                    .strokeBorder(
                        LinearGradient(
                            stops: [
                                .init(
                                    color: rimColor.opacity(min(rimOpacities.top * rimMultiplier, 1)),
                                    location: 0
                                ),
                                .init(
                                    color: rimColor.opacity(min(rimOpacities.middle * rimMultiplier, 1)),
                                    location: 0.45
                                ),
                                .init(
                                    color: rimColor.opacity(min(rimOpacities.bottom * rimMultiplier, 1)),
                                    location: 1
                                ),
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        ),
                        lineWidth: colorSchemeContrast == .increased ? 1 : 0.5
                    )
                    .allowsHitTesting(false)
            }
    }
}

/// Pins a modal's presentation background to the *base*-elevation `systemBackground`.
/// Inside a sheet the plain semantic resolves to the elevated gray, so we resolve it
/// at base level (for the current color scheme) to match the home canvas exactly.
private struct CanvasSheetBackground: ViewModifier {
    func body(content: Content) -> some View {
        content.presentationBackground { WalletCanvasBackground() }
    }
}

private struct WalletCanvasBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        Color(uiColor: UIColor.systemBackground.resolvedColor(
            with: UITraitCollection(traitsFrom: [
                UITraitCollection(userInterfaceStyle: colorScheme == .dark ? .dark : .light),
                UITraitCollection(userInterfaceLevel: .base),
            ])
        ))
        .ignoresSafeArea()
    }
}
