package com.cashu.me.rails.move

import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.model.SavingsMoveDetails
import com.cashu.me.model.SavingsMoveDirection
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.rails.UnifiedWallet
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.requests.PaymentRequestParser

/**
 * One History row per move (onchain-wallet.md §10, iOS
 * `SavingsMoveProjection`). A move is two payments to the rails: a Savings
 * transaction and a mint's on-chain deposit (to Spending), or a mint's
 * on-chain melt and a Savings receive (to Savings). With the wallet's record
 * of the move, its legs are found by quote and transaction id; without one
 * (an older move, or Bitcoin sent by hand between the wallet's own two
 * places) by the address both legs name.
 *
 * Done rule: a move is done when the money can be spent where it went. To
 * Spending: when the mint has issued the ecash. To Savings: when the Savings
 * transaction has its first confirmation (an unconfirmed receive is not in
 * the Savings balance). Until then the row is pending.
 */
object SavingsMoveProjection {
    fun rowId(key: String): String = "move-$key"

    /**
     * [cashu] are the ecash rail's rows, [onchain] Savings' rows (each with
     * `onchainRail`); the result is the one History, newest first, with each
     * move's legs folded into its row.
     */
    fun project(
        cashu: List<WalletTransaction>,
        onchain: List<WalletTransaction>,
        records: List<SavingsMoveRecord>,
        network: OnchainNetwork?,
        mintConfirmations: (String) -> Int? = { null },
    ): List<WalletTransaction> {
        val hiddenCashu = HashSet<Int>()
        val hiddenOnchain = HashSet<Int>()
        val moves = ArrayList<WalletTransaction>()

        // Lookups, built once: History is rebuilt on every change.
        val cashuByQuote = LinkedHashMap<String, MutableList<Int>>()
        val depositsByAddress = LinkedHashMap<String, MutableList<Int>>()
        val meltsByAddress = LinkedHashMap<String, MutableList<Int>>()
        cashu.forEachIndexed { index, row ->
            row.quoteId?.let { cashuByQuote.getOrPut(it) { ArrayList() } += index }
            if (row.kind != TransactionKind.Onchain || row.transfer != null) return@forEachIndexed
            val address = addressKey(row.invoice) ?: return@forEachIndexed
            if (row.type == TransactionType.Incoming) {
                depositsByAddress.getOrPut(address) { ArrayList() } += index
            } else {
                meltsByAddress.getOrPut(address) { ArrayList() } += index
            }
        }
        val onchainByTxid = HashMap<String, Int>()
        val sendsByAddress = LinkedHashMap<String, MutableList<Int>>()
        val receivesByAddress = LinkedHashMap<String, MutableList<Int>>()
        onchain.forEachIndexed { index, row ->
            val rail = row.onchainRail ?: return@forEachIndexed
            onchainByTxid[rail.txid] = index
            // A Savings row's address is the recipient (sent) or our own (received).
            val address = addressKey(row.invoice) ?: return@forEachIndexed
            if (row.type == TransactionType.Outgoing) {
                sendsByAddress.getOrPut(address) { ArrayList() } += index
            } else {
                receivesByAddress.getOrPut(address) { ArrayList() } += index
            }
        }
        fun visibleCashu(indices: List<Int>?, predicate: (WalletTransaction) -> Boolean): List<Int> =
            indices.orEmpty().filter { it !in hiddenCashu && predicate(cashu[it]) }
        fun visibleOnchain(indices: List<Int>?, predicate: (WalletTransaction) -> Boolean): Int? =
            indices.orEmpty().firstOrNull { it !in hiddenOnchain && predicate(onchain[it]) }
        fun byTxid(txid: String): Int? = onchainByTxid[txid]?.takeIf { it !in hiddenOnchain }

        for (record in records) {
            val address = addressKey(record.address)
            when (record.direction) {
                SavingsMoveDirection.ToSpending -> {
                    val deposits = visibleCashu(cashuByQuote[record.quoteId]) { it.type == TransactionType.Incoming }
                    val payment: Int? = when {
                        record.txid != null -> byTxid(record.txid)
                        record.state != SavingsMoveRecord.State.Committed || address == null -> null
                        else -> visibleOnchain(sendsByAddress[address]) { true }
                    }
                    if (record.state == SavingsMoveRecord.State.Draft && payment == null) {
                        // A quote under review, or one a review left behind:
                        // its address was never shown. Money that reaches it
                        // anyway is a deposit like any other and keeps its row.
                        deposits.filterTo(hiddenCashu) { cashu[it].isUnfundedAddress }
                        continue
                    }
                    if (payment == null && deposits.isEmpty()) continue
                    moves += toSpendingRow(
                        key = record.id,
                        dateEpochMillis = record.createdAtEpochMillis,
                        mintUrl = record.mintUrl,
                        payment = payment?.let(onchain::get),
                        deposits = deposits.map(cashu::get),
                        fallbackAmount = record.amount,
                        fallbackTxid = record.txid,
                        network = network,
                        mintConfirmations = mintConfirmations(record.mintUrl),
                        quoteId = record.quoteId,
                    )
                    hiddenCashu += deposits
                    payment?.let(hiddenOnchain::add)
                }
                SavingsMoveDirection.ToSavings -> {
                    val byQuote = visibleCashu(cashuByQuote[record.quoteId]) {
                        it.type == TransactionType.Outgoing && it.kind == TransactionKind.Onchain
                    }
                    val byAddress = visibleCashu(address?.let(meltsByAddress::get)) { sameMint(it.mintUrl, record.mintUrl) }
                    val melt = byQuote.firstOrNull() ?: byAddress.firstOrNull()
                    val amount = melt?.let { cashu[it].amount } ?: record.amount
                    val receive: Int? = if (record.txid != null) {
                        byTxid(record.txid)
                    } else {
                        visibleOnchain(address?.let(receivesByAddress::get)) { it.amount == amount }
                    }
                    if (melt == null && receive == null) continue
                    moves += toSavingsRow(
                        key = record.id,
                        dateEpochMillis = record.createdAtEpochMillis,
                        mintUrl = record.mintUrl,
                        melt = melt?.let(cashu::get),
                        receive = receive?.let(onchain::get),
                        fallbackAmount = record.amount,
                        recordFailed = record.state == SavingsMoveRecord.State.Failed,
                        network = network,
                    )
                    melt?.let(hiddenCashu::add)
                    receive?.let(hiddenOnchain::add)
                }
            }
        }

        // Without a record: Bitcoin sent from Savings to the deposit address
        // of one of the wallet's own mint quotes, or a melt paying one of
        // Savings' own addresses.
        for ((address, sends) in sendsByAddress) {
            val deposits = depositsByAddress[address] ?: continue
            for (index in sends) {
                if (index in hiddenOnchain) continue
                val legs = visibleCashu(deposits) { true }
                if (legs.isEmpty()) break
                val row = onchain[index]
                val mintUrl = legs.firstNotNullOfOrNull { cashu[it].mintUrl }
                moves += toSpendingRow(
                    key = row.onchainRail?.txid ?: row.id,
                    dateEpochMillis = row.dateEpochMillis,
                    mintUrl = mintUrl.orEmpty(),
                    payment = row,
                    deposits = legs.map(cashu::get),
                    fallbackAmount = row.amount,
                    fallbackTxid = null,
                    network = network,
                    mintConfirmations = mintUrl?.let(mintConfirmations),
                )
                hiddenOnchain += index
                hiddenCashu += legs
            }
        }
        for ((address, melts) in meltsByAddress) {
            val receives = receivesByAddress[address] ?: continue
            for (index in melts) {
                if (index in hiddenCashu) continue
                val row = cashu[index]
                val receive = visibleOnchain(receives) { it.amount == row.amount } ?: continue
                moves += toSavingsRow(
                    key = row.id,
                    dateEpochMillis = row.dateEpochMillis,
                    mintUrl = row.mintUrl.orEmpty(),
                    melt = row,
                    receive = onchain[receive],
                    fallbackAmount = row.amount,
                    recordFailed = false,
                    network = network,
                )
                hiddenCashu += index
                hiddenOnchain += receive
            }
        }

        val cashuRows = if (hiddenCashu.isEmpty()) cashu else cashu.filterIndexed { index, _ -> index !in hiddenCashu }
        val onchainRows = onchain.filterIndexed { index, _ -> index !in hiddenOnchain }
        return UnifiedWallet.mergeHistory(cashuRows, onchainRows + moves)
    }

