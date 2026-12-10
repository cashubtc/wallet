import Foundation
import Combine
import SwiftUI

/// Called by `WalletManager` before it deletes or replaces the wallet, so
/// state kept outside the CDK database is cleared with it.
@MainActor
protocol WalletBoundaryParticipant: AnyObject {
    func resetForWalletBoundary() async
}

/// Holds the payment rails, decides whether the on-chain rail is available,
/// and aggregates balance and activity for Home and History. Created next to
/// `WalletManager` and injected as an environment object.
@MainActor
final class PaymentRailRegistry: ObservableObject, WalletBoundaryParticipant {
    let cashu: CashuPaymentRail
    let onchain: OnchainPaymentRail

    private let settings: OnchainRailSettings
    private weak var walletManager: WalletManager?
    private var cancellables: Set<AnyCancellable> = []

    init(
        walletManager: WalletManager,
        onchainService: OnchainWalletService = BdkOnchainWalletService(),
        settings: OnchainRailSettings = .shared,
        mnemonicProvider: @escaping @Sendable () throws -> String? = { try KeychainService().loadMnemonic() }
    ) {
        self.walletManager = walletManager
        self.settings = settings
        cashu = CashuPaymentRail(walletManager: walletManager)
        onchain = OnchainPaymentRail(
            service: onchainService,
            settings: settings,
            mnemonicProvider: mnemonicProvider
        )
        walletManager.walletBoundaryParticipant = self

        onchain.objectWillChange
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

    // MARK: - Availability

    var activationInput: OnchainRailActivation.Input {
        let manager = walletManager
        return OnchainRailActivation.Input(
            isWalletReady: manager.map { $0.isRuntimeReady && !$0.needsOnboarding && $0.mnemonic != nil } ?? false,
            onchainMintURLs: OnchainRailActivation.onchainMintURLs(
                mints: manager?.mints ?? [],
                activeMintURL: manager?.activeMint?.url
            ),
            networkOverride: settings.networkOverride,
            retainedNetworks: settings.retainedNetworks,
            debugForcedNetwork: settings.debugForcedNetwork,
            fundedNetworks: settings.fundedNetworks
        )
    }

    /// Re-checks whether the on-chain rail is available and on which network.
    func reevaluate() {
        let decision = OnchainRailActivation.resolve(activationInput)
        guard decision != onchain.decision || (decision != nil && !onchain.isLoaded && onchain.syncError == nil) else {
            return
        }
        onchain.apply(decision)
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

    /// One history: ecash rows and on-chain rail rows, newest first.
    func mergedTransactions(_ cashuTransactions: [WalletTransaction]) -> [WalletTransaction] {
        guard onchain.isAvailable, !onchain.walletTransactions.isEmpty else { return cashuTransactions }
        return RailHistoryMerge.merge([cashuTransactions, onchain.walletTransactions])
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

    func resetForWalletBoundary() async {
        await onchain.resetForWalletBoundary()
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
