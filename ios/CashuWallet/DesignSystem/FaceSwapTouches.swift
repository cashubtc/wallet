import SwiftUI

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
        if !AppRuntime.current.animationsEnabled { return true }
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
        let skipWait = !waitOnAppear || !AppRuntime.current.animationsEnabled
        _settledFor = State(initialValue: skipWait ? trigger : nil)
    }

    func body(content: Content) -> some View {
        let settled = !AppRuntime.current.animationsEnabled || settledFor == trigger
        content
            .allowsHitTesting(settled)
            .onChange(of: trigger) { _, _ in
                if !AppRuntime.current.animationsEnabled {
                    settledFor = trigger
                } else {
                    settledFor = nil
                }
            }
            .task(id: trigger) {
                guard settledFor != trigger else { return }
                if !AppRuntime.current.animationsEnabled {
                    settledFor = trigger
                    return
                }
                try? await Task.sleep(for: SharedAxis.duration)
                guard !Task.isCancelled else { return }
                settledFor = trigger
            }
    }
}
