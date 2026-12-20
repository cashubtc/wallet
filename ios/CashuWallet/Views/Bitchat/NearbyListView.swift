import SwiftUI

/// The discover face: "You appear as" over your name (with Edit), the radar
/// with you as the dot at its centre, then what it found. One phone gets a prominent card
/// with "Pay {name}"; several get the list, ordered as the session sorts them.
/// While a phone is connecting its button or row holds a spinner and the
/// others step back; tapping it again cancels.
struct NearbyListView: View {
    let state: BitchatSendState
    let localName: String
    let useBitcoinSymbol: Bool
    let onSelect: (String) -> Void
    let onCancelConnect: () -> Void
    let onRename: (String) -> Void

    @State private var showNameSheet = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let connecting = state.phase == .handshaking ? state.selectedRequest : nil
        // Rows and the card come and go on the page's reflow; under Reduce
        // Motion they only fade.
        let motion = reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow
        // The phone being connected stays listed even if its advert lapses mid-handshake.
        let requests: [NearbyPaymentRequest] = {
            if let connecting, !state.nearbyRequests.contains(where: { $0.requestId == connecting.requestId }) {
                return state.nearbyRequests + [connecting]
            }
            return state.nearbyRequests
        }()
        let layout = NearbyPresentation.discoverLayout(count: requests.count)

        ScrollView {
            VStack(spacing: 0) {
                NearbyIdentityHeader(
                    caption: NearbyCopy.youAppearAs,
                    name: localName,
                    accessibilityLabel: NearbyCopy.youAppearAsAccessibility(localName),
                    onEdit: {
                        HapticFeedback.selection()
                        showNameSheet = true
                    }
                )
                .padding(.horizontal, 20)
                .padding(.top, 4)

                NearbyRadarView(
                    requests: requests,
                    scanning: true,
                    focusedRequestId: connecting?.requestId
                )
                .padding(.horizontal, 28)
                .padding(.vertical, 12)

                switch layout {
                case .empty:
                    Text(NearbyCopy.empty)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 16)
                        .transition(.opacity)

                case .single:
                    if let only = requests.first {
                        NearbySingleReceiverCard(
                            request: only,
                            amountLabel: NearbyPresentation.amountLabel(for: only, useBitcoinSymbol: useBitcoinSymbol),
                            connecting: connecting?.requestId == only.requestId,
                            onPay: {
                                HapticFeedback.selection()
                                if connecting?.requestId == only.requestId {
                                    onCancelConnect()
                                } else {
                                    onSelect(only.requestId)
                                }
                            }
                        )
                        .padding(.horizontal, 16)
                        .transition(.opacity)
                    }

                case .list:
                    LazyVStack(spacing: 0) {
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
                    .transition(.opacity)
                }
            }
            .padding(.bottom, 24)
            .animation(motion, value: requests.map(\.requestId))
            .animation(motion, value: layout)
        }
        .accessibilityIdentifier("bitchatNearbyList")
        .sheet(isPresented: $showNameSheet) {
            NearbyNameEditSheet(name: localName, onSave: onRename)
                .presentationDetents([.medium])
                .presentationDragIndicator(.visible)
        }
    }
}

/// "You appear as" over your name in a large title, with Edit beside it.
struct NearbyIdentityHeader<Leading: View>: View {
    let caption: String
    let name: String
    let accessibilityLabel: String
    let onEdit: (() -> Void)?
    @ViewBuilder var leading: () -> Leading

    init(
        caption: String,
        name: String,
        accessibilityLabel: String,
        onEdit: (() -> Void)?,
        @ViewBuilder leading: @escaping () -> Leading
    ) {
        self.caption = caption
        self.name = name
        self.accessibilityLabel = accessibilityLabel
        self.onEdit = onEdit
        self.leading = leading
    }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    leading()
                    Text(caption)
                        .cashuText(.metadata)
                        .foregroundStyle(.secondary)
                }
                Text(name)
                    .cashuText(.title)
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .truncationMode(.tail)
                    .minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(accessibilityLabel)
            .accessibilityInputLabels(onEdit == nil ? [] : [NearbyCopy.edit, NearbyCopy.editName])
            .accessibilityAddTraits(onEdit == nil ? [] : .isButton)
            .accessibilityAction {
                onEdit?()
            }

            if let onEdit {
                Button(NearbyCopy.edit, action: onEdit)
                    .textLinkButton()
                    .accessibilityHidden(true)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("nearbyIdentityHeader")
    }
}

extension NearbyIdentityHeader where Leading == EmptyView {
    init(caption: String, name: String, accessibilityLabel: String, onEdit: (() -> Void)?) {
        self.init(caption: caption, name: name, accessibilityLabel: accessibilityLabel, onEdit: onEdit) {
            EmptyView()
        }
    }
}

/// The one phone found: its monogram, name and trust, what it is asking for,
/// and "Pay {name}". Connecting shows a spinner in the button; tapping it again
/// cancels.
private struct NearbySingleReceiverCard: View {
    let request: NearbyPaymentRequest
    let amountLabel: String?
    let connecting: Bool
    let onPay: () -> Void

    var body: some View {
        let trust = request.trustState
        let memo = request.description?.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanMemo = (memo?.isEmpty == false) ? memo : nil
        let isCaution = NearbyPresentation.trustMark(for: trust) == .caution

        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .center, spacing: 14) {
                MintAvatarView(iconUrl: nil, name: request.displayName, size: 48)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        Text(request.displayName)
                            .cashuText(.title3)
                            .foregroundStyle(.primary)
                            .lineLimit(2)
                        NearbyTrustGlyph(trust: trust)
                    }
                    if isCaution {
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

            if let amountLabel {
                Text(amountLabel)
                    .cashuText(.amountCompact)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
            }

            if let cleanMemo {
                Text(cleanMemo)
                    .cashuText(.body)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .lineLimit(3)
            }

            Button(action: onPay) {
                LoadingButtonLabel(title: NearbyCopy.payName(request.displayName), isLoading: connecting)
            }
            .glassButton()
            .accessibilityLabel(NearbyCopy.payName(request.displayName))
            .accessibilityValue(connecting ? NearbyCopy.connecting : "")
            .accessibilityHint(connecting ? NearbyCopy.cancelAction : "")
            .accessibilityIdentifier("nearbyPaySingle")
        }
        .padding(16)
        .background(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(Color(.secondarySystemFill).opacity(0.5))
        )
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
                        NearbyCautionLine(text: NearbyCopy.notTheSaved(impersonated))
                    } else if remembered {
                        NearbyRowDetailLine(text: NearbyCopy.remembered)
                    }

                    if let cleanMemo {
                        NearbyRowDetailLine(text: cleanMemo)
                    }

                    if stacked, let amountLabel {
                        Text(amountLabel)
                            .cashuText(.amountRow)
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                            .minimumScaleFactor(0.5)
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
                                .minimumScaleFactor(0.5)
                                .layoutPriority(1)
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
            .cashuText(.callout)
            .foregroundStyle(.secondary)
            .lineLimit(1)
            .truncationMode(.tail)
    }
}
