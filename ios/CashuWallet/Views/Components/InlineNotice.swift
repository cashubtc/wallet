import SwiftUI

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

    /// Set by `DetailNotes`: the note follows a screen's detail rows, so it
    /// takes their type and has no glyph.
    @Environment(\.noticeFollowsDetailRows) private var followsDetailRows

    var body: some View {
        Group {
            if followsDetailRows {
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

    /// A note after detail rows: the rows' `.footnote`, the title on its own
    /// line, and no glyph, so the words carry the tier (`DetailNoteInk`).
    private var detailNote: some View {
        VStack(alignment: .leading, spacing: 0) {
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
                    .foregroundStyle(.secondary)
            }
        }
        .font(.footnote)
        .fixedSize(horizontal: false, vertical: true)
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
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
    /// True inside `DetailNotes`: an `InlineNotice` there follows detail rows.
    @Entry var noticeFollowsDetailRows = false
}

/// How a note after detail rows colours its words. It has no glyph, so a
/// tier said in colour (`ErrorSeverity.noteColor`: an error's red, a
/// caution's ink) goes on its first line: the title, or the message when
/// there is none. Everything else is the rows' own ink: a title primary, a
/// body secondary, like a row's value and label.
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
        case .secondary:          AnyShapeStyle(.secondary)
        case .tier(let severity): AnyShapeStyle(severity.noteForeground)
        }
    }
}
