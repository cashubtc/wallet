import Foundation
import Cdk

// MARK: - User-facing message + severity

/// A resolved, user-facing wallet message paired with the severity tier the UI
/// should render it at. The text follows the contract **{what broke}. {what to
/// try next}** in the app's quiet, native voice.
struct WalletMessage {
    /// Whether re-attempting the identical action could plausibly succeed. `.terminal`
    /// marks a permanent outcome (already paid, already issued) where a retry is futile,
    /// so the UI can offer "Done" instead of "Try Again".
    enum Recoverability { case retryable, terminal }

    let text: String
    let severity: ErrorSeverity
    var recoverability: Recoverability = .retryable
    /// The payment left the wallet but the mint hasn't confirmed its outcome, so
    /// the funds are held rather than lost. The UI shows a waiting face, not a failure.
    var awaitsMintConfirmation = false
    /// The payment failed and the mint returned the funds, so the failure face
    /// offers Done beside Try Again: the money is safe, and leaving is as
    /// reasonable as retrying on a fresh quote.
    var fundsReturned = false

    /// The {what broke} sentence alone, for a slot that holds one line. The
    /// whole text when there is no second sentence.
    var headline: String {
        guard let end = text.range(of: ". ") else { return text }
        return String(text[..<end.lowerBound]) + "."
    }

    static func error(_ text: String) -> WalletMessage { .init(text: text, severity: .error) }
    static func caution(_ text: String) -> WalletMessage { .init(text: text, severity: .caution) }
    static func info(_ text: String) -> WalletMessage { .init(text: text, severity: .info) }

    /// Mark this message as a permanent outcome that a retry cannot change.
    func terminal() -> WalletMessage {
        var message = self
        message.recoverability = .terminal
        return message
    }

    /// Mark this message as a payment the mint still has to confirm.
    func awaitingMintConfirmation() -> WalletMessage {
        var message = self
        message.awaitsMintConfirmation = true
        return message
    }

    /// Mark this message as a failed payment whose funds are back in the wallet.
    func returnedFunds() -> WalletMessage {
        var message = self
        message.fundsReturned = true
        return message
    }
}

/// Receive preview failures must not turn an unknown fee into a free receive.
enum ReceiveFeeFailure: Equatable {
    case mintUnavailable
    case unavailable

    var title: String { self == .mintUnavailable ? "Mint unreachable" : "Fee unavailable" }
    var message: String {
        self == .mintUnavailable
            ? "This mint may be offline. Check your connection and try again later."
            : "Couldn't calculate the receive fee. Try again."
    }

