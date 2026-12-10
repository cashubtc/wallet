import Foundation

/// Persisted on-chain rail preferences and wallet-scoped markers.
///
/// Server, network override and the debug switch are device preferences
/// (`settings.` keys) and survive a wallet reset. Which networks hold funds and
/// which have finished their first full scan belong to the wallet (`wallet.`
/// keys), so a reset or restore clears them with the rest of the wallet data.
/// Nothing here is secret: no addresses, descriptors or keys.
final class OnchainRailSettings {
    static let shared = OnchainRailSettings()

    enum Keys {
        static let servers = "settings.onchain.servers"
        static let networkOverride = "settings.onchain.networkOverride"
        static let debugForceEnabled = "settings.onchain.debugForceEnabled"
        static let debugForcedNetwork = "settings.onchain.debugForcedNetwork"
        static let retainedNetworks = "wallet.onchain.retainedNetworks"
        static let fullScanCompleted = "wallet.onchain.fullScanCompleted"
        /// Networks whose wallet held a balance when last open.
        static let fundedNetworks = "wallet.onchain.fundedNetworks"
        /// Payments whose broadcast outcome is unknown, "network:txid".
        static let pendingBroadcasts = "wallet.onchain.pendingBroadcasts"
        /// Frozen coins, "network:txid:vout", so a rescan keeps them.
        static let frozenCoins = "wallet.onchain.frozenCoins"
        /// Each on-chain mint's network, read from its deposit address.
        static let mintNetworks = "wallet.onchain.mintNetworks"
        /// Mint quotes created only to read a mint's network: unpaid, they
        /// stay out of History until Receive shows them or money arrives.
        static let networkProbeQuotes = "wallet.onchain.networkProbeQuotes"

        /// Debug launch arguments (`-onchainDebugForceNetwork signet`,
        /// `-onchainDebugEsploraURL <url>`), read from the argument domain.
        static let launchForceNetwork = "onchainDebugForceNetwork"
        static let launchEsploraURL = "onchainDebugEsploraURL"
    }

    private let storage: StorageProtocol
    private let launchArguments: UserDefaults

    init(storage: StorageProtocol = UserDefaultsStorage(), launchArguments: UserDefaults = .standard) {
        self.storage = storage
        self.launchArguments = launchArguments
    }

    // MARK: Server

    /// The user's own servers, per network.
    var customServers: [OnchainNetwork: OnchainChainServer] {
        get {
            let raw: [String: OnchainChainServer] = (try? storage.get(forKey: Keys.servers)) ?? [:]
            return Dictionary(uniqueKeysWithValues: raw.compactMap { key, value in
                OnchainNetwork(rawValue: key).map { ($0, value) }
            })
        }
        set {
            let raw = Dictionary(uniqueKeysWithValues: newValue.map { ($0.key.rawValue, $0.value) })
            storage.saveValue(raw, forKey: Keys.servers)
        }
    }

    func customServer(for network: OnchainNetwork) -> OnchainChainServer? {
        customServers[network]
    }

    func setCustomServer(_ server: OnchainChainServer?, for network: OnchainNetwork) {
        var servers = customServers
        servers[network] = server
        customServers = servers
    }

    /// The server the wallet uses: the debug launch URL, then the user's own,
    /// then the network default (none on regtest).
    func effectiveServer(for network: OnchainNetwork) -> OnchainChainServer? {
        if let launch = debugLaunchEsploraURL { return .esplora(launch) }
        // A cleartext server saved by a debug build is never used by a
        // release build outside regtest.
        if let custom = customServer(for: network), custom.isAllowed(on: network) { return custom }
        return network.defaultServer
    }

    // MARK: Network

    var networkOverride: OnchainNetwork? {
        get {
            let raw: String? = try? storage.get(forKey: Keys.networkOverride)
            return raw.flatMap(OnchainNetwork.init(rawValue:))
        }
        set { storage.saveOptionalValue(newValue?.rawValue, forKey: Keys.networkOverride) }
    }

    // MARK: Debug

    var debugForceEnabled: Bool {
        get { (try? storage.get(forKey: Keys.debugForceEnabled)) ?? false }
        set { storage.saveValue(newValue, forKey: Keys.debugForceEnabled) }
    }

    var debugForcedNetworkSetting: OnchainNetwork {
        get {
            let raw: String? = try? storage.get(forKey: Keys.debugForcedNetwork)
            return raw.flatMap(OnchainNetwork.init(rawValue:)) ?? .signet
        }
        set { storage.saveValue(newValue.rawValue, forKey: Keys.debugForcedNetwork) }
    }

    /// Forced availability, debug builds only. The launch argument wins over
    /// the Settings switch.
    var debugForcedNetwork: OnchainNetwork? {
        #if DEBUG
        if let launch = debugLaunchForcedNetwork { return launch }
        return debugForceEnabled ? debugForcedNetworkSetting : nil
        #else
        return nil
        #endif
    }

    var debugLaunchForcedNetwork: OnchainNetwork? {
        #if DEBUG
        return launchArguments.string(forKey: Keys.launchForceNetwork)
            .flatMap { OnchainNetwork(rawValue: $0.lowercased()) }
        #else
        return nil
        #endif
    }

    var debugLaunchEsploraURL: String? {
        #if DEBUG
        guard let raw = launchArguments.string(forKey: Keys.launchEsploraURL),
              case .esplora(let url)? = OnchainChainServer.parse(raw) else { return nil }
        return url
        #else
        return nil
        #endif
    }

    // MARK: Wallet-scoped markers

