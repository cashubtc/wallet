import Foundation

/// The Bitcoin network the on-chain rail runs on. Each network has its own
/// wallet database, default chain server and block explorer.
enum OnchainNetwork: String, Codable, CaseIterable, Identifiable, Hashable, Sendable {
    case bitcoin
    case signet
    case testnet
    case regtest

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .bitcoin: return "Bitcoin"
        case .signet: return "Signet"
        case .testnet: return "Testnet"
        case .regtest: return "Regtest"
        }
    }

    /// A guess from a mint URL's host, used only until the mint's network is
    /// read from its deposit address (`forMint(_:)`, `detect(address:host:)`):
    /// the CDK on-chain test mint and any "signet"/"mutinynet" host are
    /// signet (mutinynet), "regtest" and "testnet" hosts map by name, and
    /// everything else is bitcoin.
    static func forMintURL(_ mintURL: String) -> OnchainNetwork {
        guard let host = URL(string: mintURL)?.host?.lowercased() else {
            return .bitcoin
        }
        if host == "onchain.cashudevkit.org"
            || host.contains("signet")
            || host.contains("mutinynet") {
            return .signet
        }
        if host.contains("regtest") {
            return .regtest
        }
        if host.contains("testnet") {
            return .testnet
        }
        return .bitcoin
    }

    /// Default Esplora server. Regtest has none: the user must set one.
    var defaultEsploraURL: String? {
        switch self {
        case .bitcoin: return "https://mempool.space/api"
        case .signet: return "https://mutinynet.com/api"
        case .testnet: return "https://mempool.space/testnet/api"
        case .regtest: return nil
        }
    }

    var defaultServer: OnchainChainServer? {
        defaultEsploraURL.map(OnchainChainServer.esplora)
    }

    /// Block explorer web base. Regtest has no public explorer.
    var explorerBaseURL: String? {
        switch self {
        case .bitcoin: return "https://mempool.space"
        case .signet: return "https://mutinynet.com"
        case .testnet: return "https://mempool.space/testnet"
        case .regtest: return nil
        }
    }

    func explorerTransactionURL(txid: String) -> URL? {
        guard let base = explorerBaseURL,
              txid.count == 64, txid.allSatisfy(\.isHexDigit) else { return nil }
        return URL(string: "\(base)/tx/\(txid)")
    }

    /// Coin type in the BIP84 derivation path: 0 on bitcoin, 1 elsewhere.
    var bip84CoinType: Int { self == .bitcoin ? 0 : 1 }

    /// Expected block-0 hash used to verify a chain server matches this network.
    var genesisHash: String {
        switch self {
        case .bitcoin: return "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f"
        case .signet: return "00000008819873e925422c1ff0f99f7cc9bbb232af63a077a480a3633bee1ef6"
        case .testnet: return "000000000933ea01ad0ee984209779baaec3ced90fa3f408719526f8d77f4943"
        case .regtest: return "0f9188f13cb7b2c71f2a335e3a4fc328bf5beb436012afca590b1a11466e2206"
        }
    }

    /// Bech32 human-readable prefixes for native segwit addresses.
    var segwitPrefixes: [String] {
        switch self {
        case .bitcoin: return ["bc1"]
        case .signet, .testnet: return ["tb1"]
        case .regtest: return ["bcrt1"]
        }
    }

    /// A cheap shape check for routing: does this look like an address on
    /// this network? The wallet validates properly before it builds a payment.
    func looksLikeAddress(_ raw: String) -> Bool {
        let address = PaymentRequestParser.normalizeBitcoinRequest(raw)
        let lower = address.lowercased()
        guard !lower.isEmpty else { return false }
        if self == .regtest {
            if lower.hasPrefix("bcrt1") { return true }
        } else if segwitPrefixes.contains(where: { lower.hasPrefix($0) }) {
            // "bcrt1" starts with "bc", not "bc1", so it never matches bitcoin.
            return true
        }
        guard let first = address.first else { return false }
        switch self {
        case .bitcoin:
            return first == "1" || first == "3"
        case .signet, .testnet, .regtest:
            return first == "m" || first == "n" || first == "2"
        }
    }
}
