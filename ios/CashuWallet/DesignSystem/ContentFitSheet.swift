import SwiftUI
import UIKit

extension EnvironmentValues {
    /// Set by ``View/contentFitDetent(_:enabled:estimate:navigationBar:step:stepResize:)``
    /// so ``View/contentFitMeasured(_:)`` can report the sheet's top chrome from
    /// inside the `NavigationStack`, where the navigation bar is visible.
    @Entry var contentFitChrome: ContentFitChrome?
}

extension View {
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
