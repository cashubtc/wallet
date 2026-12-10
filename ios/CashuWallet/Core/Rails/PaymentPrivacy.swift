import Foundation

/// The one payment choice the user ever sees: whether a payment stays private
/// (ecash through a mint) or goes the standard way (on-chain from this wallet,
/// visible on the blockchain). See docs/product/onchain-wallet.md §1.
enum PaymentPrivacy: String, Codable, Hashable, Sendable, CaseIterable {
    /// Paid or received through a mint as ecash.
    case `private`
    /// Paid or received on-chain from this wallet; visible on the blockchain.
    case standard

    /// The switch's position: Private on is `.private`.
    var isPrivate: Bool { self == .private }

    init(isPrivate: Bool) {
        self = isPrivate ? .private : .standard
    }
}

/// Which privacies a payment can take. Drives whether the Private switch is
/// shown: only `.choosable` shows it ("no dead control").
enum PrivacyChoice: Equatable, Sendable {
    /// No rail can handle this payment.
    case unavailable
    /// Exactly one rail applies; the switch is hidden.
    case fixed(PaymentPrivacy)
    /// Both rails apply; the switch is shown and starts at the remembered default.
    case choosable

    var showsSwitch: Bool { self == .choosable }

    /// The privacy a payment runs with, given the remembered default.
    func resolved(default remembered: PaymentPrivacy) -> PaymentPrivacy? {
        switch self {
        case .unavailable: return nil
        case .fixed(let privacy): return privacy
        case .choosable: return remembered
        }
    }
}
