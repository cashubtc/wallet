package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Cashu.MintOnchainFeeTiers
import com.cashu.me.Models.OnchainMeltFeeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The mint's on-chain melt `fee_options` as Review's Speed tiers (onchain-wallet.md §8). */
class MintOnchainFeeTiersTest {
    @Test
    fun `estimated blocks map to tiers at 2 and 12`() {
        assertEquals(FeeTier.Fast, MintOnchainFeeTiers.tier(1))
        assertEquals(FeeTier.Fast, MintOnchainFeeTiers.tier(2))
        assertEquals(FeeTier.Normal, MintOnchainFeeTiers.tier(3))
        assertEquals(FeeTier.Normal, MintOnchainFeeTiers.tier(12))
        assertEquals(FeeTier.Slow, MintOnchainFeeTiers.tier(13))
        assertEquals(FeeTier.Slow, MintOnchainFeeTiers.tier(144))
    }

    @Test
    fun `only the tiers the mint offers are enabled`() {
        val options = listOf(OnchainMeltFeeOption(6, 900), OnchainMeltFeeOption(144, 300))
        assertEquals(setOf(FeeTier.Normal, FeeTier.Slow), MintOnchainFeeTiers.offered(options))
        // A lone option selects its own tier.
        assertEquals(setOf(FeeTier.Fast), MintOnchainFeeTiers.offered(listOf(OnchainMeltFeeOption(1, 2_000))))
        assertEquals(emptySet<FeeTier>(), MintOnchainFeeTiers.offered(emptyList()))
    }

    @Test
    fun `a tier picks its option, the cheapest when the mint offers several`() {
        val options = listOf(
            OnchainMeltFeeOption(2, 2_000),
            OnchainMeltFeeOption(1, 3_000),
            OnchainMeltFeeOption(6, 900),
            OnchainMeltFeeOption(144, 300),
        )
        assertEquals(0, MintOnchainFeeTiers.selectIndex(options, FeeTier.Fast))
        assertEquals(2, MintOnchainFeeTiers.selectIndex(options, FeeTier.Normal))
        assertEquals(3, MintOnchainFeeTiers.selectIndex(options, FeeTier.Slow))
        // No tier asked for: the mint's first option, as Send always took.
        assertEquals(0, MintOnchainFeeTiers.selectIndex(options, null))
        // A tier the mint doesn't offer falls back to its first option.
        assertEquals(0, MintOnchainFeeTiers.selectIndex(listOf(OnchainMeltFeeOption(6, 900)), FeeTier.Fast))
        assertNull(MintOnchainFeeTiers.selectIndex(emptyList(), FeeTier.Fast))
    }
}
