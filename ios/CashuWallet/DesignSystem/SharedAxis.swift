import SwiftUI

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
