package com.cashu.me.Core.Rails.Cashu

import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Models.OnchainMeltFeeOption

/**
 * The mint's on-chain melt `fee_options` as Review's Speed tiers
 * (docs/product/onchain-wallet.md §8): by `estimated_blocks`, ≤ 2 is Fast,
 * ≤ 12 Normal, anything slower Slow. Tiers the mint doesn't offer aren't
 * listed; a lone option selects its own tier.
 */
object MintOnchainFeeTiers {
    fun tier(estimatedBlocks: Int): FeeTier = when {
        estimatedBlocks <= 2 -> FeeTier.Fast
        estimatedBlocks <= 12 -> FeeTier.Normal
        else -> FeeTier.Slow
    }

    /** The tiers the mint offers. */
    fun offered(options: List<OnchainMeltFeeOption>): Set<FeeTier> =
        options.mapTo(LinkedHashSet()) { tier(it.estimatedBlocks) }

    /**
     * The option a quote for [tier] takes ([selectIndex]'s choice), so the
     * Speed sheet names the reserve that picking the tier gives. Null when
     * the mint doesn't offer the tier.
     */
    fun option(options: List<OnchainMeltFeeOption>, tier: FeeTier): OnchainMeltFeeOption? =
        options.filter { tier(it.estimatedBlocks) == tier }.minByOrNull { it.feeReserve }

    /**
     * Which option to quote: for [preferred], the cheapest option in that
     * tier; with no tier asked for, or one the mint doesn't offer, the mint's
     * first option (what Send has always taken). Null when there is none.
     */
    fun selectIndex(options: List<OnchainMeltFeeOption>, preferred: FeeTier?): Int? {
        if (options.isEmpty()) return null
        if (preferred == null) return 0
        return options.withIndex()
            .filter { tier(it.value.estimatedBlocks) == preferred }
            .minByOrNull { it.value.feeReserve }
            ?.index
            ?: 0
    }
}
