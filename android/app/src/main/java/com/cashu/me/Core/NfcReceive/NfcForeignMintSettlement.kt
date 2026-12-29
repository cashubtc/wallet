package com.cashu.me.Core.NfcReceive

import com.cashu.me.Core.AppLogger
import com.cashu.me.Models.MintUrlIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.cashu.me.Core.CDK.CdkGatewayUnavailable
import com.cashu.me.Core.CDK.ForeignNfcSettlement
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.MeltConfirmOptions
import org.cashudevkit.PaymentMethod
import org.cashudevkit.QuoteState
import org.cashudevkit.ReceiveOptions
import org.cashudevkit.SplitTarget
import org.cashudevkit.Token
import org.cashudevkit.TransactionDirection
import org.cashudevkit.Wallet
import org.cashudevkit.WalletRepository
import org.cashudevkit.WalletSqliteDatabase
import org.cashudevkit.proofsTotalAmount
import java.util.UUID

/** A foreign-mint payment whose ecash this wallet has already claimed at its own mint. */
internal data class ClaimedForeignPayment(
    val amount: Long,
    val transactionId: String,
    val fee: Long,
    val sourceMintUrl: String,
)

/**
 * Moves a claimed payment to the settlement mint with [convert], which calls its argument with the
 * amount on its way once the source mint has paid.
 *
 * Claiming is the payment: from then on the payer cannot take the ecash back, so a conversion that
 * fails changes where the money is, never whether it was received. Reporting it as failed would ask
 * the payer to pay twice.
 */
