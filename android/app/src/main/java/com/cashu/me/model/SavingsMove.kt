package com.cashu.me.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Moving money between the wallet's own two places (onchain-wallet.md §10):
// Savings → Spending pays the mint's on-chain deposit address from the BDK
// wallet, and the mint issues ecash once it sees the payment; Spending →
// Savings melts ecash to one of Savings' own addresses. One move is one
// History row, not a "Bitcoin sent" and a "Bitcoin received". iOS
// `SavingsMove.swift` parity.

/** Which way a move goes. */
@Serializable
enum class SavingsMoveDirection {
    /** Savings → Spending: an on-chain payment to a mint's deposit address. */
    @SerialName("toSpending")
    ToSpending,

    /** Spending → Savings: an on-chain melt to Savings' own address. */
    @SerialName("toSavings")
    ToSavings;

    /** The settings row and the screen's title. */
    val actionTitle: String
        get() = when (this) {
            ToSpending -> "Move to Spending"
            ToSavings -> "Move to Savings"
        }

    /** The History title and the status screen's title once done. */
    val doneTitle: String
        get() = when (this) {
            ToSpending -> "Moved to Spending"
            ToSavings -> "Moved to Savings"
        }

    /** The status screen's title while the money is on its way. */
    val pendingTitle: String
        get() = when (this) {
            ToSpending -> "Moving to Spending"
            ToSavings -> "Moving to Savings"
        }

    /** The stored name (`toSpending`, `toSavings`), the same as iOS. */
    val raw: String
        get() = when (this) {
            ToSpending -> "toSpending"
            ToSavings -> "toSavings"
        }
}

/**
 * The wallet's own record of one move, the link between its two legs. It is
 * written before any money leaves ([State.Committed]), so a move cut off by a
 * crash or a relaunch is still known and never sent twice.
 */
@Serializable
data class SavingsMoveRecord(
    val id: String,
    val direction: SavingsMoveDirection,
    val mintUrl: String,
    /** Savings → Spending: the mint quote; Spending → Savings: the melt quote. */
    val quoteId: String,
    /**
     * Savings → Spending: the mint's deposit address; Spending → Savings:
     * Savings' own address the mint pays.
     */
    val address: String,
    /** What the move sends; 0 while a draft. */
    val amount: Long = 0,
    val createdAtEpochMillis: Long,
    val state: State = State.Draft,
    /**
     * The Savings transaction: set once signed (Savings → Spending) or once
     * seen arriving (Spending → Savings).
     */
    val txid: String? = null,
) {
    @Serializable
    enum class State {
        /**
         * Savings → Spending only: the mint's deposit quote exists and is on
         * the review. Nothing was sent. The quote is kept out of History and
         * out of Receive, and a later move at the same mint reuses it.
         */
        @SerialName("draft")
        Draft,

        /** The payment was started. From here the record is never dropped. */
        @SerialName("committed")
        Committed,

        /** The melt ended without paying (Spending → Savings). */
        @SerialName("failed")
        Failed,
    }

    companion object {
        /**
         * Records kept. Old finished moves fall back to reading as their two
         * legs, which History still collapses by address.
         */
        const val LIMIT = 500
    }
}

/**
 * Mint quotes that belong to a move in any state. Receive never hands one out
 * as its deposit address.
 */
val List<SavingsMoveRecord>.moveMintQuoteIds: Set<String>
    get() = filter { it.direction == SavingsMoveDirection.ToSpending }.mapTo(HashSet()) { it.quoteId }

/**
 * Insert or replace by id, newest first, dropping the oldest finished records
 * past [SavingsMoveRecord.LIMIT]. Committed ones are never dropped.
 */
fun List<SavingsMoveRecord>.upserting(record: SavingsMoveRecord): List<SavingsMoveRecord> {
    val records = ArrayList<SavingsMoveRecord>(size + 1)
    records += record
    filterTo(records) { it.id != record.id }
    while (records.size > SavingsMoveRecord.LIMIT) {
        val index = records.indexOfLast { it.state != SavingsMoveRecord.State.Committed }
        if (index < 0) break
        records.removeAt(index)
    }
    return records
}

/** What a History row for a move carries beyond the shared fields. */
data class SavingsMoveDetails(
    val direction: SavingsMoveDirection,
    val mintUrl: String?,
    /** The mint quote (to Spending) or melt quote (to Savings), when known. */
    val quoteId: String? = null,
    /** The Savings transaction, once known. */
    val txid: String?,
    /** `OnchainNetwork.raw`, when known. */
    val network: String?,
    /** The Savings transaction's confirmations (0 while unconfirmed or unknown). */
    val confirmations: Int,
    /** The Savings transaction is known (sent, or seen arriving). */
    val isTransactionKnown: Boolean,
    /**
     * Savings → Spending: the Bitcoin network's fee for the Savings payment.
     * Spending → Savings: the mint's fee for paying out (its network fee).
     */
    val networkFee: Long,
    /** What the mint kept when it issued less than arrived. */
    val mintFee: Long,
    /**
     * The confirmations the move waits for: the mint's (to Spending), one (to
     * Savings). Null when the mint doesn't say.
     */
    val requiredConfirmations: Int? = null,
    /** "View in block explorer", when the network has one. */
    val explorerUrl: String? = null,
)

/**
 * The amount limits a mint advertises for on-chain minting (NUT-04, a
 * deposit) and melting (NUT-05, a payout) in sat. Moving between Spending and
 * Savings checks them before asking the mint for a quote. A null bound means
 * the mint sets none. iOS `OnchainSatLimits` parity.
 */
@Serializable
data class OnchainSatLimits(
    val mintMin: Long? = null,
    val mintMax: Long? = null,
    val meltMin: Long? = null,
    val meltMax: Long? = null,
)
