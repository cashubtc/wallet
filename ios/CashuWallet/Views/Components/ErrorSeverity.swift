import SwiftUI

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
    /// amount, the first line of a note after detail rows, a mint's problem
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
