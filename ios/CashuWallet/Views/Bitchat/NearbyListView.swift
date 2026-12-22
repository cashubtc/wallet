import SwiftUI

/// The discover face, in the pay screens' own layout (`PayFlowScaffold`): the
/// radar as the hero, with you at its centre and a monogram for each phone
/// asking to be paid; then the facts in the shared detail rows; then, when one
/// phone is found, "Pay {name}" pinned at the bottom as every pay screen pins
/// its button. Several phones are rows to tap. Your name is edited in
/// Settings, not here. While a phone is connecting the button holds a spinner
/// and the others step back; tapping it again cancels.
struct NearbyListView: View {
    let state: BitchatSendState
    let useBitcoinSymbol: Bool
    let onSelect: (String) -> Void
    let onCancelConnect: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The page's height, so the radar can give way on a short screen.
    @State private var pageHeight: CGFloat = 0

    /// The radar's side: its usual 300 pt, smaller on a short screen (an
    /// iPhone SE) so the rows under it clear the pinned Pay button.
    private var radarSide: CGFloat {
        guard pageHeight > 0 else { return 300 }
        return min(300, max(200, pageHeight * 0.42))
    }

    /// The empty line, the one phone's facts and the list land in one spot, so
    /// what leaves is gone before what arrives can be read over it.
    private var faceSwap: AnyTransition { SharedAxis.fadeThrough }

    var body: some View {
        let connecting = state.phase == .handshaking ? state.selectedRequest : nil
        // Rows come and go on the page's reflow; under Reduce Motion they only fade.
        let motion = reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow
        // The phone being connected stays listed even if its advert lapses mid-handshake.
        let requests: [NearbyPaymentRequest] = {
            if let connecting, !state.nearbyRequests.contains(where: { $0.requestId == connecting.requestId }) {
                return state.nearbyRequests + [connecting]
            }
            return state.nearbyRequests
        }()
        let layout = NearbyPresentation.discoverLayout(count: requests.count)
        let single = layout == .single ? requests.first : nil

        PayFlowScaffold {
            NearbyRadarView(
                requests: requests,
                scanning: true,
                focusedRequestId: connecting?.requestId
            )
            .frame(maxWidth: radarSide)
            .padding(.horizontal, 28)
        } details: {
            Group {
                switch layout {
                case .empty:
                    Text(NearbyCopy.empty)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 12)
                        .padding(.bottom, 4)
                        .transition(faceSwap)

                case .single:
                    if let single {
                        NearbySingleReceiverDetails(
                            request: single,
                            amountLabel: NearbyPresentation.amountLabel(for: single, useBitcoinSymbol: useBitcoinSymbol)
                        )
                        .transition(faceSwap)
                    }

                case .list:
                    // In a stack of its own: the box carries a plain fade that
                    // would otherwise stand in for the swap.
                    VStack(spacing: 0) {
                        DetailRowGroup {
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
                    .transition(faceSwap)
                }
            }
            // The footer's inset, so the boxes line up with Pay.
            .padding(.horizontal)
            .animation(motion, value: requests.map(\.requestId))
            .animation(motion, value: layout)
        } footer: {
            if let single {
                let isConnecting = connecting?.requestId == single.requestId
                Button {
                    HapticFeedback.selection()
                    if isConnecting {
                        onCancelConnect()
                    } else {
                        onSelect(single.requestId)
                    }
                } label: {
                    LoadingButtonLabel(title: NearbyCopy.payName(single.displayName), isLoading: isConnecting)
                }
                .flatSheetSecondaryButton()
                .accessibilityLabel(NearbyCopy.payName(single.displayName))
                .accessibilityValue(isConnecting ? NearbyCopy.connecting : "")
                .accessibilityHint(isConnecting ? NearbyCopy.cancelAction : "")
                .accessibilityIdentifier("nearbyPaySingle")
                .padding(.horizontal)
                .padding(.bottom, 16)
                .transition(.opacity)
            }
        }
        .animation(motion, value: single?.requestId)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { pageHeight = $0 }
        .accessibilityIdentifier("bitchatNearbyList")
    }
}

/// The one phone found, in the shared detail rows: who it is, what it asks
/// for and its memo. A remembered receiver says so beside its name ("Bakery,
/// remembered"); a new one is checked by emoji next. A phone borrowing a saved receiver's name says so after
/// the rows, in caution ink.
private struct NearbySingleReceiverDetails: View {
    let request: NearbyPaymentRequest
    let amountLabel: String?

