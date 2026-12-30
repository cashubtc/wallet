import Foundation
import Combine
import SwiftUI

/// Called by `WalletManager` before it deletes or replaces the wallet, so
/// state kept outside the CDK database is cleared with it.
@MainActor
protocol WalletBoundaryParticipant: AnyObject {
    func pauseForWalletBoundary() async
    func resetForWalletBoundary() async
}

/// Holds the payment rails, decides whether the on-chain rail is available,
/// and aggregates balance and activity for Home and History. Created next to
/// `WalletManager` and injected as an environment object.
@MainActor
final class PaymentRailRegistry: ObservableObject, WalletBoundaryParticipant {
    let cashu: CashuPaymentRail
    let onchain: OnchainPaymentRail
    /// Moves between Savings and Spending, and their records for History.
    let moves: SavingsMoveService

    private let settings: OnchainRailSettings
    private weak var walletManager: WalletManager?
    private var cancellables: Set<AnyCancellable> = []
    /// Reads each on-chain mint's network from its deposit address.
    let networkDetector: OnchainMintNetworkDetector

    init(
        walletManager: WalletManager,
        onchainService: OnchainWalletService = BdkOnchainWalletService(),
        settings: OnchainRailSettings = .shared,
        mnemonicProvider: @escaping @Sendable () throws -> String? = { try KeychainService().loadMnemonic() },
        depositAddressProvider: OnchainMintNetworkDetector.DepositAddressProvider? = nil
    ) {
        self.walletManager = walletManager
        self.settings = settings
        networkDetector = OnchainMintNetworkDetector(
            settings: settings,
            depositAddress: depositAddressProvider ?? Self.depositAddressProvider(walletManager: walletManager, settings: settings)
        )
        cashu = CashuPaymentRail(walletManager: walletManager)
        onchain = OnchainPaymentRail(
            service: onchainService,
            settings: settings,
            mnemonicProvider: mnemonicProvider
        )
        moves = SavingsMoveService(
            store: walletManager.walletStore,
            onchain: onchain,
            mints: WalletSavingsMoveMints(walletManager: walletManager, cashu: cashu, settings: settings)
        )
        walletManager.walletBoundaryParticipant = self
        networkDetector.onDetected = { [weak self] in self?.reevaluate() }

        onchain.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        moves.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)

        // Whether the open network still holds money decides between it and
        // a mint on another network: re-check when the balance moves.
        onchain.$snapshot
            .map(\.balance.total)
            .removeDuplicates()
            .debounce(for: .milliseconds(250), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.reevaluate() }
            .store(in: &cancellables)