    private fun toSpendingRow(
        key: String,
        dateEpochMillis: Long,
        mintUrl: String,
        payment: WalletTransaction?,
        deposits: List<WalletTransaction>,
        fallbackAmount: Long,
        fallbackTxid: String?,
        network: OnchainNetwork?,
        mintConfirmations: Int?,
        quoteId: String? = null,
    ): WalletTransaction {
        val rail = payment?.onchainRail
        val amount = payment?.amount
            ?: if (fallbackAmount > 0) fallbackAmount else deposits.maxOfOrNull { it.amount } ?: 0L
        val issued = deposits.filter { it.status == TransactionStatus.Completed }
        val isDone = issued.isNotEmpty()
        val issuedAmount = issued.sumOf { it.amount }
        val mintFee = if (isDone && issuedAmount < amount) amount - issuedAmount else 0L
        val mint = mintUrl.ifEmpty { null } ?: deposits.firstOrNull()?.mintUrl
        val txid = rail?.txid ?: fallbackTxid
        val rowNetwork = rail?.network?.let(OnchainNetwork::fromRaw) ?: network
        return row(
            key = key,
            amount = amount,
            dateEpochMillis = dateEpochMillis,
            status = if (isDone) TransactionStatus.Completed else TransactionStatus.Pending,
            mintUrl = mint,
            details = SavingsMoveDetails(
                direction = SavingsMoveDirection.ToSpending,
                mintUrl = mint,
                quoteId = quoteId ?: deposits.firstNotNullOfOrNull { it.quoteId },
                txid = txid,
                network = rowNetwork?.raw,
                confirmations = rail?.confirmations ?: 0,
                isTransactionKnown = rail != null,
                networkFee = payment?.fee ?: 0L,
                mintFee = mintFee,
                requiredConfirmations = mintConfirmations,
                explorerUrl = txid?.let { rowNetwork?.explorerTransactionUrl(it) },
            ),
        )
    }

