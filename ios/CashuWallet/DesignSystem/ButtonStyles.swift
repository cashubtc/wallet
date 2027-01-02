import SwiftUI

/// Disabled control pair (fill / content), mirroring Android's M3 disabled
/// tokens (onSurface at 12% / 38%). A deliberate grey pair, not a translucency
/// wash of the enabled colors — dimming inverse ink over a dark sheet
/// collapsed the fill and label into nearly the same grey.
enum DisabledControlOpacity {
    static let fill: Double = 0.12
    static let content: Double = 0.38

    /// Disabled fill for controls whose *enabled* state is already a quiet
    /// translucency rather than inverse ink. `fill` (0.12) demotes solid ink,
    /// but it sits above the secondary button's enabled 0.11 — reusing it there
    /// made a disabled control brighter than an active one. This stays below.
    static let secondaryFill: Double = 0.06
}

extension View {
    /// Full-width CTA capsule. Outside a flat bottom sheet it matches the
    /// home-screen's neutral Liquid Glass action; inside one it becomes a
    /// solid inverse-ink primary action.
    ///
    /// Pass `prominent: true` for the inverted-ink fill (black in light / white
    /// in dark) used by the enabled primary action — matches Android
    /// `PrimaryButton`.
    ///
    /// Pass `destructive: true` for a solid system-red fill with a white label —
    /// the commit button of a confirm sheet whose action destroys something
    /// (key reset). Matches Android's error-colored confirm.
    func glassButton(prominent: Bool = false, destructive: Bool = false) -> some View {
        self.buttonStyle(FullWidthCapsuleButtonStyle(prominent: prominent, destructive: destructive))
    }

    /// A quiet, filled action for the secondary slot beside a sheet's single
    /// primary CTA (for example, Add Mint's Paste action).
    ///
    /// Pass `small: true` for the same capsule as wide as its words: an action
    /// set in a page's content instead of in its row of buttons ("Set an
    /// amount" under a request's code). Android `SmallSecondaryButton`.
    func flatSheetSecondaryButton(small: Bool = false) -> some View {
        self.buttonStyle(FlatSheetSecondaryButtonStyle(small: small))
    }

    /// Canonical borderless text-link button for tertiary actions
    /// ("Skip", "What is ecash?", "Copy", "Add by URL"). The single
    /// text-link vocabulary in the app — see `TextLinkButtonStyle`.
    func textLinkButton() -> some View {
        self.buttonStyle(TextLinkButtonStyle())
    }

    /// The tertiary action sitting directly beneath a full-width CTA
    /// ("Receive Later", the onboarding chassis' skip slot). It carries the
    /// capsule's own label type, so the pair differs by fill and ink alone and
    /// never by type — see `CtaStackTextLinkButtonStyle`. Inline links keep
    /// `textLinkButton()`.
    func ctaStackTextLinkButton() -> some View {
        self.buttonStyle(CtaStackTextLinkButtonStyle())
    }
}

