import Foundation

/// Pure policy: is the on-chain rail available, and on which network?
///
/// - Available with no setup screen as soon as any added mint advertises the
///   NUT-04 `onchain` method; the network comes from that mint (or the user's
///   override in Settings → Bitcoin → Advanced).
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
        if let mintURL = input.onchainMintURLs.first {
            let network = input.networkOverride ?? OnchainNetwork.forMintURL(mintURL)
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

    /// Mints advertising on-chain minting, with the active mint first.
    static func onchainMintURLs(mints: [MintInfo], activeMintURL: String?) -> [String] {
        let qualifying = mints.filter { $0.supportedMintMethods.contains(.onchain) }.map(\.url)
        guard let activeMintURL, qualifying.contains(activeMintURL) else { return qualifying }
        return [activeMintURL] + qualifying.filter { $0 != activeMintURL }
    }
}
