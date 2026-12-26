import SwiftUI
import UIKit

// MARK: - Liquid Glass Adaptive Modifiers
// iOS 26+ Liquid Glass with graceful fallbacks for earlier versions.

extension EnvironmentValues {
    /// Identifies the presentation surface shared controls are rendered on.
    /// Compact sheets use an explicit tonal hierarchy; large flat sheets retain
    /// their existing semantic fills, and the wallet canvas keeps Liquid Glass.
    @Entry var bottomSheetSurfaceStyle: BottomSheetSurfaceStyle = .glass

    /// Set by ``View/contentFitDetent(_:enabled:estimate:navigationBar:step:stepResize:)``
    /// so ``View/contentFitMeasured(_:)`` can report the sheet's top chrome from
    /// inside the `NavigationStack`, where the navigation bar is visible.
    @Entry var contentFitChrome: ContentFitChrome?
}

enum BottomSheetSurfaceStyle {
    case glass
    case flat
    case compact
}

/// Disabled control pair (fill / content), mirroring Android's M3 disabled
/// tokens (onSurface at 12% / 38%). A deliberate grey pair, not a translucency
/// wash of the enabled colors — dimming inverse ink over a dark sheet
/// collapsed the fill and label into nearly the same grey.
/// Return in a multi-line machine-string field: see `returnClosesKeyboard(_:)`.
struct ReturnClosesKeyboard: ViewModifier {
    @Binding var text: String
    @FocusState private var isFocused: Bool

    /// True when `new` is `old` with one line break typed into it, which is
    /// what pressing Return does. A paste inserts more than one character.
    nonisolated static func isTypedReturn(old: String, new: String) -> Bool {
        new.count == old.count + 1
            && new.filter { $0 == "\n" }.count == old.filter { $0 == "\n" }.count + 1
            && new.replacingOccurrences(of: "\n", with: "") == old.replacingOccurrences(of: "\n", with: "")
    }

    func body(content: Content) -> some View {
        content
            .focused($isFocused)
            .submitLabel(.done)
            .onChange(of: text) { old, new in
                guard Self.isTypedReturn(old: old, new: new) else { return }
                text = old
                isFocused = false
            }
    }
}

enum DisabledControlOpacity {
    static let fill: Double = 0.12
    static let content: Double = 0.38

    /// Disabled fill for controls whose *enabled* state is already a quiet
    /// translucency rather than inverse ink. `fill` (0.12) demotes solid ink,
    /// but it sits above the secondary button's enabled 0.11 — reusing it there
    /// made a disabled control brighter than an active one. This stays below.
    static let secondaryFill: Double = 0.06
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

