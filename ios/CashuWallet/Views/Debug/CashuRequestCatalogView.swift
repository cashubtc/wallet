import SwiftUI

#if DEBUG
/// The Cashu Request page over fixture state, for screenshots without a mint,
/// a relay or a second phone. Debug-only, reached through
/// `SHOW_COMPONENT_CATALOG=cashu-request-<variant>`.
///
/// Variants: `new` (as it opens from Receive: any amount, any mint, visible
/// nearby), `any-nearby` (any amount from one mint), `amount-nearby` (₿2,100
/// from any mint), `amount-connected` (₿21, a payer connected), `no-nearby`,
/// `permission`, `bluetooth-off`,
/// `worst` (a long mint host and memo, a total, the delivery notice and a New
/// Request error) `name-sheet` and `mint-sheet` (the page under
/// its Nearby name sheet or mint picker), and `cycle`, which steps through the page's changes every
/// two seconds to watch them animate. A `-xxxl`, `-ax3` or `-ax5` suffix pins
/// Dynamic Type.
struct CashuRequestCatalogView: View {
    let variant: String

    var body: some View {
        page.dynamicTypeSize(Self.typeSize(for: variant))
    }

    private static func typeSize(for variant: String) -> DynamicTypeSize {
        if variant.hasSuffix("-ax5") { return .accessibility5 }
        if variant.hasSuffix("-ax3") { return .accessibility3 }
        if variant.hasSuffix("-xxxl") { return .xxxLarge }
        return .large
    }

    private var base: String {
        for suffix in ["-ax5", "-ax3", "-xxxl"] where variant.hasSuffix(suffix) {
            return String(variant.dropLast(suffix.count))
        }
        return variant
    }

    @ViewBuilder
    private var page: some View {
        if base == "cycle" {
            CashuRequestCycleCatalog()
        } else if base == "name-sheet" {
            // The name sheet as `NearbyReceiveRadar` presents it.
            CashuRequestCatalogPage(fixture: Fixture.named("any-nearby"))
                .sheet(isPresented: .constant(true)) {
                    NearbyNameEditSheet(name: "Bright Falcon", onSave: { _ in })
                }
        } else if base == "mint-sheet" {
            // The mint picker as `CashuRequestDetailView` presents it.
            CashuRequestCatalogPage(fixture: Fixture.named("any-nearby"))
                .sheet(isPresented: .constant(true)) {
                    CashuRequestMintPickerSheet(currentMintUrl: nil, onSelect: { _ in })
                        .presentationDetents([.medium])
                        .presentationDragIndicator(.visible)
                }
        } else {
            CashuRequestCatalogPage(fixture: Fixture.named(base))
        }
    }

    /// One state of the page.
    struct Fixture: Equatable {
        var encoded = Self.code(0)
        var amount: UInt64?
        var mint: String? = "https://testnut.cashu.space"
        var multiUnit = false
        var memo: String?
        var total: UInt64 = 0
        var nearby: NearbyReceiveRowModel.Face? = .visible
        var notice = false
        var error = false
        var longMint = false

        static func named(_ name: String) -> Fixture {
            switch name {
            case "new":
                return Fixture(mint: nil)
            case "amount-nearby":
                return Fixture(amount: 2_100, mint: nil)
            case "amount-connected":
                return Fixture(amount: 21, nearby: .connected)
            case "no-nearby":
                return Fixture(amount: 2_100, multiUnit: true, total: 1_234, nearby: nil)
            case "permission":
                return Fixture(nearby: .needsPermission)
            case "bluetooth-off":
                return Fixture(nearby: .bluetoothOff)
            case "worst":
                return Fixture(
                    amount: 123_456_789,
                    multiUnit: true,
                    memo: "Thanks for dinner on Saturday, Aleksandra! This covers my half of the wine and the taxi.",
                    total: 98_765_432,
                    nearby: .connected,
                    notice: true,
                    error: true,
                    longMint: true
                )
            default:
                return Fixture()
            }
        }

        /// A NUT-18-shaped string, so the QR looks like the real one.
        static func code(_ seed: Int) -> String {
            "creqApWF0gaNhdGVub3N0cmFheKlucHJvZmlsZTFxeTI4d3VtbjhnaGo3dW45ZDNzaGp0bnl2OWtoMnVld2Q5aHN6"
                + String(repeating: "\(seed)", count: 24) + "YWlIZGI5Nzc0NmFhdWFzYXRhbfVhbYF4GGh0dHBzOi8vdGVzdG51dC5jYXNodS5zcGFjZQ"
        }

