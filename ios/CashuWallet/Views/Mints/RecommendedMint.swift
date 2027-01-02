import Foundation

/// A known public mint surfaced as a one-tap quick-add during onboarding and
/// seed-restore.
struct RecommendedMint: Identifiable {
    let name: String
    let url: String
    /// Curated logo for the suggestion avatar. These mints aren't tracked yet,
    /// so there's no fetched `MintInfo.iconUrl` to fall back on. A miss degrades
    /// to the monogram in `MintAvatarView`, so a stale URL never breaks the row.
    var iconUrl: String? = nil
    var id: String { url }

    /// The curated shortlist offered when a user has no mints to type from memory.
    static let suggested: [RecommendedMint] = [
        RecommendedMint(name: "Minibits", url: "https://mint.minibits.cash/Bitcoin", iconUrl: "https://minibits.cash/icon-192.png"),
        RecommendedMint(name: "Chorus OFF Mint", url: "https://mint.chorus.community", iconUrl: "https://chorus.community/apple-touch-icon.png"),
        RecommendedMint(name: "Macadamia", url: "https://mint.macadamia.cash", iconUrl: "https://cypherbase.cc/images/logo_w256.png")
    ]
}
