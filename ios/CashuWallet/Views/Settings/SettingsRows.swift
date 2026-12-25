import SwiftUI

// MARK: - Settings Row Icon

/// Leading glyph for settings rows: a plain monochrome SF Symbol (no tile or
/// box), fixed-width so row titles align down a common column. Monochrome
/// (`.secondary` by default, `.red` for the lone destructive row).
struct SettingsRowIcon: View {
    let systemName: String
    var tint: Color = .secondary
    /// Grows with the text: a fixed 28pt column let the glyph run into its
    /// label at the accessibility sizes (Privacy's crossed-out eye).
    @ScaledMetric(relativeTo: .body) private var width: CGFloat = 28

    var body: some View {
        Image(systemName: systemName)
            .font(.body.weight(.semibold))
            .foregroundStyle(tint)
            .frame(width: width)
            .accessibilityHidden(true)
    }
}

// MARK: - Settings Canvas Components

/// Section grouping on a single-canvas Settings screen. Renders an
/// uppercase tracking-spaced title above its content; matches the
/// shape used by the root `SettingsView` so detail screens read as
/// the same family.
struct SettingsSectionGroup<Content: View>: View {
    let title: String?
    let content: () -> Content

    init(_ title: String? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let title {
                Text(title)
                    .cashuText(.overline)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 4)
                    .padding(.top, 16)
                    .padding(.bottom, 8)
            } else {
                Color.clear.frame(height: 8)
            }

            VStack(spacing: 0) {
                content()
            }
            .padding(.horizontal, 4)
        }
    }
}

/// Section footer text on a single-canvas Settings screen. Visual
/// weight matches an iOS Form section footer without nesting cards.
struct SettingsSectionFooter<Content: View>: View {
    let content: () -> Content

    init(@ViewBuilder content: @escaping () -> Content) {
        self.content = content
    }

    var body: some View {
        content()
            .font(.caption)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 6)
            .padding(.top, 8)
            .padding(.bottom, 12)
    }
}

/// A plain single-canvas settings action row (leading glyph + title), matching
/// `AdvancedKeysView.actionRow`. Shared by both Nostr sections.
func settingsActionRow(_ title: String, systemImage: String) -> some View {
    HStack(spacing: 14) {
        SettingsRowIcon(systemName: systemImage)
        Text(title)
            .font(.body)
            .foregroundStyle(.primary)
        Spacer(minLength: 8)
    }
    .padding(.horizontal, 4)
    .padding(.vertical, 14)
    .contentShape(Rectangle())
}
