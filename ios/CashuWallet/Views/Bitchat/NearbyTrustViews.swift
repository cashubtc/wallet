import SwiftUI

/// Trust beside a receiver's name, without colour: a small check in secondary
/// ink for a remembered key, the caution glyph for a phone that borrows a
/// saved receiver's name, and nothing for a new one.
struct NearbyTrustGlyph: View {
    let trust: PeerTrustState

    var body: some View {
        switch NearbyPresentation.trustMark(for: trust) {
        case .remembered:
            Image(systemName: "checkmark")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        case .caution:
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.footnote)
                .foregroundStyle(.orange)
                .accessibilityHidden(true)
        case .new:
            EmptyView()
        }
    }
}

/// A caution in words, in caution ink (never red). Carries no glyph of its own:
/// the caution glyph already sits beside the name it is about.
struct NearbyCautionLine: View {
    let text: String
    var lineLimit: Int? = nil

    var body: some View {
        Text(text)
            .font(.subheadline)
            .foregroundStyle(ErrorSeverity.caution.noteForeground)
            .lineLimit(lineLimit)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// The pay faces' pinned chrome: Send's To row with the receiver's monogram,
/// name and trust. A receiver reaches it remembered (directly, or by passing
/// the emoji check), so there is nothing left to verify here.
struct NearbyRecipientView: View {
    let offer: NearbyPaymentRequest

    var body: some View {
        let trust = offer.trustState
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: FlowRowMetrics.gap) {
                Text(NearbyCopy.to)
                    .cashuText(.textLink)
                    .foregroundStyle(.secondary)

                MintAvatarView(iconUrl: nil, name: offer.displayName, size: 22)

                Text(offer.displayName)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .cashuText(.body)
                    .fontWeight(.medium)
                    .foregroundStyle(.primary)

                NearbyTrustGlyph(trust: trust)

                Spacer(minLength: 0)
            }
            .padding(.vertical, FlowRowMetrics.verticalPadding)
            .frame(minHeight: FlowRowMetrics.minHeight)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(
                NearbyCopy.recipient(
                    name: offer.displayName,
                    trustWord: NearbyPresentation.trustWords(for: trust)
                )
            )
            .accessibilityIdentifier("bitchatRecipient")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