    static func iconInset(for colorScheme: ColorScheme) -> Color {
        colorScheme == .dark ? .black : .white
    }
}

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

    /// For a field that grows to several lines only to show a long machine
    /// string (a token, an invoice): Return closes the keyboard instead of
    /// typing a line break, which such a string never holds. A paste that
    /// carries line breaks is left as it is; the routing trims it.
    func returnClosesKeyboard(_ text: Binding<String>) -> some View {
        modifier(ReturnClosesKeyboard(text: text))
    }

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
    func flatSheetSecondaryButton() -> some View {
        self.buttonStyle(FlatSheetSecondaryButtonStyle())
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

    /// Make a presented sheet/cover read as the same flat canvas as the home
    /// screen — base `systemBackground` (pure black in dark, white in light) —
    /// instead of iOS's default elevated-gray modal background. Apply to the
    /// content of every `.sheet`/`.fullScreenCover` (frosted HUDs excluded).
    func canvasSheetBackground() -> some View {
        modifier(CanvasSheetBackground())
    }

    /// The ground under buttons pinned over content that scrolls behind them,
    /// on a page or sheet that wears the canvas. The quiet buttons are
    /// see-through and the cost line above them is bare text, so whatever
    /// passes under would show through both.
    func canvasFooter() -> some View {
        // In a stack a footer with nothing in it has no height. On its own an
        // empty one would take the whole page and cover it.
        VStack(spacing: 0) { self }
            .frame(maxWidth: .infinity)
            .background { WalletCanvasBackground() }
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

    /// One-shot, opacity-only fade for a full screen's content on entry. Plays
    /// once when the modified view first appears — not on internal state swaps —
    /// with zero positional or scale movement (the presenting sheet/cover owns the
    /// large motion). reduceMotion → instant, fully opaque, no animation.
    func screenEntryFade() -> some View {
        modifier(ScreenEntryFade())
    }

    /// Measures a content-fit sheet's body for
    /// ``contentFitDetent(_:enabled:estimate:navigationBar:)``. Apply to the body
    /// itself — inside the `NavigationStack`, for the sheets that host one.
    ///
    /// The `ScrollView` is load-bearing, not decoration. A detent derived from a
    /// measurement taken inside that same sheet is a feedback loop — measured
    /// height → detent → sheet height → the height proposed back to the content.
    /// Since the chrome allowance is close to the real chrome, the loop is
    /// *neutrally stable*: it settles wherever the first layout pass left it,
    /// which during the presentation transition is roughly full-screen, and then
    /// never recovers. A `ScrollView` proposes `nil` height to its content, so
    /// the measured view always reports its **ideal** size no matter how tall the
    /// sheet currently is — which breaks the loop.
    ///
    /// Never hang `.onGeometryChange` off a bare view to drive a detent.
    func contentFitMeasured(_ onHeight: @escaping (CGFloat) -> Void) -> some View {
        modifier(ContentFitMeasure(onHeight: onHeight))
    }

    /// Sizes a sheet to the height reported by ``contentFitMeasured(_:)``.
    /// Apply on the sheet root, *outside* any `NavigationStack` — detents can't
    /// be set from within the navigation content, which is why this is a pair.
    ///
    /// - Parameters:
    ///   - contentHeight: the measured body height; `0` until geometry lands.
    ///   - enabled: `false` falls through to `.large`, for steps that need the
    ///     full sheet (Send's keypad/confirm, mint discovery's scrolling list).
    ///   - estimate: first-frame stand-in before the measurement arrives, so the
    ///     sheet doesn't open tiny and then jump.
    ///   - navigationBar: whether the sheet hosts a `NavigationStack` with an
    ///     inline title. Pass `false` for a bare sheet, or its detent carries
    ///     44pt of chrome for a navigation bar that isn't there.
    ///   - stabilizeOpening: coalesce initial navigation and body measurements
    ///     while presenting a compact sheet. Later changes apply immediately.
    ///   - step: identity of the face that currently owns the height. Only
    ///     meaningful alongside `stepResize`.
    ///   - stepResize: how long the sheet takes to change height when `step`
    ///     changes; `nil` (the default) snaps. A duration rather than an
    ///     `Animation` because the modifier has to know when the move is over,
    ///     not only how to start it.
    func contentFitDetent(
        _ contentHeight: CGFloat,
        enabled: Bool = true,
        estimate: CGFloat = ContentFitSheetMetrics.bodyEstimate,
        navigationBar: Bool = true,
        stabilizeOpening: Bool = false,
        step: AnyHashable? = nil,
        stepResize: Duration? = nil
    ) -> some View {
        modifier(ContentFitDetent(
            contentHeight: contentHeight,
            enabled: enabled,
            estimate: estimate,
            navigationBar: navigationBar,
            stabilizeOpening: stabilizeOpening,
            step: step,
            stepResize: stepResize
        ))
    }

    /// Dissolves scroll content into the chrome at one or both edges, so rows
    /// fade out as they approach a pinned header or CTA instead of cutting
    /// against it.
    ///
    /// `top` / `bottom` are the distances from each edge at which the content is
    /// still fully clear — pass the measured height of whatever chrome sits
    /// there. The `band` above/below that inset is the gradient itself. `nil`
    /// leaves that edge alone, which is why `0` has to stay meaningful: it means
    /// "fade right at the container's own edge", the case where the chrome is a
    /// sibling rather than an overlay.
    ///
    /// One mask with one stop list, never two stacked masks — overlapping masks
    /// multiply their alpha and the shared band comes out twice as dark as
    /// either edge alone. Android mirrors this in `Modifier.scrollEdgeFade`.
    ///
    /// `underTabBar`: the content runs on under a tab bar, which draws iOS's
    /// own scroll edge effect over it. The mask reaches down under the bar
    /// with it; without that it stopped at the bar's edge and cut the rows
    /// there (Home). Leave `bottom` nil with it: the bar is the bottom edge.
    func scrollEdgeFade(
        top: CGFloat? = nil,
        bottom: CGFloat? = nil,
        band: CGFloat = ScrollFadeMetrics.band,
        underTabBar: Bool = false
    ) -> some View {
        mask {
            GeometryReader { proxy in
                LinearGradient(
                    stops: ScrollFadeMetrics.stops(
                        total: proxy.size.height,
                        top: top,
                        bottom: bottom,
                        band: band
                    ),
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
            .ignoresSafeArea(.container, edges: underTabBar ? .bottom : [])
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

// MARK: - Scroll Edge Fade

enum ScrollFadeMetrics {
    /// Distance over which content dissolves. Android holds the same value in
    /// `ScrollEdgeFade.kt` — the two fades are meant to be indistinguishable, so
    /// this number only ever moves in both places at once.
    static let band: CGFloat = 24

    /// Mask stops for ``SwiftUI/View/scrollEdgeFade(top:bottom:band:)``.
    ///
    /// Locations are forced non-decreasing on the way out. On a short container
    /// the two bands can otherwise cross, and a `LinearGradient` handed
    /// out-of-order stops renders a hard seam rather than clamping.
    static func stops(
        total rawTotal: CGFloat,
        top: CGFloat?,
        bottom: CGFloat?,
        band: CGFloat
    ) -> [Gradient.Stop] {
        let total = max(rawTotal, 1)
        var stops: [Gradient.Stop] = []

        if let top {
            stops.append(.init(color: .clear, location: 0))
            stops.append(.init(color: .clear, location: top / total))
            stops.append(.init(color: .black, location: (top + band) / total))
        } else {
            stops.append(.init(color: .black, location: 0))
        }

        if let bottom {
            stops.append(.init(color: .black, location: 1 - (bottom + band) / total))
            stops.append(.init(color: .clear, location: 1 - bottom / total))
            stops.append(.init(color: .clear, location: 1))
        } else {
            stops.append(.init(color: .black, location: 1))
        }

        var highWater: CGFloat = 0
        return stops.map { stop in
            highWater = max(highWater, min(max(stop.location, 0), 1))
            return .init(color: stop.color, location: highWater)
        }
    }
}

// MARK: - Sheet Close Button

/// Close ("xmark") button for sheet / full-screen-cover chrome with a full
/// 44×44pt tap target. A Button whose label is a bare SF Symbol is only
/// hit-testable on the glyph itself (~17pt), which made the sheet close
/// buttons feel broken — near-misses did nothing. Font and color propagate
/// from the call site (`.font`, `.foregroundStyle`), so styled headers can
/// use it too. Defaults to dismissing the enclosing presentation.
struct SheetCloseButton: View {
    @Environment(\.dismiss) private var dismiss
    var action: (() -> Void)? = nil

    var body: some View {
        Button {
            if let action { action() } else { dismiss() }
        } label: {
            Image(systemName: "xmark")
                .toolbarIconTapTarget()
        }
        .accessibilityLabel("Close")
    }
}

/// Sizes the label of an icon-only toolbar button.
///
/// Liquid Glass draws the button's capsule itself and sizes it to the label, so
/// a hard 44×44 frame there stretches the capsule sideways: the home screen's
/// gear and scanner, and every sheet's close button, rendered visibly wider and
/// fatter than the system back button beside them. From iOS 26 the label is
/// left alone so the system sizes and hit-tests these the way it does its own.
///
/// Before iOS 26 a toolbar icon carries no background, so it keeps the explicit
/// HIG-minimum 44×44pt tap target.
private struct ToolbarIconTapTarget: ViewModifier {
    @ViewBuilder
    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            content
        } else {
            content
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
    }
}

extension View {
    /// Gives an icon-only toolbar button's label the platform's own sizing.
    /// Apply inside the label, on the `Image`.
    func toolbarIconTapTarget() -> some View {
        modifier(ToolbarIconTapTarget())
    }
}

// MARK: - Shared Axis

/// Material 3 shared axis X — the same spec Android's `TwoFaceScreen` uses, so a
/// step swap reads identically on both platforms: both faces travel 30pt in one
/// direction over 300ms while the outgoing fades out and the incoming fades in.
///
/// This exists because a `NavigationStack` push cannot be used where the sheet's
/// height changes with the step. For the length of a UIKit push or pop the
/// arriving page is laid out at the *departing* page's height, so a sheet that
/// resizes with the transition delivers that page clipped — measured on an
/// iPhone 17 Pro, the mint shortlist came back cut through a row with ~158pt of
/// empty sheet under it. Holding the resize until the transition ends trades the
/// clip for a sheet that lands, pauses, then grows. Swapping the faces in place
/// has neither problem: the slide is ours, nothing is laid out against a stale
/// height, and the detent animates on the same beat.
///
/// The cost is the interactive back-swipe, which belongs to the push being given
/// up; callers draw a back control instead, exactly as Android does.
enum SharedAxis {
    static let duration: Duration = .seconds(0.3)
    private static let slide: CGFloat = 30
    private static let outgoingFade: TimeInterval = 0.09
    private static let incomingFade: TimeInterval = 0.21

    static func transition(forward: Bool, reduceMotion: Bool) -> AnyTransition {
        guard !reduceMotion else { return .opacity.combined(with: .leavesInert) }
        // The fades are staged, not crossed: the outgoing face is gone in 90ms
        // and the incoming one only starts after that. A plain symmetric
        // cross-dissolve leaves both legible at once and the two sets of rows
        // read as a double exposure. The travel keeps the full duration, so the
        // motion stays continuous underneath the swap.
        let travel = Animation.smooth(duration: 0.3)
        let out = Animation.easeIn(duration: outgoingFade)
        let incoming = Animation.easeOut(duration: incomingFade).delay(outgoingFade)
        return .asymmetric(
            insertion: .offset(x: forward ? slide : -slide).animation(travel)
                .combined(with: .opacity.animation(incoming)),
            removal: .offset(x: forward ? -slide : slide).animation(travel)
                .combined(with: .opacity.animation(out))
                .combined(with: .leavesInert)
        )
    }

    /// The same staged fades without the travel, for faces that replace each
    /// other in place: a status face and the confirm face it gives way to, or
    /// one status title and the next. Crossed, they shared a slot mid-swap
    /// ("Processing…" over the amount, then over "Payment Sent"). Nothing
    /// moves, so Reduce Motion keeps it.
    static let fadeThrough: AnyTransition = .asymmetric(insertion: fadeThroughIn, removal: fadeThroughOut)

    /// `fadeThrough`'s two halves, for a face that only ever arrives or only
    /// ever leaves that way. A transition chosen at run time sticks to the view
    /// from when it appeared, so one that appeared without a fade leaves
    /// without one unless its leaving half is fixed (Receive Ecash's warning).
    static let fadeThroughIn: AnyTransition = .opacity.animation(.easeOut(duration: incomingFade).delay(outgoingFade))
    static let fadeThroughOut: AnyTransition = AnyTransition.opacity.animation(.easeIn(duration: outgoingFade))
        .combined(with: .leavesInert)

    /// Drives the swap — the content transition *and* the sheet detent moving
    /// alongside it, so they are one motion rather than two.
    static func animation(reduceMotion: Bool) -> Animation {
        reduceMotion ? .easeInOut(duration: 0.2) : .smooth(duration: 0.3)
    }
}

// MARK: - Screen Entry Fade

/// A subtle opacity-only entrance for a screen's content. Because it carries its
/// own `entered` state and its own `.animation(value:)`, it fires exactly once on
/// appear and never interferes with a sibling `.animation(value:)` (e.g. a
/// confirm→success phase morph), which keys on a different value.
private struct ScreenEntryFade: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var entered = false

    func body(content: Content) -> some View {
        content
            .opacity(reduceMotion || entered ? 1 : 0)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: entered)
            .onAppear { entered = true }
    }
}

// MARK: - Canvas Sheet Background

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

// MARK: - Content-Fit Sheet Measurement

/// Reports the body's ideal height, but only from a layout pass that has actually
/// happened. See ``View/contentFitMeasured(_:)``.
///
/// The first pass after a sheet is presented reports garbage. Measured on an
/// iPhone 17 Pro presenting Send's no-mints face: the content comes back
/// **139.7 × 1032.3** while the enclosing `ScrollView` is still **139.7 × 0** —
/// the sheet has no laid-out geometry yet, so the body is measured at a third of
/// its real width, every line of text wraps about three times over, and the ideal
/// height is nearly triple the truth. The real pass, 402 × 368.3, lands
/// immediately after.
///
/// Passed straight through, that first number sets the detent to
/// `min(1032 + chrome, 90% of the screen)` — a full-height sheet with the content
/// stranded at the top, the exact bug this file's detent machinery kept being
/// blamed for. Recovery then depends on the corrected measurement arriving *and*
/// UIKit honouring it; a simulator wins that, a device need not.
///
/// So nothing is published until the container has a real height, and the last
/// measurement is re-published when it gets one. Gating on the container rather
/// than on the number itself keeps genuinely tall content — accessibility text
/// sizes — free to exceed the screen and scroll, which is what the ceiling in
/// ``ContentFitSheetMetrics/maxScreenFraction`` is for.
private struct ContentFitMeasure: ViewModifier {
    let onHeight: (CGFloat) -> Void

    @Environment(\.contentFitChrome) private var chrome
    @State private var bodyHeight: CGFloat = 0
    @State private var containerHeight: CGFloat = 0

    func body(content: Content) -> some View {
        ScrollView {
            content.onGeometryChange(for: CGFloat.self) { proxy in
                proxy.size.height
            } action: { newHeight in
                bodyHeight = newHeight
                publish()
            }
        }
        .scrollBounceBehavior(.basedOnSize)
        // Fires *after* the body's own measurement on the pass that gives the
        // sheet its geometry, which is why the republish here is load-bearing:
        // the real body height is already known by then and would otherwise
        // never be reported.
        .onGeometryChange(for: CGFloat.self) { proxy in
            proxy.size.height
        } action: { newHeight in
            containerHeight = newHeight
            publish()
        }
        // The grabber area and the inline navigation bar, as this sheet
        // actually lays them out. Unlike the height, this inset does not move
        // with the detent, so feeding it back into the detent is no loop.
        //
        // `nil` while the sheet has no height: a keyboard rising with the sheet
        // lays it out at zero for a moment, with no bar. Taken as real, that
        // shrank the detent by the bar, and UIKit ignores the correction that
        // follows while the sheet is moving, so the field ended up under the
        // keyboard.
        .onGeometryChange(for: CGFloat?.self) { proxy in
            proxy.size.height > 0 ? proxy.safeAreaInsets.top : nil
        } action: { top in
            if let top { chrome?.top = top }
        }
    }

    private func publish() {
        guard containerHeight > 0, bodyHeight > 0 else { return }
        onHeight(bodyHeight)
    }
}

// MARK: - Content-Fit Sheet Detent

/// Pins the sheet to the newest computed height.
///
/// Handing `presentationDetents` a fresh single-element set is not enough. The
/// body's height can be reported more than once as layout settles — a transient
/// value, then the real one, milliseconds apart. UIKit resolves the new set but
/// keeps the sheet on whichever detent it had already selected, so a transient
/// measurement wins and the final one is silently ignored. Measured on an
/// iPhone 17 Pro: 0 → 469 → 241pt in 70ms, leaving the sheet stuck at the 547pt
/// detent instead of settling on 319pt.
///
/// Binding the selection alongside the set removes the race — the sheet is told
/// which detent to be on, not merely which are available.
private struct ContentFitDetent: ViewModifier {
    let contentHeight: CGFloat
    let enabled: Bool
    let estimate: CGFloat
    let navigationBar: Bool
    let step: AnyHashable?
    let stepResize: Duration?
    /// The newest height for the step the sheet is moving to, held until the
    /// move ends (see `apply`). State, because the settle task runs on the
    /// view value it started with, whose `contentHeight` is the one from
    /// before the step measured itself.
    @State private var heldDetent: PresentationDetent?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var stabilizing: Bool
    @State private var selection: PresentationDetent
    /// The step `selection` was last chosen for, so a height change can be told
    /// apart from a step change. See ``apply(_:)``.
    @State private var lastStep: AnyHashable?
    /// Each step's last-known height, and whether a step resize is in flight.
    /// Both exist to keep ``detents`` right for the length of a move.
    @State private var knownPerStep: [AnyHashable?: PresentationDetent] = [:]
    @State private var moving = false
    @State private var moves = 0
    /// The sheet's own chrome, read rather than assumed. See ``measuredChrome``.
    @State private var chrome = ContentFitChrome()
    @State private var rootInsets: EdgeInsets?

    @MainActor
    init(
        contentHeight: CGFloat,
        enabled: Bool,
        estimate: CGFloat,
        navigationBar: Bool,
        stabilizeOpening: Bool,
        step: AnyHashable?,
        stepResize: Duration?
    ) {
        self.contentHeight = contentHeight
        self.enabled = enabled
        self.estimate = estimate
        self.navigationBar = navigationBar
        self.step = step
        self.stepResize = stepResize
        _stabilizing = State(initialValue: stabilizeOpening && enabled)
        // Seeded, not left nil: the first measurement to land after presentation
        // belongs to the step the sheet opened on, not a move to a new one.
        _lastStep = State(initialValue: step)
        // Seed with a detent the set actually contains. `.large` is not one:
        // while `enabled`, the set holds a single `.height(…)`, so a `.large`
        // seed is an invalid selection and the sheet opens full-height until
        // `onAppear` replaces it. That is a race — the simulator usually wins
        // it, a device often loses — and losing it is what put the Send sheet's
        // no-mints face on a full-height sheet with its content stranded at the
        // top.
        _selection = State(initialValue: Self.detent(
            for: contentHeight,
            enabled: enabled,
            estimate: estimate,
            navigationBar: navigationBar
        ))
    }

    @MainActor
    private static func detent(
        for contentHeight: CGFloat,
        enabled: Bool,
        estimate: CGFloat,
        navigationBar: Bool,
        measuredChrome: CGFloat? = nil
    ) -> PresentationDetent {
        guard enabled else { return .large }
        return .height(ContentFitSheetMetrics.detentHeight(
            for: contentHeight,
            estimate: estimate,
            hasNavigationBar: navigationBar,
            measuredChrome: measuredChrome
        ))
    }

    private var measuredDetent: PresentationDetent {
        Self.detent(
            for: contentHeight,
            enabled: enabled,
            estimate: estimate,
            navigationBar: navigationBar,
            measuredChrome: measuredChrome
        )
    }

    // Keep the opening estimate as the only target while the inline bar
    // lays out. Its top inset can report 0 → 122 → 70 in adjacent frames.
    private var detent: PresentationDetent {
        stabilizing && enabled && step == lastStep ? selection : measuredDetent
    }

    /// What the detent has to add to the body, from the sheet's own layout.
    ///
    /// A `.height` detent leaves out the window's bottom safe area: UIKit adds
    /// that below the requested height itself. So the detent needs the chrome
    /// above the body, plus any bottom inset the sheet keeps beyond the
    /// window's, which is negative where a sheet keeps less than the window.
    ///
    /// The top comes from the body, inside the `NavigationStack`, so it
    /// includes the inline navigation bar. It is never less than the root's own
    /// top inset, which covers bare sheets whose body sits in a nested scroll
    /// view. The bottom comes from the root, because a body with a pinned
    /// button below it (Receive's request) does not touch the bottom edge, and
    /// it is capped at the window's inset, because a focused field adds the
    /// keyboard to it.
    ///
    /// Until the body reports, a sheet with a navigation bar keeps the assumed
    /// chrome rather than a bare root's, which would be short by the whole bar.
    private var measuredChrome: CGFloat? {
        guard let rootInsets else { return nil }
        let top: CGFloat
        if let bodyTop = chrome.top {
            top = max(bodyTop, rootInsets.top)
        } else if !navigationBar {
            top = rootInsets.top
        } else {
            return nil
        }
        let windowBottom = ContentFitSheetMetrics.windowBottomInset
        return top + min(rootInsets.bottom, windowBottom) - windowBottom
    }

    /// The height being moved to, plus the one currently selected.
    ///
    /// At rest those are the same value, so this is a one-element set and the
    /// sheet is not user-draggable. They differ for exactly one update — a new
    /// measurement lands, `body` re-runs with the new `detent`, and `onChange`
    /// has not yet moved `selection` onto it — and that single update is the
    /// whole bug: a `selection` the set does not contain is invalid, and UIKit
    /// answers an invalid selection by opening the sheet **full height**.
    ///
    /// Seeding `selection` in `init` (see there) narrowed that window but cannot
    /// close it, because the set is recomputed from the live `contentHeight`
    /// while `selection` is frozen at the value from first construction. Whether
    /// the window is ever observed is pure timing — the same commit that never
    /// reproduced under XCUITest on a simulator reproduced every launch from
    /// Xcode, on Send's no-mints face. Keeping the old selection a member removes
    /// the race rather than narrowing it: the sheet holds its current height for
    /// that one update, then `onChange` converges it.
    ///
    /// Mid-resize the set additionally keeps every step's last-known height. A
    /// selection change only animates if the set holds the height the sheet is
    /// *currently* at for the whole animation; let a member drop the moment the
    /// selection lands and UIKit resizes on the spot, abandoning the animation a
    /// frame in. Measured: one intermediate height instead of twenty-plus.
    private var detents: Set<PresentationDetent> {
        guard stepResize != nil, moving else { return [detent, selection] }
        var members = Set(knownPerStep.values).union([detent, selection])
        if let heldDetent { members.insert(heldDetent) }
        return members
    }

    func body(content: Content) -> some View {
        content
            .environment(\.contentFitChrome, chrome)
            .onGeometryChange(for: EdgeInsets.self) { proxy in
                proxy.safeAreaInsets
            } action: { insets in
                rootInsets = insets
            }
            .presentationDetents(detents, selection: $selection)
            .task(id: stabilizing && contentHeight > 0 ? measuredDetent : nil) {
                guard stabilizing, contentHeight > 0 else { return }
                try? await Task.sleep(for: .milliseconds(40))
                guard !Task.isCancelled else { return }
                stabilizing = false
            }
            .onAppear { apply(detent) }
            .onChange(of: detent) { _, newDetent in apply(newDetent) }
            // Keep `lastStep` current even when two steps resolve to the same detent.
            .onChange(of: step) { apply(detent) }
            // A height can change in the same update as the step (the request
            // growing as its rows arrive); make sure it reaches `apply`.
            .onChange(of: contentHeight) { apply(detent) }
            // Keyed on the move counter so a second push/pop cancels the first
            // one's settle instead of pruning the set out from under it.
            .task(id: moves) {
                guard moving, let stepResize else { return }
                try? await Task.sleep(for: stepResize + .milliseconds(120))
                guard !Task.isCancelled else { return }
                // A height that arrived mid-move was held (see `apply`): move
                // onto it now, with the old height still in the set so the
                // animation runs, and drain any further updates that arrive
                // before this settle finishes.
                while let held = heldDetent {
                    heldDetent = nil
                    guard held != selection else { continue }
                    withAnimation(CashuMotion.stepResize(duration: stepResize.seconds)) { selection = held }
                    try? await Task.sleep(for: stepResize + .milliseconds(120))
                    guard !Task.isCancelled else { return }
                    knownPerStep[step] = held
                }
                moving = false
            }
    }

    /// Snaps by default. A caller that opted into `stepResize` gets an animated
    /// move, but only when the *step* changes: the height also changes as one
    /// step's measurement settles, and that arrives while the sheet is still
    /// sliding up, so animating it would make every content-fit sheet in the app
    /// visibly grow as it opens.
    private func apply(_ newDetent: PresentationDetent) {
        if step != lastStep || !enabled { stabilizing = false }
        // The step's own height can change while the sheet is still moving to
        // it (Receive's request grows as its expiry row appears). UIKit drops a
        // new selection mid-move and the sheet settled short, its last row
        // under the button. Hold it; the move's settle (see `body`) moves on.
        if moving, stepResize != nil, step == lastStep {
            heldDetent = newDetent
            return
        }
        defer {
            lastStep = step
            if stepResize != nil { knownPerStep[step] = newDetent }
        }
        guard let stepResize, step != lastStep, !reduceMotion else {
            moving = false
            heldDetent = nil
            selection = newDetent
            return
        }
        moving = true
        moves += 1
        heldDetent = nil
        withAnimation(CashuMotion.stepResize(duration: stepResize.seconds)) { selection = newDetent }
    }
}

private extension Duration {
    /// `Animation` still speaks in seconds.
    var seconds: Double {
        Double(components.seconds) + Double(components.attoseconds) / 1e18
    }
}

// MARK: - Content-Fit Sheet Metrics

/// The top chrome of one content-fit sheet, written by the measured body and
/// read by the detent. Handed down through the environment, so any measured
/// body inside the sheet, a pushed step included, can write to it.
@Observable
@MainActor
final class ContentFitChrome {
    /// The measured body's top safe-area inset: the inline navigation bar plus
    /// whatever the sheet keeps above it. `nil` until a body reports.
    var top: CGFloat?
}

/// The one place the content-fit sheet arithmetic lives. Every partial-height
/// sheet in the app — Send's compact input, Receive, Add mint, connect-a-mint,
/// onboarding's "What is ecash?" — hugs its content through
/// ``View/contentFitMeasured(_:)`` +
/// ``View/contentFitDetent(_:enabled:estimate:navigationBar:)``.
///
/// The chrome around the body is measured from the sheet itself. The constants
/// below only cover the first frame, before that measurement lands. Measured on
/// iOS 26.5 and 27, the inline navigation bar takes 70pt, not 44, which left
/// every sheet with a title 26pt short; on Receive's request that put the
/// Details row under the Copy button. On iOS 18 they added the home-indicator
/// inset that UIKit already adds, leaving sheets without a title 34pt too tall.
///
/// Measure in the sheet's own coordinates, never in `.global`: iOS 27 draws a
/// partial-height sheet scaled to its inset width (386 / 402 on an 18 Pro), so
/// global frames come out about 4% smaller than the layout they hold.
@MainActor
enum ContentFitSheetMetrics {
    /// Fallback for the inline navigation bar until the sheet's own top inset
    /// is measured.
    ///
    /// Notably absent: the drag indicator. `presentationDragIndicator` draws the
    /// grabber as an *overlay* over the content's own top padding, so reserving
    /// height for it doesn't move the content down — it just lands as dead space
    /// at the bottom of the sheet. Same for any "breathing room" fudge: each
    /// sheet's body already carries its own bottom padding, and the home
    /// indicator gets the safe-area inset below that.
    static let navigationBar: CGFloat = 44

    /// Fallback chrome above the measured body. The bottom safe area is *not*
    /// folded in here — it's 34pt on Face ID devices and 0 on home-button ones,
    /// so it's resolved per device in ``detentHeight(for:estimate:hasNavigationBar:measuredChrome:)``.
    static func chrome(hasNavigationBar: Bool) -> CGFloat {
        hasNavigationBar ? navigationBar : 0
    }

    /// First-frame stand-in before the geometry measurement lands.
    nonisolated static let bodyEstimate: CGFloat = 220

    /// Ceiling as a fraction of the screen. Past this the body scrolls inside
    /// the sheet rather than the sheet growing — at accessibility text sizes an
    /// unclamped detent would silently pin the sheet to full height.
    static let maxScreenFraction: CGFloat = 0.9

    /// - Parameter measuredChrome: the sheet's own chrome above and below the
    ///   body, once measured. `nil` uses the fallback constants.
    static func detentHeight(
        for contentHeight: CGFloat,
        estimate: CGFloat = bodyEstimate,
        hasNavigationBar: Bool = true,
        measuredChrome: CGFloat? = nil
    ) -> CGFloat {
        let body = contentHeight > 0 ? contentHeight : estimate
        let window = activeWindow
        let wanted: CGFloat
        if let measuredChrome {
            wanted = body + measuredChrome
        } else {
            let bottomInset: CGFloat
            if #available(iOS 26, *) {
                // iOS 26's floating glass sheets already rest above the home
                // indicator, so the window's bottom inset no longer applies to
                // sheet content — folding it in lands as dead space under the
                // sheet's own bottom padding (visible under onboarding's "Got it").
                bottomInset = 0
            } else {
                bottomInset = window?.safeAreaInsets.bottom ?? 0
            }
            wanted = body + chrome(hasNavigationBar: hasNavigationBar) + bottomInset
        }
        // Read the ceiling from the *screen*, never from the sheet's own
        // geometry — the latter would reintroduce the feedback loop this whole
        // mechanism exists to avoid.
        guard let screenHeight = window?.screen.bounds.height, screenHeight > 0 else { return wanted }
        return min(wanted, screenHeight * maxScreenFraction)
    }

    /// The bottom safe area UIKit adds under every `.height` detent: 34pt on
    /// Face ID iPhones, 0 on home-button ones.
    static var windowBottomInset: CGFloat {
        activeWindow?.safeAreaInsets.bottom ?? 0
    }

    static var activeWindow: UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return scene?.keyWindow ?? scene?.windows.first
    }
}

// MARK: - Settings Row Icon

/// Leading glyph for settings rows: a plain monochrome SF Symbol (no tile or
/// box), fixed-width so row titles align down a common column. Monochrome
/// (`.secondary` by default, `.red` for the lone destructive row).
struct SettingsRowIcon: View {
    let systemName: String
    var tint: Color = .secondary
    /// Grows with the text: a fixed 28pt column let the glyph run into its
    /// label at the accessibility sizes (Privacy's crossed-out eye).
    @ScaledMetric(relativeTo: .body) private var width: CGFloat = 28

    var body: some View {
        Image(systemName: systemName)
            .font(.body.weight(.semibold))
            .foregroundStyle(tint)
            .frame(width: width)
            .accessibilityHidden(true)
    }
}

// MARK: - Settings Canvas Components

/// Section grouping on a single-canvas Settings screen. Renders an
/// uppercase tracking-spaced title above its content; matches the
/// shape used by the root `SettingsView` so detail screens read as
/// the same family.
struct SettingsSectionGroup<Content: View>: View {
    let title: String?
    let content: () -> Content

    init(_ title: String? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let title {
                Text(title)
                    .cashuText(.overline)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 4)
                    .padding(.top, 16)
                    .padding(.bottom, 8)
            } else {
                Color.clear.frame(height: 8)
            }

            VStack(spacing: 0) {
                content()
            }
            .padding(.horizontal, 4)
        }
    }
}

