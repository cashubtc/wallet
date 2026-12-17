package com.cashu.me.ui.send

import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailSendResult
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnchainSendFlowTest {
    private val address = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

    @Test
    fun `a BIP21 amount pre-fills the amount step, which stays editable`() {
        val resolution = resolveSendDestination("bitcoin:$address?amount=0.002", emptyList())
        resolution as SendDestinationResolution.Melt
        assertTrue(resolution.decoded is PaymentRequestDecodeResult.Onchain)
        // The amount step still opens: the amount is a suggestion, not fixed.
        assertTrue(resolution.requiresAmountEntry)
        assertNull(resolution.knownAmount)
        assertEquals(200_000L, resolution.prefillAmountSats)

        val context = UnifiedSendAmountEntry.context(preferredPrimary = "sats", btcPrice = 0.0)
        val raw = UnifiedSendAmountEntry.rawForSats(resolution.prefillAmountSats!!, context)
        assertEquals(200_000L, UnifiedSendAmountEntry.amountSats(raw, context))

        val destination = PaymentDestination.from(resolution.request, resolution.decoded)
        // The mint is quoted with what was entered, the BIP21 URI.
        assertEquals(
            PaymentDestination.BitcoinAddress(address, amountSat = 200_000, raw = "bitcoin:$address?amount=0.002"),
            destination,
        )
    }

    @Test
    fun `a bare address or an amountless URI leaves the keypad empty`() {
        val bare = resolveSendDestination(address, emptyList()) as SendDestinationResolution.Melt
        assertNull(bare.prefillAmountSats)
        val uri = resolveSendDestination("bitcoin:$address?label=Shop", emptyList()) as SendDestinationResolution.Melt
        assertNull(uri.prefillAmountSats)
    }

    @Test
    fun `the sent face shows what was broadcast`() {
        val sending = onchainSendPaymentDetails(address, amountSat = 30_000, feeSat = 282)
        val result = RailSendResult(PaymentRailID.Onchain, amountSat = 30_000, feeSat = 250, txid = "t", explorerUrl = null)
        val sent = onchainSendPaymentDetails(result, sending)
        val values = sent.rows.associate { it.key to it.value }
        assertEquals(SendPaymentDetailValue.Sats(250), values[SendPaymentDetailKey.NetworkFee])
        assertEquals(SendPaymentDetailValue.Sats(30_250), values[SendPaymentDetailKey.Total])
        // The 8…6 cut, as on the review's To header and the receipt.
        assertEquals(SendPaymentDetailValue.Text("tb1qw508…xpjzsx"), values[SendPaymentDetailKey.Destination])
    }

    @Test
    fun `mint and wallet on-chain rows read the same`() {
        val mintWithdrawal = WalletTransaction(
            id = "m1",
            amount = 1_000,
            dateEpochMillis = 0,
            type = TransactionType.Outgoing,
            kind = TransactionKind.Onchain,
            status = TransactionStatus.Completed,
        )
        val mintDeposit = mintWithdrawal.copy(id = "m2", type = TransactionType.Incoming)
        assertEquals("Bitcoin sent", TransactionDisplay.title(mintWithdrawal))
        assertEquals("Bitcoin received", TransactionDisplay.title(mintDeposit))
    }

    @Test
    fun `a shortfall blocks Continue only when no other rail can pay`() {
        val short = UnifiedSendAmountValidation.InsufficientBalance
        // Private off with the switch on review: go on, the mint may pay.
        assertTrue(UnifiedSendAmountEntry.canContinue(short, anotherRailCanPay = true))
        // Only one rail can pay: the shortfall stops here.
        assertEquals(false, UnifiedSendAmountEntry.canContinue(short, anotherRailCanPay = false))
        assertTrue(UnifiedSendAmountEntry.canContinue(UnifiedSendAmountValidation.Valid, anotherRailCanPay = false))
        assertEquals(false, UnifiedSendAmountEntry.canContinue(UnifiedSendAmountValidation.Empty, anotherRailCanPay = true))
    }
}
