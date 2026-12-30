package com.cashu.me.rails.move

import com.cashu.me.model.MintInfo
import com.cashu.me.model.SavingsMoveDirection

/** The mint's own limits on an on-chain deposit or payout (iOS `SavingsMoveLimits`). */
data class SavingsMoveLimits(
    val minimum: Long? = null,
    val maximum: Long? = null,
) {
    /** The short inline message for an amount outside the limits, else null. */
    fun problem(amount: Long, format: (Long) -> String): String? {
        if (amount <= 0) return null
        if (minimum != null && minimum > 0 && amount < minimum) {
            return "Less than this mint's minimum of ${format(minimum)}."
        }
        if (maximum != null && maximum > 0 && amount > maximum) {
            return "More than this mint's maximum of ${format(maximum)}."
        }
        return null
    }

    companion object {
        fun of(mint: MintInfo, direction: SavingsMoveDirection): SavingsMoveLimits {
            val limits = mint.onchainSat
            return when (direction) {
                SavingsMoveDirection.ToSpending -> SavingsMoveLimits(limits?.mintMin, limits?.mintMax)
                SavingsMoveDirection.ToSavings -> SavingsMoveLimits(limits?.meltMin, limits?.meltMax)
            }
        }
    }
}
