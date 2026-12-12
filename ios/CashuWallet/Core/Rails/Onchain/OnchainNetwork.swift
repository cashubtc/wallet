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
