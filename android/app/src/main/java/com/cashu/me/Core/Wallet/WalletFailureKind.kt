package com.cashu.me.Core.Wallet

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.CDK.MintRestoreBlockedByPendingEcash
import com.cashu.me.Core.CashuRequestDeliveryReturned
import com.cashu.me.Core.PendingSendRecovery
import com.cashu.me.Models.MintTransferException
import org.cashudevkit.FfiException

/**
 * What went wrong, for code that has to act on a failure or word it. iOS's
 * `WalletFailureKind` has the same cases.
 */
internal enum class WalletFailureKind {
    // Recipient address
    InvalidLightningAddress,

    /** The address has no LNURL endpoint, so it may be a BIP-353 name. */
    LightningAddressNotFound,
    LightningAddressServiceFailed,
    Bip353AddressUnresolved,

    // Quote and payment
    QuoteBeingIssued,
    QuoteAlreadyIssued,
    InvoiceAlreadyPaid,
    QuoteUnpaid,
    OnchainPaymentNotCredited,
    PaymentPending,
    QuoteExpired,
    PaymentFailed,
    FeeTooHigh,
    QuoteAmountMismatch,
    TransactionUnbalanced,
    InsufficientBalance,
    OnchainFeeOptionsMissing,
    InvalidPaymentRequest,
    QuoteNotFound,

    // Token and keyset
    /** The mint already signed these outputs: the wallet's keyset counter is behind (NUT-13). */
    OutputsAlreadySigned,
    TokenSpent,
    TokenUnverified,
    KeysetUnknown,
    KeysetInactive,
    AmountKeyMissing,

    // What the mint accepts
    UnitUnsupported,
    PaymentMethodUnsupported,
    AmountlessInvoiceUnsupported,
    InvoiceAmountMissing,
    AmountOutOfLimits,
    MintingDisabled,
    MeltingDisabled,
    ClearAuthRequired,
    ClearAuthFailed,
    BlindAuthRequired,
    BlindAuthFailed,

    // Connection and storage
    TimedOut,
    MintUnreachable,
    MintBackupNotFound,
    SecureStorageUnavailable,
    DatabaseUnavailable,

    /**
     * The file is damaged and may be moved aside. Only
     * [WalletFailureClassifier.databaseOpenKind] reports it.
     */
    DatabaseCorrupt,
}

/** The failure to act on, or null when the wallet does not recognise it. */
internal val Throwable.walletFailureKind: WalletFailureKind?
    get() = WalletFailureClassifier.kind(this)

/**
 * The one place that reads error codes and texts.
 *
 * CDK reports most failures as a sentence: its code is 50000 for everything it
 * has no number for, and several numbers stand for more than one failure (11005
 * is an empty balance as well as an unbalanced transaction). So the texts
 * decide, and a code counts only when it means exactly one failure.
 */
internal object WalletFailureClassifier {
    /**
     * The failure to act on. Stricter than the message lookup where acting on a
     * wrong answer costs money.
     */
    fun kind(error: Throwable): WalletFailureKind? {
        val message = when (error) {
            is MintTransferException.InsufficientBalance -> return WalletFailureKind.InsufficientBalance
            // Their type says what happened. What they carry is no evidence.
            is MintTransferException, is MeltPaymentRecoveryException, is PendingSendRecovery,
            is CashuRequestDeliveryReturned, is MintRestoreBlockedByPendingEcash,
            is FfiException.PaymentRequestDeliveryFailed,
            -> return null
            else -> reportedMessage(error)
        }

        addressKind(message)?.let { return it }
        val code = (error as? FfiException.Cdk)?.code
        if (reportsIssuedQuote(error, code)) return WalletFailureKind.QuoteAlreadyIssued

        val normalized = message.lowercase()
        // Mints word this differently: "Duplicate outputs" (Nutshell), "Blinded
        // Message is already signed" (macadamia and others).
        if ("duplicate outputs" in normalized || "already signed" in normalized) {
            return WalletFailureKind.OutputsAlreadySigned
        }
        if ("no backup event found" in normalized) return WalletFailureKind.MintBackupNotFound

        return kindOfMessage(message, code).takeIf { it != WalletFailureKind.QuoteAlreadyIssued }
    }

    /**
     * Whether the wallet database that would not open is damaged. Moving the live
     * database aside is safe only for definitive corruption signals. Busy, I/O,
     * permission, and generic open failures must preserve it for retry.
     */
    fun databaseOpenKind(error: Throwable): WalletFailureKind? {
        val normalized = (error.message ?: error.toString()).lowercase()
        return WalletFailureKind.DatabaseCorrupt.takeIf { corruptionIndicators.any { it in normalized } }
    }

    private val corruptionIndicators = listOf(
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
    )

