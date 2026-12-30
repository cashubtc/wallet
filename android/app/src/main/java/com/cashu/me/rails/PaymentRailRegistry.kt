package com.cashu.me.rails

import com.cashu.me.rails.cashu.CashuPaymentRail
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.onchain.OnchainRailState
import com.cashu.me.wallet.WalletState
import kotlinx.coroutines.CoroutineScope
import com.cashu.me.rails.move.SavingsMoveService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** One rail as routing sees it at a glance. */
data class RailStatus(val isAvailable: Boolean, val spendableSat: Long)

/**
 * Holds the rails and what they add up to (§3): one balance and one history
 * for the whole wallet, plus the router screens ask which rail pays what.
 * Leaving a rail out, or adding one later, changes the list here, not screens.
 */
class PaymentRailRegistry(
    val cashu: CashuPaymentRail,
    /** Null where the on-chain rail is not built (it never is in previews). */
    val onchain: OnchainPaymentRail?,
    walletState: StateFlow<WalletState>,
    scope: CoroutineScope,
    /** Moves between Savings and Spending, and their records for History (§10). Null without Savings. */
    val moves: SavingsMoveService? = null,
) {
    val rails: List<PaymentRail> = listOfNotNull(cashu, onchain)

    val router = PaymentRouter { rails }

    /**
     * Each rail's availability and spendable balance: what Send's amount step
     * and routing read, as one value screens can observe.
     */
    val statuses: StateFlow<Map<PaymentRailID, RailStatus>> = combine(rails.map { rail ->
        combine(rail.isAvailable, rail.balance) { available, balance -> rail.id to RailStatus(available, balance.spendableSat) }
    }) { pairs -> pairs.toMap() }
        .stateIn(scope, SharingStarted.Eagerly, rails.associate { it.id to RailStatus(it.isAvailable.value, it.balance.value.spendableSat) })

    private val onchainState: StateFlow<OnchainRailState>? = onchain?.state

    /** Sum of the available rails. */
    val balance: StateFlow<RailBalance> = combine(rails.map { rail ->
        combine(rail.balance, rail.isAvailable) { balance, available -> if (available) balance else RailBalance.Zero }
    }) { balances -> balances.fold(RailBalance.Zero, RailBalance::plus) }
        .stateIn(scope, SharingStarted.Eagerly, RailBalance.Zero)

    /** Every rail's normalized history, newest first. */
    val activity: StateFlow<List<RailActivity>> = combine(rails.map { it.activity }) { lists ->
        UnifiedWallet.mergeActivity(lists.toList())
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * The wallet as Home, History and the transaction detail show it: the
     * ecash state with the on-chain rail's spendable balance added to the sat
     * balance and its transactions merged into the one history.
     */
    val unifiedWalletState: StateFlow<WalletState> = if (onchainState == null) {
        walletState
    } else {
        // Each move between Savings and Spending is one row, not its two legs.
        val moveRecords = moves?.records ?: MutableStateFlow(emptyList())
        combine(walletState, onchainState, moveRecords) { wallet, onchain, records ->
            UnifiedWallet.merge(wallet, onchain, moves = records)
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            UnifiedWallet.merge(walletState.value, onchainState.value, moves = moveRecords.value),
        )
    }

    val isOnchainAvailable: Boolean get() = onchain?.state?.value?.isAvailable == true

    suspend fun refreshAll() {
        rails.forEach { it.refresh() }
    }
}