/// Section footer text on a single-canvas Settings screen. Visual
/// weight matches an iOS Form section footer without nesting cards.
struct SettingsSectionFooter<Content: View>: View {
    let content: () -> Content

    init(@ViewBuilder content: @escaping () -> Content) {
        self.content = content
    }

    var body: some View {
        content()
            .font(.caption)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 6)
            .padding(.top, 8)
            .padding(.bottom, 12)
    }
}

// MARK: - Full Width Capsule Button Style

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
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            // A label that wraps at the largest text sizes stays centred.
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 18)
            .foregroundStyle(
                isEnabled ? Color.primary : Color.primary.opacity(DisabledControlOpacity.content)
            )
            .background(
                Color.primary.opacity(isEnabled ? 0.11 : DisabledControlOpacity.secondaryFill),
                in: Capsule()
            )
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

// MARK: - Text Link Button Style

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

// MARK: - Materialize transition (DESIGN.md §6 carve-out)

extension AnyTransition {
    /// Blur-to-sharp "materialize": content resolves from blur → sharp as it
    /// enters, riding whatever curve the caller animates with. It makes an
    /// element come *into focus* rather than merely scaling in. DESIGN.md §6
    /// carve-out — confirmation glyphs plus the onboarding stage and headline
    /// swaps (pre-wallet exemption), never money values; callers gate it
    /// behind `!reduceMotion` (this composes only onto non-reduce-motion
    /// branches).
    static var materializeBlur: AnyTransition { materializeBlur(radius: 4) }

