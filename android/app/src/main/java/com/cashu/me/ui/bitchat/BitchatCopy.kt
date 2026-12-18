package com.cashu.me.ui.bitchat

import com.cashu.me.bitchat.protocol.PaymentReceiptReason

/**
 * Every word the Nearby feature shows or speaks, in one place (the contract
 * lives in docs/product/copy-guidance.md, "Nearby"). The user-facing name is
 * "Nearby"; Bitchat is the mesh underneath and is never named on screen.
 *
 * Each line has to say something the layout cannot. The receiver's name,
 * amount and trust already sit on their row, so nothing here repeats them.
 */
internal object BitchatCopy {
    // Send's method row.
    const val MethodTitle = "Nearby"
    const val MethodSubtitle = "Pay a phone close by"
    const val MethodAccessibility = "Nearby. Pay a phone close by"
    const val MethodUnavailable = "Unavailable"

    // The Nearby sheet.
    const val SheetTitle = "Nearby"
    const val Back = "Back"
    const val Empty = "Ask them to open a Cashu Request."

    /** The radar's one description; the list under it carries each receiver. */
    fun radarSummary(count: Int): String = when (count) {
        0 -> "Looking for people nearby"
        1 -> "1 person nearby"
        else -> "$count people nearby"
    }

    // Setup faces.
    const val PermissionTitle = "Allow Bluetooth"
    const val PermissionBody = "Find people nearby who are asking to be paid."
    const val PermissionAction = "Allow Bluetooth"
    const val OpenAppSettings = "Open App Settings"
    const val BluetoothOffTitle = "Bluetooth is off"
    const val BluetoothOffBody = "Turn it on to find people nearby."
    const val BluetoothOffAction = "Open Bluetooth Settings"
    const val CheckAgain = "Check Again"
    // Android 11 and older can only scan with Location on.
    const val LocationOffTitle = "Location is off"
    const val LocationOffBody = "This phone needs it on to find people nearby."
    const val LocationOffAction = "Open Location Settings"
    const val UnavailableTitle = "Nearby isn't available"
    const val UnavailableBody = "This phone can't use Bluetooth LE."
    /** The wallet's key isn't loaded yet, so Nearby can't start; not a hardware problem. */
    const val WalletStarting = "Your wallet is still starting. Try again in a moment."

    // Receiver rows and the trust they carry.
    const val PayAction = "Pay"
    const val CancelAction = "Cancel"
    const val Connecting = "Connecting"
    const val Remembered = "Remembered"
    const val Caution = "Caution"

    /** Under the name of a phone that uses a saved receiver's name with another key. */
    fun notTheSaved(savedName: String): String = "Not the $savedName you saved"

    // Review.
    const val SafetyCode = "Safety code"
    fun remember(name: String): String = "Remember $name"
    fun impersonation(savedName: String): String = "Not the $savedName you saved. Pay only if the codes match."
    fun pay(amount: String): String = "Pay $amount"
    const val ChangeAmount = "Change Amount"
    const val Memo = "Memo"
    const val CantPay = "Can't pay this request"
    const val NoAcceptedMint = "No accepted mint"
    const val NoAcceptedMintDetail = "They only accept mints you haven't added."
    const val NotEnoughBalance = "Not enough balance."
    fun mintHolds(balance: String): String = "This mint holds $balance."

    /** One TalkBack stop for the To row. */
    fun recipient(name: String, trustWord: String?): String =
        listOfNotNull("Recipient $name", trustWord).joinToString(", ")

    /** A safety code read digit by digit ("2 4 3, 5 9 3"). */
    fun spokenCode(code: String): String =
        code.trim().split(' ').joinToString(", ") { group -> group.toList().joinToString(" ") }

    // Sender status.
    const val Processing = "Processing…"
    const val PaymentSent = "Payment sent"
    const val NotConfirmed = "Not confirmed yet."
    const val CouldNotConnect = "Couldn't connect"
    const val PaymentFailed = "Payment failed"
    const val PaymentFailedFallback = "The payment could not be sent."

    /**
     * The receiver's rejection, in this device's words. Peers send only a code
     * (see PaymentReceiptReason); their text never reaches this screen.
     */
    fun rejection(reason: PaymentReceiptReason): String = when (reason) {
        PaymentReceiptReason.REQUEST_INACTIVE -> "They're no longer asking for this payment."
        PaymentReceiptReason.RECEIVER_BUSY -> "They're receiving another payment. Try again in a moment."
        PaymentReceiptReason.INVALID_TOKEN -> "Their wallet couldn't read the payment."
        PaymentReceiptReason.TERMS_NOT_MET -> "The payment didn't match their request."
        PaymentReceiptReason.NOT_CLAIMED -> "Their wallet couldn't claim the payment."
        PaymentReceiptReason.UNSPECIFIED -> "They couldn't accept the payment."
    }
    const val TryAgain = "Try Again"
    const val Done = "Done"
    const val To = "To"
    const val Mint = "Mint"
    const val Amount = "Amount"

    // The receiver's pill on a Cashu Request.
    fun visibleAs(name: String): String = "Visible nearby as $name. Edit name"
    fun connected(senderName: String?): String = "${senderName ?: "Sender"} connected"
    const val AllowBluetooth = "Allow Bluetooth for Nearby"
    const val TurnOnBluetooth = "Turn on Bluetooth for Nearby"

    // The receiver's overlay (titles shared with the NFC overlay).
    const val Receiving = "Receiving ecash"
    const val Checking = "Checking payment"
    const val Securing = "Securing ecash"
    const val Moving = "Moving to your default mint"
    const val Received = "Payment Received!"
    const val ReceiveFailedFallback = "The payment could not be received."

    // Names.
    const val YourName = "Your name"
    const val Name = "Name"
    const val Save = "Save"
    const val Close = "Close"

    // Settings › Nearby payments.
    const val SettingsTitle = "Nearby payments"
    const val RememberedReceivers = "Remembered receivers"
    const val RememberedEmpty = "People you remember when paying appear here."
    const val Details = "Details"
    const val YourSafetyCode = "Your safety code"
    const val Key = "Key"
    const val TheirName = "Their name"
    const val ForgetReceiver = "Forget Receiver"
    const val OpenReceiver = "Edit receiver"
}
