package com.cashu.me.ui.send

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction

/** How often a waiting Send status asks the mint again, the foreground poll's pace. */
internal const val SEND_SETTLEMENT_RECHECK_MS = 10_000L

/**
 * The melt quote a status still waits on: a payment the mint accepted and is
 * settling, or one whose outcome the mint hasn't confirmed. Null once final.
 */
internal val SendStatus.awaitedMeltQuoteId: String?
    get() = when (this) {
        is SendStatus.Sent -> meltQuoteId.takeIf { result?.settlement == MeltSettlement.Pending }
        is SendStatus.Failed -> meltQuoteId.takeIf { message.awaitsMintConfirmation }
        is SendStatus.Sending -> null
        // A possibly sent on-chain payment is followed by its rail, not a melt quote.
        is SendStatus.Unconfirmed -> null
    }

/**
 * The final status a waiting payment reaches once the ledger records its
 * outcome, or null while it is still pending. A payment the mint paid lands
 * on the success face; one it failed lands on the same face an immediate
 * failure gets, since the mint has returned the funds by then.
 */
internal fun SendStatus.resolvedBy(transactions: List<WalletTransaction>): SendStatus? {
    val quoteId = awaitedMeltQuoteId ?: return null
    val transaction = transactions.firstOrNull {
        it.type == TransactionType.Outgoing && it.quoteId == quoteId && it.transfer == null
    } ?: return null
    return when (transaction.status) {
        TransactionStatus.Pending -> null
        TransactionStatus.Completed -> {
            val pending = (this as? SendStatus.Sent)?.result
            val result = MeltPaymentResult(
                preimage = transaction.preimage ?: pending?.preimage,
                amount = transaction.amount,
                feePaid = transaction.fee,
                mintUrl = transaction.mintUrl ?: pending?.mintUrl.orEmpty(),
                paymentMethod = transaction.paymentMethod ?: pending?.paymentMethod,
                request = transaction.invoice ?: pending?.request,
                settlement = MeltSettlement.Settled,
            )
            SendStatus.Sent(details.withMeltResult(result), result, meltQuoteId = quoteId)
        }
        TransactionStatus.Failed, TransactionStatus.Expired -> SendStatus.Failed(
            details = details.resolvingFailed(),
            message = MeltPaymentRecoveryException(quoteId, null, unresolved = false).walletMessage,
        )
    }
}
