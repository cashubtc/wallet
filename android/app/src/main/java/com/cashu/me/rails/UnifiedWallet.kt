package com.cashu.me.rails

import com.cashu.me.rails.onchain.OnchainDirection
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.rails.onchain.OnchainRailState
import com.cashu.me.rails.onchain.OnchainTransaction
import com.cashu.me.rails.onchain.onchainActivityId
import com.cashu.me.rails.onchain.railBalance
import com.cashu.me.wallet.WalletState
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.model.OnchainRailDetails
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.rails.move.SavingsMoveProjection
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction

/**
 * One balance and one history across rails (docs/product/onchain-wallet.md §2).
 * Pure, so the aggregation and ordering rules are unit tested.
 */
object UnifiedWallet {

    /**
     * Adds the on-chain rail to the ecash wallet state. The sat balance gains
     * the rail's spendable balance (confirmed + own unconfirmed change);
     * incoming unconfirmed value stays out and shows as a pending row.
     */
    fun merge(
        state: WalletState,
        onchain: OnchainRailState,
        nowEpochMillis: Long = System.currentTimeMillis(),
        /** Moves between Savings and Spending: each becomes one History row (§10). */
        moves: List<SavingsMoveRecord> = emptyList(),
    ): WalletState {
        val network = onchain.network.takeIf { onchain.isAvailable }
        val spendable = if (network != null) onchain.railBalance().spendableSat else 0L
        val rows = network?.let { open ->
            onchain.transactions.map { it.toWalletTransaction(open, onchain.tipHeight, nowEpochMillis) }
        }.orEmpty()
        if (spendable == 0L && rows.isEmpty() && moves.isEmpty()) return state
        val transactions = if (moves.isEmpty()) {
            mergeHistory(state.transactions, rows)
        } else {
            SavingsMoveProjection.project(
                cashu = state.transactions,
                onchain = rows,
                records = moves,
                network = network ?: onchain.network,
                mintConfirmations = { url ->
                    state.mints.firstOrNull { MintUrlIdentity.normalized(it.url) == MintUrlIdentity.normalized(url) }
                        ?.onchainMintConfirmations
                },
            )
        }
        if (spendable == 0L) return state.copy(transactions = transactions)
        val satBalance = state.balance + spendable
        return state.copy(
            balance = satBalance,
            balancesByUnit = state.balancesByUnit + ("sat" to ((state.balancesByUnit["sat"] ?: state.balance) + spendable)),
            transactions = transactions,
        )
    }

    /**
     * Newest first. Ties keep the ecash rows' own order ahead of on-chain
     * rows, so merging never reshuffles what the wallet already listed.
     */
    fun mergeHistory(ecash: List<WalletTransaction>, onchain: List<WalletTransaction>): List<WalletTransaction> {
        if (onchain.isEmpty()) return ecash
        val existing = ecash.mapTo(HashSet()) { it.id }
        return (ecash + onchain.filter { it.id !in existing }).sortedByDescending { it.dateEpochMillis }
    }

    fun mergeActivity(lists: List<List<RailActivity>>): List<RailActivity> =
        lists.flatten().distinctBy { it.railId.raw + it.id }.sortedByDescending { it.timestampEpochMillis }

    /** "2 of 3 confirmations", or null once settled. */
    fun confirmationsNote(confirmations: Int): String? =
        if (confirmations < OnchainRailDetails.SettledConfirmations) {
            "$confirmations of ${OnchainRailDetails.SettledConfirmations} confirmations"
        } else {
            null
        }
}

/** An on-chain rail transaction as a history row (kind Onchain, Private: No). */
fun OnchainTransaction.toWalletTransaction(
    network: OnchainNetwork,
    tipHeight: Int,
    nowEpochMillis: Long,
): WalletTransaction {
    val confirmations = confirmations(tipHeight)
    return WalletTransaction(
        id = onchainActivityId(txid),
        amount = amountSat,
        type = if (direction == OnchainDirection.Incoming) TransactionType.Incoming else TransactionType.Outgoing,
        kind = TransactionKind.Onchain,
        dateEpochMillis = timestampEpochMillis(nowEpochMillis),
        status = if (isConfirmed) TransactionStatus.Completed else TransactionStatus.Pending,
        // One word until the first confirmation, like a Spending deposit;
        // the confirmation count lives in the receipt, not in History.
        statusNote = if (isConfirmed) null else "Pending",
        // The detail's "To"/"From" row; History searches it like an address.
        invoice = counterpartyAddress,
        preimage = txid,
        fee = feeSat ?: 0,
        unit = "sat",
        onchainRail = OnchainRailDetails(
            txid = txid,
            network = network.raw,
            confirmations = confirmations,
            blockHeight = confirmationHeight,
            feeRateSatPerVb = feeRateSatPerVb,
            canSpeedUp = canSpeedUp,
            explorerUrl = network.explorerTransactionUrl(txid),
        ),
    )
}