    /// Parameterized variant: onboarding's stage swap enters at radius 6 and
    /// its chassis headline at 3 (onboarding-restyle-brief §5).
    static func materializeBlur(radius: CGFloat) -> AnyTransition {
        .modifier(
            active: BlurMaterializeModifier(radius: radius),
            identity: BlurMaterializeModifier(radius: 0)
        )
    }
}

// MARK: - Leaving faces stop taking touches

extension AnyTransition {
    /// A face that is leaving stops answering touches the moment it starts to
    /// go. SwiftUI keeps a removed view hit-testable for its whole removal
    /// transition, even once it has faded to nothing, so without this a tap
    /// meant for the arriving face could press a button or focus a field on the
    /// one that is already on its way out. The arriving face answers at once.
    static let leavesInert: AnyTransition = .asymmetric(
        insertion: .identity,
        removal: .modifier(
            active: HitTestingModifier(enabled: false),
            identity: HitTestingModifier(enabled: true)
        )
    )
}

private struct HitTestingModifier: ViewModifier {
    let enabled: Bool
    func body(content: Content) -> some View {
        content.allowsHitTesting(enabled)
    }
}

// MARK: - Arriving controls settle before taking touches

extension View {
    /// A control that arrives where the user just tapped ignores touches for
    /// the length of a face swap, so the second tap of a double tap cannot
    /// press it. It looks as it always does; only hit testing waits. Reduce
    /// Motion keeps the wait, since the double tap is just as likely there.
    func settlesBeforeTaps(when enabled: Bool = true) -> some View {
        modifier(SettlesBeforeTaps(trigger: true, waitOnAppear: enabled))
    }

