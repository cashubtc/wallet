package com.cashu.me.wallet

import com.cashu.me.mints.MintTransferEligibility
import com.cashu.me.model.MintTransferException

/** Severity tier the UI should render a wallet message at (iOS ErrorSeverity). */
enum class WalletMessageSeverity { Error, Caution, Info }

/**
 * A resolved, user-facing wallet message paired with the severity tier the UI
 * should render it at. Port of iOS `WalletErrors.swift`: the text follows the
 * contract **{what broke}. {what to try next}** in the app's quiet, native voice.
 *
 * `isTerminal` marks a permanent outcome (already spent / already paid) where a
 * retry is futile, so the UI can offer "Done" instead of "Try again".
 *
 * `awaitsMintConfirmation` marks a payment that left the wallet but the mint
 * hasn't confirmed, so the funds are held rather than lost. The UI shows a
 * waiting face, not a failure.
 *
 * `retryNeedsFreshQuote` marks a payment the mint failed and refunded: its
 * quote is spent, so Try Again must ask the mint for a new one and never
 * submit the old quote again.
 */
data class WalletMessage(
    val text: String,
    val severity: WalletMessageSeverity = WalletMessageSeverity.Error,
    val isTerminal: Boolean = false,
    val title: String? = null,
    val awaitsMintConfirmation: Boolean = false,
    val retryNeedsFreshQuote: Boolean = false,
) {
    /**
     * The {what broke} sentence alone, for a slot that holds one line. The
     * whole text when there is no second sentence.
     */
    val headline: String
        get() {
            val end = text.indexOf(". ")
            return if (end < 0) text else text.substring(0, end) + "."
        }
}

/** Resolve any thrown error to its user-facing message, severity, and recoverability. */
val Throwable.walletMessage: WalletMessage
    get() = WalletErrorMessages.classify(this)

/** Text-only convenience for call sites that just need the copy. */
val Throwable.userFacingWalletMessage: String
    get() = walletMessage.text

/**
 * Whether the error classifies as insufficient balance (iOS
 * `isInsufficientBalanceError`). Call sites holding balance context use it to
 * upgrade the copy — e.g. the amount fits the balance but the change-swap fee
 * doesn't.
 */
val Throwable.isInsufficientBalance: Boolean
    get() = walletFailureKind == WalletFailureKind.InsufficientBalance

object WalletErrorMessages {

    private const val GENERIC_FALLBACK =
        "The wallet couldn't finish that action. Try again in a moment."

    fun classify(error: Throwable): WalletMessage {
        if (error is com.cashu.me.wallet.CashuRequestDeliveryReturned) return WalletMessage(error.message.orEmpty())
        if (error is com.cashu.me.rails.cashu.MeltPriceChanged) return WalletMessage(error.message.orEmpty())
        if (error is com.cashu.me.rails.cashu.MeltFeeChanged) return WalletMessage(error.message.orEmpty())
        // The on-chain rail words its own failures; none of them carry data.
        if (error is com.cashu.me.rails.onchain.OnchainWalletException) {
            return WalletMessage(error.message.orEmpty())
        }
        if (error is com.cashu.me.wallet.PaymentInProgress) {
            return WalletMessage(
                text = error.message.orEmpty(),
                severity = WalletMessageSeverity.Caution,
                isTerminal = true,
                title = "Payment in progress",
            )
        }
        if (error is PendingSendRecovery) return WalletMessage(error.message.orEmpty(), WalletMessageSeverity.Caution, isTerminal = true)
        if (error is org.cashudevkit.FfiException.PaymentRequestDeliveryFailed) {
            return WalletMessage("The delivery outcome is uncertain. Check the pending send before paying again.", WalletMessageSeverity.Caution, isTerminal = true)
        }
        if (error is com.cashu.me.cdk.MintRestoreBlockedByPendingEcash) {
            return WalletMessage(error.message.orEmpty(), WalletMessageSeverity.Caution)
        }
        if (error is MintTransferException) return transferMessage(error)
        if (error is com.cashu.me.cdk.MeltPaymentRecoveryException) {
            // Unresolved: the funds are held until the mint answers, so the
            // face waits and offers nothing to retry. Resolved: the payment
            // failed and the funds are back, which is a plain failure (the
            // same words as the History row) that can be tried again on a
            // fresh quote.
            return if (error.unresolved) {
                WalletMessage(
                    text = checkNotNull(error.message),
                    severity = WalletMessageSeverity.Caution,
                    isTerminal = true,
                    title = "Waiting for mint",
                    awaitsMintConfirmation = true,
                )
            } else {
                WalletMessage(
                    text = checkNotNull(error.message),
                    severity = WalletMessageSeverity.Error,
                    title = "Payment failed",
                    retryNeedsFreshQuote = true,
                )
            }
        }
        val raw = WalletFailureClassifier.reportedMessage(error)

        classifyRawMessage(raw)?.let { return it }

        // No mapping matched: surface the CDK/mint's own message if it reads like
        // a sentence, otherwise fall back to clean generic copy instead of leaking
        // `code=11001, errorMessage=…` FFI wrappers.
        val extracted = WalletFailureClassifier.reportedText(raw).trim()
        if (extracted.isNotEmpty() && !looksLikeRawCdkError(extracted)) {
            return WalletMessage(extracted)
        }
        return WalletMessage(GENERIC_FALLBACK)
    }