    static func classify(_ error: Error) -> Self {
        if let urlError = error as? URLError,
           [.timedOut, .cannotFindHost, .cannotConnectToHost, .networkConnectionLost,
            .dnsLookupFailed, .notConnectedToInternet, .secureConnectionFailed,
            .serverCertificateUntrusted, .serverCertificateHasBadDate,
            .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid].contains(urlError.code) {
            return .mintUnavailable
        }
        let raw: String
        switch error {
        case let ffi as Cdk.FfiError:
            switch ffi {
            case .Cdk(_, let message), .Internal(let message): raw = message
            default: return .unavailable
            }
        case WalletError.networkError(let message): raw = message
        default: raw = String(describing: error)
        }
        let normalized = raw.lowercased()
        // A protocol/client rejection is not evidence that the mint is offline.
        if normalized.range(of: #"(?:http|status|response)[^\n]{0,40}\b4\d{2}\b"#, options: .regularExpression) != nil {
            return .unavailable
        }
        let serverFailure = normalized.range(of: #"(?:http|status|response)[^\n]{0,40}\b5\d{2}\b"#, options: .regularExpression) != nil
        let transportFailure = [
            "timeout", "timed out", "connection", "connect error", "cannot connect",
            "error sending request", "dns", "failed to lookup address", "failed to resolve",
            "network is unreachable", "network unreachable", "offline", "tls", "ssl",
            "certificate", "couldn't reach", "could not reach", "http transport error",
            "bad gateway", "service unavailable", "gateway timeout",
        ].contains { normalized.contains($0) }
        return serverFailure || transportFailure ? .mintUnavailable : .unavailable
    }
}

// MARK: - Error Types

enum WalletErrorMessage {
    /// Resolve an error to its user-facing message **and** severity.
    static func classified(for error: Error) -> WalletMessage {
        if let returned = error as? CashuRequestDeliveryReturned {
            return .error(returned.localizedDescription)
        }
        if let recovery = error as? PendingSendRecovery {
            return .caution(recovery.localizedDescription).terminal()
        }
        if let checkpointError = error as? WalletCheckpointError {
            return .error(checkpointError.localizedDescription)
        }
        if let meltRecoveryError = error as? MeltPaymentRecoveryError {
            switch meltRecoveryError {
            case .compensated:
                // One face on both apps: a failure (red, Payment Failed),
                // saying plainly that nothing was lost. Try Again fetches a
                // fresh quote; the old one is never sent again.
                return .error("The payment didn't go through, and your funds are back in your wallet.")
                    .returnedFunds()
            case .unresolved:
                return .caution("The mint hasn't confirmed this payment yet. Your funds are held until it's paid or refunded.")
                    .terminal()
                    .awaitingMintConfirmation()
            }
        }

        if let transferError = error as? MintTransferError {
            switch transferError {
            case .notEligible(.sameMint):
                return .caution("Choose two different mints.")
            case .notEligible(.sourceCannotSend):
                return .caution("This mint can't send over Lightning. Choose another mint.")
            case .notEligible(.destinationCannotReceive):
                return .caution("This mint can't receive over Lightning. Choose another mint.")
            case .insufficientBalance:
                return .error("Not enough balance.")
            case .nothingToTransfer:
                return .caution("Nothing left to transfer after fees.")
            case .quoteMismatch:
                return .error("The mint returned an unexpected quote. Try again or use another mint.")
            case .planExpired:
                return .caution("This quote expired. Review the transfer again.")
            case .planStale:
                return .caution("The transfer changed. Review it again.")
            case .paymentReturned:
                return .error("The transfer didn't go through. Your funds were not moved.")
            }
        }

        if error is KeychainError {
            return .error("Couldn't access the wallet's secure storage. Restart the app and try again.")
        }

        if let walletError = error as? WalletError {
            return classified(for: walletError)
        }

        if let ffiError = error as? Cdk.FfiError {
            return classified(for: ffiError)
        }

        if let mapped = classified(forRawMessage: String(describing: error)) {
            return mapped
        }

        if let localizedError = error as? LocalizedError,
           let description = localizedError.errorDescription,
           !description.isEmpty,
           !looksLikeRawCDKError(description) {
            return .error(description)
        }

        let localizedDescription = error.localizedDescription
        if !localizedDescription.isEmpty,
           !looksLikeRawCDKError(localizedDescription),
           !localizedDescription.contains("Swift.Error error 1") {
            return .error(localizedDescription)
        }

        return .error("The wallet couldn't finish that action. Try again in a moment.")
    }

    /// Text-only convenience that preserves the original string API.
    static func message(for error: Error) -> String {
        classified(for: error).text
    }

    private static func classified(for error: WalletError) -> WalletMessage {
        switch error {
        case .notInitialized:
            return .error("The wallet is still starting up. Try again in a moment.")
        case .mintAlreadyExists:
            return .error("This mint is already in your wallet.")
        case .invalidMnemonic:
            return .error("That seed phrase doesn't look right. Check the spelling and try again.")
        case .insufficientBalance:
            return .error("Not enough balance.")
        case .restoreNotFinished:
            return .error("Couldn't finish restore. Your recovered wallet is still available. Try again.")
        case .networkError(let message):
            if let mapped = classified(forRawMessage: message) {
                return mapped
            }

            let trimmedMessage = message.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedMessage.isEmpty,
               !looksLikeRawCDKError(trimmedMessage),
               !trimmedMessage.contains("Swift.Error error 1") {
                return .error(trimmedMessage)
            }

            return .error("The wallet could not complete that request. Try again in a moment.")
        }
    }

    private static func classified(for ffiError: Cdk.FfiError) -> WalletMessage {
        // CDK's FfiError already carries a spec-accurate `error_message` for both
        // `.Cdk` (Cashu protocol) and `.Internal` errors. We deliberately do NOT
        // maintain our own numeric code -> message table: it drifts from the CDK /
        // Cashu spec and produced wrong copy (see issue #40). Surface CDK's own
        // message, lightly normalised for friendlier phrasing where we recognise it.
        switch ffiError {
        case .Cdk(_, let errorMessage):
            return classified(forRawMessage: errorMessage)
                ?? cleanedCDKMessage(errorMessage)
        case .Internal(let errorMessage):
            return classified(forRawMessage: errorMessage)
                ?? cleanedCDKMessage(errorMessage)
        case .PaymentRequestDeliveryFailed:
            // The token was created but transport delivery failed; the send
            // stays pending and is reclaimed via revokeSend if unclaimed.
            return .caution("The delivery outcome is uncertain. Check the pending send before paying again.").terminal()
        }
    }

