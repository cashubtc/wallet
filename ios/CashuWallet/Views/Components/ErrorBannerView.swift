import SwiftUI

// MARK: - Severity

/// The one severity vocabulary shared by every error surface in the app, and
/// shared by name with Android's `NoticeSeverity`.
///
/// - `error`   — the action failed or is blocked. Something broke.
/// - `caution` — non-blocking "proceed carefully / this won't work here".
///               (Orange also means *pending* elsewhere; the glyph keeps the
///               two distinct.)
/// - `info`    — a neutral precondition, not a failure yet.
/// - `success` — confirmation.
///
/// The *names* match Android. The *glyphs* deliberately do not: Material uses a
/// filled circle for field errors and reserves the triangle for warnings, while
/// Apple leans on the triangle for errors. Each platform follows its own
/// convention — see docs/product/inline-error-fixes.md §2.
enum ErrorSeverity {
    case error, caution, info, success

    var icon: String {
        switch self {
        case .error:   return "exclamationmark.triangle.fill"
        case .caution: return "exclamationmark.circle.fill"
        case .info:    return "info.circle.fill"
        case .success: return "checkmark.circle.fill"
        }
    }

    /// Text + icon tint. System semantic colours only, so they adapt to dark
    /// mode and Increase Contrast without a custom palette.
    var foreground: Color {
        switch self {
        case .error:   return Color(.systemRed)
        case .caution: return Color(.systemOrange)
        case .info:    return .secondary
        case .success: return Color(.systemGreen)
        }
    }

    /// Ink for a note written in colour with no glyph: the line under an
    /// amount, the first line of a note after a screen's lines, a mint's problem
    /// on Transfer. An error is red. A caution is never red: no orange is
    /// both native and legible as text on white, so in light mode its words
    /// are the plain label ink, and in dark mode the system orange. Anything
    /// else stays secondary.
    var noteForeground: Color {
        noteColor.map { Color(uiColor: $0) } ?? .secondary
    }

    /// The colour behind `noteForeground` for the tiers that are said in
    /// colour, nil for the ones that stay secondary. System colours only.
    var noteColor: UIColor? {
        switch self {
        case .error:          return .legibleRed
        case .caution:        return .cautionWords
        case .info, .success: return nil
        }
    }

    /// Prefix spoken by VoiceOver so the tier is announced, not just the message.
    var announcementPrefix: String {
        switch self {
        case .error:   return "Error. "
        case .caution: return "Caution. "
        case .info:    return ""
        case .success: return ""
        }
    }
}

private extension UIColor {
    /// The system red, except in light mode, where it takes the red iOS uses
    /// under Increase Contrast: the standard one falls short of 4.5:1 as text
    /// on white. Dark mode's red already clears it.
    static let legibleRed = UIColor { traits in
        guard traits.userInterfaceStyle != .dark else { return .systemRed.resolvedColor(with: traits) }
        return .systemRed.resolvedColor(with: traits.modifyingTraits { $0.accessibilityContrast = .high })
    }

    /// Caution in words. The system orange is 2.2:1 as text on white, so in
    /// light mode the words are the label's ink, as Apple's own apps write
    /// them, and the orange stays on the glyphs. Dark mode carries the system
    /// orange itself.
    static let cautionWords = UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? .systemOrange.resolvedColor(with: traits)
            : .label.resolvedColor(with: traits)
    }
}

// MARK: - Inline notice (the inline channel)

/// The inline error channel: validation under a control, and preconditions that
/// block the primary action.
///
/// **Never draws a container.** Apple renders validation as plain coloured
/// caption text directly under the control it belongs to — Settings and App
/// Store account creation both do exactly this. A tinted box here would read as
/// someone else's design system.
///
/// The other channels, per docs/product/inline-error-fixes.md §1b:
/// - already happened, nothing to fix → `.errorBanner(_:)`
/// - blocks the whole screen → `ContentUnavailableView`
struct InlineNotice: View {
    let message: String
    /// Optional bold leading line (e.g. "New mint"). When present the `message`
    /// drops to a secondary explanatory body.
    var title: String? = nil
    var severity: ErrorSeverity
    /// Optional second line, always secondary — for amounts / supporting detail.
    var detail: String? = nil
    /// Hide the leading glyph, for footers that read as plain text.
    var showsIcon: Bool = true
    /// Centre the glyph + text as a group, for a notice that floats under a
    /// centred amount rather than sitting in a left-aligned form.
    var isCentered: Bool = false