    private fun transferMessage(failure: MintTransferException): WalletMessage = when (failure) {
        is MintTransferException.NotEligible -> when (failure.blocker) {
            MintTransferEligibility.Blocker.SameMint ->
                caution("Choose two different mints.")
            MintTransferEligibility.Blocker.SourceCannotSend ->
                caution("This mint can't send over Lightning. Choose another mint.")
            MintTransferEligibility.Blocker.DestinationCannotReceive ->
                caution("This mint can't receive over Lightning. Choose another mint.")
        }
        is MintTransferException.InsufficientBalance ->
            error("Not enough balance.")
        is MintTransferException.NothingToTransfer ->
            caution("Nothing left to transfer after fees.")
        is MintTransferException.QuoteMismatch ->
            error("The mint returned an unexpected quote. Try again or use another mint.")
        is MintTransferException.PlanExpired ->
            caution("This quote expired. Review the transfer again.")
        is MintTransferException.PlanStale ->
            caution("The transfer changed. Review it again.")
        is MintTransferException.PaymentReturned ->
            error("The transfer didn't go through. Your funds were not moved.")
    }

    private fun classifyRawMessage(rawMessage: String): WalletMessage? =
        WalletFailureClassifier.kindOfMessage(rawMessage)?.let { messageFor(it, rawMessage) }

    /** The copy for a failure. Null when the reported text is shown instead. */
    private fun messageFor(kind: WalletFailureKind, rawMessage: String): WalletMessage? = when (kind) {
        WalletFailureKind.InvalidLightningAddress ->
            error("That Lightning address does not look valid. Check it and try again.")
        WalletFailureKind.LightningAddressNotFound, WalletFailureKind.LightningAddressServiceFailed -> {
            val status = WalletFailureClassifier.lightningAddressServiceStatus(rawMessage)
            error(if (status != null)
                "The recipient’s Lightning address service is unavailable (HTTP $status). Try again later."
            else "Couldn't get an invoice from the recipient’s Lightning address service. Check the address or try again later.")
        }
        WalletFailureKind.Bip353AddressUnresolved ->
            error("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")

        WalletFailureKind.QuoteBeingIssued ->
            error("This payment is already being claimed. Give it a moment and refresh.")
        WalletFailureKind.QuoteAlreadyIssued ->
            terminal("Ecash has already been issued for this quote.")
        WalletFailureKind.InvoiceAlreadyPaid ->
            terminal("This invoice has already been paid.")
        WalletFailureKind.QuoteUnpaid ->
            error("The invoice has not been paid yet.")
        WalletFailureKind.OnchainPaymentNotCredited ->
            error("The mint has not credited this on-chain payment yet. Try again shortly.")
        WalletFailureKind.PaymentPending ->
            error("The payment is still pending. Try again shortly.")
        WalletFailureKind.QuoteExpired ->
            error("This quote has expired. Create a new request.")
        WalletFailureKind.PaymentFailed ->
            error("The payment failed. Try again or use another mint.")
        WalletFailureKind.FeeTooHigh ->
            caution("The fee is higher than this wallet allows. Lower the amount or try another mint.")
        WalletFailureKind.QuoteAmountMismatch ->
            error("The mint declined the payment amount. Try again or use another mint.")
        // Unbalanced almost always means the wallet and mint disagreed on the fee, and
        // re-quoting usually clears it.
        WalletFailureKind.TransactionUnbalanced ->
            error("The wallet and mint disagreed on the fee. Try again or use another mint.")
        WalletFailureKind.InsufficientBalance ->
            error("Not enough balance.")
        WalletFailureKind.OnchainFeeOptionsMissing ->
            caution("This mint can't quote an on-chain payment right now. Try another mint.")
        WalletFailureKind.InvalidPaymentRequest ->
            error("That payment request isn't valid. Check it and try again.")
        WalletFailureKind.QuoteNotFound ->
            error("The mint could not find that quote. Create a new request and try again.")

        WalletFailureKind.OutputsAlreadySigned ->
            error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")
        WalletFailureKind.TokenSpent ->
            terminal("This token was already redeemed.")
        WalletFailureKind.TokenUnverified ->
            error("This token could not be verified. Ask the sender for a new token.")
        WalletFailureKind.KeysetUnknown ->
            error("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")
        WalletFailureKind.KeysetInactive ->
            error("This mint no longer accepts this token's keyset.")
        WalletFailureKind.AmountKeyMissing ->
            error("This mint can't issue ecash for that amount right now. Try another mint.")

        WalletFailureKind.UnitUnsupported ->
            caution("This mint doesn't support that unit. Choose another mint.")
        WalletFailureKind.PaymentMethodUnsupported ->
            caution("This mint doesn't support that payment method. Choose another mint.")
        WalletFailureKind.AmountlessInvoiceUnsupported ->
            caution("This mint can't pay invoices without an amount. Choose another mint.")
        WalletFailureKind.InvoiceAmountMissing ->
            caution("This invoice doesn't set an amount. Ask the sender for one with the amount set.")
        WalletFailureKind.AmountOutOfLimits ->
            caution("This amount is outside the mint's limits. Try a different amount.")
        WalletFailureKind.MintingDisabled ->
            caution("This mint has paused deposits. Choose another mint.")
        WalletFailureKind.MeltingDisabled ->
            caution("This mint has paused payments. Choose another mint.")
        WalletFailureKind.ClearAuthRequired ->
            error("This mint requires authentication before this action.")
        WalletFailureKind.ClearAuthFailed ->
            error("Mint authentication failed. Check your mint credentials.")
        WalletFailureKind.BlindAuthRequired ->
            error("This mint requires blind authentication before this action.")
        WalletFailureKind.BlindAuthFailed ->
            error("Blind authentication failed. Check the mint and try again.")

        WalletFailureKind.TimedOut ->
            error("The mint took too long to respond. Check your connection and try again.")
        WalletFailureKind.MintUnreachable ->
            error("Couldn't reach the mint. Check your connection and try again.")
        WalletFailureKind.SecureStorageUnavailable ->
            error("Couldn't access the wallet's secure storage. Restart the app and try again.")
        WalletFailureKind.DatabaseUnavailable ->
            error("The wallet database could not be opened. Restart the app and try again.")

        // `kindOfMessage` never answers these: they only steer the wallet.
        WalletFailureKind.DatabaseCorrupt, WalletFailureKind.MintBackupNotFound -> null
    }

