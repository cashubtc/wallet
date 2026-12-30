import Foundation

/// Pure policy: is the Savings (on-chain) rail available, and on which network?
///
/// - On by default, even without an on-chain mint: until the user turns the
///   Savings switch off, Savings opens on `defaultNetwork` (Bitcoin mainnet in
///   release), or on the detected network of a held mint advertising
///   NUT-04/05 `onchain`.
/// - Turned off in Settings → Savings, it stays off, except that funds are
///   never hidden: while any network holds a balance (`fundedNetworks`),
///   Savings stays available.
/// - Deterministic UI tests start with `savingsOnByDefault == false`, so an
///   untouched switch behaves as before (only a mint or funds turn it on).
/// - Developers in DEBUG builds can configure `defaultNetwork` (e.g. Signet /
///   mutinynet) via launch/environment config or the DEBUG-only Network picker,
///   or force availability via `-onchainDebugForceNetwork`.
enum OnchainRailActivation {
    struct Input: Equatable, Sendable {
        /// A wallet exists and its runtime is ready (not onboarding).
        var isWalletReady: Bool
        /// User preference from the Settings → Savings switch.
        /// `nil` = never touched (follows `savingsOnByDefault`);
        /// `true` = explicitly on; `false` = explicitly off (ignored while funded).
        var savingsEnabled: Bool? = nil
        /// What an untouched switch means. Always true in the app; deterministic
        /// UI tests set it false so they never reach a real chain server.
        var savingsOnByDefault: Bool = true
        /// URLs of mints advertising on-chain minting or melting, preferred first.
        var onchainMintURLs: [String]
        /// Each on-chain mint's network, once read from its deposit address
        /// (keyed by normalized mint URL). A mint without one doesn't activate.
        var mintNetworks: [String: OnchainNetwork] = [:]
        /// DEBUG builds only: explicit developer network override. Always nil in release.
        var networkOverride: OnchainNetwork?
        /// Default network when enabled without an on-chain mint (Bitcoin mainnet in release).
        var defaultNetwork: OnchainNetwork = .bitcoin
        /// Networks whose on-chain wallet holds balance or history.
        var retainedNetworks: Set<OnchainNetwork>
        /// DEBUG builds only: forced availability from `-onchainDebugForceNetwork`.
        var debugForcedNetwork: OnchainNetwork?
        /// Networks whose on-chain wallet held a balance when last open.
        var fundedNetworks: Set<OnchainNetwork> = []
    }

    enum Reason: Equatable, Sendable {
        case mint
        case userEnabled
        /// The switch was never touched and Savings is on by default.
        case defaultOn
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
        // User explicitly turned Savings off: stay off unless funds exist.
        if input.savingsEnabled == false {
            guard !funded.isEmpty else { return nil }
            if let override = input.networkOverride {
                return Decision(network: override, reason: .retainedFunds)
            }
            return Decision(network: preferred(funded), reason: .retainedFunds)
        }
        let switchedOn: Reason? = switch input.savingsEnabled {
        case true?: .userEnabled
        case nil where input.savingsOnByDefault: .defaultOn
        default: nil
        }
        let hasActiveSource = switchedOn != nil
            || !input.onchainMintURLs.isEmpty
            || !funded.isEmpty
            || !input.retainedNetworks.isEmpty
        // DEBUG-only explicit network override wins whenever Savings is active.
        if hasActiveSource, let override = input.networkOverride {
            let reason: Reason = !input.onchainMintURLs.isEmpty
                ? .mint
                : (switchedOn ?? .retainedFunds)
            return Decision(network: override, reason: reason)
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
        if !funded.isEmpty {
            return Decision(network: preferred(funded), reason: .retainedFunds)
        }
        if !input.retainedNetworks.isEmpty {
            return Decision(network: preferred(input.retainedNetworks), reason: .retainedFunds)
        }
        if let switchedOn {
            return Decision(network: input.defaultNetwork, reason: switchedOn)
        }
        return nil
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
