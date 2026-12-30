package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Core.Rails.FeeRateRules
import java.io.File

/**
 * In-memory [OnchainWalletService] for JVM tests and previews: no BDK, no
 * network. Tests script its balance, history and fee table and read back what
 * the rail asked of it.
 */
class FakeOnchainWalletService(
    override val network: OnchainNetwork = OnchainNetwork.Signet,
    override val server: OnchainChainServer = OnchainChainServer.Esplora("https://example.invalid/api"),
    var balance: OnchainBalance = OnchainBalance.Zero,
    var history: List<OnchainTransaction> = emptyList(),
    var tip: Int = 0,
    var fees: OnchainFeeEstimates = OnchainFeeEstimates(mapOf(1 to 20.0, 6 to 10.0, 144 to 2.0)),
    var utxoList: List<OnchainUtxo> = emptyList(),
    var addresses: ArrayDeque<String> = ArrayDeque(listOf("tb1qexampleaddress0000000000000000000000000")),
    /** Events the next [sync] reports. */
    var pendingEvents: List<OnchainWalletEvent> = emptyList(),
    var neverSynced: Boolean = true,
    var failSync: OnchainWalletException? = null,
) : OnchainWalletService {
    val syncCalls = mutableListOf<Boolean>()
    /** The stop gap of each full scan, rescans included. */
    val fullScanStopGaps = mutableListOf<Int>()
    val sentDrafts = mutableListOf<OnchainSendDraft>()
    val frozen = mutableSetOf<String>()
    var closed = false
        private set
    var opened = false
        private set

    override suspend fun open(): Boolean {
        opened = true
        closed = false
        return neverSynced
    }

    override suspend fun sync(fullScan: Boolean, stopGap: Int): OnchainSyncReport {
        if (closed) throw OnchainWalletException.Closed()
        failSync?.let { throw it }
        syncCalls += fullScan
        if (fullScan) fullScanStopGaps += stopGap
        neverSynced = false
        val events = pendingEvents
        pendingEvents = emptyList()
        return OnchainSyncReport(events = events, tipHeight = tip, wasFullScan = fullScan)
    }

    override suspend fun balance(): OnchainBalance = balance
    override suspend fun transactions(): List<OnchainTransaction> = history
    override suspend fun tipHeight(): Int = tip
    override suspend fun nextReceiveAddress(): String = addresses.first()
    override suspend fun isValidAddress(address: String): Boolean = network.accepts(address)
    override suspend fun feeEstimates(): OnchainFeeEstimates = fees

    /** vsize of every fake transaction; change it to make a rebuilt payment cost more. */
    var vsize: Int = FakeVsize

    /** Set to fail the next broadcasts this way; null broadcasts succeed. */
    var broadcastFailure: OnchainBroadcastPolicy.Failure? = null

    /** False: asking the server whether it has a transaction fails too. */
    var serverReachable: Boolean = true

    /** Transactions the server has (broadcasts it accepted, or scripted). */
    val serverTransactions = mutableSetOf<String>()

    /** Every broadcast attempt, by txid, in order. */
    val broadcastAttempts = mutableListOf<String>()

    private data class Reservation(val inputs: List<OnchainOutpoint>, val amountSat: Long, val feeSat: Long)

    /** Signed payments recorded before broadcast: their coins are spent. */
    private val reservations = linkedMapOf<String, Reservation>()
    private var nextTxid = 0

    val reservedTxids: Set<String> get() = reservations.keys

    private fun reservedInputs(): Set<String> = reservations.values.flatMap { it.inputs }.mapTo(HashSet()) { it.id }

    /** Coins automatic selection may spend: not frozen, not untrusted, not reserved. */
    private suspend fun spendableCoins(): List<OnchainUtxo> {
        val reserved = reservedInputs()
        return utxos().filter { it.isSpendable && it.outpoint.id !in reserved }
    }

    override suspend fun preview(draft: OnchainSendDraft): OnchainSendPreview {
        if (!network.accepts(draft.address)) throw OnchainWalletException.InvalidAddress()
        val fee = (draft.feeRateSatPerVb * vsize).toLong()
        if (utxoList.isEmpty()) {
            // Balance-only scripting: one synthetic coin worth the spendable balance.
            val available = balance.spendableSat
            val amount = if (draft.sendMax) available - fee else draft.amountSat
            if (amount <= 0 || amount + fee > available) {
                throw OnchainWalletException.InsufficientFunds(neededSat = draft.amountSat + fee, availableSat = available)
            }
            return OnchainSendPreview(amount, fee, draft.feeRateSatPerVb, listOf(OnchainOutpoint("a".repeat(64), 0)))
        }
        val spendable = spendableCoins()
        val chosen = draft.coins?.let { wanted ->
            val byId = utxos().associateBy { it.outpoint.id }
            wanted.map { outpoint ->
                val coin = byId[outpoint.id] ?: throw OnchainWalletException.CoinsUnavailable()
                if (!coin.isSpendable || outpoint.id in reservedInputs()) throw OnchainWalletException.CoinsUnavailable()
                coin
            }
        } ?: if (draft.sendMax) {
            spendable
        } else {
            val picked = mutableListOf<OnchainUtxo>()
            for (coin in spendable.sortedByDescending { it.amountSat }) {
                if (picked.sumOf { it.amountSat } >= draft.amountSat + fee) break
                picked += coin
            }
            picked
        }
        val available = chosen.sumOf { it.amountSat }
        val amount = if (draft.sendMax) available - fee else draft.amountSat
        if (amount <= 0 || amount + fee > available) {
            throw OnchainWalletException.InsufficientFunds(
                neededSat = draft.amountSat + fee,
                availableSat = spendable.sumOf { it.amountSat },
            )
        }
        return OnchainSendPreview(amount, fee, draft.feeRateSatPerVb, chosen.map { it.outpoint })
    }

    private var onBroadcastReserved: ((String) -> Unit)? = null

    override fun setOnBroadcastReserved(listener: ((String) -> Unit)?) {
        onBroadcastReserved = listener
    }

    override suspend fun send(draft: OnchainSendDraft): OnchainBroadcast {
        val built = try {
            preview(draft)
        } catch (unavailable: OnchainWalletException.CoinsUnavailable) {
            if (draft.maxFeeSat != null) throw OnchainWalletException.QuoteChanged()
            throw unavailable
        }
        OnchainSendGuard.verify(draft, built.amountSat, built.feeSat)
        sentDrafts += draft
        val txid = (nextTxid++).toString(16).padStart(64, 'f')
        reservations[txid] = Reservation(built.inputs, built.amountSat, built.feeSat)
        onBroadcastReserved?.invoke(txid)
        return broadcast(txid)
    }

    override suspend fun confirmBroadcast(txid: String): OnchainBroadcast {
        val reservation = reservations[txid]
        if (!serverReachable) throw OnchainWalletException.PossiblySent(txid)
        if (txid in serverTransactions) {
            return OnchainBroadcast(txid, reservation?.amountSat ?: 0, reservation?.feeSat ?: 0)
        }
        // Released (or never ours): nothing to resend.
        if (reservation == null) throw OnchainWalletException.BroadcastRejected()
        return broadcast(txid)
    }

    private fun broadcast(txid: String): OnchainBroadcast {
        val reservation = checkNotNull(reservations[txid])
        broadcastAttempts += txid
        val failure = broadcastFailure
        if (failure == null) {
            serverTransactions += txid
            return OnchainBroadcast(txid = txid, amountSat = reservation.amountSat, feeSat = reservation.feeSat)
        }
        val known = if (serverReachable) txid in serverTransactions else null
        return when (OnchainBroadcastPolicy.resolve(failure, known)) {
            OnchainBroadcastPolicy.Resolution.Sent ->
                OnchainBroadcast(txid = txid, amountSat = reservation.amountSat, feeSat = reservation.feeSat)
            OnchainBroadcastPolicy.Resolution.Release -> {
                reservations.remove(txid)
                throw OnchainWalletException.BroadcastRejected()
            }
            OnchainBroadcastPolicy.Resolution.PossiblySent -> throw OnchainWalletException.PossiblySent(txid)
        }
    }

    override suspend fun previewSpeedUp(txid: String, feeRateSatPerVb: Double): OnchainSendPreview {
        val original = history.firstOrNull { it.txid == txid && it.canSpeedUp } ?: throw OnchainWalletException.NotReplaceable()
        val floor = FeeRateRules.minimumSpeedUpRate(original.feeRateSatPerVb)
        if (floor != null && feeRateSatPerVb < floor) throw OnchainWalletException.FeeTooLow(floor)
        return OnchainSendPreview(original.amountSat, (feeRateSatPerVb * vsize).toLong(), feeRateSatPerVb)
    }

    override suspend fun speedUp(txid: String, feeRateSatPerVb: Double, maxFeeSat: Long?): OnchainBroadcast {
        val preview = previewSpeedUp(txid, feeRateSatPerVb)
        if (maxFeeSat != null && preview.feeSat > maxFeeSat) throw OnchainWalletException.QuoteChanged()
        val replacementTxid = "e".repeat(64)
        onBroadcastReserved?.invoke(replacementTxid)
        val failure = broadcastFailure
        if (failure == OnchainBroadcastPolicy.Failure.Rejected) throw OnchainWalletException.BroadcastRejected()
        if (failure == OnchainBroadcastPolicy.Failure.Unknown) throw OnchainWalletException.PossiblySent(replacementTxid)
        return OnchainBroadcast(txid = replacementTxid, amountSat = preview.amountSat, feeSat = preview.feeSat)
    }

    override suspend fun utxos(): List<OnchainUtxo> {
        // A reserved payment's coins are spent, as BDK's `listUnspent` says.
        val reserved = reservedInputs()
        return utxoList.filter { it.outpoint.id !in reserved }.map { it.copy(isFrozen = it.outpoint.id in frozen) }
    }

    override suspend fun setFrozen(outpoint: OnchainOutpoint, frozen: Boolean) {
        if (frozen) this.frozen += outpoint.id else this.frozen -= outpoint.id
    }

    override suspend fun publicDescriptors(): OnchainPublicDescriptors = OnchainPublicDescriptors(
        external = "wpkh([00000000/84'/1'/0']tpubFAKE/0/*)#fakechk0",
        change = "wpkh([00000000/84'/1'/0']tpubFAKE/1/*)#fakechk1",
    )

    override suspend fun rescan(stopGap: Int): OnchainSyncReport = sync(fullScan = true, stopGap = stopGap)

    override suspend fun close() {
        closed = true
    }

    companion object {
        /** A one-input, two-output P2WPKH spend. */
        const val FakeVsize = 141
    }
}

/** Hands out [FakeOnchainWalletService]s and records what was created. */
class FakeOnchainWalletServiceFactory(
    private val make: (OnchainNetwork, OnchainChainServer) -> FakeOnchainWalletService = { network, server ->
        FakeOnchainWalletService(network = network, server = server)
    },
) : OnchainWalletServiceFactory {
    val created = mutableListOf<FakeOnchainWalletService>()
    var connectionHeight: Int = 100

    override fun create(
        network: OnchainNetwork,
        server: OnchainChainServer,
        databaseFile: File?,
        mnemonic: () -> String?,
    ): OnchainWalletService = make(network, server).also { created += it }

    override suspend fun testConnection(server: OnchainChainServer, expectedNetwork: OnchainNetwork?): Int = connectionHeight
}
