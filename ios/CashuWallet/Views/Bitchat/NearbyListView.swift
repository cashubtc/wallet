import SwiftUI

/// The discover face: "You appear as" over your name (with Edit), the radar
/// with you as the dot at its centre, then what it found. One phone gets a
/// card docked at the bottom with "Pay {name}"; several are plain rows to tap.
/// The radar holds its place whichever of the two is under it. While a phone
/// is connecting its button or row holds a spinner and the others step back;
/// tapping it again cancels.
struct NearbyListView: View {
    let state: BitchatSendState
    let localName: String
    let useBitcoinSymbol: Bool
    let onSelect: (String) -> Void
    let onCancelConnect: () -> Void
    let onRename: (String) -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// What the docked card needs at this text size, kept clear under the radar.
    @ScaledMetric(relativeTo: .body) private var cardRoom: CGFloat = 264

    /// The empty line, the one phone's card and the list land in one spot, so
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

        GeometryReader { geo in
            ScrollView {
                NearbyDiscoverPage(pageHeight: geo.size.height, cardRoom: cardRoom) {
                    NearbyIdentityHeader(name: localName) {
                        HapticFeedback.selection()
                        showNameSheet = true
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 4)

                    NearbyRadarView(
                        requests: requests,
                        scanning: true,
                        focusedRequestId: connecting?.requestId
                    )

                    ZStack(alignment: .top) {
                        switch layout {
                        case .empty:
                            Text(NearbyCopy.empty)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)
                                .frame(maxWidth: .infinity)
                                .padding(.horizontal, 28)
                                .padding(.bottom, 24)
                                .transition(faceSwap)

                        case .single:
                            if let only = requests.first {
                                NearbySingleReceiverCard(
                                    request: only,
                                    amountLabel: NearbyPresentation.amountLabel(for: only, useBitcoinSymbol: useBitcoinSymbol),
                                    connecting: connecting?.requestId == only.requestId,
                                    onPay: { tap(only, connecting: connecting) }
                                )
                                .padding(.horizontal, 12)
                                // The home indicator's inset is margin enough where there is one.
                                .padding(.bottom, geo.safeAreaInsets.bottom > 0 ? 0 : 12)
                                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                                .transition(faceSwap)
                            }

                        case .list:
                            VStack(spacing: 0) {
                                ForEach(requests) { request in
                                    let isConnecting = connecting?.requestId == request.requestId
                                    NearbyReceiverRow(
                                        request: request,
                                        amountLabel: NearbyPresentation.amountLabel(for: request, useBitcoinSymbol: useBitcoinSymbol),
                                        connecting: isConnecting,
                                        enabled: connecting == nil || isConnecting,
                                        onTap: { tap(request, connecting: connecting) }
                                    )
                                    .transition(.opacity)
                                }
                            }
                            .padding(.bottom, 24)
                            .transition(faceSwap)
                        }
                    }
                    .animation(motion, value: requests.map(\.requestId))
                    .animation(motion, value: layout)
                }
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .accessibilityIdentifier("bitchatNearbyList")
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(name: localName, onSave: onRename)
        }
    }

    /// Connects to a phone, or cancels the one already connecting.
    private func tap(_ request: NearbyPaymentRequest, connecting: NearbyPaymentRequest?) {
        HapticFeedback.selection()
        if connecting?.requestId == request.requestId {
            onCancelConnect()
        } else {
            onSelect(request.requestId)
        }
    }
}

/// The discover page's three parts, top to bottom: your name, the radar, and
/// what it found. The radar's band depends only on the page and the name, so
/// it never moves as phones come and go. It gives up size on a short screen or
/// at large text, down to `minRadar`; past that the page scrolls. What was
/// found gets at least the rest of the page, so a card can sit at its bottom.
private struct NearbyDiscoverPage: Layout {
    let pageHeight: CGFloat
    /// Room the docked card needs under the radar.
    let cardRoom: CGFloat

    private static let minRadar: CGFloat = 200
    private static let maxRadar: CGFloat = 300
    private static let radarInset: CGFloat = 28
    /// Air above and below the radar at its full size.
    private static let maxAir: CGFloat = 48
    /// Air kept even when the radar has given way.
    private static let minAir: CGFloat = 8

    private struct Metrics {
        let header: CGFloat
        let radarSide: CGFloat
        let band: CGFloat
        let found: CGFloat
    }

