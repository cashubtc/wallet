package com.cashu.me.ui.send

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Wallet.WalletMessage
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.send.SendFlow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendStatusSettlementTest {
    @Test
    fun processingPaymentStaysUntilTheLedgerHasAFinalOutcome() {
        val processing = Step.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        assertEquals(QuoteId, processing.awaitedMeltQuoteId)
        assertNull(processing.resolvedBy(emptyList()))
        assertNull(processing.resolvedBy(listOf(melt(TransactionStatus.Pending))))
        // Another payment's outcome is not this one's.
        assertNull(processing.resolvedBy(listOf(melt(TransactionStatus.Failed, quoteId = "other"))))
    }

    @Test
    fun processingPaymentThatTheMintFailsMovesToTheFailureFace() {
        val processing = Step.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        val resolved = processing.resolvedBy(listOf(melt(TransactionStatus.Failed)))

        resolved as Step.Failed
        assertEquals(ImmediateFailure, resolved.failure.message)
        assertEquals("Payment failed", resolved.failure.message.title)
        assertFalse(resolved.failure.message.awaitsMintConfirmation)
        assertTrue(resolved.failure.message.retryNeedsFreshQuote)
        assertNull(resolved.awaitedMeltQuoteId)
    }

    @Test
    fun paymentWaitingForTheMintMovesToTheFailureFaceOnceFailed() {
        val waiting = Step.Failed(
            details = Details.resolvingFailed(),
            failure = SendFailure(
                MeltPaymentRecoveryException(QuoteId, null, unresolved = true).walletMessage,
                awaitedQuoteId = QuoteId,
            ),
        )
        assertTrue(waiting.failure.message.awaitsMintConfirmation)
        assertEquals(QuoteId, waiting.awaitedMeltQuoteId)

        val resolved = waiting.resolvedBy(listOf(melt(TransactionStatus.Failed)))

        resolved as Step.Failed
        assertEquals(ImmediateFailure, resolved.failure.message)
        assertEquals("Payment failed", resolved.failure.message.title)
        assertTrue(resolved.failure.message.retryNeedsFreshQuote)
    }

    @Test
    fun paymentWaitingForTheMintMovesToTheSuccessFaceOncePaid() {
        val waiting = Step.Failed(
            details = Details.resolvingFailed(),
            failure = SendFailure(
                MeltPaymentRecoveryException(QuoteId, null, unresolved = true).walletMessage,
                awaitedQuoteId = QuoteId,
            ),
        )

        val resolved = waiting.resolvedBy(listOf(melt(TransactionStatus.Completed, fee = 2)))

        resolved as Step.Sent
        assertEquals(MeltSettlement.Settled, resolved.result?.settlement)
        assertEquals(2L, resolved.result?.feePaid)
        assertNull(resolved.awaitedMeltQuoteId)
    }

    @Test
    fun processingPaymentThatSettlesShowsTheFinalFee() {
        val processing = Step.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        val resolved = processing.resolvedBy(listOf(melt(TransactionStatus.Completed, fee = 1)))

        resolved as Step.Sent
        assertEquals(MeltSettlement.Settled, resolved.result?.settlement)
        assertEquals("preimage", resolved.result?.preimage)
        assertEquals(
            SendPaymentDetailValue.Sats(1),
            resolved.details.rows.first { it.key == SendPaymentDetailKey.NetworkFee }.value,
        )
    }

    @Test
    fun finalStatusesAreNotFollowed() {
        val settled = Step.Sent(Details, pendingResult().copy(settlement = MeltSettlement.Settled), QuoteId)
        val failed = Step.Failed(Details, SendFailure(WalletMessage("Mint unavailable."), awaitedQuoteId = QuoteId))

        assertNull(settled.awaitedMeltQuoteId)
        assertNull(failed.awaitedMeltQuoteId)
        assertNull(settled.resolvedBy(listOf(melt(TransactionStatus.Failed))))
    }

    private fun pendingResult() = MeltPaymentResult(
        preimage = "preimage",
        amount = 50,
        feePaid = 5,
        mintUrl = Mint.url,
        paymentMethod = PaymentMethodKind.Bolt11,
        settlement = MeltSettlement.Pending,
    )

    private fun melt(
        status: TransactionStatus,
        quoteId: String = QuoteId,
        fee: Long = 0,
    ) = WalletTransaction(
        id = "tx-$quoteId",
        amount = 50,
        type = TransactionType.Outgoing,
        kind = TransactionKind.Lightning,
        dateEpochMillis = 0,
        status = status,
        mintUrl = Mint.url,
        fee = fee,
        quoteId = quoteId,
        paymentMethod = PaymentMethodKind.Bolt11,
    )

    private companion object {
        const val QuoteId = "melt-quote"
        val Mint = MintInfo(url = "https://mint.example", name = "Testnut", balance = 100)
        val Details = buildSendPaymentDetails(
            rail = LockedRail.Melt("lnbc1invoice", PaymentRequestDecodeResult.Bolt11(50, null), 50),
            cashuRoute = null,
            amountSats = 50,
            mint = Mint,
            meltQuote = MeltQuoteInfo(
                id = QuoteId,
                mintUrl = Mint.url,
                amount = 50,
                feeReserve = 5,
                paymentMethod = PaymentMethodKind.Bolt11,
                state = MeltQuoteState.Unpaid,
                expiryEpochSeconds = null,
            ),
        )
        val ImmediateFailure =
            MeltPaymentRecoveryException(QuoteId, null, unresolved = false).walletMessage
    }
}
