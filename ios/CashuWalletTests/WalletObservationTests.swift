import Observation
import SwiftUI
import XCTest
@testable import CashuWallet

/// What a screen reads of the wallet has to tell it when it changes, or the
/// screen goes on showing the old value.
@MainActor
final class WalletObservationTests: XCTestCase {
    private var manager: WalletManager!

    override func setUp() async throws {
        manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
    }

    func testBalancesTellTheirReaders() {
        assertTold(reading: { manager.balances.sat }, when: { manager.balance = 21 }, now: 21)
        assertTold(reading: { manager.balances.byUnit }, when: { manager.balancesByUnit = ["usd": 5] }, now: ["usd": 5])
        assertTold(reading: { manager.balances.hasAny }, when: { manager.balancesByUnit = [:] }, now: false)
    }

    func testMintsTellTheirReaders() {
        let mint = MintInfo(url: "https://mint.example", name: "Example", isActive: true, balance: 0)

        assertTold(reading: { manager.mintList.all }, when: { manager.mintService.mints = [mint] }, now: [mint])
        assertTold(reading: { manager.mintList.active }, when: { manager.mintService.activeMint = mint }, now: mint)
        assertTold(
            reading: { manager.mintList.all.first?.balance },
            when: { _ = manager.mintService.updateMintBalances([mint.url: 8]) },
            now: 8
        )
        assertTold(reading: { manager.isMintKnown(url: mint.url) }, when: { manager.mintService.clearState() }, now: false)
    }

    func testHistoryTellsItsReaders() {
        let service = manager.transactionService
        let token = PendingReceiveToken(
            tokenId: "held", token: "cashuB", amount: 3, unit: "sat", date: .now, mintUrl: "https://mint.example"
        )
        let payment = WalletTransaction(
            id: "payment", amount: 3, type: .incoming, kind: .ecash, date: .now, memo: nil, status: .completed
        )

        assertTold(reading: { manager.history.transactions.map(\.id) }, when: { service.transactions = [payment] }, now: ["payment"])
        assertTold(reading: { manager.history.hasLoaded }, when: { service.publishCatalogTransactions([]) }, now: true)
        assertTold(
            reading: { manager.history.pendingReceiveTokens },
            when: { service.pendingReceiveTokens = [token] },
            now: [token]
        )
        assertTold(reading: { manager.history.hasLoaded }, when: { service.clearState() }, now: false)
    }

    /// Every screen that acts on the wallet observes the manager, so whatever it
    /// publishes redraws them all.
    func testTheManagerPublishesNothingTheStoresHold() {
        var published = 0
        let subscription = manager.objectWillChange.sink { published += 1 }
        defer { subscription.cancel() }

        manager.balance = 21
        manager.balancesByUnit = ["sat": 21]
        manager.mintService.mints = [MintInfo(url: "https://mint.example", name: "Example", isActive: true, balance: 0)]
        manager.transactionService.publishCatalogTransactions([])
        RunLoop.main.run(until: .now + 0.05)
        XCTAssertEqual(published, 0)

        manager.isRuntimeReady = true
        XCTAssertEqual(published, 1)
    }

    private func assertTold<Value: Equatable>(
        reading value: () -> Value,
        when change: () -> Void,
        now expected: Value,
        line: UInt = #line
    ) {
        let told = expectation(description: "told")
        withObservationTracking { _ = value() } onChange: { told.fulfill() }
        change()
        XCTAssertEqual(XCTWaiter.wait(for: [told], timeout: 0), .completed, line: line)
        XCTAssertEqual(value(), expected, line: line)
    }
}

/// SwiftUI follows what `body` reads. These read a store only inside content
/// that is built later, where a missed read would leave the old value on screen.
@MainActor
final class WalletObservationInLateContentTests: XCTestCase {
    private var window: UIWindow!
    private var previousWindow: UIWindow?

    override func setUp() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        previousWindow = scene.windows.first(where: \.isKeyWindow)
        window = UIWindow(windowScene: scene)
    }

    override func tearDown() async throws {
        window.rootViewController?.dismiss(animated: false)
        window.isHidden = true
        window = nil
        previousWindow?.makeKeyAndVisible()
    }

    func testAListRowFollowsTheWallet() async {
        await assertFollows { read in List { ForEach(0..<1, id: \.self) { _ in read() } } }
    }

    func testALazyStackFollowsTheWallet() async {
        await assertFollows { read in ScrollView { LazyVStack { ForEach(0..<1, id: \.self) { _ in read() } } } }
    }

    func testAGeometryReaderFollowsTheWallet() async {
        await assertFollows { read in GeometryReader { _ in read() } }
    }

    func testAnInsetFollowsTheWallet() async {
        await assertFollows { read in Color.clear.safeAreaInset(edge: .top) { read() } }
    }

    func testAToolbarFollowsTheWallet() async {
        await assertFollows { read in
            NavigationStack { Color.clear.toolbar { ToolbarItem(placement: .topBarTrailing) { read() } } }
        }
    }

    func testASheetFollowsTheWallet() async {
        await assertFollows { read in Color.clear.sheet(isPresented: .constant(true)) { read() } }
    }

    func testACoverFollowsTheWallet() async {
        await assertFollows { read in Color.clear.fullScreenCover(isPresented: .constant(true)) { read() } }
    }

    func testAPushedPageFollowsTheWallet() async {
        await assertFollows { read in
            NavigationStack(path: .constant([1])) {
                Color.clear.navigationDestination(for: Int.self) { _ in read() }
            }
        }
    }

    private final class Seen { var values: [UInt64] = [] }

    private struct Screen<Content: View>: View {
        let seen: Seen
        @ViewBuilder let content: (@escaping () -> Text) -> Content
        @Environment(WalletBalances.self) private var walletBalances

        var body: some View {
            content {
                seen.values.append(walletBalances.sat)
                return Text(String(walletBalances.sat))
            }
        }
    }

    private func assertFollows<Content: View>(
        line: UInt = #line, @ViewBuilder _ content: @escaping (@escaping () -> Text) -> Content
    ) async {
        let manager = WalletManager(walletStore: WalletStore(storage: InMemoryStorage()))
        let seen = Seen()
        window.rootViewController = UIHostingController(rootView: Screen(seen: seen, content: content).wallet(manager))
        window.makeKeyAndVisible()
        await waitUntil { seen.values.last == 0 }
        XCTAssertEqual(seen.values.last, 0, "never shown", line: line)

        manager.balance = 21
        await waitUntil { seen.values.last == 21 }
        XCTAssertEqual(seen.values.last, 21, line: line)
    }

    private func waitUntil(_ condition: () -> Bool) async {
        for _ in 0..<150 where !condition() { try? await Task.sleep(for: .milliseconds(20)) }
    }
}
