import SwiftUI

/// The caution glyph beside the name of a phone that borrows a saved
/// receiver's name. Every other trust state shows in words instead
/// ("Remembered" under the name), so a check never reads as "selected".
struct NearbyTrustGlyph: View {
    let trust: PeerTrustState

    var body: some View {
        if NearbyPresentation.trustMark(for: trust) == .caution {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.footnote)
                .foregroundStyle(.orange)
                .accessibilityHidden(true)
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
            .cashuText(.callout)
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