    /// The same wait for a control that stays in place while its job changes
    /// (a Back that becomes a leave, a button relabelled for the next step):
    /// it starts again each time `trigger` changes.
    func settlesBeforeTaps<Trigger: Hashable>(after trigger: Trigger) -> some View {
        modifier(SettlesBeforeTaps(trigger: trigger, waitOnAppear: false))
    }
}

/// The same wait, kept by the action rather than by hit testing. A fast
/// second tap can be hit-tested against the screen before it redraws and
/// still run the action of the control that replaced it, so a control whose
/// job changes with the step also checks this gate when it fires. The step
/// change stamps it at the moment the state changes, not when the screen
/// catches up.
@MainActor
final class StepTapGate {
    private var changedAt: ContinuousClock.Instant?

    func stepChanged() {
        changedAt = .now
    }

    var isSettled: Bool {
        if IntegrationTestConfig.shouldDisableAnimations { return true }
        guard let changedAt else { return true }
        return ContinuousClock.now - changedAt >= SharedAxis.duration
    }
}

private struct SettlesBeforeTaps<Trigger: Hashable>: ViewModifier {
    let trigger: Trigger
    let waitOnAppear: Bool
    /// The trigger the control has settled for. A new trigger reads as
    /// unsettled in the same update that brings it, so no touch slips through
    /// before the wait starts.
    @State private var settledFor: Trigger?

