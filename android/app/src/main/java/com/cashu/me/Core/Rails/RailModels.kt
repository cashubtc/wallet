package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainFeeEstimates
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
import kotlin.math.ceil

/** What one rail holds, in sat. */
data class RailBalance(
    /** Spendable now: what the home balance adds up. */
    val spendableSat: Long = 0,
    /** On its way in, not yet spendable (unconfirmed receipts). */
    val pendingIncomingSat: Long = 0,
    /** On its way out, already gone from [spendableSat]. */
    val pendingOutgoingSat: Long = 0,
) {
    operator fun plus(other: RailBalance) = RailBalance(
        spendableSat = spendableSat + other.spendableSat,
        pendingIncomingSat = pendingIncomingSat + other.pendingIncomingSat,
        pendingOutgoingSat = pendingOutgoingSat + other.pendingOutgoingSat,
    )

    companion object {
        val Zero = RailBalance()
    }
}

enum class RailActivityDirection { Incoming, Outgoing }

enum class RailActivityStatus { Pending, Completed, Failed }

/** One normalized history item of a rail. */
data class RailActivity(
    val id: String,
    val railId: PaymentRailID,
    val direction: RailActivityDirection,
    val amountSat: Long,
    val feeSat: Long,
    val timestampEpochMillis: Long,
    val status: RailActivityStatus,
    /** On-chain: confirmations so far (0 while unconfirmed). */
    val confirmations: Int? = null,
    val blockHeight: Int? = null,
    /** On-chain: where it went, or our address that received it. */
    val counterparty: String? = null,
    val txid: String? = null,
    val feeRateSatPerVb: Double? = null,
    val canSpeedUp: Boolean = false,
)

/**
 * The fee choices on the on-chain Review (§5): Slow / Normal / Fast, each a
 * confirmation target and the arrival hint the Arrives row and the Speed
 * sheet show.
 */
enum class FeeTier(
    val title: String,
    val targetBlocks: Int,
    val arrivalHint: String,
    /** Spoken form of [arrivalHint]. */
    val spokenArrivalHint: String,
) {
    Slow("Slow", 144, "~1 day", "about a day"),
    Normal("Normal", 6, "~1 hr", "about an hour"),
    Fast("Fast", 1, "~10 min", "about 10 minutes");

    companion object {
        /** The Speed sheet's order. */
        val fastestFirst: List<FeeTier> = listOf(Fast, Normal, Slow)
    }
}

/** A fee picked on Review: a tier, or a custom sat/vB rate. */
sealed interface FeeSelection {
    data class Tier(val tier: FeeTier) : FeeSelection
    data class Custom(val satPerVb: Double) : FeeSelection
}

