import Foundation

/// Every word the Nearby feature shows or speaks, in one place (the contract
/// lives in `docs/product/copy-guidance.md`, "Nearby"). The user-facing name is
/// "Nearby"; Bitchat is the mesh underneath and is never named on screen.
enum NearbyCopy {
    // Send's method row.
    static let methodTitle = "Nearby"
    static let methodSubtitle = "Pay a phone close by"
    static let methodAccessibility = "Nearby. Pay a phone close by"
    static let methodUnavailable = "Unavailable"

    // The Nearby sheet.
    static let sheetTitle = "Nearby"
    static let back = "Back"
    static let empty = "Ask them to open a Cashu Request."

    /// The radar's one VoiceOver description; the list under it carries each receiver.
    static func radarSummary(count: Int) -> String {
        switch count {
        case 0: return "Looking for people nearby"
        case 1: return "1 person nearby"
        default: return "\(count) people nearby"
        }
    }

    // Setup faces.
    static let permissionTitle = "Allow Bluetooth"
    static let permissionBody = "Find people nearby who are asking to be paid."
    static let permissionAction = "Allow Bluetooth"
    static let openAppSettings = "Open App Settings"
    static let bluetoothOffTitle = "Bluetooth is off"
    static let bluetoothOffBody = "Turn it on to find people nearby."
    static let bluetoothOffAction = "Open Settings"
    static let checkAgain = "Check Again"
    static let unavailableTitle = "Nearby isn't available"
    static let unavailableBody = "This phone can't use Bluetooth LE."
    static let walletStarting = "Your wallet is still starting. Try again in a moment."

    // Receiver rows and the trust they carry.
    static let payAction = "Pay"
    static let cancelAction = "Cancel"
    static let connecting = "Connecting"
    static let remembered = "Remembered"
    static let caution = "Caution"

    static func notTheSaved(_ savedName: String) -> String {
        "Not the \(savedName) you saved"
    }

    // Review.
    static let safetyCode = "Safety code"
    static func remember(_ name: String) -> String { "Remember \(name)" }
    static func impersonation(_ savedName: String) -> String {
        "Not the \(savedName) you saved. Pay only if the codes match."
    }
    static func pay(_ amount: String) -> String { "Pay \(amount)" }
    static let continueLabel = "Continue"
    static let changeAmount = "Change Amount"
    static let memo = "Memo"
    static let cantPay = "Can't pay this request"
    static let unsupportedUnit = "This wallet can only pay sat-denominated Cashu Requests."
    static let noAcceptedMint = "No accepted mint"
    static let noAcceptedMintDetail = "They only accept mints you haven't added."
    static let notEnoughBalance = "Not enough balance."
    static func mintHolds(_ balance: String) -> String { "This mint holds \(balance)." }

    static func recipient(name: String, trustWord: String?) -> String {
        if let trustWord, !trustWord.isEmpty {
            return "Recipient \(name), \(trustWord)"
        }
        return "Recipient \(name)"
    }

    /// A safety code read digit by digit ("2 4 3, 5 9 3").
    static func spokenCode(_ code: String) -> String {
        code.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(separator: " ")
            .map { group in group.map(String.init).joined(separator: " ") }
            .joined(separator: ", ")
    }

    // Sender status.
    static let processing = "Processing…"
    static let paymentSent = "Payment Sent!"
    static let notConfirmed = "Not confirmed yet."
    static let couldNotConnect = "Couldn't Connect"
    static let paymentFailed = "Payment Failed"
    static let paymentFailedFallback = "The payment could not be sent."

    /// The receiver's rejection, in this device's words. Peers send only a code
    /// (`PaymentReceiptReason`); their text never reaches this screen.
    static func rejection(_ reason: PaymentReceiptReason) -> String {
        switch reason {
        case .requestInactive: return "They're no longer asking for this payment."
        case .receiverBusy: return "They're receiving another payment. Try again in a moment."
        case .invalidToken: return "Their wallet couldn't read the payment."
        case .termsNotMet: return "The payment didn't match their request."
        case .notClaimed: return "Their wallet couldn't claim the payment."
        case .unspecified: return "They couldn't accept the payment."
        }
    }

    static let tryAgain = "Try Again"
    static let done = "Done"
    static let to = "To"
    static let mint = "Mint"
    static let amount = "Amount"

    // Receiver pill on Cashu Request.
    static func visibleAs(_ name: String) -> String { "Visible nearby as \(name). Edit name" }
    static func connected(senderName: String?) -> String { "\(senderName ?? "Sender") connected" }
    static let allowBluetooth = "Allow Bluetooth for Nearby"
    static let turnOnBluetooth = "Turn on Bluetooth for Nearby"

    // Receiver overlay.
    static let receiving = "Receiving ecash"
    static let checking = "Checking payment"
    static let securing = "Securing ecash"
    static let moving = "Moving to your default mint"
    static let received = "Payment Received!"
    static let receiveFailedFallback = "The payment could not be received."

    // Names.
    static let yourName = "Your name"
    static let name = "Name"
    static let save = "Save"

    // Settings › Nearby payments.
    static let settingsTitle = "Nearby payments"
    static let rememberedReceivers = "Remembered receivers"
    static let rememberedEmpty = "People you remember when paying appear here."
    static let details = "Details"
    static let yourSafetyCode = "Your safety code"
    static let key = "Key"
    static let theirName = "Their name"
    static let forgetReceiver = "Forget Receiver"
}