    init(trigger: Trigger, waitOnAppear: Bool) {
        self.trigger = trigger
        self.waitOnAppear = waitOnAppear
        let skipWait = !waitOnAppear || IntegrationTestConfig.shouldDisableAnimations
        _settledFor = State(initialValue: skipWait ? trigger : nil)
    }

    func body(content: Content) -> some View {
        let settled = IntegrationTestConfig.shouldDisableAnimations || settledFor == trigger
        content
            .allowsHitTesting(settled)
            .onChange(of: trigger) { _, _ in
                if IntegrationTestConfig.shouldDisableAnimations {
                    settledFor = trigger
                } else {
                    settledFor = nil
                }
            }
            .task(id: trigger) {
                guard settledFor != trigger else { return }
                if IntegrationTestConfig.shouldDisableAnimations {
                    settledFor = trigger
                    return
                }
                try? await Task.sleep(for: SharedAxis.duration)
                guard !Task.isCancelled else { return }
                settledFor = trigger
            }
    }
}

private struct BlurMaterializeModifier: ViewModifier {
    let radius: CGFloat
    func body(content: Content) -> some View {
        content.blur(radius: radius)
    }
}

// MARK: - Edge swipe back with a custom Back button

extension View {
    /// Keeps the system's edge swipe back on a pushed page that draws its own
    /// Back button. Hiding the system button turns the swipe off; turn it back
    /// on only where the custom Back simply leaves the page, never where it
    /// steps back inside the page.
    func edgeSwipeBack(enabled: Bool) -> some View {
        background(EdgeSwipeBack(enabled: enabled).frame(width: 0, height: 0))
    }
}

