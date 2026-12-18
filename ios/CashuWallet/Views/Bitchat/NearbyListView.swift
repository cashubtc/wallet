import SwiftUI

/// The list face: the radar, then one row per phone asking to be paid. While a
/// row is connecting it holds a spinner where its amount was and the others
/// step back; tapping it again cancels.
struct NearbyListView: View {
    let state: BitchatSendState
    let useBitcoinSymbol: Bool
    let onSelect: (String) -> Void
    let onCancelConnect: () -> Void

    var body: some View {
        let connecting = state.phase == .handshaking ? state.selectedRequest : nil
        // The row being connected stays listed even if its advert lapses mid-handshake.
        let requests: [NearbyPaymentRequest] = {
            if let connecting, !state.nearbyRequests.contains(where: { $0.requestId == connecting.requestId }) {
                return state.nearbyRequests + [connecting]
            }
            return state.nearbyRequests
        }()

        ScrollView {
            LazyVStack(spacing: 0) {
                NearbyRadarView(requests: requests, scanning: true)
                    .padding(.horizontal, 28)
                    .padding(.vertical, 8)

                if requests.isEmpty {
                    Text(NearbyCopy.empty)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 16)
                } else {
                    ForEach(requests) { request in
                        let isConnecting = connecting?.requestId == request.requestId
                        let enabled = connecting == nil || isConnecting
                        NearbyReceiverRow(
                            request: request,
                            amountLabel: NearbyPresentation.amountLabel(for: request, useBitcoinSymbol: useBitcoinSymbol),
                            connecting: isConnecting,
                            enabled: enabled,
                            onTap: {
                                HapticFeedback.selection()
                                if isConnecting {
                                    onCancelConnect()
                                } else {
                                    onSelect(request.requestId)
                                }
                            }
                        )
                    }
                }
            }
            .padding(.bottom, 24)
            .animation(CashuMotion.reflow, value: requests.map(\.requestId))
        }
        .accessibilityIdentifier("bitchatNearbyList")
    }
}

private struct NearbyReceiverRow: View {
    let request: NearbyPaymentRequest
    let amountLabel: String?
    let connecting: Bool
    let enabled: Bool
    let onTap: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private static let waitingRowAlpha: Double = 0.38

    var body: some View {
        let impersonated = NearbyPresentation.impersonatedName(for: request.trustState)
        let memo = request.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanMemo = (memo?.isEmpty == false) ? memo : nil
        let stacked = dynamicTypeSize.isAccessibilitySize

        Button(action: onTap) {
            HStack(alignment: .center, spacing: 14) {
                MintAvatarView(iconUrl: nil, name: request.displayName, size: 40)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        Text(request.displayName)
                            .cashuText(.bodyEmphasis)
                            .foregroundStyle(.primary)
                            .lineLimit(stacked ? 2 : 1)
                            .truncationMode(.tail)

                        NearbyTrustGlyph(trust: request.trustState)
                    }

                    if let impersonated {
                        NearbyCautionLine(text: NearbyCopy.notTheSaved(impersonated), lineLimit: 1)
                    }

                    if let cleanMemo {
                        Text(cleanMemo)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }

                    if stacked, let amountLabel {
                        Text(amountLabel)
                            .cashuText(.amountRow)
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                    }
                }

                Spacer(minLength: 8)

                if (!stacked && amountLabel != nil) || connecting {
                    ZStack(alignment: .trailing) {
                        if !stacked, let amountLabel {
                            Text(amountLabel)
                                .cashuText(.amountRow)
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                                .opacity(connecting ? 0 : 1)
                        }
                        if connecting {
                            ProgressView()
                                .controlSize(.small)
                                .tint(.secondary)
                        }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 60, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : Self.waitingRowAlpha)
        .animation(CashuMotion.flip, value: enabled)
        .accessibilityElement(children: .combine)
        .accessibilityValue(accessibilityValue(impersonated: impersonated))
        .accessibilityHint(connecting ? NearbyCopy.cancelAction : NearbyCopy.payAction)
        .accessibilityIdentifier("bitchatReceiver")
    }

    private func accessibilityValue(impersonated: String?) -> String {
        if connecting { return NearbyCopy.connecting }
        if impersonated == nil, let words = NearbyPresentation.trustWords(for: request.trustState) {
            return words
        }
        return ""
    }
}
