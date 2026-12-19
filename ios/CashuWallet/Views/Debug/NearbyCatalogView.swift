import SwiftUI

#if DEBUG
/// Nearby's faces over fixture state, for screenshots without a second phone.
/// Debug-only, reached through `SHOW_COMPONENT_CATALOG=nearby-<variant>`.
///
/// Variants: `discover-empty`, `discover-one`, `discover-caution`,
/// `discover-many`, `discover-crowded`, `check-payer`, `check-payer-caution`,
/// `check-payer-xxxl`, `check-payer-ax5`, `check-receiver`,
/// `check-receiver-matched`, `receive-card`, `receive-card-connected`,
/// `stopped-local`, `stopped-peer`. The `-xxxl` and `-ax5` variants pin
/// Dynamic Type to `.xxxLarge` and `.accessibility5`.
struct NearbyCatalogView: View {
    let variant: String

    /// The spec's first test vector: Tennis, Pineapple, Snowman, Beer.
    private static let code = [0x90, 0x44, 0x7C, 0x70]

    var body: some View {
        content.dynamicTypeSize(Self.typeSize(for: variant))
    }

    private static func typeSize(for variant: String) -> DynamicTypeSize {
        if variant.hasSuffix("-ax5") { return .accessibility5 }
        if variant.hasSuffix("-xxxl") { return .xxxLarge }
        return .large
    }

    @ViewBuilder
    private var content: some View {
        switch variant {
        case "check-receiver", "check-receiver-matched":
            NearbyReceiveEmojiCheckView(
                state: Self.receiveState(phase: .verifying, sender: "Quiet Otter"),
                matched: variant == "check-receiver-matched",
                onStop: {}
            )
        case "receive-card", "receive-card-connected":
            ScrollView {
                VStack(spacing: 16) {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(Color(.secondarySystemFill))
                        .aspectRatio(1, contentMode: .fit)
                        .frame(maxWidth: 260)
                        .overlay(Image(systemName: "qrcode").font(.statusGlyph).foregroundStyle(.secondary))
                    let model = NearbyReceiveRowModel.make(
                        offered: true,
                        state: Self.receiveState(
                            phase: variant == "receive-card" ? .broadcasting : .connected,
                            sender: "Quiet Otter"
                        ),
                        fallbackName: "Bright Falcon"
                    )!
                    VStack(spacing: 6) {
                        NearbyReceiveStatusLine(model: model)
                        DetailRowGroup {
                            NearbyReceiveRow(
                                model: model,
                                permissionDenied: false,
                                onWillEditName: {},
                                onRename: { _ in },
                                onPermissionAction: {}
                            )
                        }
                    }
                }
                .padding(16)
            }
        default:
            NavigationStack {
                sheetFace
                    .navigationTitle(NearbyCopy.sheetTitle)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbarBackground(.hidden, for: .navigationBar)
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Image(systemName: variant.hasPrefix("stopped") ? "xmark" : "chevron.left")
                                .toolbarIconTapTarget()
                        }
                    }
            }
        }
    }

    @ViewBuilder
    private var sheetFace: some View {
        switch variant {
        case "check-payer", "check-payer-caution", "check-payer-xxxl", "check-payer-ax5":
            NearbyPayerEmojiCheckView(
                offer: Self.request(
                    name: "Bakery",
                    trust: variant == "check-payer-caution" ? .possibleImpersonation(conflictingLabel: "Bakery") : .new
                ),
                indexes: Self.code,
                onMatch: {},
                onStop: {}
            )
        case "stopped-local", "stopped-peer":
            NearbyStatusView(
                state: {
                    var state = BitchatSendState(phase: .failure)
                    state.selectedRequest = Self.request(name: "Bakery", trust: .new)
                    state.verificationStop = variant == "stopped-local" ? .local : .peer
                    return state
                }(),
                mints: [],
                useBitcoinSymbol: false,
                onDone: {},
                onRetry: {}
            )
        default:
            NearbyListView(
                state: BitchatSendState(phase: .scanning, localNickname: "Bright Falcon", nearbyRequests: discovered),
                localName: "Bright Falcon",
                useBitcoinSymbol: false,
                onSelect: { _ in },
                onCancelConnect: {},
                onRename: { _ in }
            )
        }
    }

    private var discovered: [NearbyPaymentRequest] {
        switch variant {
        case "discover-empty":
            return []
        case "discover-caution":
            return [Self.request(name: "Bakery", trust: .possibleImpersonation(conflictingLabel: "Bakery"), amount: 2_100)]
        case "discover-many":
            return [
                Self.request(name: "Bakery", trust: .new, amount: 2_100, memo: "Two croissants", rssi: -48, peer: "a1"),
                Self.request(name: "Quiet Otter", trust: .remembered(Self.saved("Quiet Otter")), amount: nil, rssi: -70, peer: "b2"),
                Self.request(name: "Corner Shop", trust: .new, amount: 500, rssi: -80, peer: "c3"),
            ]
        case "discover-crowded":
            return [
                Self.request(name: "Bakery", trust: .new, amount: 2_100, rssi: -48, peer: "a1"),
                Self.request(name: "Quiet Otter", trust: .remembered(Self.saved("Quiet Otter")), amount: nil, rssi: -70, peer: "b2"),
                Self.request(name: "Corner Shop", trust: .new, amount: 500, rssi: -80, peer: "c3"),
                Self.request(name: "Flower Stall", trust: .new, amount: 800, rssi: -55, peer: "d4"),
                Self.request(name: "Night Owl", trust: .new, amount: 1_000, rssi: -85, peer: "e5"),
                Self.request(name: "Tea House", trust: .new, amount: 300, rssi: -60, peer: "f6"),
            ]
        default:
            return [Self.request(name: "Bakery", trust: .new, amount: 2_100, memo: "Two croissants", rssi: -48)]
        }
    }

    private static func saved(_ name: String) -> RememberedBitchatPeer {
        RememberedBitchatPeer(
            noisePublicKeyHex: String(repeating: "c", count: 64),
            signingPublicKeyHex: String(repeating: "d", count: 64),
            savedLabel: name,
            lastSeenNickname: name,
            createdAtEpochMs: 0,
            lastPaidAtEpochMs: nil
        )
    }

    private static func request(
        name: String,
        trust: PeerTrustState,
        amount: Int64? = 2_100,
        memo: String? = nil,
        rssi: Int = -50,
        peer: String = "a1"
    ) -> NearbyPaymentRequest {
        NearbyPaymentRequest(
            requestId: "catalog-\(peer)",
            encodedRequest: "creqA",
            peerId: String(repeating: peer, count: 8),
            noisePublicKeyHex: String(repeating: "a", count: 64),
            signingPublicKeyHex: String(repeating: "b", count: 64),
            advertisedNickname: name,
            shortFingerprint: "aaaaaa…aaaaaa",
            amount: amount,
            unit: "sat",
            mints: ["https://mint.example"],
            description: memo,
            trustState: trust,
            rssi: rssi,
            hops: 0,
            lastSeenMs: 0
        )
    }

    private static func receiveState(phase: BitchatReceivePhase, sender: String) -> BitchatReceiveState {
        var state = BitchatReceiveState(phase: phase, localNickname: "Bright Falcon")
        if phase == .verifying || phase == .connected {
            state.senderNickname = sender
            state.senderPeerId = "0011223344556677"
        }
        if phase == .verifying {
            state.emojiIndexes = code
        }
        return state
    }
}
#endif