    /// Set by `DetailNotes`: the note follows a screen's centred lines, so it
    /// is centred like them and has no glyph.
    @Environment(\.noticeFollowsDetailLines) private var followsDetailLines

    var body: some View {
        Group {
            if followsDetailLines {
                detailNote
            } else {
                standalone
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityText)
        .onChange(of: accessibilityText, initial: true) { _, _ in
            // Owned here so no call site can forget it. This is exactly what the
            // hand-rolled copy in SendView used to drop.
            guard severity != .info else { return }
            AccessibilityNotification.Announcement(accessibilityText).post()
        }
    }

    /// A note after a screen's lines: `.footnote`, one step under them, the
    /// title on its own line, and no glyph, so the words carry the tier
    /// (`DetailNoteInk`).
    private var detailNote: some View {
        VStack(spacing: 2) {
            if let title {
                Text(title)
                    .fontWeight(.semibold)
                    .foregroundStyle(DetailNoteInk.title(severity).style)
            }

            Text(message)
                .foregroundStyle(DetailNoteInk.message(severity, hasTitle: title != nil).style)
                .textSelection(.enabled)

            if let detail {
                Text(detail)
                    .foregroundStyle(DetailNoteInk.secondary.style)
            }
        }
        .font(.footnote)
        .fixedSize(horizontal: false, vertical: true)
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
    }

    private var standalone: some View {
        HStack(alignment: .top, spacing: 6) {
            if showsIcon {
                Image(systemName: severity.icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(severity.foreground)
                    .accessibilityHidden(true)
            }

            VStack(alignment: isCentered ? .center : .leading, spacing: 2) {
                if let title {
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                // Selectable, so a mint's own error can be copied into a
                // support message with a long press.
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)

                if let detail {
                    Text(detail)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if !isCentered {
                Spacer(minLength: 0)
            }
        }
        .multilineTextAlignment(isCentered ? .center : .leading)
        .frame(maxWidth: .infinity, alignment: isCentered ? .center : .leading)
    }

    private var accessibilityText: String {
        Self.spokenText(message: message, title: title, severity: severity, detail: detail)
    }

    /// What VoiceOver hears, with the tier first: "Caution. New mint. You
    /// haven't used…". The same with a glyph or without one.
    static func spokenText(message: String, title: String?, severity: ErrorSeverity, detail: String?) -> String {
        var parts = [severity.announcementPrefix + (title.map { "\($0). " } ?? "") + message]
        if let detail { parts.append(detail) }
        return parts.joined(separator: " ")
    }
}

extension EnvironmentValues {
    /// True inside `DetailNotes`: an `InlineNotice` there follows the
    /// screen's centred lines.
    @Entry var noticeFollowsDetailLines = false
}

/// How a note after a screen's lines colours its words. It has no glyph, so a
/// tier said in colour (`ErrorSeverity.noteColor`: an error's red, a
/// caution's ink) goes on its first line: the title, or the message when
/// there is none. Everything else keeps a plain ink: a title primary, a body
/// secondary like the lines above it.
enum DetailNoteInk: Equatable {
    case primary
    case secondary
    case tier(ErrorSeverity)

    static func title(_ severity: ErrorSeverity) -> DetailNoteInk {
        severity.noteColor == nil ? .primary : .tier(severity)
    }

    static func message(_ severity: ErrorSeverity, hasTitle: Bool) -> DetailNoteInk {
        guard !hasTitle, severity.noteColor != nil else { return .secondary }
        return .tier(severity)
    }

    var style: AnyShapeStyle {
        switch self {
        case .primary:            AnyShapeStyle(.primary)
        case .secondary:          AnyShapeStyle(DetailLineMetrics.ink)
        case .tier(let severity): AnyShapeStyle(severity.noteForeground)
        }
    }
}

// MARK: - Banner presentation (the transient channel)

extension View {
    /// Pins a floating error banner to the bottom safe area while `message` is
    /// non-nil. For failures that already happened and have nothing to fix in
    /// place — a backup that failed, a delete that didn't take.
    ///
    /// Do NOT use on screens whose bottom safe area is owned by a primary CTA
    /// (Send/Pay); those use `InlineNotice`.
    func errorBanner(
        _ message: Binding<String?>,
        severity: ErrorSeverity = .error,
        retry: (() -> Void)? = nil
    ) -> some View {
        modifier(ErrorBannerModifier(message: message, severity: severity, retry: retry))
    }

    /// Softens the presenting canvas while a native bottom sheet is visible.
    /// The system scrim still owns separation; this deliberately stays subtle.
    func bottomSheetBackdrop(isPresented: Bool) -> some View {
        modifier(BottomSheetBackdropModifier(isPresented: isPresented))
    }

    /// Reports user-driven native sheet dismissal before its animation begins.
    /// SwiftUI updates an item-backed sheet binding later for outside taps, so
    /// the presenting canvas uses this signal to release its blur in sync.
    func observeBottomSheetDismissal(
        _ onDismissalStateChanged: @escaping (Bool) -> Void
    ) -> some View {
        background {
            BottomSheetDismissalObserver(
                onDismissalStateChanged: onDismissalStateChanged
            )
            .frame(width: 0, height: 0)
        }
    }

    /// Reports `true` when the sheet this view sits in starts to close (a
    /// swipe, a tap outside, or a close in code) and `false` if a swipe is let
    /// go of and the sheet stays. Reads only the sheet's own appearance, so it
    /// can sit inside a sheet that `observeBottomSheetDismissal` also watches.
    func onSheetClosingChange(_ action: @escaping (Bool) -> Void) -> some View {
        background {
            SheetClosingObserver(onChange: action)
                .frame(width: 0, height: 0)
        }
    }

    /// `.sheet(isPresented:)` that also softens the presenting screen.
    ///
    /// Home and History hand-wire `bottomSheetBackdrop` because they own every
    /// presentation flag at the screen root. Settings (and any screen built
    /// from self-contained sections) can't: the flags live in nested sections
    /// that never see the page root. This wrapper reports its effective
    /// presentation upward as a preference — dismissal-synced through the same
    /// observer Home uses — and `bottomSheetBackdropHost()` on the page root
    /// turns any reported sheet into the canvas blur. One vocabulary, every
    /// bottom sheet.
    func backdropSheet<C: View>(
        isPresented: Binding<Bool>,
        onDismiss: (() -> Void)? = nil,
        @ViewBuilder content: @escaping () -> C
    ) -> some View {
        modifier(BackdropSheetModifier(
            isPresented: isPresented,
            onDismiss: onDismiss,
            sheetContent: content
        ))
    }

    /// Item-backed twin of `backdropSheet(isPresented:)`.
    func backdropSheet<Item: Identifiable, C: View>(
        item: Binding<Item?>,
        onDismiss: (() -> Void)? = nil,
        @ViewBuilder content: @escaping (Item) -> C
    ) -> some View {
        modifier(BackdropSheetItemModifier(
            item: item,
            onDismiss: onDismiss,
            sheetContent: content
        ))
    }

    /// Apply at a page's root: softens the whole page while any
    /// `backdropSheet` presented from its subtree is up.
    func bottomSheetBackdropHost() -> some View {
        modifier(BottomSheetBackdropHost())
    }
}

/// Count of effectively-presented `backdropSheet`s below a host. A count, not
/// a Bool, so sibling sheets on one chain accumulate via `transformPreference`
/// instead of the last `.preference` silently winning.
private struct BottomSheetPresenceKey: PreferenceKey {
    static var defaultValue = 0
    static func reduce(value: inout Int, nextValue: () -> Int) {
        value += nextValue()
    }
}

private struct BackdropSheetModifier<C: View>: ViewModifier {
    @Binding var isPresented: Bool
    let onDismiss: (() -> Void)?
    @ViewBuilder let sheetContent: () -> C

    @State private var isDismissing = false

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $isPresented, onDismiss: onDismiss) {
                sheetContent()
                    .observeBottomSheetDismissal { isDismissing = $0 }
            }
            .transformPreference(BottomSheetPresenceKey.self) {
                $0 += (isPresented && !isDismissing) ? 1 : 0
            }
            .onChange(of: isPresented) { _, presented in
                if presented { isDismissing = false }
            }
    }
}

private struct BackdropSheetItemModifier<Item: Identifiable, C: View>: ViewModifier {
    @Binding var item: Item?
    let onDismiss: (() -> Void)?
    @ViewBuilder let sheetContent: (Item) -> C

    @State private var isDismissing = false

    func body(content: Content) -> some View {
        content
            .sheet(item: $item, onDismiss: onDismiss) { value in
                sheetContent(value)
                    .observeBottomSheetDismissal { isDismissing = $0 }
            }
            .transformPreference(BottomSheetPresenceKey.self) {
                $0 += (item != nil && !isDismissing) ? 1 : 0
            }
            .onChange(of: item != nil) { _, presented in
                if presented { isDismissing = false }
            }
    }
}

private struct BottomSheetBackdropHost: ViewModifier {
    @State private var presentedCount = 0

    func body(content: Content) -> some View {
        content
            .onPreferenceChange(BottomSheetPresenceKey.self) { presentedCount = $0 }
            .bottomSheetBackdrop(isPresented: presentedCount > 0)
    }
}

private struct BottomSheetBackdropModifier: ViewModifier {
    let isPresented: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        let animation: Animation? = if reduceMotion {
            nil
        } else if isPresented {
            .easeOut(duration: 0.14)
        } else {
            .easeOut(duration: 0.03)
        }

        content
            .blur(radius: isPresented ? 2.5 : 0)
            .animation(animation, value: isPresented)
    }
}

private struct SheetClosingObserver: UIViewControllerRepresentable {
    let onChange: (Bool) -> Void

