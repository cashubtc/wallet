package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainFeeEstimates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class FeeTierRatesTest {
    @Test
    fun `tiers take the 1, 6 and 144 block targets`() {
        val rates = FeeTierRates.from(OnchainFeeEstimates(mapOf(1 to 25.3, 2 to 20.0, 6 to 12.0, 144 to 3.0, 1008 to 1.0)))
        assertEquals(FeeTierRates(slow = 3.0, normal = 12.0, fast = 25.3), rates)
        assertEquals(25.3, rates.rate(FeeTier.Fast), 0.0)
        assertEquals(12.0, rates.rate(FeeSelection.Tier(FeeTier.Normal)), 0.0)
    }

    @Test
    fun `fast falls back to the 2 block target and missing targets use the next faster one`() {
        val rates = FeeTierRates.from(OnchainFeeEstimates(mapOf(2 to 8.0, 3 to 6.0, 25 to 2.5)))
        assertEquals(8.0, rates.fast, 0.0)
        // No 6: the closest faster target is 3.
        assertEquals(6.0, rates.normal, 0.0)
        // No 144: the closest faster target is 25.
        assertEquals(2.5, rates.slow, 0.0)
    }

    @Test
    fun `tiers never invert and never go below 1 sat per vB`() {
        val rates = FeeTierRates.from(OnchainFeeEstimates(mapOf(1 to 2.0, 6 to 5.0, 144 to 0.2)))
        assertEquals(2.0, rates.fast, 0.0)
        assertEquals(2.0, rates.normal, 0.0)
        assertEquals(1.0, rates.slow, 0.0)
    }

    @Test
    fun `no estimates uses the fallback table, marked as such`() {
        assertEquals(FeeTierRates.Fallback, FeeTierRates.from(OnchainFeeEstimates(emptyMap())))
        assertEquals(FeeTierRates.Fallback, FeeTierRates.from(OnchainFeeEstimates(mapOf(1 to Double.NaN, 0 to 4.0))))
        assertTrue(FeeTierRates.Fallback.isFallback)
        assertFalse(FeeTierRates.from(OnchainFeeEstimates(mapOf(1 to 3.0))).isFallback)
    }

    @Test
    fun `custom rates are rounded up to a tenth and floored at the relay minimum`() {
        assertEquals(1.0, FeeTierRates.normalizedRate(0.4), 0.0)
        assertEquals(3.5, FeeTierRates.normalizedRate(3.41), 0.0)
        assertEquals(7.0, FeeTierRates.Fallback.rate(FeeSelection.Custom(7.0)), 0.0)
    }

    @Test
    fun `tier hints match the review copy`() {
        assertEquals(listOf("~1 day", "~1 hr", "~10 min"), FeeTier.entries.map { it.arrivalHint })
        assertEquals(listOf(144, 6, 1), FeeTier.entries.map { it.targetBlocks })
    }
}

class Bip21Test {
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"

    @Test
    fun `an amount builds a BIP21 URI in BTC`() {
        assertEquals("bitcoin:$address?amount=0.001", Bip21.build(address, 100_000))
        assertEquals("bitcoin:$address?amount=0.00000001", Bip21.build(address, 1))
        assertEquals("bitcoin:$address?amount=21", Bip21.build(address, 2_100_000_000))
    }

    @Test
    fun `no amount is the bare address`() {
        assertEquals(address, Bip21.build(address, null))
        assertEquals(address, Bip21.build(address, 0))
    }

    @Test
    fun `URIs parse back to address and sats`() {
        assertEquals(Bip21.Parsed(address, 100_000), Bip21.parse("bitcoin:$address?amount=0.001"))
        assertEquals(Bip21.Parsed(address, 100_000), Bip21.parse("BITCOIN:$address?label=x&amount=0.001"))
        assertEquals(Bip21.Parsed(address, null), Bip21.parse("bitcoin:$address"))
        assertNull(Bip21.parse(address))
    }

    @Test
    fun `amounts with more than 8 decimals or below one sat are refused`() {
        assertNull(Bip21.satsFromBtc("0.000000001"))
        assertNull(Bip21.satsFromBtc("0"))
        assertNull(Bip21.satsFromBtc("-1"))
        assertEquals(150_000_000L, Bip21.satsFromBtc("1.5"))
    }
}