/// Full-width capsule rendered as subtly-frosted Liquid Glass on iOS 26+,
/// with a `.quaternary` fill fallback on iOS 18–25. In a flat bottom sheet,
/// the same control becomes opaque inverse ink so its commit action remains
/// unmistakable against the quiet sheet surface.
///
/// `prominent` swaps to inverted ink — pure black fill / white label in light
/// mode, pure white fill / black label in dark — matching Android
/// `PrimaryButton`. Absolute colors (not `Color.primary` /
/// `systemBackground`) so sheets don't resolve to elevated greys.
struct FullWidthCapsuleButtonStyle: ButtonStyle {
    var prominent: Bool = false
    /// Solid system-red fill + white label in every scheme — the destructive
    /// confirm. Disabled still falls to the neutral grey pair.
    var destructive: Bool = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.bottomSheetSurfaceStyle) private var bottomSheetSurfaceStyle
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let ink = destructive ? Color(.systemRed) : (colorScheme == .dark ? Color.white : Color.black)
        let onInk = destructive ? Color.white : (colorScheme == .dark ? Color.black : Color.white)
        let solid = prominent || destructive || bottomSheetSurfaceStyle != .glass

        let labelInk = isEnabled
            ? (solid ? onInk : Color.primary)
            : Color.primary.opacity(DisabledControlOpacity.content)
        let label = configuration.label
            .font(.body.weight(.semibold))
            .frame(maxWidth: .infinity)
            .padding(.vertical, 18)
            .foregroundStyle(labelInk)
            // A spinner in the label (`LoadingButtonLabel`) takes its colour
            // from the tint, not the foreground: without this it stays the
            // system's light grey and vanishes into the white capsule in dark.
            .tint(labelInk)
            .contentShape(Capsule())

        return Group {
            if !isEnabled {
                // Disabled swaps to the grey pair regardless of surface — a
                // dimmed inverse-ink or glass ghost reads muddier than a
                // deliberate quiet fill with a muted label.
                label.background(Color.primary.opacity(DisabledControlOpacity.fill), in: Capsule())
            } else if solid {
                label
                    .background(ink, in: Capsule())
                    .scaleEffect(!reduceMotion && configuration.isPressed ? 0.97 : 1)
            } else if #available(iOS 26, *) {
                if reduceMotion {
                    label.glassEffect(
                        .regular.tint(Color.primary.opacity(0.15)),
                        in: Capsule()
                    )
                } else {
                    label.glassEffect(
                        .regular.tint(Color.primary.opacity(0.15)).interactive(),
                        in: Capsule()
                    )
                }
            } else {
                // iOS 26's `.interactive()` glass supplies its own press squish;
                // the fallback surface gets a scale-on-press so the tactile
                // feedback is at parity below iOS 26.
                label.background(.quaternary, in: Capsule())
                    .scaleEffect(!reduceMotion && configuration.isPressed ? 0.97 : 1)
            }
        }
        .opacity(isEnabled && configuration.isPressed ? 0.85 : 1)
        // Asymmetric, matching PressableButtonStyle: feedback belongs on
        // touch-down and has to feel immediate, while the release is the system
        // responding and can settle.
        .animation(
            reduceMotion
                ? nil
                : CashuMotion.press(isPressed: configuration.isPressed),
            value: configuration.isPressed
        )
    }
}

/// Equal-weight secondary companion to the solid primary sheet CTA. This is
/// intentionally opaque and quiet: sheets use it for a reversible helper
/// action, never to compete with the committing action alongside it.
struct FlatSheetSecondaryButtonStyle: ButtonStyle {
    /// As wide as its words and 36 pt tall, still 44 pt to a finger.
    var small = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font((small ? Font.subheadline : .body).weight(.semibold))
            .frame(maxWidth: small ? nil : .infinity)
            .padding(.horizontal, small ? 18 : 0)
            .padding(.vertical, small ? 8 : 18)
            .foregroundStyle(
                isEnabled ? Color.primary : Color.primary.opacity(DisabledControlOpacity.content)
            )
            .background(
                Color.primary.opacity(isEnabled ? 0.11 : DisabledControlOpacity.secondaryFill),
                in: Capsule()
            )
            .frame(minHeight: small ? 44 : nil)
            .contentShape(Capsule())
            .scaleEffect(isEnabled && !reduceMotion && configuration.isPressed ? 0.97 : 1)
            .opacity(isEnabled && configuration.isPressed ? 0.85 : 1)
            .animation(
                reduceMotion
                    ? nil
                    : CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}

/// Stable-geometry CTA content morph. The action label keeps the button's
/// width while a system progress indicator resolves in over it. Semantics stay
/// on the owning Button, whose accessibility label remains stable.
struct LoadingButtonLabel: View {
    let title: String
    let isLoading: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            Text(title)
                .opacity(isLoading ? 0 : 1)
                .blur(radius: !reduceMotion && isLoading ? 2 : 0)

            ProgressView()
                .opacity(isLoading ? 1 : 0)
                .blur(radius: !reduceMotion && isLoading ? 0 : 2)
        }
        .animation(
            reduceMotion ? .easeOut(duration: 0.15) : .smooth(duration: 0.26),
            value: isLoading
        )
        .accessibilityHidden(true)
    }
}

/// Borderless, text-only tertiary action ("Skip", "What is ecash?", "Copy",
/// "Add by URL"). The single canonical style for plain text links —
/// `.subheadline.weight(.medium)`, `.secondary`, with a press-dim and disabled
/// fade that match the rest of the button family. Layout (full-width, padding,
/// optional leading SF Symbol) stays at the call site, since text links vary
/// from inline ("Copy") to full-width ("Add by URL").
struct TextLinkButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.medium))
            .foregroundStyle(.secondary)
            .contentShape(Rectangle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
            .animation(
                CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}

/// A text link that reads as the CTA's sibling: same `.body.weight(.semibold)`
/// as `FullWidthCapsuleButtonStyle`, separated from it by ink and the absent
/// fill rather than by a second type size. Stacking a 15pt regular label under a
/// 17pt semibold capsule made the pair look like two unrelated controls.
struct CtaStackTextLinkButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 18)
            .contentShape(Rectangle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
            .animation(
                CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}
