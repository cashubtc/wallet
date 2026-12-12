package com.cashu.me.ui.send

import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailSendResult
import com.cashu.me.Models.MeltPaymentResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** A Bitcoin address's status rows read the same whichever rail paid (onchain-wallet.md §8). */
class BitcoinSendDetailsTest {
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val order = listOf(
        SendPaymentDetailKey.Amount,
        SendPaymentDetailKey.Destination,
        SendPaymentDetailKey.NetworkFee,
        SendPaymentDetailKey.Total,
        SendPaymentDetailKey.From,
    )

    private fun mint() = bitcoinSendPaymentDetails(
        address, 10_000,
        SendPaymentDetailValue.Sats(900, isUpperBound = true),
        SendPaymentDetailValue.Sats(10_900, excludesMintFees = true),
        "Spending · Big",
    )

    private fun onchain() = bitcoinSendPaymentDetails(
        address, 10_000, SendPaymentDetailValue.Sats(281), SendPaymentDetailValue.Sats(10_281), "Savings",
    )

    @Test
    fun `both rails list the same rows in the same order`() {
        assertEquals(order, mint().keys)
        assertEquals(order, onchain().keys)
        assertEquals(mint().rows.map { it.label }, onchain().rows.map { it.label })
        // The source is named in From; there is no "Private" row.
        assertEquals(SendPaymentDetailValue.Text("Spending · Big"), mint().rows.last().value)
        assertEquals(SendPaymentDetailValue.Text("Savings"), onchain().rows.last().value)
        assertEquals(order, onchainSendPaymentDetails(address, 10_000, 281).keys)
    }

    @Test
    fun `To shows the address in the 8…6 cut, whichever rail pays`() {
        val shown = SendPaymentDetailValue.Text("bc1qcr8t…306fyu")
        assertEquals(shown, mint().rows.first { it.key == SendPaymentDetailKey.Destination }.value)
        assertEquals(shown, onchain().rows.first { it.key == SendPaymentDetailKey.Destination }.value)
        // The broadcast's rows keep it.
        val sent = onchainSendPaymentDetails(
            RailSendResult(PaymentRailID.Onchain, amountSat = 10_000, feeSat = 250, txid = "a".repeat(64), explorerUrl = null),
            onchain(),
        )
        assertEquals(shown, sent.rows.first { it.key == SendPaymentDetailKey.Destination }.value)
    }

    @Test
    fun `the mint's result keeps the rows and the Total label`() {
        val paid = mint().withMeltResult(MeltPaymentResult(preimage = null, amount = 10_000, feePaid = 600, mintUrl = "https://big.example"))
        assertEquals(order, paid.keys)
        assertEquals("Total", paid.rows.first { it.key == SendPaymentDetailKey.Total }.label)
    }

    @Test
    fun `the broadcast adds its transaction id at the end, after the shared rows`() {
        val sent = onchainSendPaymentDetails(
            RailSendResult(PaymentRailID.Onchain, amountSat = 10_000, feeSat = 250, txid = "a".repeat(64), explorerUrl = null),
            onchain(),
        )
        assertEquals(order + SendPaymentDetailKey.TransactionId, sent.keys)
        assertEquals(SendPaymentDetailValue.Sats(250), sent.rows.first { it.key == SendPaymentDetailKey.NetworkFee }.value)
        assertEquals(SendPaymentDetailValue.Sats(10_250), sent.rows.first { it.key == SendPaymentDetailKey.Total }.value)
    }
}
