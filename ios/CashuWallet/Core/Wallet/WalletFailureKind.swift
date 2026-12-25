import Foundation
import Cdk

/// What went wrong, for code that has to act on a failure or word it. Android's
/// `WalletFailureKind` has the same cases.
enum WalletFailureKind {
    // Recipient address
    case invalidLightningAddress
    /// The address has no LNURL endpoint, so it may be a BIP-353 name.
    case lightningAddressNotFound
    case lightningAddressServiceFailed
    case bip353AddressUnresolved

    // Quote and payment
    case quoteBeingIssued
    case quoteAlreadyIssued
    case invoiceAlreadyPaid
    case quoteUnpaid
    case onchainPaymentNotCredited
    case paymentPending
    case quoteExpired
    case paymentFailed
    case feeTooHigh
    case quoteAmountMismatch
    case transactionUnbalanced
    case insufficientBalance
    case onchainFeeOptionsMissing
    case invalidPaymentRequest
    case quoteNotFound

    // Token and keyset
    /// The mint already signed these outputs: the wallet's keyset counter is
    /// behind (NUT-13).
    case outputsAlreadySigned
    case tokenSpent
    case tokenUnverified
    case keysetUnknown
    case keysetInactive
    case amountKeyMissing

    // What the mint accepts
    case unitUnsupported
    case paymentMethodUnsupported
    case amountlessInvoiceUnsupported
    case invoiceAmountMissing
    case amountOutOfLimits
    case mintingDisabled
    case meltingDisabled
    case clearAuthRequired
    case clearAuthFailed
    case blindAuthRequired
    case blindAuthFailed

    // Connection and storage
    case timedOut
    case mintUnreachable
    case mintBackupNotFound
    case secureStorageUnavailable
    case databaseUnavailable
    /// The file is damaged and may be moved aside. Only
    /// `WalletFailureClassifier.databaseOpenKind(of:)` reports it.
    case databaseCorrupt
}

extension Error {
    /// The failure to act on, or nil when the wallet does not recognise it.
    var walletFailureKind: WalletFailureKind? {
        WalletFailureClassifier.kind(of: self)
    }
}

/// The one place that reads error codes and texts.
///
/// CDK reports most failures as a sentence: its code is 50000 for everything it
/// has no number for, and several numbers stand for more than one failure
/// (11005 is an empty balance as well as an unbalanced transaction). So the
/// texts decide, and a code counts only when it means exactly one failure.
enum WalletFailureClassifier {
    /// The failure to act on. Stricter than the message lookup where acting on a
    /// wrong answer costs money.
    static func kind(of error: Error) -> WalletFailureKind? {
        let message: String
        var code: UInt32?
        switch error {
        case WalletError.insufficientBalance, MintTransferError.insufficientBalance:
            return .insufficientBalance
        case is KeychainError:
            return .secureStorageUnavailable
        // Their type says what happened. What they carry, such as a mint's
        // address, is no evidence.
        case is MintTransferError, is MeltPaymentRecoveryError, is PendingSendRecovery,
             is CashuRequestDeliveryReturned, is WalletCheckpointError,
             FfiError.PaymentRequestDeliveryFailed:
            return nil
        case FfiError.Cdk(let reportedCode, let errorMessage):
            message = errorMessage
            code = reportedCode
        case FfiError.Internal(let errorMessage), WalletError.networkError(let errorMessage):
            message = errorMessage
        default:
            message = String(describing: error)
        }

        if let kind = addressKind(ofMessage: message) { return kind }
        if reportsIssuedQuote(error, code: code) { return .quoteAlreadyIssued }

        let description = String(describing: error).lowercased()
        // Mints word this differently: "Duplicate outputs" (Nutshell), "Blinded
        // Message is already signed" (macadamia and others).
        if description.contains("duplicate outputs") || description.contains("already signed") {
            return .outputsAlreadySigned
        }
        if description.contains("no backup event found") { return .mintBackupNotFound }

        let kind = kind(ofMessage: message, code: code)
        return kind == .quoteAlreadyIssued ? nil : kind
    }

    /// Whether the wallet database that would not open is damaged. Moving the
    /// live database aside is safe only for definitive corruption signals. Busy,
    /// I/O, permission, and generic open failures must preserve it for retry.
    static func databaseOpenKind(of error: Error) -> WalletFailureKind? {
        let description = String(describing: error).lowercased()
        return corruptionIndicators.contains(where: description.contains) ? .databaseCorrupt : nil
    }

