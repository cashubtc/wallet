import Foundation

/// Pure policy: is the on-chain rail available, and on which network?
///
/// - Available with no setup screen as soon as any added mint advertises the
///   NUT-04 `onchain` method and its network is known: read from the address
///   of one of its on-chain mint quotes (`OnchainMintNetworkDetector`), never
///   guessed from its hostname. The user's override in Settings → Bitcoin →
///   Advanced replaces it.
/// - Once activated for a network it stays available while that wallet holds
///   any balance or history, even if the mint is removed: funds are never hidden.
/// - Without either, the app is exactly the Cashu-only wallet: no switch, no
///   Bitcoin settings, no sync, no chain-server requests.
/// - Debug builds can force it on for testing (mutinynet).
enum OnchainRailActivation {
    struct Input: Equatable, Sendable {
        /// A wallet exists and its runtime is ready (not onboarding).
        var isWalletReady: Bool
        /// URLs of mints advertising on-chain minting, preferred first (the
        /// active mint leads when it qualifies).
        var onchainMintURLs: [String]
        /// Each on-chain mint's network, once read from its deposit address
        /// (keyed by normalized mint URL). A mint without one doesn't activate.
        var mintNetworks: [String: OnchainNetwork] = [:]
        /// Settings → Bitcoin → Advanced → Network.
        var networkOverride: OnchainNetwork?
        /// Networks whose on-chain wallet holds balance or history.
        var retainedNetworks: Set<OnchainNetwork>
        /// Debug builds only: forced availability on this network.
        var debugForcedNetwork: OnchainNetwork?
        /// Networks whose on-chain wallet held a balance when last open.
        var fundedNetworks: Set<OnchainNetwork> = []
    }

    enum Reason: Equatable, Sendable {
        case mint
        case retainedFunds
        case debugForced
    }

    struct Decision: Equatable, Sendable {
        let network: OnchainNetwork
        let reason: Reason
    }

    /// nil when the rail is unavailable.
    static func resolve(_ input: Input) -> Decision? {
        guard input.isWalletReady else { return nil }
        if let forced = input.debugForcedNetwork {
            return Decision(network: forced, reason: .debugForced)
        }
        let funded = input.fundedNetworks
        // An explicit choice in Settings → Savings → Advanced always wins
        // when an on-chain mint is present (matching Android).
        if !input.onchainMintURLs.isEmpty, let override = input.networkOverride {
            return Decision(network: override, reason: .mint)
        }
        let detected = input.onchainMintURLs.lazy
            .compactMap { input.mintNetworks[MintURLIdentity.normalized($0)] }
            .first
        if let network = detected {
            // A mint on another network never hides money: while the mint's
            // network holds nothing and another one does, the rail stays on
            // the funded one.
            if !funded.isEmpty, !funded.contains(network) {
                return Decision(network: preferred(funded), reason: .retainedFunds)
            }
            return Decision(network: network, reason: .mint)
        }
        guard !input.retainedNetworks.isEmpty || !funded.isEmpty else { return nil }
        if let override = input.networkOverride,
           funded.contains(override) || (funded.isEmpty && input.retainedNetworks.contains(override)) {
            return Decision(network: override, reason: .retainedFunds)
        }
        // Money before history; then a stable preference, real money first.
        let network = preferred(funded.isEmpty ? input.retainedNetworks : funded)
        return Decision(network: network, reason: .retainedFunds)
    }

    private static func preferred(_ networks: Set<OnchainNetwork>) -> OnchainNetwork {
        OnchainNetwork.allCases.first { networks.contains($0) }!
    }

    /// Mints advertising on-chain minting or melting, with the active mint first.
    static func onchainMintURLs(mints: [MintInfo], activeMintURL: String?) -> [String] {
        let qualifying = mints
            .filter { $0.supportedMintMethods.contains(.onchain) || $0.supportedMeltMethods.contains(.onchain) }
            .map(\.url)
        guard let activeMintURL, qualifying.contains(activeMintURL) else { return qualifying }
        return [activeMintURL] + qualifying.filter { $0 != activeMintURL }
    }
}
