import SwiftUI

extension View {
    /// Applies Liquid Glass on iOS 26+; falls back to `.quaternary` background.
    func liquidGlass<S: InsettableShape>(in shape: S, interactive: Bool = false) -> some View {
        modifier(AdaptiveGlassSurface(shape: shape, interactive: interactive))
    }

    /// Liquid Glass treatment for text-entry containers. The semantic separator
    /// adds a hairline edge that adapts with the system appearance and increased
    /// contrast settings without changing the field's layout or hit testing.
    func liquidGlassInput<S: InsettableShape>(in shape: S) -> some View {
        self
            .liquidGlass(in: shape)
            .overlay {
                shape
                    .stroke(Color(uiColor: .separator), lineWidth: 0.5)
                    .allowsHitTesting(false)
            }
    }
}

/// Shared implementation for the legacy glass modifiers. Bottom sheets opt
/// into an opaque surface vocabulary through the environment; all other views
/// retain their existing iOS 26 Liquid Glass behavior and earlier-OS fallback.
private struct AdaptiveGlassSurface<S: InsettableShape>: ViewModifier {
    @Environment(\.bottomSheetSurfaceStyle) private var bottomSheetSurfaceStyle
    @Environment(\.colorScheme) private var colorScheme

    let shape: S
    let interactive: Bool
    var fallbackMaterial: Material?

    @ViewBuilder
    func body(content: Content) -> some View {
        if bottomSheetSurfaceStyle == .compact {
            content.background(CompactSheetPalette.control(for: colorScheme), in: shape)
        } else if bottomSheetSurfaceStyle == .flat {
            content.background(Color.primary.opacity(0.11), in: shape)
        } else if #available(iOS 26, *) {
            content.glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else if let fallbackMaterial {
            content.background(fallbackMaterial, in: shape)
        } else {
            content.background(.quaternary, in: shape)
        }
    }
}