    private static let corruptionIndicators = [
        "sqlite_corrupt",
        "sqlite_notadb",
        "database disk image is malformed",
        "malformed database schema",
        "database disk image is corrupt",
        "file is not a database",
        "database corruption",
        "database is corrupt",
        "database is corrupted",
        "corrupt database",
    ]

    /// A quote marked as minted is never claimed again, so a text that denies it
    /// or says it is still under way does not count, whatever else it says.
    private static func reportsIssuedQuote(_ error: Error, code: UInt32?) -> Bool {
        let text = "\(error.localizedDescription) \(String(describing: error))".lowercased()

        if text.contains("already being minted")
            || text.contains("not issued")
            || text.contains("not yet")
            || text.contains("unissued") {
            return false
        }

        return code.flatMap(kind(ofCode:)) == .quoteAlreadyIssued
            || text.contains("already issued")
            || text.contains("already minted")
            || text.contains("quote is issued")
            || text.contains("state=issued")
    }

    /// The codes that stand for one failure only and have never been renumbered,
    /// in CDK or in the Cashu protocol. Check both before adding another.
    private static func kind(ofCode code: UInt32) -> WalletFailureKind? {
        switch code {
        case 11001: return .tokenSpent
        case 20002: return .quoteAlreadyIssued
        default: return nil
        }
    }

    /// The failure a reported text describes, for wording it. The first match
    /// wins, so the order matters.
    static func kind(ofMessage rawMessage: String, code: UInt32? = nil) -> WalletFailureKind? {
        let message = reportedText(in: rawMessage)
        return addressKind(ofMessage: message) ?? mintKind(ofMessage: message) ?? code.flatMap(kind(ofCode:))
    }

    /// CDK flattens address resolver errors into text. Only a 404 or 410 from the
    /// discovery stage says that an address has no endpoint. Callback and mint
    /// errors must never send the payment on to BIP-353.
    private static func addressKind(ofMessage message: String) -> WalletFailureKind? {
        let discovery = "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some("
        if [404, 410].contains(where: { message.hasPrefix("\(discovery)\($0)):") }) {
            return .lightningAddressNotFound
        }

        let normalized = message.lowercased()
        if normalized.hasPrefix("failed to parse lightning address:") {
            return .invalidLightningAddress
        }
        if normalized.hasPrefix("failed to request invoice from lightning address service:") {
            return .lightningAddressServiceFailed
        }
        if normalized.hasPrefix("failed to resolve bip353 address:")
            || normalized.hasPrefix("failed to parse bip353 address:")
            || normalized.hasPrefix("no bolt12 offer found in bip353")
            || normalized.hasPrefix("failed to parse bip321 payment instruction:") {
            return .bip353AddressUnresolved
        }
        return nil
    }

