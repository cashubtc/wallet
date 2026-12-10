import Foundation

/// Picks the rail for a payment and says which privacies are possible.
/// Pure: it only asks the registered rails what they can do.
@MainActor
struct PaymentRouter {
    let rails: [any PaymentRail]

    /// Rails that can pay this destination now.
    func capableRails(for destination: PaymentDestination) -> [any PaymentRail] {
        rails.filter { $0.isAvailable && $0.canPay(destination) }
    }

    /// Which privacies this payment can take. Only sat payments to a Bitcoin
    /// address can ever choose; everything else has at most one rail.
    func privacyChoice(for destination: PaymentDestination) -> PrivacyChoice {
        Self.choice(from: Set(capableRails(for: destination).map(\.privacy)))
    }

    /// The rail that runs the payment with `privacy`, falling back to the only
    /// capable rail when the payment can't choose.
    func rail(for destination: PaymentDestination, privacy: PaymentPrivacy) -> (any PaymentRail)? {
        let capable = capableRails(for: destination)
        return capable.first { $0.privacy == privacy } ?? (capable.count == 1 ? capable.first : nil)
    }

    /// Which privacies a receive can take.
    func receivePrivacyChoice(for kind: ReceiveKind) -> PrivacyChoice {
        Self.choice(from: Set(rails.filter { $0.isAvailable && $0.canReceive(kind) }.map(\.privacy)))
    }

    nonisolated static func choice(from privacies: Set<PaymentPrivacy>) -> PrivacyChoice {
        switch privacies.count {
        case 0: return .unavailable
        case 1: return .fixed(privacies.first!)
        default: return .choosable
        }
    }
}
