import SwiftUI
import UIKit

extension View {
    /// Keyboard settings for a field that takes a private key (an nsec). The
    /// keyboard must not learn the key, offer it back later as a suggestion,
    /// or hand it to a password manager, while the key itself stays visible.
    ///
    /// Autocorrection off stops the keyboard tracking the typed word, and
    /// spell checking follows it off. Inline predictions and Writing Tools
    /// are turned off too, and no content type is set, so AutoFill has no
    /// reason to offer to save it. Secure entry would do more, but it hides
    /// the key behind dots, which makes a pasted key impossible to check.
    func privateKeyEntry() -> some View {
        self
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.asciiCapable)
            .textContentType(nil)
            .writingToolsBehavior(.disabled)
            .background(PrivateKeyTraitsApplier())
    }
}

/// SwiftUI has no modifier for inline predictions or spell checking, so this
/// finds the text field it sits behind and sets them on it directly.
private struct PrivateKeyTraitsApplier: UIViewRepresentable {
    func makeUIView(context: Context) -> FinderView {
        let view = FinderView()
        view.isUserInteractionEnabled = false
        view.isAccessibilityElement = false
        return view
    }

    func updateUIView(_ view: FinderView, context: Context) {
        view.applySoon()
    }

    final class FinderView: UIView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            applySoon()
        }

        func applySoon() {
            // The field may not be in the hierarchy yet on this pass.
            DispatchQueue.main.async { [weak self] in self?.apply() }
        }

        private func apply() {
            guard let window, let field = nearestTextField(in: window) else { return }
            var changed = false
            if field.autocorrectionType != .no { field.autocorrectionType = .no; changed = true }
            if field.spellCheckingType != .no { field.spellCheckingType = .no; changed = true }
            if field.inlinePredictionType != .no { field.inlinePredictionType = .no; changed = true }
            if field.smartQuotesType != .no { field.smartQuotesType = .no; changed = true }
            if field.smartDashesType != .no { field.smartDashesType = .no; changed = true }
            if field.textContentType != nil { field.textContentType = nil; changed = true }
            // A field that already has the keyboard up only picks the new
            // settings up when it reloads its input.
            if changed, field.isFirstResponder { field.reloadInputViews() }
        }

        /// The text field this view is drawn behind: the one whose frame holds
        /// this view's centre, found from the closest shared ancestor out.
        private func nearestTextField(in window: UIWindow) -> UITextField? {
            let centre = convert(CGPoint(x: bounds.midX, y: bounds.midY), to: window)
            var ancestor = superview
            for _ in 0..<6 {
                guard let current = ancestor else { return nil }
                if let match = Self.textFields(in: current).first(where: {
                    $0.convert($0.bounds, to: window).contains(centre)
                }) {
                    return match
                }
                ancestor = current.superview
            }
            return nil
        }

        private static func textFields(in view: UIView) -> [UITextField] {
            view.subviews.flatMap { child -> [UITextField] in
                if let field = child as? UITextField { return [field] }
                return textFields(in: child)
            }
        }
    }
}
