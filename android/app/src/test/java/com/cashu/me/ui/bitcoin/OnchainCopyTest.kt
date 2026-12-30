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
    fun `Settings names the sources Spending and Savings, with short row titles`() {
        assertEquals("Spending", sourceName(PaymentPrivacy.Private))
        assertEquals("Savings", sourceName(PaymentPrivacy.Standard))
        assertEquals("Savings", SavingsSettingsTitle)
        assertEquals(listOf("Pay from", "Receive to"), RouteDefault.entries.map { it.title })
        assertEquals("Rescan wallet?", SavingsCopy.RescanTitle)
        assertEquals("Checks the blockchain again for this wallet's payments.", SavingsCopy.RescanMessage)
        assertEquals("Deep rescan", SavingsCopy.DeepRescan)
        assertEquals("Connected · block 850,000", SavingsCopy.connected(850_000))
    }

    @Test
    fun `Last updated says when, in short words`() {
        val now = 1_800_000_000_000L
        assertEquals("Updating…", savingsLastUpdated(updating = true, lastSyncEpochMillis = now, nowEpochMillis = now))
        assertEquals("Not yet", savingsLastUpdated(updating = false, lastSyncEpochMillis = null, nowEpochMillis = now))
        assertEquals("Just now", savingsLastUpdated(false, now - 59_000, now))
        assertEquals("2 min ago", savingsLastUpdated(false, now - 2 * 60_000, now))
        assertEquals("3 hr ago", savingsLastUpdated(false, now - 3 * 3_600_000, now))
        assertEquals("1 day ago", savingsLastUpdated(false, now - 25 * 3_600_000, now))
        assertEquals("2 days ago", savingsLastUpdated(false, now - 49 * 3_600_000, now))
        assertEquals("a clock running behind reads as now", "Just now", savingsLastUpdated(false, now + 5_000, now))
    }

    @Test
    fun `payments start from Spending by default, in each direction`() {
        // The remembered values default to Spending (the mint), as on iOS.
        assertEquals(PaymentPrivacy.Private, SettingsState().sendPrivacyPreference)
        assertEquals(PaymentPrivacy.Private, SettingsState().receivePrivacyPreference)
        assertTrue(SettingsState().sendPrivacyPreference.isPrivate)
    }

    @Test
    fun `receive copy names a request with an amount, else the address`() {
        assertEquals("Copied Bitcoin address", OnchainReceiveCopy.toast("bc1qaddress"))
        assertEquals("Copied payment request", OnchainReceiveCopy.toast("bitcoin:bc1qaddress?amount=0.0001"))
        assertTrue(OnchainReceiveCopy.isPaymentRequest("BITCOIN:BC1QADDRESS?amount=1"))
    }

    @Test
    fun `custom fee entry accepts sensible rates only`() {
        assertEquals(3.0, parseCustomFeeRate("3").getOrThrow(), 0.0)
        // Whole sat/vB only, as on iOS.
        assertTrue(parseCustomFeeRate("2.5").isFailure)
        assertTrue(parseCustomFeeRate("2,5").isFailure)
        assertTrue(parseCustomFeeRate("0").isFailure)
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
        assertEquals("the Coins screen's switch says Frozen", "Unconfirmed · tb1qw508…xpjzsx", coinSubtitle(coin, sayFrozen = false))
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
        // A fractional floor rounds up to the next whole rate.
        assertTrue(parseCustomFeeRate("3", minimumRate = 3.4).isFailure)
        assertEquals(4.0, parseCustomFeeRate("4", minimumRate = 3.4).getOrThrow(), 0.0)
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