private struct EdgeSwipeBack: UIViewControllerRepresentable {
    let enabled: Bool

    func makeUIViewController(context: Context) -> Controller { Controller() }

    func updateUIViewController(_ controller: Controller, context: Context) {
        controller.enabled = enabled
        controller.apply()
    }

    /// Stands in as the pop gesture's delegate while the page shows, and hands
    /// the gesture back to its own delegate when the page goes.
    final class Controller: UIViewController, UIGestureRecognizerDelegate {
        var enabled = false
        /// True between appearing and starting to leave. The gesture is taken
        /// only then: a SwiftUI update that lands after the page has started
        /// to go must not take it again, since nothing would hand it back and
        /// the stack would be left without a delegate once this page is freed.
        private var isShowing = false
        private weak var navigation: UINavigationController?
        private weak var originalDelegate: UIGestureRecognizerDelegate?

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            isShowing = true
            apply()
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            isShowing = false
            release()
        }

        func apply() {
            guard isShowing,
                  let navigation = navigationController ?? navigation,
                  let pop = navigation.interactivePopGestureRecognizer else { return }
            if pop.delegate !== self {
                originalDelegate = pop.delegate
                pop.delegate = self
            }
            self.navigation = navigation
            pop.isEnabled = true
        }

        private func release() {
            guard let pop = navigation?.interactivePopGestureRecognizer,
                  pop.delegate === self else { return }
            pop.delegate = originalDelegate
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            enabled && (navigation?.viewControllers.count ?? 0) > 1
        }
    }
}