internal suspend fun settleClaimedForeignPayment(
    claimed: ClaimedForeignPayment,
    settlementMintUrl: String,
    onConversionFailed: (Throwable) -> Unit = {},
    convert: suspend (onSourcePaid: (Long) -> Unit) -> ForeignNfcSettlement,
): ForeignNfcSettlement {
    var amountOnItsWay: Long? = null
    return try {
        convert { amountOnItsWay = it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        onConversionFailed(e)
        val pending = amountOnItsWay
        ForeignNfcSettlement(
            amountReceived = pending ?: claimed.amount,
            transactionId = claimed.transactionId,
            feePaid = claimed.fee,
            sourceMintUrl = claimed.sourceMintUrl,
            settlementMintUrl = if (pending == null) claimed.sourceMintUrl else settlementMintUrl,
        )
    }
}

/** CDK implementation of Numo-style foreign-mint settlement. */
internal suspend fun settleForeignNfcTokenWithCdk(
    repository: WalletRepository,
    database: WalletSqliteDatabase,
    tokenString: String,
    settlementMintUrl: String,
): ForeignNfcSettlement {
    val token = Token.decode(tokenString)
    val sourceMint = normalizeMint(token.mintUrl().url)
    val targetMint = normalizeMint(settlementMintUrl)
    require(sourceMint != targetMint) { "Source and settlement mint are the same." }
    validateForeignMintUrl(sourceMint, allowLocalTestHost = isLocalTestMintUrl(targetMint))
    require(token.unit() == CurrencyUnit.Sat) { "Foreign-mint conversion supports sat tokens only." }
    val gross = token.value().value.toLong()
    require(gross > 1L) { "Payment is too small to convert." }

    // Secure the incoming token through CDK's receive/swap saga first. Melt
    // compensation assumes its inputs already belong to this wallet and returns
    // them to Unspent, including after a restart before confirmation.
    repository.createWallet(org.cashudevkit.MintUrl(sourceMint), CurrencyUnit.Sat, null)
    val sourceWallet = repository.getWallet(org.cashudevkit.MintUrl(sourceMint), CurrencyUnit.Sat)
    val targetWallet = repository.getWallet(org.cashudevkit.MintUrl(targetMint), CurrencyUnit.Sat)
    val earlierClaims = sourceWallet.listTransactions(TransactionDirection.INCOMING).map { it.id.hex }.toSet()
    val received = sourceWallet.receive(
        token,
        ReceiveOptions(SplitTarget.None, emptyList(), emptyList(), emptyMap()),
    ).value.toLong()
    val receiveFee = gross - received
    val claimed = ClaimedForeignPayment(
        amount = received,
        transactionId = runCatching { sourceWallet.listTransactions(TransactionDirection.INCOMING) }
            .getOrNull()
            ?.firstOrNull { it.id.hex !in earlierClaims }
            ?.id?.hex
            // Only the record is missing: the ecash is here all the same.
            ?: "claim-${UUID.randomUUID()}",
        fee = receiveFee,
        sourceMintUrl = sourceMint,
    )
    return settleClaimedForeignPayment(
        claimed = claimed,
        settlementMintUrl = targetMint,
        onConversionFailed = { AppLogger.wallet.error("Claimed payment was not moved to the settlement mint", it) },
    ) { onSourcePaid ->
        convertClaimedPayment(database, sourceWallet, targetWallet, claimed, gross, targetMint, onSourcePaid)
    }
}

private suspend fun convertClaimedPayment(
    database: WalletSqliteDatabase,
    sourceWallet: Wallet,
    targetWallet: Wallet,
    claimed: ClaimedForeignPayment,
    gross: Long,
    targetMint: String,
    onSourcePaid: (Long) -> Unit,
): ForeignNfcSettlement {
    val received = claimed.amount
    val receiveFee = claimed.fee
    val existingTransactionIds = targetWallet.listTransactions(TransactionDirection.INCOMING)
        .map { it.id.hex }
        .toSet()
    val maximumFee = kotlin.math.ceil(gross * 0.05).toLong().coerceAtLeast(1L)
    val estimateAmount = gross - maximumFee
    require(estimateAmount > 0) { "Payment is too small after the conversion fee limit." }

    val estimateQuote = targetWallet.mintQuote(PaymentMethod.Bolt11, Amount(estimateAmount.toULong()), null, null)
    val estimateMelt = try {
        sourceWallet.meltQuote(PaymentMethod.Bolt11, estimateQuote.request, null, null)
    } finally {
        runCatching { database.removeMintQuote(estimateQuote.id) }
    }
    val reserveU = estimateMelt.feeReserve.value
    require(reserveU <= Long.MAX_VALUE.toULong()) {
        "Foreign mint fee exceeds the 5% safety limit."
    }
    val reserve = reserveU.toLong()
    require(receiveFee <= maximumFee && reserve <= maximumFee - receiveFee) {
        "Foreign mint fee exceeds the 5% safety limit."
    }

    val minimumOverhead = kotlin.math.ceil(gross * 0.005).toLong().coerceAtLeast(1L)
    require(received > reserve && received - reserve > minimumOverhead) {
        "Payment is too small after conversion fees."
    }
    val targetAmount = received - reserve - minimumOverhead
    val targetQuote = targetWallet.mintQuote(PaymentMethod.Bolt11, Amount(targetAmount.toULong()), null, null)
    val prepared = try {
        val meltQuote = sourceWallet.meltQuote(PaymentMethod.Bolt11, targetQuote.request, null, null)
        val meltAmountU = meltQuote.amount.value
        val meltReserveU = meltQuote.feeReserve.value
        require(
            meltAmountU <= received.toULong() &&
                meltReserveU <= received.toULong() - meltAmountU,
        ) {
            "Foreign mint requires more ecash than was received."
        }
        val prepared = sourceWallet.prepareMelt(meltQuote.id)
        // Selection may include larger proofs from an existing source balance. Its
        // change is retained, but this receipt must cover all of the actual costs.
        val feeBudget = minOf(received - meltAmountU.toLong(), maximumFee - receiveFee)
        val reserveCost = meltReserveU
        if (feeBudget < 0 || reserveCost > feeBudget.toULong() ||
            prepared.inputFeeWithoutSwap().value > feeBudget.toULong() - reserveCost
        ) {
            withContext(NonCancellable) { prepared.cancel() }
            throw CdkGatewayUnavailable("Foreign mint fee exceeds the conversion budget.")
        }
        prepared
    } catch (e: Throwable) {
        // Nobody will pay this invoice: don't leave it behind as a pending receive.
        withContext(NonCancellable) { runCatching { database.removeMintQuote(targetQuote.id) } }
        throw e
    }
    val finalized = prepared.confirmWithOptions(MeltConfirmOptions(skipSwap = true))
    require(finalized.state == QuoteState.PAID) { "Foreign mint did not settle the payment." }
    onSourcePaid(targetAmount)

    var checked = targetWallet.checkMintQuote(targetQuote.id)
    for (attempt in 0 until 20) {
        if (checked.state == QuoteState.PAID || checked.state == QuoteState.ISSUED) break
        delay(500)
        checked = targetWallet.checkMintQuote(targetQuote.id)
    }
    val credited = when (checked.state) {
        QuoteState.PAID -> proofsTotalAmount(
            targetWallet.mintUnified(targetQuote.id, SplitTarget.None, null),
        ).value.toLong()
        QuoteState.ISSUED -> targetAmount
        else -> throw CdkGatewayUnavailable("Settlement mint has not credited the paid quote yet.")
    }
    val transactionId = targetWallet.listTransactions(TransactionDirection.INCOMING)
        .firstOrNull { it.id.hex !in existingTransactionIds && it.quoteId == targetQuote.id }
        ?.id?.hex
        ?: throw CdkGatewayUnavailable("CDK did not record the NFC settlement transaction.")
    return ForeignNfcSettlement(
        amountReceived = credited,
        transactionId = transactionId,
        // The difference also includes change kept at the source mint.
        // Include the receive swap as well as the melt's actual cost.
        feePaid = finalized.feePaid.value.let { feeU ->
            if (feeU > (Long.MAX_VALUE - receiveFee).toULong()) Long.MAX_VALUE else receiveFee + feeU.toLong()
        },
        sourceMintUrl = claimed.sourceMintUrl,
        settlementMintUrl = targetMint,
    )
}

private fun normalizeMint(url: String): String = MintUrlIdentity.normalized(url)
