import SwiftUI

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