    func makeUIViewController(context: Context) -> ObserverViewController {
        let controller = ObserverViewController()
        controller.onChange = onChange
        return controller
    }

    func updateUIViewController(_ controller: ObserverViewController, context: Context) {
        controller.onChange = onChange
    }

    final class ObserverViewController: UIViewController {
        var onChange: ((Bool) -> Void)?

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            // Covered by another page is not closing; only a dismissal counts.
            var ancestor: UIViewController? = self
            while let current = ancestor {
                if current.isBeingDismissed || current.navigationController?.isBeingDismissed == true {
                    onChange?(true)
                    current.transitionCoordinator?.animate(alongsideTransition: nil) { [weak self] context in
                        if context.isCancelled { self?.onChange?(false) }
                    }
                    return
                }
                ancestor = current.parent
            }
        }
    }
}

private struct BottomSheetDismissalObserver: UIViewControllerRepresentable {
    let onDismissalStateChanged: (Bool) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onDismissalStateChanged: onDismissalStateChanged)
    }

    func makeUIViewController(context: Context) -> ObserverViewController {
        let controller = ObserverViewController()
        controller.coordinator = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: ObserverViewController, context: Context) {
        context.coordinator.onDismissalStateChanged = onDismissalStateChanged
        controller.coordinator = context.coordinator
        context.coordinator.attach(from: controller)
    }

    static func dismantleUIViewController(
        _ controller: ObserverViewController,
        coordinator: Coordinator
    ) {
        coordinator.detach()
    }

    final class ObserverViewController: UIViewController {
        weak var coordinator: Coordinator?

        override func didMove(toParent parent: UIViewController?) {
            super.didMove(toParent: parent)
            coordinator?.attach(from: self)
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            coordinator?.presentationDidAppear()
            coordinator?.attach(from: self)
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            coordinator?.presentationWillDisappear(from: self)
        }
    }

    final class Coordinator: NSObject, UIAdaptivePresentationControllerDelegate {
        var onDismissalStateChanged: (Bool) -> Void
        private weak var presentationController: UIPresentationController?
        private weak var forwardingDelegate: UIAdaptivePresentationControllerDelegate?
        private var isDismissalReported = false

        init(onDismissalStateChanged: @escaping (Bool) -> Void) {
            self.onDismissalStateChanged = onDismissalStateChanged
        }

        func attach(from controller: UIViewController) {
            var ancestor: UIViewController? = controller
            while let current = ancestor {
                if let presentationController = current.presentationController {
                    attach(to: presentationController)
                    return
                }
                ancestor = current.parent
            }
        }

        func detach() {
            if presentationController?.delegate === self {
                presentationController?.delegate = forwardingDelegate
            }
            presentationController = nil
            forwardingDelegate = nil
        }

        func presentationDidAppear() {
            guard isDismissalReported else { return }
            isDismissalReported = false
            onDismissalStateChanged(false)
        }

        func presentationWillDisappear(from controller: UIViewController) {
            var ancestor: UIViewController? = controller
            while let current = ancestor {
                if current.isBeingDismissed || current.navigationController?.isBeingDismissed == true {
                    beginDismissal(using: current.transitionCoordinator)
                    return
                }
                ancestor = current.parent
            }
        }

        private func attach(to presentationController: UIPresentationController) {
            guard presentationController.delegate !== self else { return }
            detach()
            self.presentationController = presentationController
            forwardingDelegate = presentationController.delegate
            presentationController.delegate = self
        }

        func presentationControllerShouldDismiss(
            _ presentationController: UIPresentationController
        ) -> Bool {
            forwardingDelegate?.presentationControllerShouldDismiss?(presentationController) ?? true
        }

        func presentationControllerWillDismiss(
            _ presentationController: UIPresentationController
        ) {
            beginDismissal(
                using: presentationController.presentedViewController.transitionCoordinator
            )
            forwardingDelegate?.presentationControllerWillDismiss?(presentationController)
        }

        private func beginDismissal(
            using transitionCoordinator: UIViewControllerTransitionCoordinator?
        ) {
            guard !isDismissalReported else { return }
            isDismissalReported = true
            onDismissalStateChanged(true)

            transitionCoordinator?
                .notifyWhenInteractionChanges { [weak self] context in
                    guard context.isCancelled, let self else { return }
                    self.isDismissalReported = false
                    self.onDismissalStateChanged(false)
                }
        }

        func presentationControllerDidDismiss(
            _ presentationController: UIPresentationController
        ) {
            forwardingDelegate?.presentationControllerDidDismiss?(presentationController)
        }

        func presentationControllerDidAttemptToDismiss(
            _ presentationController: UIPresentationController
        ) {
            forwardingDelegate?.presentationControllerDidAttemptToDismiss?(presentationController)
        }
    }
}

