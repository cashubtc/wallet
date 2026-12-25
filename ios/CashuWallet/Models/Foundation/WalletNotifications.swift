import Foundation

extension Notification.Name {
    static let cashuTokenReceived = Notification.Name("cashuTokenReceived")
    static let cashuTransactionsUpdated = Notification.Name("cashuTransactionsUpdated")
}

/// The surface that confirms a payment that has arrived. Receive flows show
/// their own success face, with its haptic. Anything else has none, so Home
/// owns the haptic.
enum ReceiveConfirmationOwner {
    case inFlow
    case home
}