    private func metrics(width: CGFloat, subviews: Subviews) -> Metrics {
        let header = subviews[0].sizeThatFits(.init(width: width, height: nil)).height
        let free = pageHeight - header - cardRoom
        let band = min(max(free, Self.minRadar + 2 * Self.minAir), Self.maxRadar + 2 * Self.maxAir)
        let side = max(0, min(Self.maxRadar, band - 2 * Self.minAir, width - 2 * Self.radarInset))
        let natural = subviews[2].sizeThatFits(.init(width: width, height: nil)).height
        return Metrics(header: header, radarSide: side, band: band, found: max(natural, pageHeight - header - band))
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.replacingUnspecifiedDimensions().width
        let m = metrics(width: width, subviews: subviews)
        return CGSize(width: width, height: m.header + m.band + m.found)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let m = metrics(width: bounds.width, subviews: subviews)
        subviews[0].place(at: bounds.origin, proposal: .init(width: bounds.width, height: m.header))
        subviews[1].place(
            at: CGPoint(x: bounds.midX, y: bounds.minY + m.header + m.band / 2),
            anchor: .center,
            proposal: .init(width: m.radarSide, height: m.radarSide)
        )
        subviews[2].place(
            at: CGPoint(x: bounds.minX, y: bounds.minY + m.header + m.band),
            proposal: .init(width: bounds.width, height: m.found)
        )
    }
}

/// "You appear as" over your name in a large title, with Edit beside it.
private struct NearbyIdentityHeader: View {
    let name: String
    let onEdit: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(NearbyCopy.youAppearAs)
                    .cashuText(.metadata)
                    .foregroundStyle(.secondary)
                Text(name)
                    .lineLimit(2)
                    .truncationMode(.tail)
                    .minimumScaleFactor(0.8)
                    .cashuText(.title)
                    .foregroundStyle(.primary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(NearbyCopy.youAppearAsAccessibility(name))
            .accessibilityInputLabels([NearbyCopy.edit, NearbyCopy.editName])
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { onEdit() }

            Button(NearbyCopy.edit, action: onEdit)
                .textLinkButton()
                .accessibilityHidden(true)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("nearbyIdentityHeader")
    }
}

/// The one phone found: its monogram, name and trust, what it is asking for
/// with the memo close under it, and "Pay {name}". Connecting shows a spinner
/// in the button; tapping it again cancels.
private struct NearbySingleReceiverCard: View {
    let request: NearbyPaymentRequest
    let amountLabel: String?
    let connecting: Bool
    let onPay: () -> Void

    var body: some View {
        let trust = request.trustState
        let memo = request.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanMemo = (memo?.isEmpty == false) ? memo : nil

        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 14) {
                MintAvatarView(iconUrl: nil, name: request.displayName, size: 48)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        Text(request.displayName)
                            .lineLimit(2)
                            .cashuText(.title3)
                            .foregroundStyle(.primary)
                        NearbyTrustGlyph(trust: trust)
                    }
                    if NearbyPresentation.trustMark(for: trust) == .caution {
                        NearbyCautionLine(text: NearbyPresentation.cardTrustWords(for: trust))
                    } else {
                        Text(NearbyPresentation.cardTrustWords(for: trust))
                            .cashuText(.metadata)
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .accessibilityElement(children: .combine)

            VStack(alignment: .leading, spacing: 2) {
                // A request open to any amount says so, in grey.
                Text(amountLabel ?? NearbyCopy.anyAmount)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .cashuText(.amountCompact)
                    .foregroundStyle(amountLabel == nil ? .secondary : .primary)

                if let cleanMemo {
                    Text(cleanMemo)
                        .lineLimit(3)
                        .cashuText(.body)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .padding(.top, 16)
            .accessibilityElement(children: .combine)

            Button(action: onPay) {
                LoadingButtonLabel(title: NearbyCopy.payName(request.displayName), isLoading: connecting)
            }
            .glassButton()
            .accessibilityLabel(NearbyCopy.payName(request.displayName))
            .accessibilityValue(connecting ? NearbyCopy.connecting : "")
            .accessibilityHint(connecting ? NearbyCopy.cancelAction : "")
            .accessibilityIdentifier("nearbyPaySingle")
            .padding(.top, 20)
        }
        .padding(20)
        .background(
            RoundedRectangle(cornerRadius: 36, style: .continuous)
                .fill(Color(.secondarySystemFill).opacity(0.5))
        )
        .frame(maxWidth: 560)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("nearbySingleReceiver")
    }
}

/// One of several phones: monogram, name and trust, the memo, and the amount.
/// A bare row on the page, with no box around it.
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