    private fun looksLikeRawCdkError(message: String): Boolean {
        val lowered = message.lowercase()
        return message.contains("FfiError") ||
            message.contains("FfiException") ||
            message.contains("errorMessage") ||
            message.contains("CALL_ERROR") ||
            message.contains("::") ||
            lowered.contains("cashudevkit") ||
            lowered.contains("cdk_wallet") ||
            lowered.contains("uniffi") ||
            lowered.contains("code=") ||
            lowered.contains("unknown error response") ||
            lowered.contains("backtrace") ||
            lowered.contains("failed printing to std") ||
            lowered.contains("os error") ||
            lowered.contains("panicked at") ||
            lowered.contains("rustpanic") ||
            lowered.contains("exception")
    }

    private fun error(text: String) = WalletMessage(text, WalletMessageSeverity.Error)
    private fun caution(text: String) = WalletMessage(text, WalletMessageSeverity.Caution)
    private fun terminal(text: String) = WalletMessage(text, WalletMessageSeverity.Error, isTerminal = true)
}

/** Receive preview failures keep an unknown fee distinct from a free receive. */
internal enum class ReceiveFeeFailure(val title: String, val message: String) {
    MintUnavailable("Mint unreachable", "This mint may be offline. Check your connection and try again later."),
    Unavailable("Fee unavailable", "Couldn't calculate the receive fee. Try again.");

    companion object {
        fun classify(error: Throwable): ReceiveFeeFailure {
            val raw = when (error) {
                is org.cashudevkit.FfiException.Cdk -> error.errorMessage
                is org.cashudevkit.FfiException.Internal -> error.errorMessage
                else -> error.toString()
            }.lowercase()
            // Client/protocol rejections do not imply that the mint is offline.
            if (Regex("(?:http|status|response)[^\\n]{0,40}\\b4\\d{2}\\b").containsMatchIn(raw)) return Unavailable
            val serverFailure = Regex("(?:http|status|response)[^\\n]{0,40}\\b5\\d{2}\\b").containsMatchIn(raw)
            val transportFailure = error is java.net.ConnectException ||
                error is java.net.UnknownHostException || error is java.net.SocketTimeoutException ||
                error is javax.net.ssl.SSLException || listOf(
                    "timeout", "timed out", "connection", "connect error", "cannot connect",
                    "error sending request", "dns", "failed to lookup address", "failed to resolve",
                    "network is unreachable", "network unreachable", "offline", "tls", "ssl",
                    "certificate", "couldn't reach", "could not reach", "http transport error",
                    "bad gateway", "service unavailable", "gateway timeout",
                ).any(raw::contains)
            return if (serverFailure || transportFailure) MintUnavailable else Unavailable
        }
    }
}