// MARK: - Confirmation toast (the transient success channel)

/// Brief confirmation feedback is rendered in one pass-through overlay window.
/// That gives the app exactly one toast at the physical top center, above native
/// sheets, their system scrims, and the presenting canvas blur.
@MainActor
enum ConfirmationToast {
    static func show(_ message: String) {
        ConfirmationToastPresenter.shared.show(message)
    }
}

private struct ConfirmationToastMessage: Equatable {
    let text: String
}

private struct ConfirmationToastView: View {
    let message: String

    var body: some View {
        Text(message)
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.primary)
            .lineLimit(2)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(.regularMaterial, in: Self.shape)
            .overlay {
                Self.shape
                    .stroke(Color(uiColor: .separator), lineWidth: 0.5)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(message)
    }

    /// A capsule while the message is one line at ordinary sizes (the radius
    /// is half that height). A message that wraps, as at the largest text
    /// sizes, keeps this radius instead of a capsule's, whose deep ends cut
    /// into the first and last lines.
    private static let shape = RoundedRectangle(cornerRadius: 22, style: .continuous)
}

@MainActor
private final class ConfirmationToastPresenter: ObservableObject {
    static let shared = ConfirmationToastPresenter()

    @Published private(set) var toast: ConfirmationToastMessage?

    private var dismissTask: Task<Void, Never>?
    private var overlayWindow: ConfirmationToastWindow?