    /**
     * Whether a quote refresh failed because the quote is gone. Every "not found"
     * counts here, a mint's bare 404 included.
     */
    fun quoteRefreshKind(error: Throwable): WalletFailureKind? {
        val text = "${error.message.orEmpty()} $error".lowercase()
        return WalletFailureKind.QuoteNotFound.takeIf {
            "not found" in text || "no stored mint quote" in text || "missing quote" in text
        }
    }

    /**
     * A quote marked as minted is never claimed again, so a text that denies it or
     * says it is still under way does not count, whatever else it says.
     */
    private fun reportsIssuedQuote(error: Throwable, code: UInt?): Boolean {
        val text = "${error.message.orEmpty()} $error".lowercase()
        if (
            "already being minted" in text ||
            "not issued" in text ||
            "not yet" in text ||
            "unissued" in text
        ) {
            return false
        }
        return kindOfCode(code) == WalletFailureKind.QuoteAlreadyIssued ||
            "already issued" in text ||
            "already minted" in text ||
            "quote is issued" in text ||
            "state=issued" in text
    }

    /**
     * The codes that stand for one failure only and have never been renumbered, in
     * CDK or in the Cashu protocol. Check both before adding another.
     */
    private fun kindOfCode(code: UInt?): WalletFailureKind? = when (code) {
        11001u -> WalletFailureKind.TokenSpent
        20002u -> WalletFailureKind.QuoteAlreadyIssued
        else -> null
    }

    /**
     * The failure a reported text describes, for wording it. The first match wins,
     * so the order matters.
     */
    fun kindOfMessage(rawMessage: String, code: UInt? = null): WalletFailureKind? {
        val message = reportedText(rawMessage)
        return addressKind(message) ?: mintKind(message) ?: kindOfCode(code)
    }

    /** What the error reports, without the wrapper the binding prints around it. */
    fun reportedMessage(error: Throwable): String = when (error) {
        is FfiException.Cdk -> error.errorMessage
        is FfiException.Internal -> error.errorMessage
        else -> error.message ?: error.toString()
    }

    private const val AddressDiscoveryPrefix =
        "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some("

    /**
     * CDK flattens address resolver errors into text. Only a 404 or 410 from the
     * discovery stage says that an address has no endpoint. Callback and mint
     * errors must never send the payment on to BIP-353.
     */
    private fun addressKind(message: String): WalletFailureKind? {
        if (listOf(404, 410).any { message.startsWith("$AddressDiscoveryPrefix$it):") }) {
            return WalletFailureKind.LightningAddressNotFound
        }

        val normalized = message.lowercase()
        return when {
            normalized.startsWith("failed to parse lightning address:") -> WalletFailureKind.InvalidLightningAddress
            normalized.startsWith("failed to request invoice from lightning address service:") ->
                WalletFailureKind.LightningAddressServiceFailed
            normalized.startsWith("failed to resolve bip353 address:") ||
                normalized.startsWith("failed to parse bip353 address:") ||
                normalized.startsWith("no bolt12 offer found in bip353") ||
                normalized.startsWith("failed to parse bip321 payment instruction:") ->
                WalletFailureKind.Bip353AddressUnresolved
            else -> null
        }
    }

