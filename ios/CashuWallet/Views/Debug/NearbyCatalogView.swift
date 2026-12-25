import SwiftUI

#if DEBUG
/// Nearby's faces over fixture state, for screenshots without a second phone.
/// Debug-only, reached through `SHOW_COMPONENT_CATALOG=nearby-<variant>`.
///
/// Variants: `discover-empty`, `discover-one`, `discover-caution`, `discover-one-open`,
/// `discover-many`, `discover-crowded`, `check-payer`, `check-payer-caution`,
/// `check-payer-xxxl`, `check-payer-ax5`, `check-receiver`,
/// `check-receiver-matched`, `receive-card`, `receive-card-connected`,
/// `stopped-local`, `stopped-peer`. The `-xxxl` and `-ax5` variants pin
/// Dynamic Type to `.xxxLarge` and `.accessibility5`.
///
/// Scripts that play the discover face's changes on a timer, to watch the
/// radar move: `discover-arrive-leave` (phones arrive one, then two more,
/// and leave again), `discover-crowding` (a fifth phone comes and goes) and
/// `discover-connecting` (connecting to Bakery, then cancelling).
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
        case "setup-permission", "setup-denied", "setup-off":
            // The pay sheet's first face, sized and surfaced as `NearbyPaySheet`
            // shows it over the wallet.
            Color(.systemBackground)
                .ignoresSafeArea()
                .sheet(isPresented: .constant(true)) {
                    NavigationStack {
                        NearbySetupView(
                            phase: variant == "setup-off" ? .bluetoothOff : .permissionRequired,
                            permissionDenied: variant == "setup-denied",
                            walletStarting: false,
                            onAllowBluetooth: {},
                            onOpenAppSettings: {},
                            onCheckAgain: {}
                        )
                        .navigationTitle(NearbyCopy.sheetTitle)
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbarBackground(.hidden, for: .navigationBar)
                        .toolbar {
                            ToolbarItem(placement: .topBarLeading) {
                                Image(systemName: "xmark").toolbarIconTapTarget()
                            }
                        }
                    }
                    .presentationDetents([.height(variant == "setup-off" ? 420 : 380)])
                    .presentationDragIndicator(.visible)
                    .walletSheetSurface(fillsScreen: false)
                }
        case "receive-card", "receive-card-connected", "receive-card-off":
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
                            phase: variant == "receive-card" ? .broadcasting
                                : variant == "receive-card-off" ? .permissionRequired : .connected,
                            sender: "Quiet Otter"
                        ),
                        fallbackName: "Bright Falcon"
                    )!
                    VStack(spacing: 12) {
                        NearbyReceiveRadar(model: model, permissionDenied: false, onPermissionAction: {})
                        if !model.isSetup {
                            DetailRowGroup {
                                NearbyReceiveRow(model: model, onWillEditName: {}, onRename: { _ in })
                            }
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
                            Image(systemName: closesSheet ? "xmark" : "chevron.left")
                                .toolbarIconTapTarget()
                        }
                    }
            }
            // The pay sheet's own surface (`walletSheetSurface`), as on the phone.
            .environment(\.bottomSheetSurfaceStyle, .compact)
        }
    }

    /// The discover face closes the sheet with X, as `NearbyPaySheet` does;
    /// connecting and the later steps go back.
    private var closesSheet: Bool {
        variant.hasPrefix("stopped") || (variant.hasPrefix("discover") && !variant.contains("connecting"))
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
        case "discover-arrive-leave", "discover-crowding", "discover-connecting":
            NearbyDiscoverScript(steps: Self.script(for: variant))
        case "discover-single-connecting":
            // One phone, its Pay button connecting, on the Nearby sheet's
            // own surface (`walletSheetSurface`), where the button is solid.
            NearbyListView(
                state: {
                    var state = BitchatSendState(phase: .handshaking, localNickname: "Bright Falcon", nearbyRequests: [Self.bakery])
                    state.selectedRequest = Self.bakery
                    return state
                }(),
                localName: "Bright Falcon",
                useBitcoinSymbol: false,
                onSelect: { _ in },
                onCancelConnect: {},
                onRename: { _ in }
            )
            .environment(\.bottomSheetSurfaceStyle, .compact)
        case "recipient":
            VStack {
                NearbyRecipientView(offer: Self.coffeeCart)
                    .padding(.horizontal, 16)
                Spacer()
            }
            .padding(.top, 24)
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
        case "discover-trust":
            // The Android list preview's phones: remembered with a memo, new,
            // borrowing a saved name, and new with an open amount.
            return [
                Self.coffeeCart,
                Self.request(name: "Market Stall", trust: .new, amount: 21, rssi: -78, peer: "b2"),
                Self.request(name: "Coffee Cart", trust: .possibleImpersonation(conflictingLabel: "Coffee Cart"), amount: 5_000, rssi: -80, peer: "c3"),
                Self.request(name: "Tip Jar", trust: .new, amount: nil, memo: "Thanks for the show", rssi: -60, peer: "d4"),
            ]
        case "discover-one-remembered":
            return [Self.coffeeCart]
        case "discover-one-open":
            return [Self.quietOtter]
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

    private static var coffeeCart: NearbyPaymentRequest {
        request(name: "Coffee Cart", trust: .remembered(saved("Coffee Cart")), amount: 2_100, memo: "Flat white", rssi: -52, peer: "a1")
    }
    private static var bakery: NearbyPaymentRequest {
        request(name: "Bakery", trust: .new, amount: 2_100, memo: "Two croissants", rssi: -48, peer: "a1")
    }
    private static var quietOtter: NearbyPaymentRequest {
        request(name: "Quiet Otter", trust: .remembered(saved("Quiet Otter")), amount: nil, rssi: -70, peer: "b2")
    }
    private static var cornerShop: NearbyPaymentRequest {
        request(name: "Corner Shop", trust: .new, amount: 500, rssi: -80, peer: "c3")
    }
    private static var flowerStall: NearbyPaymentRequest {
        request(name: "Flower Stall", trust: .new, amount: 800, rssi: -55, peer: "d4")
    }
    private static var nightOwl: NearbyPaymentRequest {
        request(name: "Night Owl", trust: .new, amount: 1_000, rssi: -85, peer: "e5")
    }

    /// A script's steps: how long after it starts each state lands.
    private static func script(for variant: String) -> [(at: Double, state: BitchatSendState)] {
        func scanning(_ requests: [NearbyPaymentRequest]) -> BitchatSendState {
            BitchatSendState(phase: .scanning, localNickname: "Bright Falcon", nearbyRequests: requests)
        }
        switch variant {
        case "discover-crowding":
            let four = [bakery, quietOtter, cornerShop, flowerStall]
            return [(0, scanning(four)), (2, scanning(four + [nightOwl])), (5, scanning(four))]
        case "discover-connecting":
            let three = [bakery, quietOtter, cornerShop]
            var connecting = scanning(three)
            connecting.phase = .handshaking
            connecting.selectedRequest = bakery
            return [(0, scanning(three)), (2, connecting), (6, scanning(three))]
        default:
            return [
                (0, scanning([])),
                (1.5, scanning([bakery])),
                (4, scanning([bakery, quietOtter, cornerShop])),
                (7, scanning([bakery, quietOtter])),
                (9.5, scanning([bakery])),
                (12, scanning([])),
            ]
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

/// Plays a discover script: each state lands at its time, with no animation
/// of its own, so what moves is what the face itself animates.
private struct NearbyDiscoverScript: View {
    let steps: [(at: Double, state: BitchatSendState)]
    @State private var state: BitchatSendState

    init(steps: [(at: Double, state: BitchatSendState)]) {
        self.steps = steps
        _state = State(initialValue: steps.first?.state ?? BitchatSendState(phase: .scanning))
    }

    var body: some View {
        NearbyListView(
            state: state,
            localName: "Bright Falcon",
            useBitcoinSymbol: false,
            onSelect: { _ in },
            onCancelConnect: {},
            onRename: { _ in }
        )
        .task {
            let start = ContinuousClock.now
            for step in steps.dropFirst() {
                try? await Task.sleep(until: start + .milliseconds(Int(step.at * 1000)), clock: .continuous)
                guard !Task.isCancelled else { return }
                state = step.state
            }
        }
    }
}
#endif
