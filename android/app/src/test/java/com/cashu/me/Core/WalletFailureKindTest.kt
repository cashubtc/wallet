package com.cashu.me.Core

import com.cashu.me.Core.CDK.CdkGatewayUnavailable
import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.WalletFailureClassifier
import com.cashu.me.Core.Wallet.WalletFailureKind
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.WalletMessageSeverity
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Core.Wallet.walletFailureKind
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Models.MintTransferException
import org.cashudevkit.FfiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the wallet does about a failure, and what it tells the user, for the
 * texts CDK and mints are known to report. `WalletFailureKindTests` on iOS holds
 * the same table.
 *
 * Three of these decisions move or strand funds: `QuoteAlreadyIssued` marks a
 * paid quote as minted, `InsufficientBalance` picks another way to fund a
 * payment, and a corrupt database is moved aside.
 */
class WalletFailureKindTest {
    private enum class Decision {
        QuoteAlreadyIssued, InsufficientBalance, LightningAddressNotFound, MintBackupNotFound, DatabaseCorrupt,
    }

    /**
     * [decision] is null when the text changes nothing but the message. [message]
     * is null when the reported text is shown as it is.
     */
    private data class Reported(val code: Int, val text: String, val decision: Decision?, val message: WalletMessage?)

    private val reported = listOf(
        // What CDK 0.18.3 reports, with the code it always pairs with the text.
        Reported(20002, "Quote already issued", Decision.QuoteAlreadyIssued, terminal("Ecash has already been issued for this quote.")),
        Reported(11001, "Token Already Spent", null, terminal("This token was already redeemed.")),
        Reported(11003, "Blinded Message is already signed", null, failure("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        Reported(11008, "Duplicate outputs", null, failure("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        Reported(11005, "Insufficient funds", Decision.InsufficientBalance, failure("Not enough balance.")),
        Reported(11005, "Inputs: 0, Outputs: 0, expected_fee: 0. Transaction inputs should equal outputs less fee", null, null),
        Reported(11005, "Split Values must be less then or equal to amount", null, null),
        Reported(11005, "Cannot issue more than amount paid", null, null),
        Reported(11007, "Duplicate Inputs", null, null),
        Reported(11002, "Token Pending", null, null),
        Reported(11006, "Amount must be between `0` and `0` is `0`", null, caution("This amount is outside the mint's limits. Try a different amount.")),
        Reported(11011, "Amount Less Invoice is not allowed", null, caution("This mint can't pay invoices without an amount. Choose another mint.")),
        Reported(11011, "Invoice Amount undefined", null, caution("This invoice doesn't set an amount. Ask the sender for one with the amount set.")),
        Reported(11012, "Incorrect quote amount", null, failure("The mint declined the payment amount. Try again or use another mint.")),
        Reported(11013, "Unit unsupported", null, caution("This mint doesn't support that unit. Choose another mint.")),
        Reported(10001, "Could not verify DLEQ proof", null, failure("This token could not be verified. Ask the sender for a new token.")),
        Reported(12001, "Unknown Keyset", null, failure("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")),
        Reported(12001, "Keyset id not known: `009a1f293253e41e`", null, failure("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")),
        Reported(12001, "No Key for Amount", null, failure("This mint can't issue ecash for that amount right now. Try another mint.")),
        Reported(12002, "Inactive Keyset", null, failure("This mint no longer accepts this token's keyset.")),
        Reported(12002, "No active keyset", null, failure("This mint can't issue ecash for that amount right now. Try another mint.")),
        Reported(20001, "Quote not paid", null, failure("The invoice has not been paid yet.")),
        Reported(20003, "Minting is disabled", null, caution("This mint has paused deposits. Choose another mint.")),
        Reported(20003, "Melting is disabled", null, caution("This mint has paused payments. Choose another mint.")),
        Reported(20004, "Payment failed", null, failure("The payment failed. Try again or use another mint.")),
        Reported(20005, "Quote pending", null, failure("The payment is still pending. Try again shortly.")),
        Reported(20005, "Payment pending", null, failure("The payment is still pending. Try again shortly.")),
        Reported(20006, "Invoice already paid.", null, terminal("This invoice has already been paid.")),
        Reported(20006, "Quote is already paid", null, terminal("This invoice has already been paid.")),
        Reported(20007, "Expired quote: Expired: `0`, Time: `0`", null, failure("This quote has expired. Create a new request.")),
        Reported(30001, "Clear Auth Required", null, failure("This mint requires authentication before this action.")),
        Reported(30002, "Clear Auth Failed", null, failure("Mint authentication failed. Check your mint credentials.")),
        Reported(31001, "Blind Auth Required", null, failure("This mint requires blind authentication before this action.")),
        Reported(31002, "Blind Auth Failed", null, failure("Blind authentication failed. Check the mint and try again.")),
        Reported(50000, "Unknown quote", null, null),
        Reported(50000, "Max fee exceeded", null, caution("The fee is higher than this wallet allows. Lower the amount or try another mint.")),
        Reported(50000, "Invalid payment method", null, caution("This mint doesn't support that payment method. Choose another mint.")),
        Reported(50000, "Amountless invoices are not supported for unit `sat` and method `bolt11`", null, caution("This mint can't pay invoices without an amount. Choose another mint.")),
        Reported(50000, "Could not parse bolt12", null, failure("That payment request isn't valid. Check it and try again.")),
        Reported(50000, "Invalid payment request", null, failure("That payment request isn't valid. Check it and try again.")),
        Reported(50000, "Operation timeout", null, failure("The mint took too long to respond. Check your connection and try again.")),
        Reported(50000, "Http transport error None: connection refused", null, failure("Couldn't reach the mint. Check your connection and try again.")),
        Reported(50000, "Http transport error Some(404): Not Found", null, failure("Couldn't reach the mint. Check your connection and try again.")),
        Reported(50000, "`No backup event found`", Decision.MintBackupNotFound, null),
        // The recipient's address service, reported before any mint is involved.
        Reported(50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(404): Not Found", Decision.LightningAddressNotFound, failure("The recipient’s Lightning address service is unavailable (HTTP 404). Try again later.")),
        Reported(50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(410): Gone", Decision.LightningAddressNotFound, failure("The recipient’s Lightning address service is unavailable (HTTP 410). Try again later.")),
        Reported(50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(502): Bad Gateway", null, failure("The recipient’s Lightning address service is unavailable (HTTP 502). Try again later.")),
        Reported(50000, "Failed to request invoice from Lightning address service: Http transport error Some(404): callback missing", null, failure("The recipient’s Lightning address service is unavailable (HTTP 404). Try again later.")),
        Reported(50000, "Failed to request invoice from Lightning address service: insufficient funds", null, failure("Couldn't get an invoice from the recipient’s Lightning address service. Check the address or try again later.")),
        Reported(50000, "Failed to parse Lightning address: missing domain", null, failure("That Lightning address does not look valid. Check it and try again.")),
        Reported(50000, "Failed to resolve BIP353 address: DNS timeout", null, failure("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")),
        Reported(50000, "No BOLT12 offer found in BIP353 payment instructions", null, failure("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")),
        // Mints whose own code CDK does not know: it reports 50000 and wraps the mint's words.
        Reported(50000, "Unknown error response: `code: 0, detail: tokens already issued for this quote`", Decision.QuoteAlreadyIssued, terminal("Ecash has already been issued for this quote.")),
        Reported(50000, "Unknown error response: `code: 11000, detail: quote already minted`", Decision.QuoteAlreadyIssued, terminal("Ecash has already been issued for this quote.")),
        Reported(50000, "Unknown error response: `code: 10002, detail: Blinded Message is already signed`", null, failure("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        Reported(50000, "Unknown error response: `code: 20000, detail: Lightning payment failed: insufficient balance`", null, failure("The payment failed. Try again or use another mint.")),
        Reported(50000, "Unknown error response: `code: 0, detail: quote not found`", null, failure("The mint could not find that quote. Create a new request and try again.")),
        // Issued and not issued read alike, and only the first may mark a quote as minted.
        Reported(50000, "Quote is issued", Decision.QuoteAlreadyIssued, terminal("Ecash has already been issued for this quote.")),
        Reported(50000, "mint quote 1f0a state=ISSUED", Decision.QuoteAlreadyIssued, null),
        Reported(50000, "Mint quote is already being minted.", null, failure("This payment is already being claimed. Give it a moment and refresh.")),
        Reported(50000, "Quote is not issued", null, null),
        Reported(50000, "Quote is unissued", null, null),
        Reported(50000, "Quote already issued, but not yet signed", null, terminal("Ecash has already been issued for this quote.")),
        // Not about the balance, but read as such today.
        Reported(50000, "Insufficient blind auth tokens, must reauth", Decision.InsufficientBalance, failure("Not enough balance.")),
        // Other wordings the wallet recognises.
        Reported(50000, "not enough proofs", Decision.InsufficientBalance, failure("Not enough balance.")),
        Reported(50000, "no spendable proofs", Decision.InsufficientBalance, failure("Not enough balance.")),
        Reported(50000, "No available proofs", Decision.InsufficientBalance, failure("Not enough balance.")),
        Reported(50000, "balance too low", Decision.InsufficientBalance, failure("Not enough balance.")),
        Reported(50000, "outputs already signed", null, failure("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        Reported(50000, "Transaction unbalanced", null, failure("The wallet and mint disagreed on the fee. Try again or use another mint.")),
        Reported(50000, "Inputs: `0`, Outputs: `0`, Expected Fee: `0`", null, failure("The wallet and mint disagreed on the fee. Try again or use another mint.")),
        Reported(50000, "Mint has not credited this on-chain quote yet (amount_paid=0, amount_issued=0).", null, failure("The mint has not credited this on-chain payment yet. Try again shortly.")),
        Reported(50000, "proof already used", null, terminal("This token was already redeemed.")),
        Reported(50000, "token not verified", null, failure("This token could not be verified. Ask the sender for a new token.")),
        Reported(50000, "No on-chain melt fee options", null, caution("This mint can't quote an on-chain payment right now. Try another mint.")),
        Reported(50000, "database is locked", null, failure("The wallet database could not be opened. Restart the app and try again.")),
        Reported(50000, "file is corrupt", null, failure("The wallet database could not be opened. Restart the app and try again.")),
    )

    private fun failure(text: String) = WalletMessage(text)
    private fun caution(text: String) = WalletMessage(text, WalletMessageSeverity.Caution)
    private fun terminal(text: String) = WalletMessage(text, isTerminal = true)

    private fun decisions(error: Throwable): List<Decision> = buildList {
        if (error.walletFailureKind == WalletFailureKind.QuoteAlreadyIssued) add(Decision.QuoteAlreadyIssued)
        if (error.isInsufficientBalance) add(Decision.InsufficientBalance)
        if (error is FfiException.Cdk && error.walletFailureKind == WalletFailureKind.LightningAddressNotFound) {
            add(Decision.LightningAddressNotFound)
        }
        if (error.walletFailureKind == WalletFailureKind.MintBackupNotFound) add(Decision.MintBackupNotFound)
        if (WalletFailureClassifier.databaseOpenKind(error) == WalletFailureKind.DatabaseCorrupt) add(Decision.DatabaseCorrupt)
    }

    @Test
    fun `reported by the binding`() {
        for (row in reported) {
            // CDK reports 50000 for a code it does not know, so no decision may
            // rest on the code alone.
            for (code in listOf(row.code, 50000)) {
                val error = FfiException.Cdk(code.toUInt(), row.text)
                assertEquals("$error", listOfNotNull(row.decision), decisions(error))
                assertEquals("$error", row.message ?: WalletMessage(row.text), error.walletMessage)
            }
        }
    }

    /**
     * The binding reports failures outside the protocol without a code. Only a
     * protocol error may say what went wrong at a Lightning address.
     */
    @Test
    fun `reported without a code`() {
        for (row in reported) {
            for (error in listOf(
                FfiException.Internal(row.text), CdkGatewayUnavailable(row.text), IllegalStateException(row.text),
            )) {
                val decision = row.decision.takeIf { it != Decision.LightningAddressNotFound }
                assertEquals("$error", listOfNotNull(decision), decisions(error))
                assertEquals("$error", row.message ?: WalletMessage(row.text), error.walletMessage)
            }
        }
    }

    /** Android does nothing about these kinds itself, so only the names are at stake. */
    @Test
    fun `failures only iOS acts on have the same kind`() {
        for ((text, kind) in listOf(
            "Blinded Message is already signed" to WalletFailureKind.OutputsAlreadySigned,
            "Duplicate outputs" to WalletFailureKind.OutputsAlreadySigned,
            "Failed to request invoice from Lightning address service: Http transport error Some(404): callback missing"
                to WalletFailureKind.LightningAddressServiceFailed,
            "Failed to parse Lightning address: missing domain" to WalletFailureKind.InvalidLightningAddress,
        )) {
            assertEquals(text, kind, FfiException.Cdk(50000u, text).walletFailureKind)
        }
    }

    /**
     * 20002 stands for one failure, so it holds when CDK or a mint rewords the
     * text. A text that says something else still wins: marking a paid quote as
     * minted gives up its ecash.
     */
    @Test
    fun `only the unambiguous code counts and only without a known text`() {
        fun kind(code: UInt, text: String) = FfiException.Cdk(code, text).walletFailureKind
        assertEquals(WalletFailureKind.QuoteAlreadyIssued, kind(20002u, "Reworded"))
        assertNull(kind(20002u, "Quote is not issued"))
        assertNull(kind(20002u, "Quote already issued, but not yet signed"))
        assertEquals(WalletFailureKind.InsufficientBalance, kind(20002u, "Insufficient funds"))
        assertEquals(WalletFailureKind.OutputsAlreadySigned, kind(20002u, "Blinded Message is already signed"))
        for (code in listOf(0u, 10002u, 11001u, 11003u, 11005u, 11008u, 20001u, 20005u, 50000u)) {
            assertNull("$code", kind(code, "Reworded"))
        }
        // Messages never rest on a code.
        assertEquals(WalletMessage("Reworded"), FfiException.Cdk(20002u, "Reworded").walletMessage)
    }

    /** An error has one kind, so a text that names two takes the first of these. */
    @Test
    fun `a text that names two failures`() {
        fun kind(text: String) = FfiException.Cdk(50000u, text).walletFailureKind
        assertEquals(WalletFailureKind.InvalidLightningAddress, kind("Failed to parse Lightning address: quote already issued"))
        assertEquals(WalletFailureKind.QuoteAlreadyIssued, kind("state=ISSUED, already signed, insufficient"))
        assertEquals(WalletFailureKind.OutputsAlreadySigned, kind("Insufficient funds: outputs already signed"))
        assertEquals(WalletFailureKind.PaymentFailed, kind("Payment failed: insufficient balance"))
        assertEquals(WalletFailureKind.MintUnreachable, kind("Http transport error Some(404): Not Found"))
    }

    @Test
    fun `typed errors keep their meaning`() {
        assertEquals(
            listOf(Decision.InsufficientBalance),
            decisions(MintTransferException.InsufficientBalance(required = 42, available = 40)),
        )
        // A mint's address is no evidence, whatever it spells.
        for (error in listOf(
            MeltPaymentRecoveryException(quoteId = "insufficient", operationId = "1", unresolved = true),
            MeltPaymentRecoveryException(quoteId = "insufficient", operationId = "1", unresolved = false),
            PendingSendRecovery(mintUrl = "https://insufficient.example", unit = "sat"),
            MintTransferException.NothingToTransfer(), MintTransferException.PlanExpired(), CashuRequestDeliveryReturned(),
            FfiException.PaymentRequestDeliveryFailed("1", "insufficient"),
        )) {
            assertEquals("$error", emptyList<Decision>(), decisions(error))
        }
    }

    @Test
    fun `a missing quote is not reported as a failed refresh`() {
        for (text in listOf(
            "No stored mint quote for 1f0a.", "Missing quote", "Unknown error response: `code: 0, detail: quote not found`",
            "Http transport error Some(404): Not Found",
        )) {
            assertEquals(text, WalletFailureKind.QuoteNotFound, WalletFailureClassifier.quoteRefreshKind(CdkGatewayUnavailable(text)))
        }
        for (text in listOf("Unknown quote", "Quote already issued", "Operation timeout")) {
            assertNull(text, WalletFailureClassifier.quoteRefreshKind(CdkGatewayUnavailable(text)))
        }
    }
}