        var mints: [MintInfo] {
            guard let mint else { return [] }
            return [MintInfo(
                url: mint,
                name: longMint ? "" : "Testnut",
                isActive: true,
                balance: 0,
                units: multiUnit ? ["sat", "usd"] : ["sat"],
                mintUnits: multiUnit ? ["sat", "usd"] : ["sat"]
            )]
        }

        var request: CashuRequest {
            CashuRequest(
                id: "catalog",
                encoded: encoded,
                amount: amount,
                mints: mint.map { [longMint ? "https://mint.northwind-industries-holdings.example.com/Bitcoin" : $0] } ?? [],
                memo: memo,
                receivedPayments: total > 0
                    ? [CashuRequestPayment(transactionId: "catalog-payment", amount: total, receivedAt: .now)]
                    : []
            )
        }

        var rows: [CashuRequestInspectorRow] {
            CashuRequestInspectorRows.build(request: request, mints: mints, transferActive: false) { amount, _ in
                AmountFormatter.sats(amount, useBitcoinSymbol: true)
            }
        }

        var nearbyModel: NearbyReceiveRowModel? {
            nearby.map {
                NearbyReceiveRowModel(
                    face: $0,
                    name: "Bright Falcon",
                    overline: $0 == .connected ? NearbyCopy.connected(senderName: "Quiet Otter") : NearbyCopy.visibleNearby
                )
            }
        }
    }
}

/// The page itself: the real layout, rows and footer over a fixture.
private struct CashuRequestCatalogPage: View {
    let fixture: CashuRequestCatalogView.Fixture
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        NavigationStack {
            CashuRequestInspectorLayout { size in
                PaymentCodeCard(content: fixture.encoded, size: size, onCopy: {}, onShare: {})
                    .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: fixture.encoded)
            } details: {
                CashuRequestInspectorDetails(
                    nearby: fixture.nearbyModel,
                    deliveryNotice: fixture.notice
                        ? .init(
                            title: "Nostr key unavailable",
                            message: "This wallet can't receive payments for this request. Check your Nostr key under Nostr in Settings."
                        )
                        : nil,
                    rows: fixture.rows,
                    regenerationError: fixture.error ? "Couldn't update the request. Please try again." : nil,
                    onEdit: { _ in },
                    onDetails: {}
                )
            } footer: {
                let layout = dynamicTypeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(spacing: 12))
                    : AnyLayout(HStackLayout(spacing: 12))
                layout {
                    Button("Copy") {}.flatSheetSecondaryButton()
                    Button("New Request") {}.flatSheetSecondaryButton()
                }
                .padding(.horizontal)
                .padding(.top, 8)
                .padding(.bottom, 16)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Text("Cashu Request").font(.headline)
                }
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton {}
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Image(systemName: "square.and.arrow.up").toolbarIconTapTarget()
                }
            }
        }
    }
}

/// Steps through the page's changes, one every two seconds, to watch each
/// animate: the amount set, a payer connecting, a payment's total, a memo and
/// another mint, a New Request with an error, Bluetooth going off, Nearby
/// leaving, and back.
private struct CashuRequestCycleCatalog: View {
    @State private var step = 0

    private static let steps: [CashuRequestCatalogView.Fixture] = {
        typealias F = CashuRequestCatalogView.Fixture
        return [
            F(),
            F(amount: 21),
            F(amount: 21, nearby: .connected),
            F(amount: 21, total: 21),
            F(amount: 21, mint: "https://mint.minibits.cash/Bitcoin", memo: "Coffee", total: 21),
            F(encoded: F.code(1), amount: 21, mint: "https://mint.minibits.cash/Bitcoin", memo: "Coffee", total: 21, error: true),
            F(encoded: F.code(1), amount: 21, memo: "Coffee", total: 21, nearby: .bluetoothOff),
            F(encoded: F.code(1), amount: 21, total: 21, nearby: nil, notice: true),
        ]
    }()

    var body: some View {
        CashuRequestCatalogPage(fixture: Self.steps[step % Self.steps.count])
            .task {
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(2))
                    step += 1
                }
            }
    }
}
#endif
