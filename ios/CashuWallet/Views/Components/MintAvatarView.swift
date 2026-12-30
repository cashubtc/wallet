import SwiftUI

// MARK: - Mint Avatar

/// Circular mint avatar — the mint's published logo when available, otherwise a
/// tinted monogram of its initial (the Contacts / Wallet idiom) rather than a
/// generic glyph, so each mint reads as distinct. Loads via `AsyncImage`,
/// matching the app's other mint-icon sites; the monogram also covers the
/// loading and failure phases. Used by the onboarding first-mint picker and the
/// suggested-mints quick-add.
struct MintAvatarView: View {
    let iconUrl: String?
    let name: String
    var size: CGFloat = 36
    var fallbackSystemImage: String? = nil
    var showsBorder = true

    private var monogram: String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first else { return "#" }
        return String(first).uppercased()
    }

    var body: some View {
        Group {
            if let iconUrl, let url = URL(string: iconUrl) {
                CachedAsyncImage(url: url) { image in
                    image.resizable().aspectRatio(contentMode: .fill)
                } placeholder: {
                    placeholder
                }
            } else {
                placeholder
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
        .overlay(
            Circle().strokeBorder(Color.primary.opacity(showsBorder ? 0.08 : 0), lineWidth: 0.5)
        )
    }

    private var placeholder: some View {
        Circle()
            .fill(.quaternary)
            .overlay(
                Group {
                    if let fallbackSystemImage {
                        Image(systemName: fallbackSystemImage).font(.caption)
                    } else {
                        Text(monogram).font(.system(size: size * 0.42, weight: .semibold))
                    }
                }
                .foregroundStyle(.secondary)
            )
    }
}