    private static func cleanedCDKMessage(_ rawMessage: String) -> WalletMessage {
        let message = WalletFailureClassifier.reportedText(in: rawMessage)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !message.isEmpty, !looksLikeRawCDKError(message) {
            return .error(message)
        }
        return .error("The mint rejected the request. Try again or choose another mint.")
    }

    private static func classified(forRawMessage rawMessage: String) -> WalletMessage? {
        guard let kind = WalletFailureClassifier.kind(ofMessage: rawMessage) else { return nil }
        return message(for: kind, rawMessage: rawMessage)
    }

    /// The copy for a failure. Nil when the reported text is shown instead.
    private static func message(for kind: WalletFailureKind, rawMessage: String) -> WalletMessage? {
        switch kind {
        case .invalidLightningAddress:
            return .error("That Lightning address does not look valid. Check it and try again.")
        case .lightningAddressNotFound, .lightningAddressServiceFailed:
            if let status = WalletFailureClassifier.lightningAddressServiceStatus(in: rawMessage) {
                return .error("The recipient’s Lightning address service is unavailable (HTTP \(status)). Try again later.")
            }
            return .error("Couldn't get an invoice from the recipient’s Lightning address service. Check the address or try again later.")
        case .bip353AddressUnresolved:
            return .error("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")

        case .quoteBeingIssued:
            return .error("This payment is already being claimed. Give it a moment and refresh.")
        case .quoteAlreadyIssued:
            return .error("Ecash has already been issued for this quote.").terminal()
        case .invoiceAlreadyPaid:
            return .error("This invoice has already been paid.").terminal()
        case .quoteUnpaid:
            return .error("The invoice has not been paid yet.")
        case .onchainPaymentNotCredited:
            return .error("The mint has not credited this on-chain payment yet. Try again shortly.")
        case .paymentPending:
            return .error("The payment is still pending. Try again shortly.")
        case .quoteExpired:
            return .error("This quote has expired. Create a new request.")
        case .paymentFailed:
            return .error("The payment failed. Try again or use another mint.")
        case .feeTooHigh:
            return .caution("The fee is higher than this wallet allows. Lower the amount or try another mint.")
        // The mint declined the amount for this quote (amount drift / MPP / amountless
        // mismatch). Switching mints is the reliable recovery.
        case .quoteAmountMismatch:
            return .error("The mint declined the payment amount. Try again or use another mint.")
        // Unbalanced almost always means the wallet and mint disagreed on the fee, and
        // re-quoting usually clears it.
        case .transactionUnbalanced:
            return .error("The wallet and mint disagreed on the fee. Try again or use another mint.")
        case .insufficientBalance:
            return .error("Not enough balance.")
        case .onchainFeeOptionsMissing:
            return .caution("This mint can't quote an on-chain payment right now. Try another mint.")
        case .invalidPaymentRequest:
            return .error("That payment request isn't valid. Check it and try again.")
        case .quoteNotFound:
            return .error("The mint could not find that quote. Create a new request and try again.")

        // TokenService auto-recovers on receive (restore + retry); this copy is the
        // fallback if that recovery is exhausted, and stays non-terminal so "Try Again"
        // (which re-runs the recovery) remains available.
        case .outputsAlreadySigned:
            return .error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")
        case .tokenSpent:
            return .error("This token was already redeemed.").terminal()
        case .tokenUnverified:
            return .error("This token could not be verified. Ask the sender for a new token.")
        case .keysetUnknown:
            return .error("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")
        case .keysetInactive:
            return .error("This mint no longer accepts this token's keyset.")
        case .amountKeyMissing:
            return .error("This mint can't issue ecash for that amount right now. Try another mint.")

        case .unitUnsupported:
            return .caution("This mint doesn't support that unit. Choose another mint.")
        case .paymentMethodUnsupported:
            return .caution("This mint doesn't support that payment method. Choose another mint.")
        case .amountlessInvoiceUnsupported:
            return .caution("This mint can't pay invoices without an amount. Choose another mint.")
        case .invoiceAmountMissing:
            return .caution("This invoice doesn't set an amount. Ask the sender for one with the amount set.")
        case .amountOutOfLimits:
            return .caution("This amount is outside the mint's limits. Try a different amount.")
        case .mintingDisabled:
            return .caution("This mint has paused deposits. Choose another mint.")
        case .meltingDisabled:
            return .caution("This mint has paused payments. Choose another mint.")
        case .clearAuthRequired:
            return .error("This mint requires authentication before this action.")
        case .clearAuthFailed:
            return .error("Mint authentication failed. Check your mint credentials.")
        case .blindAuthRequired:
            return .error("This mint requires blind authentication before this action.")
        case .blindAuthFailed:
            return .error("Blind authentication failed. Check the mint and try again.")

        case .timedOut:
            return .error("The mint took too long to respond. Check your connection and try again.")
        case .mintUnreachable:
            return .error("Couldn't reach the mint. Check your connection and try again.")
        case .databaseUnavailable:
            return .error("The wallet database could not be opened. Restart the app and try again.")

        // `kind(ofMessage:)` never answers these: `KeychainError` has its copy
        // above, and the other two only steer the wallet.
        case .secureStorageUnavailable, .databaseCorrupt, .mintBackupNotFound:
            return nil
        }
    }