    // Same table and order as iOS `mintKind(ofMessage:)`.
    private fun mintKind(message: String): WalletFailureKind? {
        val normalized = message.lowercase()
        fun has(vararg needles: String): Boolean = needles.any { normalized.contains(it) }

        return when {
            has("already being minted") -> WalletFailureKind.QuoteBeingIssued
            has("already issued", "already minted", "quote is issued", "tokens already issued") ->
                WalletFailureKind.QuoteAlreadyIssued
            has("already paid", "request already paid", "invoice already paid") -> WalletFailureKind.InvoiceAlreadyPaid
            has("not paid", "unpaid quote", "quote is not paid") -> WalletFailureKind.QuoteUnpaid
            has("not credited this on-chain quote yet") ||
                (has("not credited") && has("on-chain")) -> WalletFailureKind.OnchainPaymentNotCredited
            has("pending quote", "payment pending", "quote pending") -> WalletFailureKind.PaymentPending
            has("expired quote", "quote expired", "invoice expired") -> WalletFailureKind.QuoteExpired
            has("payment failed") -> WalletFailureKind.PaymentFailed
            has("max fee exceeded", "fee exceeded", "fee is higher") -> WalletFailureKind.FeeTooHigh
            has("incorrect quote amount", "quote amount mismatch", "mismatched quote amount") ->
                WalletFailureKind.QuoteAmountMismatch

            // Same zeroing defect as the amount-limit rule below: a decoded 11005 response
            // becomes `TransactionUnbalanced(0, 0, 0)`, which CDK renders as
            // "Inputs: `0`, Outputs: `0`, Expected Fee: `0`".
            has("transaction unbalanced", "expected fee") -> WalletFailureKind.TransactionUnbalanced
            has("insufficient", "not enough", "no spendable", "no available proofs", "balance too low") ->
                WalletFailureKind.InsufficientBalance
            has("duplicate outputs", "already signed", "outputs already signed") ->
                WalletFailureKind.OutputsAlreadySigned
            has("token already spent", "proof already used", "already redeemed", "proofs are spent") ->
                WalletFailureKind.TokenSpent
            has("token not verified", "invalid proof", "could not verify", "dleq") -> WalletFailureKind.TokenUnverified
            has("keyset not found", "unknown keyset", "keyset id not known") -> WalletFailureKind.KeysetUnknown
            has("keyset inactive", "inactive keyset") -> WalletFailureKind.KeysetInactive
            has("unsupported unit", "unit unsupported") -> WalletFailureKind.UnitUnsupported
            has("unsupported payment method", "invalid payment method", "payment method not supported") ->
                WalletFailureKind.PaymentMethodUnsupported
            has("no key for amount", "amount key", "no active keyset") -> WalletFailureKind.AmountKeyMissing

            // The mint refused NUT-05 amountless for this invoice. cdk-common renders the
            // decoded response as "Amount Less Invoice is not allowed"; its wallet-side
            // twin is "Amountless invoices are not supported for unit … and method …".
            has("amount less invoice is not allowed", "amountless invoices are not supported") ->
                WalletFailureKind.AmountlessInvoiceUnsupported
            has(
                "invoice has no amount", "has no amount", "amountless invoice",
                "invoice amount undefined", "amount is required",
            ) -> WalletFailureKind.InvoiceAmountMissing

            // CDK's own wording for a NUT-04/05 limit rejection is "Amount must be between
            // `{min}` and `{max}` is `{amount}`". Wallet-side that message is worthless: when
            // the mint's 11006 response is decoded back into an Error, cdk-common rebuilds the
            // variant with three `Amount::default()`, so it always reads `0`/`0`/`0` and the
            // mint's real limits (carried in the response `detail`) are dropped. Match the
            // phrasing here so the raw zeros never reach the UI.
            has("amount out", "outside of allowed", "amount is outside", "amount must be between") ->
                WalletFailureKind.AmountOutOfLimits

            // CDK words these "Minting is disabled" / "Melting is disabled".
            has("minting disabled", "minting is disabled") -> WalletFailureKind.MintingDisabled
            has("melting disabled", "melting is disabled") -> WalletFailureKind.MeltingDisabled

            has("clear auth required") -> WalletFailureKind.ClearAuthRequired
            has("clear auth failed") -> WalletFailureKind.ClearAuthFailed
            has("blind auth required") -> WalletFailureKind.BlindAuthRequired
            has("blind auth failed") -> WalletFailureKind.BlindAuthFailed
            has("no on-chain melt fee options") -> WalletFailureKind.OnchainFeeOptionsMissing
            has("invalid payment request", "invalid invoice") ||
                (has("bolt11") && has("parse")) ||
                (has("bolt12") && has("parse")) -> WalletFailureKind.InvalidPaymentRequest
            has("timeout", "timed out") -> WalletFailureKind.TimedOut
            has(
                "network", "http", "connection", "connect", "dns", "resolve",
                "offline", "tls", "ssl", "certificate", "couldn't reach", "could not reach",
            ) -> WalletFailureKind.MintUnreachable
            has("not found") -> WalletFailureKind.QuoteNotFound
            has("keystore", "keychain", "secure storage") -> WalletFailureKind.SecureStorageUnavailable
            has("sqlite", "database", "corrupt", "malformed") -> WalletFailureKind.DatabaseUnavailable
            else -> null
        }
    }

    /** The HTTP status a Lightning address service answered with, if it answered. */
    fun lightningAddressServiceStatus(rawMessage: String): String? =
        Regex("^failed to request invoice from lightning address service: (?:failed to fetch pay request data: )?http transport error Some\\((\\d{3})\\):", RegexOption.IGNORE_CASE)
            .find(reportedText(rawMessage))?.groupValues?.get(1)

    /**
     * Pull the human sentence out of a raw CDK/FFI wrapper. Handles both quoted
     * Rust-debug forms (`errorMessage: "Token Already Spent"`) and the Kotlin
     * data-class form the bindings throw (`code=11001, errorMessage=Token Already Spent`).
     */
    fun reportedText(rawMessage: String): String {
        for (key in listOf("errorMessage: \"", "error_message: \"", "message: \"")) {
            val start = rawMessage.indexOf(key)
            if (start >= 0) {
                val begin = start + key.length
                val end = rawMessage.indexOf('"', begin)
                if (end > begin) return rawMessage.substring(begin, end)
            }
        }
        for (key in listOf("errorMessage=", "error_message=", "message=")) {
            val start = rawMessage.indexOf(key)
            if (start >= 0) {
                return rawMessage.substring(start + key.length).trim().removeSuffix(")")
            }
        }
        return rawMessage
    }
}