    var retainedNetworks: Set<OnchainNetwork> {
        get { networkSet(forKey: Keys.retainedNetworks) }
        set { saveNetworkSet(newValue, forKey: Keys.retainedNetworks) }
    }

    var fullScanCompletedNetworks: Set<OnchainNetwork> {
        get { networkSet(forKey: Keys.fullScanCompleted) }
        set { saveNetworkSet(newValue, forKey: Keys.fullScanCompleted) }
    }

    func setRetained(_ retained: Bool, network: OnchainNetwork) {
        var networks = retainedNetworks
        let changed = retained ? networks.insert(network).inserted : networks.remove(network) != nil
        if changed { retainedNetworks = networks }
    }

    var fundedNetworks: Set<OnchainNetwork> {
        get { networkSet(forKey: Keys.fundedNetworks) }
        set { saveNetworkSet(newValue, forKey: Keys.fundedNetworks) }
    }

    func setFunded(_ funded: Bool, network: OnchainNetwork) {
        var networks = fundedNetworks
        let changed = funded ? networks.insert(network).inserted : networks.remove(network) != nil
        if changed { fundedNetworks = networks }
    }

    // MARK: Mint networks

    /// Each on-chain mint's network, keyed by normalized mint URL.
    var mintNetworks: [String: OnchainNetwork] {
        let raw: [String: String] = (try? storage.get(forKey: Keys.mintNetworks)) ?? [:]
        return raw.compactMapValues(OnchainNetwork.init(rawValue:))
    }

    func mintNetwork(for mintURL: String) -> OnchainNetwork? {
        mintNetworks[MintURLIdentity.normalized(mintURL)]
    }

    func setMintNetwork(_ network: OnchainNetwork?, for mintURL: String) {
        var raw = mintNetworks.mapValues(\.rawValue)
        raw[MintURLIdentity.normalized(mintURL)] = network?.rawValue
        if raw.isEmpty {
            storage.removeValues(keys: [Keys.mintNetworks])
        } else {
            storage.saveValue(raw, forKey: Keys.mintNetworks)
        }
    }

    /// Quotes made only to read a mint's network.
    var networkProbeQuoteIDs: Set<String> {
        let raw: [String] = (try? storage.get(forKey: Keys.networkProbeQuotes)) ?? []
        return Set(raw)
    }

    func setNetworkProbeQuote(_ probe: Bool, quoteID: String) {
        var ids = networkProbeQuoteIDs
        let changed = probe ? ids.insert(quoteID).inserted : ids.remove(quoteID) != nil
        guard changed else { return }
        if ids.isEmpty {
            storage.removeValues(keys: [Keys.networkProbeQuotes])
        } else {
            storage.saveValue(ids.sorted(), forKey: Keys.networkProbeQuotes)
        }
    }

    // MARK: Per-network wallet lists

    /// Payments sent but not yet known to have reached the network.
    func pendingBroadcasts(network: OnchainNetwork) -> [String] {
        entries(forKey: Keys.pendingBroadcasts, network: network)
    }

    func setPendingBroadcast(_ pending: Bool, txid: String, network: OnchainNetwork) {
        setEntry(txid, present: pending, forKey: Keys.pendingBroadcasts, network: network)
    }

    /// Frozen coins ("txid:vout"), kept outside the wallet database so a
    /// rescan or rebuild doesn't unfreeze them.
    func frozenCoins(network: OnchainNetwork) -> [String] {
        entries(forKey: Keys.frozenCoins, network: network)
    }

    func setFrozenCoin(_ frozen: Bool, outpoint: String, network: OnchainNetwork) {
        setEntry(outpoint, present: frozen, forKey: Keys.frozenCoins, network: network)
    }

    private func entries(forKey key: String, network: OnchainNetwork) -> [String] {
        let raw: [String] = (try? storage.get(forKey: key)) ?? []
        let prefix = "\(network.rawValue):"
        return raw.filter { $0.hasPrefix(prefix) }.map { String($0.dropFirst(prefix.count)) }
    }

    private func setEntry(_ value: String, present: Bool, forKey key: String, network: OnchainNetwork) {
        var raw: [String] = (try? storage.get(forKey: key)) ?? []
        let entry = "\(network.rawValue):\(value)"
        if present {
            guard !raw.contains(entry) else { return }
            raw.append(entry)
        } else {
            guard raw.contains(entry) else { return }
            raw.removeAll { $0 == entry }
        }
        if raw.isEmpty {
            storage.removeValues(keys: [key])
        } else {
            storage.saveValue(raw, forKey: key)
        }
    }

    func setFullScanCompleted(_ completed: Bool, network: OnchainNetwork) {
        var networks = fullScanCompletedNetworks
        let changed = completed ? networks.insert(network).inserted : networks.remove(network) != nil
        if changed { fullScanCompletedNetworks = networks }
    }

    /// Forget the wallet-scoped markers (wallet reset or a new seed).
    func clearWalletScopedData() {
        storage.removeValues(keys: [
            Keys.retainedNetworks, Keys.fullScanCompleted, Keys.fundedNetworks,
            Keys.pendingBroadcasts, Keys.frozenCoins, Keys.mintNetworks,
            Keys.networkProbeQuotes,
        ])
    }

    private func networkSet(forKey key: String) -> Set<OnchainNetwork> {
        let raw: [String] = (try? storage.get(forKey: key)) ?? []
        return Set(raw.compactMap(OnchainNetwork.init(rawValue:)))
    }

    private func saveNetworkSet(_ networks: Set<OnchainNetwork>, forKey key: String) {
        if networks.isEmpty {
            storage.removeValues(keys: [key])
        } else {
            storage.saveValue(networks.map(\.rawValue).sorted(), forKey: key)
        }
    }
}