    private static func looksLikeRawCDKError(_ message: String) -> Bool {
        let lowered = message.lowercased()
        return message.contains("FfiError")
            || message.contains("CashuDevKit")
            || message.contains("errorMessage:")
            || message.contains("CALL_ERROR")
            // Generic CDK "Unknown error response: `code: N, detail: …`" wrappers. Any
            // detail we recognize is already mapped above in classified(forRawMessage:);
            // anything left carries only a numeric code + internal detail, so route it to
            // the clean generic fallback instead of leaking `code: 0` / `code: 50000`.
            || lowered.contains("unknown error response")
            // Raw Rust panics (e.g. a failed stderr write inside the CDK FFI). These carry
            // no useful user-facing detail, so route them to the generic fallback instead
            // of showing the panic text verbatim.
            || lowered.contains("failed printing to std")
            || lowered.contains("os error")
            || lowered.contains("panicked at")
            || lowered.contains("rustpanic")
    }
}

/// A melt failed after CDK may have reserved proofs or contacted the mint.
/// Keeping this separate from transport errors prevents the UI from treating
/// an unknown payment outcome as a safe retry.
enum MeltPaymentRecoveryError: LocalizedError, WalletOperationOutcomeError {
    case compensated(operationID: String)
    case unresolved(quoteID: String, mintURL: String, operationID: String)

    var operationID: String {
        switch self {
        case .compensated(let operationID): operationID
        case .unresolved(_, _, let operationID): operationID
        }
    }

    var retryRequiresFreshQuote: Bool {
        if case .compensated = self { return true }
        return false
    }

    var unresolvedQuote: (id: String, mintURL: String)? {
        guard case .unresolved(let quoteID, let mintURL, _) = self else { return nil }
        return (quoteID, mintURL)
    }

    var walletOperationFailureOutcome: WalletOperationCoordinator.FailureOutcome {
        switch self {
        case .compensated: .definiteFailure
        case .unresolved: .ambiguousFailure
        }
    }

    var errorDescription: String? {
        WalletErrorMessage.message(for: self)
    }
}

extension Error {
    /// Text-only user-facing message (defaults the UI to the `.error` tier).
    var userFacingWalletMessage: String {
        WalletErrorMessage.message(for: self)
    }

    /// Why a mint stayed in the wallet. A removal still queued when the wallet
    /// was replaced is cancelled, which has no message of its own.
    var mintRemovalMessage: String {
        self is CancellationError
            ? "The mint could not be removed. Keep it connected and try again."
            : userFacingWalletMessage
    }

    /// User-facing message paired with the severity tier the UI should render.
    var walletMessage: WalletMessage {
        WalletErrorMessage.classified(for: self)
    }

    /// True when the error is an out-of-balance condition — lets a call site
    /// render the richer "you have X here · choose another mint" notice.
    var isInsufficientBalanceError: Bool {
        walletFailureKind == .insufficientBalance
    }

    var meltRetryRequiresFreshQuote: Bool {
        (self as? MeltPaymentRecoveryError)?.retryRequiresFreshQuote == true
    }
}

enum WalletCheckpointError: LocalizedError, Equatable {
    case busy

    var errorDescription: String? {
        "Wallet database is still busy. Try again in a moment."
    }
}

enum WalletError: LocalizedError {
    case notInitialized
    case mintAlreadyExists
    case invalidMnemonic
    case insufficientBalance
    case restoreNotFinished
    case networkError(String)

    var errorDescription: String? {
        switch self {
        case .notInitialized:
            return "The wallet is still starting up. Try again in a moment."
        case .mintAlreadyExists:
            return "This mint is already in your wallet."
        case .invalidMnemonic:
            return "That seed phrase doesn't look right. Check the spelling and try again."
        case .insufficientBalance:
            return "Not enough balance."
        case .restoreNotFinished, .networkError:
            return WalletErrorMessage.message(for: self)
        }
    }
}
