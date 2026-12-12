import Foundation

/// Which kind of source a payment uses: `.private` is Spending (ecash through
/// a mint), `.standard` is Savings (on-chain from this wallet, public on the
/// Bitcoin network). Users only ever see "Spending" and "Savings"; see
/// docs/product/onchain-wallet.md §1.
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

/// Which sources a payment can take. Drives whether the route row offers a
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
