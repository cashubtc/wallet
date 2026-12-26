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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendStatusSettlementTest {
    @Test
    fun processingPaymentStaysUntilTheLedgerHasAFinalOutcome() {
        val processing = SendStatus.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        assertEquals(QuoteId, processing.awaitedMeltQuoteId)
        assertNull(processing.resolvedBy(emptyList()))
        assertNull(processing.resolvedBy(listOf(melt(TransactionStatus.Pending))))
        // Another payment's outcome is not this one's.
        assertNull(processing.resolvedBy(listOf(melt(TransactionStatus.Failed, quoteId = "other"))))
    }

    @Test
    fun processingPaymentThatTheMintFailsMovesToTheFailureFace() {
        val processing = SendStatus.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        val resolved = processing.resolvedBy(listOf(melt(TransactionStatus.Failed)))

        resolved as SendStatus.Failed
        assertEquals(ImmediateFailure, resolved.message)
        assertEquals("Payment failed", resolved.message.title)
        assertFalse(resolved.message.awaitsMintConfirmation)
        assertTrue(resolved.message.retryNeedsFreshQuote)
        assertNull(resolved.awaitedMeltQuoteId)
    }

    @Test
    fun paymentWaitingForTheMintMovesToTheFailureFaceOnceFailed() {
        val waiting = SendStatus.Failed(
            details = Details.resolvingFailed(),
            message = MeltPaymentRecoveryException(QuoteId, null, unresolved = true).walletMessage,
            meltQuoteId = QuoteId,
        )
        assertTrue(waiting.message.awaitsMintConfirmation)
        assertEquals(QuoteId, waiting.awaitedMeltQuoteId)

        val resolved = waiting.resolvedBy(listOf(melt(TransactionStatus.Failed)))

        resolved as SendStatus.Failed
        assertEquals(ImmediateFailure, resolved.message)
        assertEquals("Payment failed", resolved.message.title)
        assertTrue(resolved.message.retryNeedsFreshQuote)
    }

    @Test
    fun paymentWaitingForTheMintMovesToTheSuccessFaceOncePaid() {
        val waiting = SendStatus.Failed(
            details = Details.resolvingFailed(),
            message = MeltPaymentRecoveryException(QuoteId, null, unresolved = true).walletMessage,
            meltQuoteId = QuoteId,
        )

        val resolved = waiting.resolvedBy(listOf(melt(TransactionStatus.Completed, fee = 2)))

        resolved as SendStatus.Sent
        assertEquals(MeltSettlement.Settled, resolved.result?.settlement)
        assertEquals(2L, resolved.result?.feePaid)
        assertNull(resolved.awaitedMeltQuoteId)
    }

    @Test
    fun processingPaymentThatSettlesShowsTheFinalFee() {
        val processing = SendStatus.Sent(Details, pendingResult(), meltQuoteId = QuoteId)

        val resolved = processing.resolvedBy(listOf(melt(TransactionStatus.Completed, fee = 1)))

        resolved as SendStatus.Sent
        assertEquals(MeltSettlement.Settled, resolved.result?.settlement)
        assertEquals("preimage", resolved.result?.preimage)
        assertEquals(SendPaymentFee.Sats(1), resolved.details?.fee)
    }

    @Test
    fun finalStatusesAreNotFollowed() {
        val settled = SendStatus.Sent(Details, pendingResult().copy(settlement = MeltSettlement.Settled), QuoteId)
        val failed = SendStatus.Failed(Details, WalletMessage("Mint unavailable."), meltQuoteId = QuoteId)

        assertNull(settled.awaitedMeltQuoteId)
        assertNull(failed.awaitedMeltQuoteId)
        assertNull(settled.resolvedBy(listOf(melt(TransactionStatus.Failed))))
        // Nothing has been sent yet, so there is nothing to follow.
        assertNull(SendStatus.Sending(Details).awaitedMeltQuoteId)
        assertNull(SendStatus.Quoting.awaitedMeltQuoteId)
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