    private init() {}

    func show(_ message: String) {
        ensureOverlayWindow()
        dismissTask?.cancel()

        // Reduce Motion keeps the toast's fade and drops only its slide: the
        // transition is already opacity alone there, so it needs a curve to run.
        let animation: Animation = UIAccessibility.isReduceMotionEnabled
            ? CashuMotion.reducedFade
            : CashuMotion.toastEnter
        withAnimation(animation) {
            toast = ConfirmationToastMessage(text: message)
        }
        AccessibilityNotification.Announcement(message).post()

        dismissTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(2.2))
            guard !Task.isCancelled, let self else { return }
            withAnimation(UIAccessibility.isReduceMotionEnabled ? CashuMotion.reducedFade : CashuMotion.toastExit) {
                self.toast = nil
            }
        }
    }

    private func ensureOverlayWindow() {
        guard let windowScene = UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene })
            .first(where: { $0.activationState == .foregroundActive })
        else { return }

        if overlayWindow?.windowScene === windowScene {
            return
        }

        overlayWindow?.isHidden = true

        let window = ConfirmationToastWindow(windowScene: windowScene)
        window.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.normal.rawValue + 1)
        window.backgroundColor = .clear

        let hostingController = UIHostingController(
            rootView: ConfirmationToastOverlay(presenter: self)
        )
        hostingController.view.backgroundColor = .clear
        window.rootViewController = hostingController
        window.isHidden = false
        overlayWindow = window
    }
}