    private fun toSavingsRow(
        key: String,
        dateEpochMillis: Long,
        mintUrl: String,
        melt: WalletTransaction?,
        receive: WalletTransaction?,
        fallbackAmount: Long,
        recordFailed: Boolean,
        network: OnchainNetwork?,
    ): WalletTransaction {
        val rail = receive?.onchainRail
        val confirmations = rail?.confirmations ?: 0
        val failed = recordFailed || melt?.status == TransactionStatus.Failed || melt?.status == TransactionStatus.Expired
        val status = when {
            failed && rail == null -> TransactionStatus.Failed
            confirmations > 0 -> TransactionStatus.Completed
            else -> TransactionStatus.Pending
        }
        // An on-chain melt's payment proof is the payout's transaction id.
        val proof = melt?.preimage?.takeIf(::isTxid)
        val txid = rail?.txid ?: proof
        val rowNetwork = rail?.network?.let(OnchainNetwork::fromRaw) ?: network
        val mint = mintUrl.ifEmpty { null } ?: melt?.mintUrl
        return row(
            key = key,
            amount = melt?.amount ?: receive?.amount ?: fallbackAmount,
            dateEpochMillis = dateEpochMillis,
            status = status,
            mintUrl = mint,
            details = SavingsMoveDetails(
                direction = SavingsMoveDirection.ToSavings,
                mintUrl = mint,
                quoteId = melt?.quoteId,
                txid = txid,
                network = rowNetwork?.raw,
                confirmations = confirmations,
                isTransactionKnown = rail != null,
                networkFee = melt?.fee ?: 0L,
                mintFee = 0L,
                requiredConfirmations = 1,
                explorerUrl = txid?.let { rowNetwork?.explorerTransactionUrl(it) },
            ),
        )
    }

    private fun row(
        key: String,
        amount: Long,
        dateEpochMillis: Long,
        status: TransactionStatus,
        mintUrl: String?,
        details: SavingsMoveDetails,
    ) = WalletTransaction(
        id = rowId(key),
        amount = amount,
        type = TransactionType.Outgoing,
        kind = TransactionKind.Onchain,
        dateEpochMillis = dateEpochMillis,
        status = status,
        statusNote = if (status == TransactionStatus.Pending) "Pending" else null,
        mintUrl = mintUrl,
        preimage = details.txid,
        fee = saturatingAdd(details.networkFee, details.mintFee),
        unit = "sat",
        savingsMove = details,
    )

    /**
     * An address as both legs name it: no `bitcoin:` scheme or query,
     * lowercased (bech32 is case-insensitive). Null for nothing.
     */
    fun addressKey(value: String?): String? {
        value ?: return null
        return PaymentRequestParser.normalizeBitcoinRequest(value).lowercase().ifEmpty { null }
    }

    fun sameAddress(lhs: String?, rhs: String?): Boolean {
        val left = addressKey(lhs) ?: return false
        return left == addressKey(rhs)
    }

    internal fun sameMint(url: String?, other: String): Boolean =
        url != null && MintUrlIdentity.normalized(url) == MintUrlIdentity.normalized(other)

    /** A Bitcoin transaction id: 64 hex characters. */
    fun isTxid(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun saturatingAdd(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}

/**
 * Whether a Savings receive is a move's payout (to Savings): the user's own
 * money arriving, never a payment received. Found by its txid once the move
 * knows it, else by Savings' address and the move's amount (iOS `isPayout`).
 */
fun List<SavingsMoveRecord>.isPayout(txid: String, address: String?, amountSat: Long): Boolean = any { record ->
    if (record.direction != SavingsMoveDirection.ToSavings || record.state == SavingsMoveRecord.State.Draft) {
        return@any false
    }
    record.txid == txid ||
        SavingsMoveProjection.sameAddress(address, record.address) && (record.amount == 0L || record.amount == amountSat)
}
