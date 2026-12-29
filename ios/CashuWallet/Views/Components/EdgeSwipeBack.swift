import SwiftUI
import UIKit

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