private final class ConfirmationToastWindow: UIWindow {
    override var canBecomeKey: Bool { false }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        nil
    }
}

private struct ConfirmationToastOverlay: View {
    @ObservedObject var presenter: ConfirmationToastPresenter

    var body: some View {
        ZStack(alignment: .top) {
            Color.clear

            if let toast = presenter.toast {
                ConfirmationToastView(message: toast.text)
                    .padding(.horizontal, 24)
                    .padding(.top, 8)
                    .transition(
                        UIAccessibility.isReduceMotionEnabled
                            ? .opacity
                            : .asymmetric(
                                insertion: .move(edge: .top).combined(with: .opacity),
                                removal: .opacity
                            )
                    )
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .safeAreaPadding(.top, 8)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The floating banner. Not a general-purpose inline component — reach it only
/// through `.errorBanner(_:)`.
///
/// This is the one error surface that genuinely floats over content, so it is
/// the one that takes a material rather than a flat tint, matching the material
/// vocabulary in DESIGN.md. Colour stays on the icon.
struct ErrorBannerView: View {
    let message: String
    var severity: ErrorSeverity
    var retry: (() -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: severity.icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(severity.foreground)
                    .accessibilityHidden(true)

                // Selectable, so a mint's own error can be copied into a
                // support message with a long press. Dismiss stays its own
                // button, so the two never compete.
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .accessibilityElement(children: .combine)
            .accessibilityLabel(severity.announcementPrefix + message)

            if let retry {
                // The 44pt frame sits inside the label: outside the button it
                // grew the layout but left the tappable area at the word.
                Button(action: retry) {
                    Text("Retry")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .font(.subheadline.weight(.semibold))
                .buttonStyle(.plain)
                .foregroundStyle(severity.foreground)
            }

            if let onDismiss {
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Dismiss")
            }
        }
        .padding(12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .onAppear {
            guard severity != .info else { return }
            AccessibilityNotification.Announcement(message).post()
        }
    }
}

private struct ErrorBannerModifier: ViewModifier {
    @Binding var message: String?
    var severity: ErrorSeverity
    var retry: (() -> Void)?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .bottom) {
                if let message {
                    ErrorBannerView(
                        message: message,
                        severity: severity,
                        retry: retry,
                        onDismiss: { withAnimation(CashuMotion.settle) { self.message = nil } }
                    )
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    // Enter slides up from the bottom edge; exit is a quiet fade
                    // only — the user's focus has already moved on. The fading
                    // banner lets taps through to whatever it uncovers.
                    .transition(
                        reduceMotion
                            ? AnyTransition.opacity.combined(with: .leavesInert)
                            : .asymmetric(
                                insertion: .move(edge: .bottom).combined(with: .opacity),
                                removal: AnyTransition.opacity.combined(with: .leavesInert)
                            )
                    )
                }
            }
            // Reduce Motion fades the banner rather than cutting it in: the
            // transition is opacity alone there, and a fade still says it arrived.
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.settle, value: message)
    }
}
