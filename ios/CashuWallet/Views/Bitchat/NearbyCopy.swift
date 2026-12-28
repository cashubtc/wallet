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
    static let close = "Close"
    static let empty = "Ask them to open a Cashu Request."

    // Discover header: the name other phones see.
    static let youAppearAs = "You appear as"
    static let edit = "Edit"
    static func youAppearAsAccessibility(_ name: String) -> String { "You appear as \(name). Edit name" }

    /// The single phone's primary action.
    static func payName(_ name: String) -> String { "Pay \(name)" }
    static let newReceiver = "New"

    /// The radar's one VoiceOver description; the list under it carries each receiver.
    static func radarSummary(count: Int) -> String {
        switch count {
        case 0: return "Looking for people nearby"
        case 1: return "1 person nearby"
        default: return "\(count) people nearby"
        }
    }

    // Setup faces.
    /// What Nearby does, before it has ever asked: the button asks.
    static let permissionTitle = "Pay people nearby"
    static let permissionBody = "Use Bluetooth to find people next to you who are asking to be paid."
    static let permissionAction = "Allow Bluetooth"
    /// Once permission was refused, iOS won't ask again: say so plainly.
    static let permissionDeniedTitle = "Bluetooth is off for Cashu"
    static let permissionDeniedBody = "Turn on Bluetooth for Cashu in Settings to find people nearby."
    static let openSettings = "Open Settings"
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

    // The emoji check (both phones).
    static let checkTitle = "Check the emojis"
    static func checkPayerBody(_ name: String) -> String { "\(name) should show the same four." }
    static func checkReceiverBody(_ senderName: String?) -> String {
        let trimmed = senderName?.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = (trimmed?.isEmpty == false) ? trimmed! : "Someone"
        return "\(name) wants to pay you. They should see the same four."
    }
    static let theyMatch = "They match"
    static let theyDontMatch = "They don't match"
    static let matched = "Matched"
    /// What VoiceOver hears for the four emojis: their labels, in code order.
    static func emojiSequence(_ labels: [String]) -> String { labels.joined(separator: ", ") }

    // Review.
    static func pay(_ amount: String) -> String { "Pay \(amount)" }
    static let continueLabel = "Continue"
    static let changeAmount = "Change Amount"
    static let memo = "Memo"
    static let cantPay = "Can't pay this request"
    static let unsupportedUnit = "This wallet can only pay sat-denominated Cashu Requests."
    static let noAcceptedMint = "No accepted mint"
    static let noAcceptedMintDetail = "They only accept mints you haven't added."
    static let notEnoughBalance = "Insufficient balance"
    static func mintHolds(_ balance: String) -> String { "This mint holds \(balance)." }

    static func recipient(name: String, trustWord: String?) -> String {
        if let trustWord, !trustWord.isEmpty {
            return "Recipient \(name), \(trustWord)"
        }
        return "Recipient \(name)"
    }

    // Sender status.
    static let processing = "Processing…"
    static let paymentSent = "Payment sent"
    static let notConfirmed = "Not confirmed yet."
    static let couldNotConnect = "Couldn't Connect"
    static let paymentFailed = "Payment Failed"
    static let paymentFailedFallback = "The payment could not be sent."
    static let alreadyClaimed = "Already claimed"
    static let alreadyClaimedDetail = "This payment was already claimed at the mint. Check History before paying again."
    static let reclaimUnconfirmedDetail = "This payment couldn't be reclaimed yet. Check History before trying again."
    static let stopped = "Stopped"
    static let stoppedLocally = "Nothing was sent."
    static let stoppedByReceiver = "They said the emojis didn't match. Nothing was sent."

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
    /// The discover face's amount when the request takes any amount.
    static let anyAmount = "Any amount"
    static let mint = "Mint"
    static let amount = "Amount"

    // Receiver card on Cashu Request.
    /// The Nearby row's VoiceOver label; who connected follows as its value.
    static let editName = "Edit name"
    static let editNameHint = "Edits the name people nearby see"
    static func connected(senderName: String?) -> String {
        let trimmed = senderName?.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = (trimmed?.isEmpty == false) ? trimmed! : "Sender"
        return "\(name) connected"
    }
    static let allowBluetooth = "Allow Bluetooth for Nearby"
    static let turnOnBluetooth = "Turn on Bluetooth for Nearby"
    /// The status line under the QR while payers can see this phone.
    static let visibleNearby = "Visible nearby"
    /// The radar's line while payers can see this phone, before your name.
    static let visibleNearbyAsPrefix = "Visible nearby as"
    static func visibleNearbyAs(_ name: String) -> String { "\(visibleNearbyAsPrefix) \(name)" }
    /// The radar's line while Bluetooth needs permission or is off, before
    /// what tapping it does.
    static let nearbyOff = "Nearby is off."
    static let nearbyOffAccessibility = "Nearby is off"
    /// The radar's action once Bluetooth has been refused.
    static let openSettingsShort = "Open Settings"
    /// The name payers see: its sheet's title, and what Voice Control can call it.
    static let nearbyName = "Nearby name"
    /// What Voice Control can call the radar while Bluetooth needs setting up.
    static let nearbyRowLabel = "Nearby"
    static let allowBluetoothShort = "Allow Bluetooth"
    static let turnOnBluetoothShort = "Turn on Bluetooth"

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
    static let key = "Key"
    static let theirName = "Their name"
    static let forgetReceiver = "Forget Receiver"
}
