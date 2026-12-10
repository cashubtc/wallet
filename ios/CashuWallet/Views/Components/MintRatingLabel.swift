import SwiftUI

/// "★ 4.8 (31)" — inherits font and colour from its context.
struct MintRatingLabel: View {
    let rating: MintRating

    var body: some View {
        HStack(spacing: 3) {
            Image(systemName: "star.fill")
                .imageScale(.small)
            Text(rating.average, format: .number.precision(.fractionLength(1)))
                .monospacedDigit()
            Text("(\(rating.count))")
                .foregroundStyle(.tertiary)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            "Rated \(rating.average.formatted(.number.precision(.fractionLength(1)))) out of 5 from \(rating.count) \(rating.count == 1 ? "review" : "reviews")"
        )
    }
}

/// The line under a listed mint's name: its rating, when it has one, and host.
struct DiscoveredMintSubtitle: View {
    let mint: DiscoveredMint

    var body: some View {
        HStack(spacing: 5) {
            if let rating = mint.rating {
                MintRatingLabel(rating: rating)
                    .layoutPriority(1)
                Text("·")
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            Text(mint.host)
                .lineLimit(1)
                .truncationMode(.middle)
        }
        .foregroundStyle(.secondary)
        .accessibilityElement(children: .combine)
    }
}

#Preview {
    VStack(alignment: .leading, spacing: 12) {
        DiscoveredMintSubtitle(mint: DiscoveredMint(
            url: "https://mint.minibits.cash/Bitcoin",
            name: "Minibits",
            pubkey: nil,
            rating: MintRating(average: 4.77, count: 31)
        ))
        DiscoveredMintSubtitle(mint: DiscoveredMint(url: "https://mint.example.com", name: nil, pubkey: nil))
    }
    .font(.caption)
    .padding()
}
