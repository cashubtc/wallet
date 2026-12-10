import Foundation

// MARK: - Network from an address

extension OnchainNetwork {
    /// The network of an on-chain mint, read from the address of one of its
    /// on-chain mint quotes (onchain-wallet.md §1 Network). The prefix tells
    /// it: `bc1`/`1`/`3` bitcoin, `bcrt1` regtest, `tb1`/`m`/`n`/`2` a test
    /// network. A test prefix can't tell signet from testnet, so only there
    /// the mint's host decides: "testnet" in it → testnet, otherwise signet
    /// (mutinynet). The address must be valid (bech32/bech32m or
    /// base58check checksum and shape, `BitcoinAddressValidator`); nil when
    /// it isn't: no guessing.
    /// Vectors: CI/fixtures/payment-routing-vectors.json → `network`.
    static func detect(address raw: String, host: String) -> OnchainNetwork? {
        var address = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if address.lowercased().hasPrefix("bitcoin:") {
            address = String(address.dropFirst("bitcoin:".count))
        }
        if let query = address.firstIndex(of: "?") {
            address = String(address[..<query])
        }
        guard let kind = BitcoinAddressValidator.networkKind(of: address) else { return nil }
        switch kind {
        case .mainnet: return .bitcoin
        case .regtest: return .regtest
        case .test:
            return host.lowercased().contains("testnet") ? .testnet : .signet
        }
    }

    /// The network a mint's own calls use (its BIP-353 resolution, its
    /// deposit explorer): the one read from its deposit address once known,
    /// the hostname guess only before that.
    static func forMint(_ mintURL: String, settings: OnchainRailSettings = .shared) -> OnchainNetwork {
        settings.mintNetwork(for: mintURL) ?? forMintURL(mintURL)
    }

    /// The host of a mint URL, for `detect(address:host:)`.
    static func host(ofMintURL mintURL: String) -> String {
        URL(string: mintURL)?.host?.lowercased() ?? mintURL.lowercased()
    }
}

// MARK: - Per-mint detection

/// Reads and caches the network of each on-chain mint from the address of
/// one of its on-chain mint quotes (an unpaid one is reused, as Receive does;
/// otherwise one is created). Until a mint's network is known it doesn't
/// activate the rail. The cache is wallet-scoped (`OnchainRailSettings`).
@MainActor
final class OnchainMintNetworkDetector {
    /// The deposit address of an on-chain mint quote at a mint, and the quote's id.
    typealias DepositAddressProvider = @MainActor (_ mintURL: String) async throws -> (address: String, quoteID: String?)

    private let settings: OnchainRailSettings
    private let depositAddress: DepositAddressProvider
    private let retryInterval: TimeInterval
    private let now: () -> Date
    private var inFlight: Set<String> = []
    private var lastAttempt: [String: Date] = [:]

    /// Called after a mint's network becomes known.
    var onDetected: (() -> Void)?

    init(
        settings: OnchainRailSettings,
        retryInterval: TimeInterval = 300,
        now: @escaping () -> Date = Date.init,
        depositAddress: @escaping DepositAddressProvider
    ) {
        self.settings = settings
        self.retryInterval = retryInterval
        self.now = now
        self.depositAddress = depositAddress
    }

    /// Known networks, keyed by mint URL.
    var networks: [String: OnchainNetwork] { settings.mintNetworks }

    /// Starts detection for each mint whose network isn't known yet. A mint
    /// that failed is asked again after `retryInterval`.
    func detectMissing(_ mintURLs: [String]) {
        for url in mintURLs where settings.mintNetwork(for: url) == nil && !inFlight.contains(url) {
            if let last = lastAttempt[url], now().timeIntervalSince(last) < retryInterval { continue }
            inFlight.insert(url)
            lastAttempt[url] = now()
            Task { [weak self] in await self?.detect(url) }
        }
    }

    /// Detects one mint now. Returns the network, or nil when it can't be read.
    @discardableResult
    func detect(_ mintURL: String) async -> OnchainNetwork? {
        defer { inFlight.remove(mintURL) }
        if let known = settings.mintNetwork(for: mintURL) { return known }
        do {
            let deposit = try await depositAddress(mintURL)
            guard let network = OnchainNetwork.detect(
                address: deposit.address,
                host: OnchainNetwork.host(ofMintURL: mintURL)
            ) else {
                AppLogger.wallet.error("onchain network detection: unreadable deposit address")
                return nil
            }
            settings.setMintNetwork(network, for: mintURL)
            onDetected?()
            return network
        } catch {
            AppLogger.wallet.error("onchain network detection failed error_type=\(String(reflecting: type(of: error)), privacy: .public)")
            return nil
        }
    }
}
