package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainDirection
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.Onchain.OnchainTransaction
import com.cashu.me.Core.Rails.Onchain.onchainActivityId
import com.cashu.me.Core.Rails.Onchain.railBalance
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.OnchainRailDetails
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction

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
    ): WalletState {
        val network = onchain.network
        if (!onchain.isAvailable || network == null) return state
        val spendable = onchain.railBalance().spendableSat
        val rows = onchain.transactions.map { it.toWalletTransaction(network, onchain.tipHeight, nowEpochMillis) }
        if (spendable == 0L && rows.isEmpty()) return state
        val satBalance = state.balance + spendable
        return state.copy(
            balance = satBalance,
            balancesByUnit = state.balancesByUnit + ("sat" to ((state.balancesByUnit["sat"] ?: state.balance) + spendable)),
            transactions = mergeHistory(state.transactions, rows),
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
