package com.cashu.me.Core.CDK

import java.net.URI
import kotlinx.coroutines.Deferred
import org.cashudevkit.PendingMelt
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintQuoteInfo

/**
 * Every wallet operation CDK provides. Code that needs one area depends on
 * that area's interface instead.
 */
interface CdkWalletGateway :
    WalletRepositoryGateway,
    MintBackupGateway,
    MintQuoteGateway,
    MeltGateway,
    EcashGateway

/** A destination mint quote and the source melt quote that pays it. */
data class CrossMintQuotes(
    val mintQuote: MintQuoteInfo,
    val meltQuote: MeltQuoteInfo,
    /** Input fee for spending every unspent source proof. Zero on most mints. */
    val inputFee: Long,
)

/**
 * The proofs on hand no longer cost what the quote was sized for, so melting
 * them would not leave the amount the quote promised. Nothing was sent.
 */
class MeltInputFeeChangedException(val expected: Long, val actual: Long) :
    IllegalStateException("Melt input fee changed from $expected to $actual.")

internal fun mintRemovalUrlsMatch(lhs: String, rhs: String): Boolean {
    fun identity(raw: String): List<Any?>? = runCatching {
        val uri = URI(raw.trim())
        val scheme = uri.scheme?.lowercase() ?: return@runCatching null
        var authority = uri.rawAuthority?.lowercase() ?: return@runCatching null
        // Match iOS mint identity while preserving the original URL for DB reads.
        if ((scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)) {
            authority = authority.substringBeforeLast(':')
        }
        var path = uri.rawPath.orEmpty()
        while (path.length > 1 && path.endsWith('/')) path = path.dropLast(1)
        if (path == "/") path = ""
        listOf(scheme, authority, path, uri.rawQuery, uri.rawFragment)
    }.getOrNull()

    val left = identity(lhs) ?: return lhs.trim() == rhs.trim()
    val right = identity(rhs) ?: return false
    return left == right
}

data class ForeignNfcSettlement(
    val amountReceived: Long,
    val transactionId: String,
    val feePaid: Long,
    val sourceMintUrl: String,
    val settlementMintUrl: String,
)

/**
 * Outcome of confirming a melt (iOS LightningService.MeltConfirmation parity).
 * Lightning melts settle synchronously in the common case — an async-accepted
 * (NUT-05) lightning melt is awaited in-lane via the handle's `wait()` for a
 * bounded window before the gateway gives up on a terminal answer. A
 * `PendingMelt` handle survives here only for on-chain melts (minutes-scale by
 * nature) and lightning waits that outlived the cap; the manager re-arms
 * `wait()` on it in the background. The handle dies with the process, after
 * which CDK's durable saga (surfaced as a Pending transaction) is the
 * reconciliation path.
 */
data class MeltConfirmation(
    val result: MeltPaymentResult,
    val pendingMelt: PendingMelt?,
    /**
     * Set when a confirmation that cannot answer asynchronously outlived the
     * cap: the still-running native call. It is never cancelled mid-payment;
     * the manager observes it to refresh the moment settlement lands.
     */
    val residualSettlement: Deferred<*>? = null,
)

/** Counts from CDK's `recoverIncompleteSagas()` for one mint. */
data class SagaRecoveryReport(
    val recovered: Long,
    val compensated: Long,
    val skipped: Long,
    val failed: Long,
) {
    val hasActivity: Boolean get() = recovered > 0 || compensated > 0 || skipped > 0 || failed > 0
}

data class NfcReceiveReceipt(
    val amountReceived: Long,
    val transactionId: String,
)

class CdkGatewayUnavailable(message: String) : IllegalStateException(message)

/** App-internal account identity. This does not alter any payment protocol. */
data class WalletAccountReference(val mintUrl: String, val unit: String)

/** Internal receive-recovery account reference; no bearer token is copied out of CDK. */
data class ReceiveRecoveryCandidate(val mintUrl: String, val unit: String)