    var body: some View {
        let memo = request.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanMemo = (memo?.isEmpty == false) ? memo : nil
        let impersonated = NearbyPresentation.impersonatedName(for: request.trustState)
        let remembered = NearbyPresentation.trustMark(for: request.trustState) == .remembered
        let name = remembered ? NearbyCopy.rememberedName(request.displayName) : request.displayName

        VStack(spacing: 0) {
            DetailRowGroup {
                PaymentMetadataRow(label: NearbyCopy.to, value: name)
                PaymentMetadataRow(label: NearbyCopy.amount, value: amountLabel ?? NearbyCopy.anyAmount)
                if let cleanMemo {
                    PaymentMetadataRow(label: NearbyCopy.memo, value: cleanMemo)
                }
            }
            DetailNotes {
                if let impersonated {
                    InlineNotice(message: NearbyCopy.notTheSaved(impersonated), severity: .caution)
                }
            }
        }
        .accessibilityIdentifier("nearbySingleReceiver")
    }
}

private struct NearbyReceiverRow: View {
    let request: NearbyPaymentRequest
    let amountLabel: String?
    let connecting: Bool
    let enabled: Bool
    let onTap: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let waitingRowAlpha: Double = 0.38

    var body: some View {
        let impersonated = NearbyPresentation.impersonatedName(for: request.trustState)
        let remembered = NearbyPresentation.trustMark(for: request.trustState) == .remembered
        let memo = request.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanMemo = (memo?.isEmpty == false) ? memo : nil
        // From xxLarge the amount moves under the name (Android's row does
        // from 130% text), so neither the name nor "Any amount" is cut short
        // on a narrow phone.
        let stacked = dynamicTypeSize >= .xxLarge

        Button(action: onTap) {
            HStack(alignment: .center, spacing: 14) {
                MintAvatarView(iconUrl: nil, name: request.displayName, size: 40)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        // Limits go before the role, which sets its own.
                        Text(request.displayName)
                            .lineLimit(stacked ? 2 : 1)
                            .truncationMode(.tail)
                            .cashuText(.bodyEmphasis)
                            .foregroundStyle(.primary)

                        NearbyTrustGlyph(trust: request.trustState)
                    }

                    if let impersonated {
                        NearbyCautionLine(text: NearbyCopy.notTheSaved(impersonated))
                    } else if remembered {
                        NearbyRowDetailLine(text: NearbyCopy.remembered)
                    }

                    if let cleanMemo {
                        NearbyRowDetailLine(text: cleanMemo)
                    }

                    if stacked {
                        Text(amountLabel ?? NearbyCopy.anyAmount)
                            .cashuText(.amountRow)
                            .foregroundStyle(amountLabel == nil ? .secondary : .primary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.5)
                    }
                }

                Spacer(minLength: 8)

                if !stacked || connecting {
                    ZStack(alignment: .trailing) {
                        if !stacked {
                            // A request open to any amount says so, in grey,
                            // rather than leaving the space empty.
                            Text(amountLabel ?? NearbyCopy.anyAmount)
                                .cashuText(.amountRow)
                                .foregroundStyle(amountLabel == nil ? .secondary : .primary)
                                .opacity(connecting ? 0 : 1)
                                .blur(radius: connecting && !reduceMotion ? 2 : 0)
                        }
                        if connecting {
                            ProgressView()
                                .controlSize(.small)
                                .tint(.secondary)
                                .transition(reduceMotion ? .opacity : AnyTransition(.blurReplace))
                        }
                    }
                    // The amount and the spinner trade places as the Pay
                    // button's words and spinner do (`LoadingButtonLabel`).
                    .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: connecting)
                    // The amount keeps its width; the name gives way.
                    .fixedSize(horizontal: true, vertical: false)
                    .layoutPriority(1)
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
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: enabled)
        .accessibilityElement(children: .combine)
        .accessibilityValue(connecting ? NearbyCopy.connecting : "")
        .accessibilityHint(connecting ? NearbyCopy.cancelAction : NearbyCopy.payAction)
        .accessibilityIdentifier("bitchatReceiver")
    }
}

/// A receiver row's second line, "Remembered" or the memo: one line in the
/// memo's grey, cut at the end.
private struct NearbyRowDetailLine: View {
    let text: String

    var body: some View {
        Text(text)
            .lineLimit(1)
            .truncationMode(.tail)
            .cashuText(.callout)
            .foregroundStyle(.secondary)
    }
}