    private static func mintKind(ofMessage message: String) -> WalletFailureKind? {
        let normalized = message.lowercased()
        func has(_ needles: String...) -> Bool { needles.contains(where: normalized.contains) }

        if has("already being minted") { return .quoteBeingIssued }
        if has("already issued", "already minted", "quote is issued", "tokens already issued") { return .quoteAlreadyIssued }
        if has("already paid", "request already paid", "invoice already paid") { return .invoiceAlreadyPaid }
        if has("not paid", "unpaid quote", "quote is not paid") { return .quoteUnpaid }
        if has("not credited this on-chain quote yet") || (has("not credited") && has("on-chain")) {
            return .onchainPaymentNotCredited
        }
        if has("pending quote", "payment pending", "quote pending") { return .paymentPending }
        if has("expired quote", "quote expired", "invoice expired") { return .quoteExpired }
        if has("payment failed") { return .paymentFailed }
        if has("max fee exceeded", "fee exceeded", "fee is higher") { return .feeTooHigh }
        if has("incorrect quote amount", "quote amount mismatch", "mismatched quote amount") { return .quoteAmountMismatch }

        // Same zeroing defect as the amount-limit rule below: a decoded 11005 response
        // becomes `TransactionUnbalanced(0, 0, 0)`, which CDK renders as
        // "Inputs: `0`, Outputs: `0`, Expected Fee: `0`".
        if has("transaction unbalanced", "expected fee") { return .transactionUnbalanced }
        if has("insufficient", "not enough", "no spendable", "no available proofs", "balance too low") {
            return .insufficientBalance
        }
        if has("duplicate outputs", "already signed", "outputs already signed") { return .outputsAlreadySigned }
        if has("token already spent", "proof already used", "already redeemed", "proofs are spent") { return .tokenSpent }
        if has("token not verified", "invalid proof", "could not verify", "dleq") { return .tokenUnverified }
        if has("keyset not found", "unknown keyset", "keyset id not known") { return .keysetUnknown }
        if has("keyset inactive", "inactive keyset") { return .keysetInactive }
        if has("unsupported unit", "unit unsupported") { return .unitUnsupported }
        if has("unsupported payment method", "invalid payment method", "payment method not supported") {
            return .paymentMethodUnsupported
        }
        if has("no key for amount", "amount key", "no active keyset") { return .amountKeyMissing }

        // The mint refused NUT-05 amountless for this invoice. cdk-common renders the
        // decoded response as "Amount Less Invoice is not allowed"; its wallet-side
        // twin is "Amountless invoices are not supported for unit … and method …".
        if has("amount less invoice is not allowed", "amountless invoices are not supported") {
            return .amountlessInvoiceUnsupported
        }
        if has("invoice has no amount", "has no amount", "amountless invoice", "invoice amount undefined", "amount is required") {
            return .invoiceAmountMissing
        }

        // CDK's own wording for a NUT-04/05 limit rejection is "Amount must be between
        // `{min}` and `{max}` is `{amount}`". Wallet-side that message is worthless: when
        // the mint's 11006 response is decoded back into an Error, cdk-common rebuilds the
        // variant with three `Amount::default()`, so it always reads `0`/`0`/`0` and the
        // mint's real limits (carried in the response `detail`) are dropped. Match the
        // phrasing here so the raw zeros never reach the UI.
        if has("amount out", "outside of allowed", "amount is outside", "amount must be between") { return .amountOutOfLimits }

        // CDK words these "Minting is disabled" / "Melting is disabled".
        if has("minting disabled", "minting is disabled") { return .mintingDisabled }
        if has("melting disabled", "melting is disabled") { return .meltingDisabled }

        if has("clear auth required") { return .clearAuthRequired }
        if has("clear auth failed") { return .clearAuthFailed }
        if has("blind auth required") { return .blindAuthRequired }
        if has("blind auth failed") { return .blindAuthFailed }
        if has("no on-chain melt fee options") { return .onchainFeeOptionsMissing }
        if has("invalid payment request", "invalid invoice")
            || (has("bolt11") && has("parse"))
            || (has("bolt12") && has("parse")) {
            return .invalidPaymentRequest
        }
        if has("timeout", "timed out") { return .timedOut }
        if has(
            "network", "http", "connection", "connect", "dns", "resolve",
            "offline", "tls", "ssl", "certificate", "couldn't reach", "could not reach"
        ) {
            return .mintUnreachable
        }
        if has("not found") { return .quoteNotFound }
        if has("sqlite", "database", "corrupt", "malformed") { return .databaseUnavailable }
        return nil
    }

    /// The HTTP status a Lightning address service answered with, if it answered.
    static func lightningAddressServiceStatus(in rawMessage: String) -> String? {
        let message = reportedText(in: rawMessage)
        let pattern = #"^Failed to request invoice from Lightning address service: (?:Failed to fetch pay request data: )?Http transport error Some\((\d{3})\):"#
        guard let expression = try? NSRegularExpression(pattern: pattern, options: .caseInsensitive),
              let match = expression.firstMatch(in: message, range: NSRange(message.startIndex..., in: message)),
              let range = Range(match.range(at: 1), in: message) else { return nil }
        return String(message[range])
    }

    /// The sentence inside a printed binding error, or the text itself.
    static func reportedText(in rawMessage: String) -> String {
        let keys = ["errorMessage: \"", "error_message: \"", "message: \""]
        for key in keys {
            guard let keyRange = rawMessage.range(of: key) else { continue }
            let remainder = rawMessage[keyRange.upperBound...]
            if let end = remainder.firstIndex(of: "\"") {
                return String(remainder[..<end])
            }
        }

        return rawMessage
    }
}