        // Mints, the active mint and runtime readiness all live on the wallet
        // manager; re-check availability once a burst of changes settles.
        walletManager.objectWillChange
            .debounce(for: .milliseconds(250), scheduler: RunLoop.main)
            .sink { [weak self] _ in self?.reevaluate() }
            .store(in: &cancellables)
    }

    var rails: [any PaymentRail] { [cashu, onchain] }

    var router: PaymentRouter { PaymentRouter(rails: rails) }

    var isOnchainAvailable: Bool { onchain.isAvailable }

    /// A rail other than the mints can pay, so Send works with no mint.
    var canPayWithoutMint: Bool {
        rails.contains { $0.id != .cashu && $0.isAvailable }
    }

    /// Money a rail other than the mints can spend.
    var hasSpendableFundsOutsideMints: Bool {
        rails.contains { $0.id != .cashu && $0.isAvailable && $0.balance.spendableSat > 0 }
    }

    // MARK: - Availability

    var activationInput: OnchainRailActivation.Input {
        let manager = walletManager
        return OnchainRailActivation.Input(
            isWalletReady: manager.map { $0.isRuntimeReady && !$0.needsOnboarding && $0.mnemonic != nil } ?? false,
            savingsEnabled: settings.savingsEnabled,
            savingsOnByDefault: settings.savingsOnByDefault,
            onchainMintURLs: OnchainRailActivation.onchainMintURLs(
                mints: manager?.mints ?? [],
                activeMintURL: manager?.activeMint?.url
            ),
            mintNetworks: settings.mintNetworks,
            networkOverride: settings.networkOverride,
            defaultNetwork: settings.defaultNetwork,
            retainedNetworks: settings.retainedNetworks,
            debugForcedNetwork: settings.debugForcedNetwork,
            fundedNetworks: settings.fundedNetworks
        )
    }

    /// Re-checks whether the on-chain rail is available and on which network.
    func reevaluate() {
        let input = activationInput
        // Read the network of every on-chain mint that hasn't told it yet,
        // unless the network is forced or chosen by the user.
        if input.isWalletReady, input.debugForcedNetwork == nil, input.networkOverride == nil {
            networkDetector.detectMissing(input.onchainMintURLs)
        }
        let decision = OnchainRailActivation.resolve(input)
        guard decision != onchain.decision || (decision != nil && !onchain.isLoaded && onchain.syncError == nil) else {
            return
        }
        onchain.apply(decision)
    }

    /// The address of an on-chain mint quote at `mintURL`: an unpaid one is
    /// reused, as Receive does; otherwise one is created, and kept out of
    /// History until Receive shows it or money arrives.
    private static func depositAddressProvider(
        walletManager: WalletManager,
        settings: OnchainRailSettings
    ) -> OnchainMintNetworkDetector.DepositAddressProvider {
        { [weak walletManager] mintURL in
            guard let walletManager else { throw WalletError.notInitialized }
            if let existing = try await walletManager.existingOnchainMintQuote(mintURL: mintURL) {
                return (existing.request, existing.id)
            }
            let quote = try await walletManager.createMintQuote(
                amount: nil,
                method: .onchain,
                targetMintURL: mintURL,
                onCreated: { settings.setNetworkProbeQuote(true, quoteID: $0.id) }
            )
            return (quote.request, quote.id)
        }
    }

    /// Receive is showing this on-chain mint quote: if it was made only to
    /// read the mint's network, it's a real request now and lists in History.
    /// True when that changed anything.
    @discardableResult
    func markOnchainQuoteShown(_ quoteID: String) -> Bool {
        guard settings.networkProbeQuoteIDs.contains(quoteID) else { return false }
        settings.setNetworkProbeQuote(false, quoteID: quoteID)
        return true
    }

    // MARK: - Aggregation

    var totalBalance: RailBalance {
        RailBalanceAggregation.total(rails.map(\.balance))
    }

    /// Home's per-unit balances: ecash plus the on-chain rail's spendable sats.
    func unifiedBalancesByUnit(_ cashuBalances: [String: UInt64]) -> [String: UInt64] {
        RailBalanceAggregation.unifiedBalancesByUnit(
            cashu: cashuBalances,
            onchainSpendableSat: onchain.isAvailable ? onchain.balance.spendableSat : 0
        )
    }

    func unifiedSatBalance(_ cashuSats: UInt64) -> UInt64 {
        onchain.isAvailable ? cashuSats.saturatingAdd(onchain.balance.spendableSat) : cashuSats
    }

    /// One history: ecash rows and on-chain rail rows, newest first, with
    /// each move between Savings and Spending as one row.
    func mergedTransactions(_ cashuTransactions: [WalletTransaction]) -> [WalletTransaction] {
        let onchainRows = onchain.isAvailable ? onchain.walletTransactions : []
        guard !onchainRows.isEmpty || !moves.records.isEmpty else { return cashuTransactions }
        let mints = walletManager?.mints ?? []
        return SavingsMoveProjection.project(
            cashu: cashuTransactions,
            onchain: onchainRows,
            records: moves.records,
            network: onchain.network,
            mintConfirmations: { url in
                mints.first { MintURLIdentity.normalized($0.url) == MintURLIdentity.normalized(url) }?
                    .onchainMintConfirmations
            }
        )
    }

    // MARK: - Lifecycle

    /// Pull-to-refresh: the on-chain rail syncs (the ecash rail's refresh
    /// stays with its existing callers).
    func refreshOnchain() async {
        guard onchain.isAvailable else { return }
        if !onchain.isLoaded {
            // The wallet failed to open earlier: try again.
            onchain.apply(OnchainRailActivation.resolve(activationInput))
            await onchain.waitForActivation()
            return
        }
        await onchain.syncNow()
    }

    func handleScenePhase(_ phase: ScenePhase) {
        switch phase {
        case .active:
            if onchain.isAvailable, !onchain.isLoaded, onchain.syncError != nil {
                onchain.apply(OnchainRailActivation.resolve(activationInput))
            }
            onchain.setForeground(true)
        case .background: onchain.setForeground(false)
        default: break
        }
    }

    func pauseForWalletBoundary() async {
        await onchain.pauseForWalletBoundary()
        moves.reload()
    }

    func resetForWalletBoundary() async {
        await onchain.resetForWalletBoundary()
        moves.reload()
    }

    #if DEBUG
    /// A registry for previews: no BDK, no network.
    static func preview(walletManager: WalletManager? = nil) -> PaymentRailRegistry {
        PaymentRailRegistry(
            walletManager: walletManager ?? WalletManager(),
            onchainService: FakeOnchainWalletService(),
            settings: OnchainRailSettings(storage: PreviewStorage()),
            mnemonicProvider: { nil }
        )
    }

    private final class PreviewStorage: StorageProtocol {
        private var values: [String: Data] = [:]
        func set<T: Codable>(_ value: T, forKey key: String) throws { values[key] = try JSONEncoder().encode(value) }
        func get<T: Codable>(forKey key: String) throws -> T? {
            try values[key].map { try JSONDecoder().decode(T.self, from: $0) }
        }
        func remove(forKey key: String) throws { values[key] = nil }
        func exists(forKey key: String) -> Bool { values[key] != nil }
        func keys(withPrefix prefix: String) -> [String] { values.keys.filter { $0.hasPrefix(prefix) } }
    }
    #endif
}
