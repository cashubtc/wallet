import SwiftUI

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

extension View {
    /// Gives an icon-only toolbar button's label the platform's own sizing.
    /// Apply inside the label, on the `Image`.
    func toolbarIconTapTarget() -> some View {
        modifier(ToolbarIconTapTarget())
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
