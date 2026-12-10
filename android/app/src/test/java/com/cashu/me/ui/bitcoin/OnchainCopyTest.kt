package com.cashu.me.ui.bitcoin

import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import com.cashu.me.Core.Rails.Onchain.OnchainPublicDescriptors
import com.cashu.me.Core.Rails.Onchain.OnchainUtxo
import com.cashu.me.Core.Rails.Onchain.SpeedUpAvailability
import com.cashu.me.Core.Rails.Onchain.speedUpAvailability
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.SettingsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnchainCopyTest {
    @Test
    fun `the Private row explains the consequence of each state`() {
        assertEquals("Paid through your mint as ecash", privatePaymentSupportingText(true, PrivatePaymentContext.Send))
        assertEquals(
            "Sent on-chain. Visible on the blockchain",
            privatePaymentSupportingText(false, PrivatePaymentContext.Send),
        )
        assertEquals("Received as ecash at your mint", privatePaymentSupportingText(true, PrivatePaymentContext.Receive))
        assertEquals(
            "Your own address. Visible on the blockchain",
            privatePaymentSupportingText(false, PrivatePaymentContext.Receive),
        )
    }

    @Test
    fun `payments start private by default`() {
        // The remembered value defaults to Private (the mint), as on iOS.
        assertTrue(SettingsState().privatePaymentsDefault)
        assertEquals(PaymentPrivacy.Private, PaymentPrivacy.of(SettingsState().privatePaymentsDefault))
        assertEquals(
            PaymentPrivacy.Standard,
            PaymentPrivacy.of(SettingsState(privatePaymentsDefault = false).privatePaymentsDefault),
        )
    }

    @Test
    fun `custom fee entry accepts sensible rates only`() {
        assertEquals(2.5, parseCustomFeeRate("2.5").getOrThrow(), 0.0)
        assertEquals(2.5, parseCustomFeeRate("2,5").getOrThrow(), 0.0)
        assertTrue(parseCustomFeeRate("0.5").isFailure)
        assertTrue(parseCustomFeeRate("").isFailure)
        assertTrue(parseCustomFeeRate("5000").isFailure)
    }

    @Test
    fun `coin rows say frozen, confirmations and a short address`() {
        val coin = OnchainUtxo(
            outpoint = OnchainOutpoint("a".repeat(64), 0),
            amountSat = 1_000,
            address = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx",
            confirmations = 0,
            isFrozen = true,
            isChange = false,
        )
        assertEquals("Frozen · Unconfirmed · tb1qw508…xpjzsx", coinSubtitle(coin))
        assertEquals("3 confirmations · tb1qw508…xpjzsx", coinSubtitle(coin.copy(isFrozen = false, confirmations = 3)))
    }

    @Test
    fun `the exported descriptor is watch-only text`() {
        val text = exportedDescriptorText(
            OnchainPublicDescriptors(external = "wpkh([f/84'/1'/0']tpubX/0/*)#a", change = "wpkh([f/84'/1'/0']tpubX/1/*)#b"),
        )
        assertEquals(2, text.lines().size)
        assertFalse(text.contains("prv"))
    }

    @Test
    fun `no fee rate is shown before estimates load, and standard rates say so`() {
        val normal = com.cashu.me.Core.Rails.FeeSelection.Tier(com.cashu.me.Core.Rails.FeeTier.Normal)
        assertEquals("~1 hr", feeSelectionHint(normal, rates = null))
        assertEquals("~1 hr · 12 sat/vB", feeSelectionHint(normal, com.cashu.me.Core.Rails.FeeTierRates(3.0, 12.0, 25.0)))
        assertEquals(null, feeRatesNote(rates = null, failed = false))
        assertEquals(null, feeRatesNote(com.cashu.me.Core.Rails.FeeTierRates(3.0, 12.0, 25.0), failed = false))
        assertTrue(feeRatesNote(com.cashu.me.Core.Rails.FeeTierRates.Fallback, failed = true)!!.startsWith("Couldn't load network fee estimates"))
        assertTrue(feeRatesNote(com.cashu.me.Core.Rails.FeeTierRates.Fallback, failed = false)!!.contains("no fee estimates"))
    }

    @Test
    fun `a custom speed up rate must beat the original`() {
        assertEquals(3.0, parseCustomFeeRate("3", minimumRate = 3.0).getOrThrow(), 0.0)
        assertEquals(
            "To speed this up, choose at least 3 sat/vB.",
            parseCustomFeeRate("2", minimumRate = 3.0).exceptionOrNull()?.message,
        )
    }

    @Test
    fun `coins from others read as spendable once confirmed and can't be picked`() {
        val incoming = OnchainUtxo(OnchainOutpoint("b".repeat(64), 1), 5_000, null, confirmations = 0, isFrozen = false, isChange = false)
        assertFalse(incoming.isSpendable)
        assertEquals("Spendable once confirmed · Unconfirmed", coinSubtitle(incoming))
        assertTrue(incoming.copy(isChange = true).isSpendable)
    }

    @Test
    fun `speed up settles once the payment confirms or is replaced`() {
        val pending = com.cashu.me.Core.Rails.Onchain.OnchainTransaction(
            txid = "d".repeat(64),
            direction = com.cashu.me.Core.Rails.Onchain.OnchainDirection.Outgoing,
            amountSat = 10_000,
            feeSat = 282,
            feeRateSatPerVb = 2.0,
            confirmationHeight = null,
            confirmationTimeEpochSeconds = null,
            lastSeenEpochSeconds = 1,
            counterpartyAddress = null,
            signalsReplaceable = true,
        )
        fun state(vararg txs: com.cashu.me.Core.Rails.Onchain.OnchainTransaction) =
            com.cashu.me.Core.Rails.Onchain.OnchainRailState(transactions = txs.toList())
        val id = pending.txid
        assertEquals(SpeedUpAvailability.Available, state(pending).speedUpAvailability(id))
        assertEquals(SpeedUpAvailability.Confirmed, state(pending.copy(confirmationHeight = 100)).speedUpAvailability(id))
        assertEquals(SpeedUpAvailability.Unavailable, state().speedUpAvailability(id))
        assertEquals(SpeedUpAvailability.Unavailable, state(pending.copy(signalsReplaceable = false)).speedUpAvailability(id))
        assertEquals("Already confirmed. This payment doesn't need a higher fee.", speedUpSettledText(SpeedUpAvailability.Confirmed))
        assertEquals("This payment can't be sped up anymore.", speedUpSettledText(SpeedUpAvailability.Unavailable))
    }
}