/** sat/vB for each tier, never below the 1 sat/vB relay floor and never inverted. */
data class FeeTierRates(
    val slow: Double,
    val normal: Double,
    val fast: Double,
    /**
     * The server gave no estimates (or couldn't be reached), so these are
     * [Fallback]'s standard rates. The UI says so next to the fee.
     */
    val isFallback: Boolean = false,
) {
    fun rate(tier: FeeTier): Double = when (tier) {
        FeeTier.Slow -> slow
        FeeTier.Normal -> normal
        FeeTier.Fast -> fast
    }

    fun rate(selection: FeeSelection): Double = when (selection) {
        is FeeSelection.Tier -> rate(selection.tier)
        is FeeSelection.Custom -> normalizedRate(selection.satPerVb)
    }

    /**
     * The tiers for replacing a transaction that paid [originalSatPerVb]:
     * each at least [FeeRateRules.minimumSpeedUpRate], so every choice can
     * actually replace it even when the estimates are flat (mutinynet's are
     * all ~1 sat/vB). Unknown original: the tiers as they are.
     */
    fun forSpeedUp(originalSatPerVb: Double?): FeeTierRates {
        val floor = FeeRateRules.minimumSpeedUpRate(originalSatPerVb) ?: return this
        return copy(
            slow = slow.coerceAtLeast(floor),
            normal = normal.coerceAtLeast(floor),
            fast = fast.coerceAtLeast(floor),
        )
    }

    companion object {
        const val MinimumRate = 1.0
        /** Cap matching iOS (`OnchainFeeEstimates.maximumRateSatPerVb`), preventing overflow or runaway fees. */
        const val MaximumRate = 10_000.0

        /**
         * Standard rates used only when the server gives no estimates
         * (regtest, or an outage); always shown with [isFallback]'s note.
         */
        val Fallback = FeeTierRates(slow = 1.0, normal = 2.0, fast = 5.0, isFallback = true)

        /**
         * Maps a server's target → sat/vB table onto the tiers. Fast takes the
         * 1- or 2-block estimate, Normal 6 and Slow 144; a missing target uses
         * the nearest faster one the server gave. The tiers are then made
         * monotonic (Slow ≤ Normal ≤ Fast) and rounded up to 0.1 sat/vB.
         */
        fun from(estimates: OnchainFeeEstimates): FeeTierRates {
            val table = estimates.byTarget.filter { (target, rate) -> target > 0 && rate.isFinite() && rate > 0 }
            if (table.isEmpty()) return Fallback
            fun at(target: Int): Double {
                table[target]?.let { return it }
                // The closest faster target is the conservative choice.
                val faster = table.keys.filter { it < target }.maxOrNull()
                if (faster != null) return table.getValue(faster)
                return table.getValue(table.keys.min())
            }
            val fast = normalizedRate(table[1] ?: table[2] ?: at(1))
            val normal = normalizedRate(at(FeeTier.Normal.targetBlocks)).coerceAtMost(fast)
            val slow = normalizedRate(at(FeeTier.Slow.targetBlocks)).coerceAtMost(normal)
            return FeeTierRates(slow = slow, normal = normal, fast = fast)
        }

        /** At least [MinimumRate], at most [MaximumRate], rounded up to one decimal place. */
        fun normalizedRate(satPerVb: Double): Double {
            if (!satPerVb.isFinite()) return MinimumRate
            val clamped = satPerVb.coerceIn(MinimumRate, MaximumRate)
            // The epsilon keeps binary noise (25.3 * 10 = 253.00000000000003)
            // from rounding a whole tenth up.
            return (ceil(clamped * 10.0 - 1e-9) / 10.0).coerceIn(MinimumRate, MaximumRate)
        }
    }
}

/** Fee-rate rules shared by Review, Speed up and the rails. */
object FeeRateRules {
    /** Bitcoin Core's default incremental relay fee: what a replacement must add per vbyte. */
    const val IncrementalRelayRate = 1.0

    /**
     * The lowest rate that can replace (RBF, BIP125) a transaction paying
     * [originalSatPerVb]: its rate plus the incremental relay fee, rounded up
     * to a tenth. Null when the original rate is unknown.
     */
    fun minimumSpeedUpRate(originalSatPerVb: Double?): Double? {
        val original = originalSatPerVb?.takeIf { it.isFinite() && it > 0 } ?: return null
        return FeeTierRates.normalizedRate(original + IncrementalRelayRate)
    }
}

/** A send as Review describes it to a rail. */
data class RailSendRequest(
    val destination: PaymentDestination.BitcoinAddress,
    val amountSat: Long,
    val sendMax: Boolean,
    val fee: FeeSelection,
    /** Null spends automatically. */
    val coins: List<OnchainOutpoint>? = null,
)

/** A previewed, not yet signed, send. */
data class RailSendQuote(
    val request: RailSendRequest,
    val amountSat: Long,
    val feeSat: Long,
    val feeRateSatPerVb: Double,
    /** On-chain: the coins the reviewed transaction spends; sending spends exactly these. */
    val inputs: List<OnchainOutpoint> = emptyList(),
) {
    val totalSat: Long get() = amountSat + feeSat
}

/** A broadcast transaction: what was actually sent, and where to follow it. */
data class RailSendResult(
    val railId: PaymentRailID,
    val amountSat: Long,
    val feeSat: Long,
    val txid: String?,
    val explorerUrl: String?,
) : RailPaymentDetail

/** What Receive shows: the address, and the URI the QR, Copy and Share carry. */
data class RailReceiveRequest(
    val address: String,
    val uri: String,
    val amountSat: Long?,
)
