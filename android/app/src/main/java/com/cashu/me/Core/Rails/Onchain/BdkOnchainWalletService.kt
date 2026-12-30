package com.cashu.me.Core.Rails.Onchain

import com.cashu.me.Core.AppLogger
import java.io.File
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bitcoindevkit.Address
import org.bitcoindevkit.Amount
import org.bitcoindevkit.BumpFeeTxBuilder
import org.bitcoindevkit.ChainPosition
import org.bitcoindevkit.CreateTxException
import org.bitcoindevkit.Descriptor
import org.bitcoindevkit.DescriptorSecretKey
import org.bitcoindevkit.Disposable
import org.bitcoindevkit.ElectrumClient
import org.bitcoindevkit.ElectrumException
import org.bitcoindevkit.EvictedTx
import org.bitcoindevkit.EsploraClient
import org.bitcoindevkit.EsploraException
import org.bitcoindevkit.FeeRate
import org.bitcoindevkit.FullScanRequest
import org.bitcoindevkit.KeychainKind
import org.bitcoindevkit.LocalOutput
import org.bitcoindevkit.LoadWithPersistException
import org.bitcoindevkit.Mnemonic
import org.bitcoindevkit.Network
import org.bitcoindevkit.NetworkKind
import org.bitcoindevkit.OutPoint
import org.bitcoindevkit.Persister
import org.bitcoindevkit.Psbt
import org.bitcoindevkit.Script
import org.bitcoindevkit.SyncRequest
import org.bitcoindevkit.Transaction
import org.bitcoindevkit.TxBuilder
import org.bitcoindevkit.Txid
import org.bitcoindevkit.UnconfirmedTx
import org.bitcoindevkit.Update
import org.bitcoindevkit.Wallet
import org.bitcoindevkit.WalletEvent
import org.bitcoindevkit.use

/**
 * Production [OnchainWalletServiceFactory]. Together with
 * [BdkOnchainWalletService] this is the only code that imports BDK
 * (`BdkImportGuardTest` enforces it).
 */
class BdkOnchainWalletServiceFactory : OnchainWalletServiceFactory {
    override fun create(
        network: OnchainNetwork,
        server: OnchainChainServer,
        databaseFile: File?,
        mnemonic: () -> String?,
    ): OnchainWalletService = BdkOnchainWalletService(network, server, databaseFile, mnemonic)

    override suspend fun testConnection(server: OnchainChainServer, expectedNetwork: OnchainNetwork?): Int =
        withContext(Dispatchers.IO) {
            try {
                BdkChainClient.open(server).use { client ->
                    if (expectedNetwork != null) {
                        val genesis = client.genesisHash()
                        if (!genesis.equals(expectedNetwork.genesisHash, ignoreCase = true)) {
                            throw OnchainWalletException.WrongNetworkServer()
                        }
                    }
                    client.height()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: OnchainWalletException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.network.error("Bitcoin server test failed", error.sanitized())
                throw OnchainWalletException.ServerUnreachable()
            }
        }
}

/**
 * The BDK wallet for one network: BIP84 (`wpkh`) descriptors from the wallet
 * seed, persisted to a per-network SQLite file that holds only public
 * descriptors and chain data. The seed is read when the wallet opens and lives
 * in BDK's signer only, in memory.
 *
 * BDK calls block, so everything runs on [Dispatchers.IO]. [walletMutex]
 * serializes wallet access; chain requests run outside it (under
 * [syncMutex]) so a long scan never holds up a fee preview. Every mutation is
 * persisted right away.
 */
class BdkOnchainWalletService internal constructor(
    override val network: OnchainNetwork,
    override val server: OnchainChainServer,
    private val databaseFile: File?,
    private val mnemonic: () -> String?,
    private val openClient: (OnchainChainServer) -> BdkChainClient = { BdkChainClient.open(it) },
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) : OnchainWalletService {

    private class Session(val wallet: Wallet, val persister: Persister) {
        fun close() {
            runCatching { wallet.destroy() }
            runCatching { persister.destroy() }
        }
    }

    private val walletMutex = Mutex()
    private val syncMutex = Mutex()
    private var session: Session? = null
    @Volatile
    private var onBroadcastReserved: ((String) -> Unit)? = null

    override fun setOnBroadcastReserved(listener: ((String) -> Unit)?) {
        onBroadcastReserved = listener
    }

    private val bdkNetwork: Network = when (network) {
        OnchainNetwork.Bitcoin -> Network.BITCOIN
        OnchainNetwork.Signet -> Network.SIGNET
        OnchainNetwork.Testnet -> Network.TESTNET
        OnchainNetwork.Regtest -> Network.REGTEST
    }
    private val networkKind: NetworkKind = if (network == OnchainNetwork.Bitcoin) NetworkKind.MAIN else NetworkKind.TEST

    override suspend fun open(): Boolean = io {
        walletMutex.withLock {
            val current = session ?: loadSession().also { session = it }
            current.wallet.latestCheckpoint().use { it.height } == 0u
        }
    }

    override suspend fun sync(fullScan: Boolean, stopGap: Int): OnchainSyncReport = io {
        syncMutex.withLock { syncLocked(fullScan, stopGap) }
    }

    private suspend fun syncLocked(fullScan: Boolean, stopGap: Int = OnchainStopGap.Standard): OnchainSyncReport {
        class Prepared(
            val owner: Session,
            val full: Boolean,
            val known: Set<String>,
            val fullRequest: FullScanRequest?,
            val syncRequest: SyncRequest?,
        )

        val prepared = walletMutex.withLock {
            val owner = requireSession()
            val wallet = owner.wallet
            // A wallet that never reached the chain scans for history first.
            val full = fullScan || wallet.latestCheckpoint().use { it.height } == 0u
            Prepared(
                owner = owner,
                full = full,
                known = knownTxids(wallet),
                fullRequest = if (full) wallet.startFullScan().use { it.build() } else null,
                syncRequest = if (full) null else wallet.startSyncWithRevealedSpks().use { it.build() },
            )
        }
        val update: Update = try {
            withClient { chain ->
                prepared.fullRequest?.let { chain.fullScan(it, stopGap) } ?: chain.sync(checkNotNull(prepared.syncRequest))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw chainError(error, "Bitcoin sync failed")
        } finally {
            Disposable.destroy(prepared.fullRequest, prepared.syncRequest)
        }
        return walletMutex.withLock {
            update.use {
                val owner = session
                if (owner == null || owner !== prepared.owner) throw OnchainWalletException.Closed()
                val wallet = owner.wallet
                val events = try {
                    wallet.applyUpdateEvents(update)
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Bitcoin sync could not be applied", error.sanitized())
                    throw OnchainWalletException.Failed()
                }
                val mapped = try {
                    events.mapNotNull { event -> mapEvent(wallet, event, prepared.known) }
                } finally {
                    Disposable.destroy(events)
                }
                persist(owner)
                OnchainSyncReport(
                    events = mapped,
                    tipHeight = wallet.latestCheckpoint().use { it.height.toInt() },
                    wasFullScan = prepared.full,
                )
            }
        }
    }

    override suspend fun balance(): OnchainBalance = withWallet { owner ->
        owner.wallet.balance().use { balance ->
            OnchainBalance(
                confirmedSat = balance.confirmed.sat(),
                trustedPendingSat = balance.trustedPending.sat(),
                untrustedPendingSat = balance.untrustedPending.sat(),
                immatureSat = balance.immature.sat(),
            )
        }
    }

    override suspend fun transactions(): List<OnchainTransaction> = withWallet { owner ->
        val wallet = owner.wallet
        val canonical = wallet.transactions()
        try {
            canonical.mapNotNull { item -> mapTransaction(wallet, item.transaction, item.chainPosition) }
                .sortedWith(
                    compareByDescending<OnchainTransaction> { !it.isConfirmed }
                        .thenByDescending { it.confirmationHeight ?: Int.MAX_VALUE }
                        .thenByDescending { it.lastSeenEpochSeconds ?: it.confirmationTimeEpochSeconds ?: 0L },
                )
        } finally {
            Disposable.destroy(canonical)
        }
    }

    override suspend fun tipHeight(): Int = withWallet { owner ->
        owner.wallet.latestCheckpoint().use { it.height.toInt() }
    }

    override suspend fun nextReceiveAddress(): String = withWallet { owner ->
        val address = owner.wallet.nextUnusedAddress(KeychainKind.EXTERNAL).use { it.address.toString() }
        persist(owner)
        address
    }

    /** The address at [index] of the receive or change keychain, without revealing it (tests). */
    internal suspend fun peekAddress(change: Boolean, index: Int): String = withWallet { owner ->
        val keychain = if (change) KeychainKind.INTERNAL else KeychainKind.EXTERNAL
        owner.wallet.peekAddress(keychain, index.toUInt()).use { it.address.toString() }
    }

    override suspend fun isValidAddress(address: String): Boolean = io {
        runCatching { parseAddress(address).use { true } }.getOrDefault(false)
    }

    override suspend fun feeEstimates(): OnchainFeeEstimates = io {
        try {
            OnchainFeeEstimates(withClient { it.feeEstimates() })
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw chainError(error, "Bitcoin fee estimates failed")
        }
    }

    override suspend fun preview(draft: OnchainSendDraft): OnchainSendPreview = withWallet { owner ->
        buildPsbt(owner.wallet, draft, sending = false).use { built ->
            try {
                OnchainSendPreview(
                    amountSat = built.recipientAmount,
                    feeSat = built.psbt.fee().toLong(),
                    feeRateSatPerVb = draft.feeRateSatPerVb,
                    inputs = built.inputs,
                )
            } finally {
                releaseChange(owner.wallet, built.psbt)
            }
        }
    }

    override suspend fun send(draft: OnchainSendDraft): OnchainBroadcast {
        val signed = withWallet { owner ->
            buildPsbt(owner.wallet, draft, sending = true).use { built ->
                try {
                    // Exactly what was reviewed, or nothing is signed.
                    OnchainSendGuard.verify(draft, built.recipientAmount, built.psbt.fee().toLong())
                    signAndReserve(owner, built.psbt, recipientAmount = built.recipientAmount)
                } catch (error: Throwable) {
                    releaseChange(owner.wallet, built.psbt)
                    throw error
                }
            }
        }
        onBroadcastReserved?.invoke(signed.txid)
        return broadcastReserved(signed)
    }

    override suspend fun confirmBroadcast(txid: String): OnchainBroadcast {
        val known = serverHasTransaction(txid) ?: throw OnchainWalletException.PossiblySent(txid)
        if (known) {
            val (amount, fee) = withWallet { owner -> paidAmounts(owner.wallet, txid) } ?: (0L to 0L)
            return OnchainBroadcast(txid = txid, amountSat = amount, feeSat = fee)
        }
        val pending = withWallet { owner -> reservedTransaction(owner, txid) }
        // A sync dropped it: the server never had it, and its coins are free
        // again. Resending it now could pay twice if they funded another payment.
        pending ?: throw OnchainWalletException.BroadcastRejected()
        return broadcastReserved(pending)
    }

    override suspend fun previewSpeedUp(txid: String, feeRateSatPerVb: Double): OnchainSendPreview =
        withWallet { owner ->
            val original = originalOutgoingAmount(owner.wallet, txid)
            bumpPsbt(owner.wallet, txid, feeRateSatPerVb).use { psbt ->
                try {
                    OnchainSendPreview(amountSat = original, feeSat = psbt.fee().toLong(), feeRateSatPerVb = feeRateSatPerVb)
                } finally {
                    releaseChange(owner.wallet, psbt)
                }
            }
        }

    override suspend fun speedUp(txid: String, feeRateSatPerVb: Double, maxFeeSat: Long?): OnchainBroadcast {
        val signed = withWallet { owner ->
            val original = originalOutgoingAmount(owner.wallet, txid)
            bumpPsbt(owner.wallet, txid, feeRateSatPerVb).use { psbt ->
                try {
                    if (maxFeeSat != null && psbt.fee().toLong() > maxFeeSat) {
                        throw OnchainWalletException.QuoteChanged()
                    }
                    signAndReserve(owner, psbt, recipientAmount = original)
                } catch (error: Throwable) {
                    releaseChange(owner.wallet, psbt)
                    throw error
                }
            }
        }
        onBroadcastReserved?.invoke(signed.txid)
        return broadcastReserved(signed)
    }

    override suspend fun utxos(): List<OnchainUtxo> = withWallet { owner ->
        val wallet = owner.wallet
        val tip = wallet.latestCheckpoint().use { it.height.toInt() }
        val locked = wallet.listLockedOutpoints().let { list ->
            try {
                list.mapTo(HashSet()) { it.key() }
            } finally {
                Disposable.destroy(list)
            }
        }
        val outputs = wallet.listUnspent()
        try {
            outputs.map { output ->
                val outpoint = OnchainOutpoint(output.outpoint.txid.toString(), output.outpoint.vout.toInt())
                val confirmations = when (val position = output.chainPosition) {
                    is ChainPosition.Confirmed -> {
                        val height = position.confirmationBlockTime.blockId.height.toInt()
                        if (tip < height) 1 else tip - height + 1
                    }
                    is ChainPosition.Unconfirmed -> 0
                }
                OnchainUtxo(
                    outpoint = outpoint,
                    amountSat = output.txout.value.sat(),
                    address = addressOf(output.txout.scriptPubkey),
                    confirmations = confirmations,
                    isFrozen = outpoint.id in locked,
                    isChange = output.keychain == KeychainKind.INTERNAL,
                )
            }.sortedWith(compareByDescending<OnchainUtxo> { it.amountSat }.thenBy { it.outpoint.id })
        } finally {
            Disposable.destroy(outputs)
        }
    }

    override suspend fun setFrozen(outpoint: OnchainOutpoint, frozen: Boolean) = withWallet { owner ->
        bdkOutpoint(outpoint).use { bdk ->
            if (frozen) owner.wallet.lockOutpoint(bdk) else owner.wallet.unlockOutpoint(bdk)
        }
        persist(owner)
    }

    override suspend fun publicDescriptors(): OnchainPublicDescriptors = withWallet { owner ->
        OnchainPublicDescriptors(
            external = owner.wallet.publicDescriptor(KeychainKind.EXTERNAL),
            change = owner.wallet.publicDescriptor(KeychainKind.INTERNAL),
        )
    }

    override suspend fun rescan(stopGap: Int): OnchainSyncReport = io {
        syncMutex.withLock {
            walletMutex.withLock { rebuildDatabaseKeepingFrozen() }
            syncLocked(fullScan = true, stopGap = stopGap)
        }
    }

    /**
     * Drops this network's chain data and opens a fresh wallet. Frozen coins
     * are a choice the user made, not chain data: they carry over.
     */
    private fun rebuildDatabaseKeepingFrozen() {
        val frozen = session?.let { lockedOutpoints(it.wallet) }.orEmpty()
        session?.close()
        session = null
        deleteDatabaseFiles()
        val fresh = loadSession()
        try {
            frozen.forEach { outpoint -> bdkOutpoint(outpoint).use { fresh.wallet.lockOutpoint(it) } }
            if (frozen.isNotEmpty()) persist(fresh)
        } catch (error: Throwable) {
            fresh.close()
            throw error
        }
        session = fresh
    }

    /** Tests: [rescan]'s database rebuild without the scan, which needs a server. */
    internal suspend fun rebuildDatabaseForTest() = io { walletMutex.withLock { rebuildDatabaseKeepingFrozen() } }

    /** Tests: frozen coins as `txid:vout`. */
    internal suspend fun frozenOutpointsForTest(): Set<String> = withWallet { owner ->
        lockedOutpoints(owner.wallet).mapTo(HashSet()) { it.id }
    }

    /** Tests: records a raw transaction as unconfirmed, as a mempool sync would. */
    internal suspend fun applyUnconfirmedForTest(raw: ByteArray, seenAtEpochSeconds: Long) = withWallet { owner ->
        Transaction(raw).use { tx ->
            owner.wallet.applyUnconfirmedTxs(listOf(UnconfirmedTx(tx, seenAtEpochSeconds.toULong())))
        }
        persist(owner)
    }

    private fun lockedOutpoints(wallet: Wallet): List<OnchainOutpoint> {
        val locked = wallet.listLockedOutpoints()
        return try {
            locked.map { OnchainOutpoint(it.txid.toString(), it.vout.toInt()) }
        } finally {
            Disposable.destroy(locked)
        }
    }

    override suspend fun close() = io {
        // Not under syncMutex: a sync waiting on the server must not hold up
        // a wallet reset. Its update finds the session gone and is dropped.
        walletMutex.withLock {
            session?.close()
            session = null
        }
    }

    // --- Wallet lifecycle ----------------------------------------------------

    private fun loadSession(): Session {
        val rawWords = mnemonic() ?: throw OnchainWalletException.SeedUnavailable()
        val words = rawWords.lowercase().trim().split(Regex("\\s+")).joinToString(" ")
        // Key and descriptor errors can quote key material: never surface them.
        val descriptors = try {
            Mnemonic.fromString(words).use { mnemonic ->
                DescriptorSecretKey(networkKind, mnemonic, null).use { key ->
                    Descriptor.newBip84(key, KeychainKind.EXTERNAL, networkKind) to
                        Descriptor.newBip84(key, KeychainKind.INTERNAL, networkKind)
                }
            }
        } catch (error: Throwable) {
            throw OnchainWalletException.SeedUnavailable()
        }
        val (external, change) = descriptors
        try {
            val hasDatabase = databaseFile?.let { it.isFile && it.length() > 0L } == true
            var persister = openPersister()
            var carriedLocks: List<OnchainOutpoint> = emptyList()
            val wallet = try {
                if (hasDatabase) {
                    val loaded = Wallet.load(external, change, persister, Lookahead)
                    if (loaded.network() == bdkNetwork) {
                        loaded
                    } else {
                        AppLogger.wallet.error("On-chain database network mismatch; starting fresh")
                        carriedLocks = lockedOutpoints(loaded)
                        loaded.destroy()
                        persister.destroy()
                        deleteDatabaseFiles()
                        persister = openPersister()
                        Wallet(external, change, bdkNetwork, persister, Lookahead)
                    }
                } else {
                    Wallet(external, change, bdkNetwork, persister, Lookahead)
                }
            } catch (error: LoadWithPersistException.CouldNotLoad) {
                // An empty database: create the wallet in it.
                Wallet(external, change, bdkNetwork, persister, Lookahead)
            } catch (error: LoadWithPersistException.InvalidChangeSet) {
                // Another seed's or network's wallet (a restore replaced the
                // seed), or data BDK can't read: its chain data is useless
                // here, so start over and scan. Only this case deletes the
                // file; a read or write failure (LoadWithPersistException.Persist)
                // is rethrown below and the database is kept for the next try.
                AppLogger.wallet.info("On-chain database belongs to another wallet; starting fresh")
                persister.destroy()
                deleteDatabaseFiles()
                persister = openPersister()
                Wallet(external, change, bdkNetwork, persister, Lookahead)
            } catch (error: Throwable) {
                persister.destroy()
                throw error
            }
            carriedLocks.forEach { outpoint -> bdkOutpoint(outpoint).use { wallet.lockOutpoint(it) } }
            val opened = Session(wallet, persister)
            persist(opened)
            return opened
        } catch (error: OnchainWalletException) {
            throw error
        } catch (error: Throwable) {
            AppLogger.wallet.error("On-chain wallet could not be opened", error.sanitized())
            throw OnchainWalletException.Failed("The on-chain wallet couldn't be opened. Try again.")
        } finally {
            external.destroy()
            change.destroy()
        }
    }

    private fun openPersister(): Persister {
        val file = databaseFile ?: return Persister.newInMemory()
        file.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) throw OnchainWalletException.Failed()
        }
        return Persister.newSqlite(file.absolutePath)
    }

    private fun deleteDatabaseFiles() {
        val file = databaseFile ?: return
        (listOf(file) + DatabaseSidecars.map { File(file.absolutePath + it) })
            .filter(File::exists)
            .forEach { if (!it.delete()) AppLogger.wallet.error("Couldn't delete an on-chain database file") }
    }

    private fun persist(owner: Session) {
        try {
            owner.wallet.persist(owner.persister)
        } catch (error: Throwable) {
            AppLogger.wallet.error("On-chain wallet could not be saved", error.sanitized())
            throw OnchainWalletException.Failed("The on-chain wallet couldn't be saved. Try again.")
        }
    }

    private fun requireSession(): Session = session ?: throw OnchainWalletException.Closed()

    // --- Building and sending -----------------------------------------------

    private class BuiltPsbt(val psbt: Psbt, val recipientAmount: Long, val inputs: List<OnchainOutpoint>) : Disposable {
        override fun destroy() = psbt.destroy()
    }

    /** The wallet's unspent coins, split into the ones a payment may spend and the rest. */
    private class CoinState(val spendable: Set<String>, val blocked: List<OnchainOutpoint>)

    private fun coinState(wallet: Wallet): CoinState {
        val frozen = lockedOutpoints(wallet).mapTo(HashSet()) { it.id }
        val outputs = wallet.listUnspent()
        try {
            val spendable = HashSet<String>()
            val blocked = mutableListOf<OnchainOutpoint>()
            outputs.forEach { output ->
                val outpoint = OnchainOutpoint(output.outpoint.txid.toString(), output.outpoint.vout.toInt())
                if (outpoint.id in frozen || isUntrustedPending(output)) blocked += outpoint else spendable += outpoint.id
            }
            // Frozen coins whose output the wallet no longer lists stay blocked too.
            frozen.filterNot { id -> blocked.any { it.id == id } || id in spendable }
                .forEach { id -> blocked += OnchainOutpoint(id.substringBeforeLast(':'), id.substringAfterLast(':').toInt()) }
            return CoinState(spendable, blocked)
        } finally {
            Disposable.destroy(outputs)
        }
    }

    /** An unconfirmed coin someone else sent: it may never confirm, so it isn't spent. */
    private fun isUntrustedPending(output: LocalOutput): Boolean = OnchainCoinPolicy.isUntrustedPending(
        confirmations = if (output.chainPosition is ChainPosition.Confirmed) 1 else 0,
        isChange = output.keychain == KeychainKind.INTERNAL,
    )

    /**
     * [sending]: building a reviewed quote to sign. Its coins must all still
     * be spendable, or the quote changed under the user.
     */
    private fun buildPsbt(wallet: Wallet, draft: OnchainSendDraft, sending: Boolean): BuiltPsbt {
        if (!draft.sendMax && draft.amountSat <= 0) throw OnchainWalletException.AmountTooSmall()
        val natives = mutableListOf<Any?>()
        try {
            val address = parseAddress(draft.address).also(natives::add)
            val script = address.scriptPubkey().also(natives::add)
            val scriptBytes = script.toBytes()
            val coinState = coinState(wallet)
            var builder = TxBuilder().also(natives::add)
            val chosen = draft.coins
            if (chosen != null) {
                if (chosen.isEmpty()) throw OnchainWalletException.Failed("Choose at least one coin to spend.")
                if (chosen.any { it.id !in coinState.spendable }) {
                    throw if (sending) OnchainWalletException.QuoteChanged() else OnchainWalletException.CoinsUnavailable()
                }
                val coins = chosen.map(::bdkOutpoint).also(natives::add)
                // Exactly these coins: a reviewed quote's inputs, or coin control's pick.
                builder = builder.addUtxos(coins).also(natives::add)
                builder = builder.manuallySelectedOnly().also(natives::add)
            } else {
                // Frozen coins and unconfirmed coins from others stay out of
                // automatic selection, draining included; our own unconfirmed
                // change stays spendable.
                if (coinState.blocked.isNotEmpty()) {
                    val blocked = coinState.blocked.map(::bdkOutpoint).also(natives::add)
                    builder = builder.unspendable(blocked).also(natives::add)
                }
                if (draft.sendMax) builder = builder.drainWallet().also(natives::add)
            }
            builder = if (draft.sendMax) {
                builder.drainTo(script)
            } else {
                Amount.fromSat(draft.amountSat.toULong()).also(natives::add).let { builder.addRecipient(script, it) }
            }.also(natives::add)
            builder = feeRate(draft.feeRateSatPerVb).also(natives::add).let { builder.feeRate(it) }.also(natives::add)
            val psbt = try {
                builder.finish(wallet)
            } catch (error: CreateTxException) {
                throw if (sending && error is CreateTxException.UnknownUtxo) {
                    OnchainWalletException.QuoteChanged()
                } else {
                    createTxError(error, wallet)
                }
            }
            try {
                val (recipientAmount, inputs) = psbt.extractTxUncheckedFeeRate().use { tx ->
                    val amount = if (draft.sendMax) outputValue(tx, scriptBytes) else draft.amountSat
                    amount to inputsOf(tx)
                }
                return BuiltPsbt(psbt, recipientAmount, inputs)
            } catch (error: Throwable) {
                psbt.destroy()
                throw error
            }
        } finally {
            Disposable.destroy(*natives.toTypedArray())
        }
    }

    private fun inputsOf(transaction: Transaction): List<OnchainOutpoint> {
        val inputs = transaction.input()
        return try {
            inputs.map { OnchainOutpoint(it.previousOutput.txid.toString(), it.previousOutput.vout.toInt()) }
        } finally {
            Disposable.destroy(inputs)
        }
    }

    private fun bumpPsbt(wallet: Wallet, txid: String, feeRateSatPerVb: Double): Psbt {
        val id = try {
            Txid.fromString(txid)
        } catch (error: Throwable) {
            throw OnchainWalletException.NotReplaceable()
        }
        return id.use {
            // The lowest rate that can replace it: what it paid, plus the relay increment.
            val minimum = wallet.txDetails(id)?.use { details ->
                details.feeRate?.use { it.toSatPerKwu().toDouble() / WeightUnitsPerVbyte }
            }.let(com.cashu.me.Core.Rails.FeeRateRules::minimumSpeedUpRate)
            if (minimum != null && feeRateSatPerVb < minimum) throw OnchainWalletException.FeeTooLow(minimum)
            // Frozen coins and unconfirmed coins from others.
            val blocked = coinState(wallet).blocked.mapTo(HashSet()) { it.id }
            val psbt = feeRate(feeRateSatPerVb).use { rate ->
                BumpFeeTxBuilder(id, rate).use { builder ->
                    try {
                        builder.finish(wallet)
                    } catch (error: CreateTxException) {
                        throw when (error) {
                            is CreateTxException.FeeTooLow,
                            is CreateTxException.FeeRateTooLow -> OnchainWalletException.FeeTooLow(minimum)
                            is CreateTxException.InsufficientFunds,
                            is CreateTxException.CoinSelection -> createTxError(error, wallet)
                            else -> OnchainWalletException.NotReplaceable()
                        }
                    }
                }
            }
            // The original's own inputs are spent, so they aren't in this
            // set: anything here is a coin the replacement added.
            val added = try {
                psbt.extractTxUncheckedFeeRate().use(::inputsOf)
            } catch (error: Throwable) {
                psbt.destroy()
                throw error
            }
            if (added.any { it.id in blocked }) {
                releaseChange(wallet, psbt)
                psbt.destroy()
                throw OnchainWalletException.Failed(
                    "Speeding this up needs coins that can't be spent yet. Try again once your coins confirm.",
                )
            }
            psbt
        }
    }

    /**
     * Building a transaction marks a change address as used. Releasing it on
     * previews and failed sends keeps repeated previews from pushing change
     * past the BIP84 scan stop gap (20) on restore or rescan.
     */
    private fun releaseChange(wallet: Wallet, psbt: Psbt) {
        val tx = runCatching { psbt.extractTxUncheckedFeeRate() }.getOrNull() ?: return
        tx.use { transaction ->
            val outputs = transaction.output()
            try {
                outputs.forEach { output ->
                    val derivation = wallet.derivationOfSpk(output.scriptPubkey)
                    if (derivation != null && derivation.keychain == KeychainKind.INTERNAL) {
                        wallet.unmarkUsed(KeychainKind.INTERNAL, derivation.index)
                    }
                }
            } finally {
                Disposable.destroy(outputs)
            }
        }
    }

    /** What the replaced transaction paid to others, kept by its replacement. */
    private fun originalOutgoingAmount(wallet: Wallet, txid: String): Long {
        val id = runCatching { Txid.fromString(txid) }.getOrNull() ?: throw OnchainWalletException.NotReplaceable()
        return id.use {
            val details = wallet.txDetails(id) ?: throw OnchainWalletException.NotReplaceable()
            details.use {
                if (details.chainPosition is ChainPosition.Confirmed) throw OnchainWalletException.NotReplaceable()
                val fee = details.fee?.use { it.sat() } ?: 0L
                (details.sent.sat() - details.received.sat() - fee).coerceAtLeast(0)
            }
        }
    }

    private class SignedTransaction(
        val owner: Session,
        val transaction: Transaction,
        val txid: String,
        val amountSat: Long,
        val feeSat: Long,
        val reservedAtEpochSeconds: Long,
    )

    /**
     * Signs [psbt] and records the transaction as unconfirmed before anything
     * is broadcast: from here its coins count as spent, so no other payment
     * can be funded from them while its broadcast is unresolved.
     */
    private fun signAndReserve(owner: Session, psbt: Psbt, recipientAmount: Long): SignedTransaction {
        val finalized = try {
            owner.wallet.sign(psbt, null)
        } catch (error: Throwable) {
            AppLogger.wallet.error("On-chain signing failed", error.sanitized())
            throw OnchainWalletException.Failed("The payment couldn't be signed. Nothing was sent.")
        }
        if (!finalized) throw OnchainWalletException.Failed("The payment couldn't be signed. Nothing was sent.")
        val transaction = try {
            psbt.extractTx()
        } catch (error: Throwable) {
            AppLogger.wallet.error("On-chain transaction could not be finalized", error.sanitized())
            throw OnchainWalletException.Failed("The payment couldn't be signed. Nothing was sent.")
        }
        val txid = transaction.computeTxid().use { it.toString() }
        val reservedAt = nowEpochSeconds()
        try {
            owner.wallet.applyUnconfirmedTxs(listOf(UnconfirmedTx(transaction, reservedAt.toULong())))
            // Also keeps the revealed change address.
            persist(owner)
        } catch (error: Throwable) {
            // Not broadcast: put the coins back before giving up.
            runCatching { evict(owner, txid, reservedAt) }
            transaction.destroy()
            throw error as? OnchainWalletException ?: OnchainWalletException.Failed("The payment couldn't be saved. Nothing was sent.")
        }
        return SignedTransaction(
            owner = owner,
            transaction = transaction,
            txid = txid,
            amountSat = recipientAmount,
            feeSat = psbt.fee().toLong(),
            reservedAtEpochSeconds = reservedAt,
        )
    }

    /**
     * Broadcasts a reserved transaction. A failure is resolved by asking the
     * server for the txid ([OnchainBroadcastPolicy]): the coins are released
     * only when the server refused it and doesn't have it.
     */
    private suspend fun broadcastReserved(signed: SignedTransaction): OnchainBroadcast = io {
        signed.transaction.use { transaction ->
            val failure = try {
                withClient { it.broadcast(transaction) }
                null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                broadcastFailure(error)
            }
            if (failure != null) {
                val known = serverHasTransaction(signed.txid)
                when (OnchainBroadcastPolicy.resolve(failure, known)) {
                    OnchainBroadcastPolicy.Resolution.Sent -> Unit
                    OnchainBroadcastPolicy.Resolution.Release -> {
                        walletMutex.withLock {
                            if (session === signed.owner) {
                                runCatching { evict(signed.owner, signed.txid, signed.reservedAtEpochSeconds) }
                                    .onFailure { AppLogger.wallet.error("Couldn't release a refused payment", it.sanitized()) }
                            }
                        }
                        throw OnchainWalletException.BroadcastRejected()
                    }
                    OnchainBroadcastPolicy.Resolution.PossiblySent -> throw OnchainWalletException.PossiblySent(signed.txid)
                }
            }
            OnchainBroadcast(txid = signed.txid, amountSat = signed.amountSat, feeSat = signed.feeSat)
        }
    }

    /** Whether the server has [txid]; null when it couldn't be asked. */
    private suspend fun serverHasTransaction(txid: String): Boolean? = try {
        withClient { it.hasTransaction(txid) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        AppLogger.network.error("Bitcoin transaction lookup failed", error.sanitized())
        null
    }

    /** Takes a never-sent transaction out of the wallet so its coins are spendable again. */
    private fun evict(owner: Session, txid: String, reservedAtEpochSeconds: Long) {
        Txid.fromString(txid).use { id ->
            // Strictly after both wall-clock and reservation time so clock step-back cannot defeat eviction.
            val at = maxOf(nowEpochSeconds(), reservedAtEpochSeconds) + 1
            owner.wallet.applyEvictedTxs(listOf(EvictedTx(id, at.toULong())))
        }
        persist(owner)
    }

    /** What [txid] paid to others, and its fee; null when the wallet doesn't know it. */
    private fun paidAmounts(wallet: Wallet, txid: String): Pair<Long, Long>? =
        Txid.fromString(txid).use { id ->
            wallet.txDetails(id)?.use { details ->
                val paid = details.fee?.use { it.sat() } ?: 0L
                (details.sent.sat() - details.received.sat() - paid).coerceAtLeast(0) to paid
            }
        }

    /**
     * The unconfirmed transaction [txid] while it still holds its coins (it
     * is canonical in the wallet), copied for a rebroadcast; null otherwise.
     */
    private fun reservedTransaction(owner: Session, txid: String): SignedTransaction? {
        val wallet = owner.wallet
        val canonical = wallet.transactions()
        try {
            val item = canonical.firstOrNull { it.transaction.computeTxid().use { id -> id.toString() } == txid }
                ?: return null
            if (item.chainPosition is ChainPosition.Confirmed) return null
            val (amount, fee) = paidAmounts(wallet, txid) ?: (0L to 0L)
            val lastSeen = (item.chainPosition as? ChainPosition.Unconfirmed)?.timestamp?.toLong()
                ?: nowEpochSeconds()
            return SignedTransaction(
                owner = owner,
                transaction = Transaction(item.transaction.serialize()),
                txid = txid,
                amountSat = amount,
                feeSat = fee,
                reservedAtEpochSeconds = lastSeen,
            )
        } finally {
            Disposable.destroy(canonical)
        }
    }

    // --- Mapping -------------------------------------------------------------

    private fun mapTransaction(wallet: Wallet, transaction: Transaction, position: ChainPosition): OnchainTransaction? {
        val txid = transaction.computeTxid()
        return txid.use {
            val details = wallet.txDetails(txid) ?: return@use null
            details.use {
                val sent = details.sent.sat()
                val received = details.received.sat()
                val fee = details.fee?.use { it.sat() }
                val delta = details.balanceDelta
                val incoming = sent == 0L || delta > 0
                val amount = when {
                    sent == 0L -> received
                    delta > 0 -> delta
                    else -> (-delta - (fee ?: 0L)).coerceAtLeast(0)
                }
                val confirmed = position as? ChainPosition.Confirmed
                OnchainTransaction(
                    txid = txid.toString(),
                    direction = if (incoming) OnchainDirection.Incoming else OnchainDirection.Outgoing,
                    amountSat = amount,
                    feeSat = fee.takeIf { !incoming },
                    feeRateSatPerVb = details.feeRate?.use { it.toSatPerKwu().toDouble() / WeightUnitsPerVbyte }
                        ?.takeIf { !incoming },
                    confirmationHeight = confirmed?.confirmationBlockTime?.blockId?.height?.toInt(),
                    confirmationTimeEpochSeconds = confirmed?.confirmationBlockTime?.confirmationTime?.toLong(),
                    lastSeenEpochSeconds = (position as? ChainPosition.Unconfirmed)?.timestamp?.toLong(),
                    counterpartyAddress = counterparty(wallet, transaction, mine = incoming),
                    signalsReplaceable = transaction.isExplicitlyRbf(),
                )
            }
        }
    }

    private fun counterparty(wallet: Wallet, transaction: Transaction, mine: Boolean): String? {
        val outputs = transaction.output()
        return try {
            outputs.firstOrNull { wallet.isMine(it.scriptPubkey) == mine }?.let { addressOf(it.scriptPubkey) }
        } finally {
            Disposable.destroy(outputs)
        }
    }

    private fun mapEvent(wallet: Wallet, event: WalletEvent, known: Set<String>): OnchainWalletEvent? {
        val (txid, transaction, kind) = when (event) {
            is WalletEvent.TxUnconfirmed -> Triple(event.txid, event.tx, OnchainWalletEvent.Kind.Seen)
            is WalletEvent.TxConfirmed -> Triple(event.txid, event.tx, OnchainWalletEvent.Kind.Confirmed)
            is WalletEvent.TxReplaced -> Triple(event.txid, event.tx, OnchainWalletEvent.Kind.Replaced)
            is WalletEvent.TxDropped -> Triple(event.txid, event.tx, OnchainWalletEvent.Kind.Dropped)
            is WalletEvent.TxRejected -> Triple(event.txid, event.tx, OnchainWalletEvent.Kind.Dropped)
            is WalletEvent.ChainTipChanged -> return null
        }
        val id = txid.toString()
        val net = wallet.sentAndReceived(transaction).use { it.received.sat() - it.sent.sat() }
        return OnchainWalletEvent(txid = id, kind = kind, netSat = net, isNew = id !in known)
    }

    private fun knownTxids(wallet: Wallet): Set<String> {
        val canonical = wallet.transactions()
        return try {
            canonical.mapTo(HashSet()) { item -> item.transaction.computeTxid().use { it.toString() } }
        } finally {
            Disposable.destroy(canonical)
        }
    }

    private fun outputValue(transaction: Transaction, scriptBytes: ByteArray): Long {
        val outputs = transaction.output()
        return try {
            outputs.firstOrNull { it.scriptPubkey.toBytes().contentEquals(scriptBytes) }?.value?.sat() ?: 0L
        } finally {
            Disposable.destroy(outputs)
        }
    }

    private fun addressOf(script: Script): String? =
        runCatching { Address.fromScript(script, bdkNetwork).use { it.toString() } }.getOrNull()

    private fun parseAddress(raw: String): Address {
        val address = try {
            Address(raw.trim(), bdkNetwork)
        } catch (error: Throwable) {
            throw OnchainWalletException.InvalidAddress()
        }
        if (!address.isValidForNetwork(bdkNetwork)) {
            address.destroy()
            throw OnchainWalletException.InvalidAddress()
        }
        return address
    }

    private fun bdkOutpoint(outpoint: OnchainOutpoint): OutPoint =
        OutPoint(Txid.fromString(outpoint.txid), outpoint.vout.toUInt())

    private fun OutPoint.key(): String = "${txid}:${vout}"

    // --- Chain client ---------------------------------------------------------

    /** Opens a dedicated client for one network operation so concurrent calls never destroy a shared handle. */
    private fun <T> withClient(block: (BdkChainClient) -> T): T = openClient(server).use(block)

    // --- Helpers -------------------------------------------------------------

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun <T> withWallet(block: (Session) -> T): T = io {
        walletMutex.withLock {
            val owner = requireSession()
            try {
                block(owner)
            } catch (error: OnchainWalletException) {
                throw error
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("On-chain wallet operation failed", error.sanitized())
                throw OnchainWalletException.Failed()
            }
        }
    }

    private fun createTxError(error: CreateTxException, wallet: Wallet): OnchainWalletException = when (error) {
        is CreateTxException.InsufficientFunds -> OnchainWalletException.InsufficientFunds(
            neededSat = error.needed.toLong(),
            availableSat = error.available.toLong(),
        )
        // Coin selection fails only when the coins can't cover amount and fee.
        is CreateTxException.CoinSelection -> OnchainWalletException.InsufficientFunds(
            neededSat = 0,
            availableSat = wallet.balance().use { it.trustedSpendable.sat() },
        )
        is CreateTxException.OutputBelowDustLimit -> OnchainWalletException.AmountTooSmall()
        is CreateTxException.FeeTooLow,
        is CreateTxException.FeeRateTooLow -> OnchainWalletException.FeeTooLow()
        is CreateTxException.NoUtxosSelected -> OnchainWalletException.InsufficientFunds(neededSat = 0, availableSat = 0)
        else -> {
            AppLogger.wallet.error("On-chain transaction could not be built", error.sanitized())
            OnchainWalletException.Failed("This payment couldn't be prepared. Try a different amount.")
        }
    }

    private fun chainError(error: Throwable, logMessage: String): OnchainWalletException {
        if (error is OnchainWalletException) return error
        AppLogger.network.error(logMessage, error.sanitized())
        return OnchainWalletException.ServerUnreachable()
    }

    /**
     * Only an answer refusing the transaction is a rejection; a timeout, a
     * dropped connection or a server error leaves it unknown whether the
     * network has it.
     */
    private fun broadcastFailure(error: Throwable): OnchainBroadcastPolicy.Failure {
        AppLogger.network.error("Bitcoin broadcast failed", error.sanitized())
        return when (error) {
            is EsploraException.HttpResponse -> if (OnchainBroadcastPolicy.isDefiniteHttpRejection(error.status.toInt())) {
                OnchainBroadcastPolicy.Failure.Rejected
            } else {
                OnchainBroadcastPolicy.Failure.Unknown
            }
            is ElectrumException.Protocol -> OnchainBroadcastPolicy.Failure.Rejected
            else -> OnchainBroadcastPolicy.Failure.Unknown
        }
    }

    private fun feeRate(satPerVb: Double): FeeRate {
        val clamped = if (satPerVb.isFinite()) {
            satPerVb.coerceIn(
                com.cashu.me.Core.Rails.FeeTierRates.MinimumRate,
                com.cashu.me.Core.Rails.FeeTierRates.MaximumRate,
            )
        } else {
            com.cashu.me.Core.Rails.FeeTierRates.MinimumRate
        }
        val satPerKwu = ceil(clamped * WeightUnitsPerVbyte).toLong().coerceAtLeast(MinimumSatPerKwu)
        return FeeRate.fromSatPerKwu(satPerKwu.toULong())
    }

    private fun Amount.sat(): Long = use { it.toSat().toLong() }

    companion object {
        private const val Lookahead = 25u
        private const val WeightUnitsPerVbyte = 250.0
        private const val MinimumSatPerKwu = 250L
        private val DatabaseSidecars = listOf("-wal", "-shm", "-journal")
    }
}

/**
 * One chain backend behind [OnchainChainServer]: Esplora over HTTPS or
 * Electrum. Open (not sealed) only so instrumented tests can stand in a
 * server that fails on cue.
 */
abstract class BdkChainClient internal constructor() : AutoCloseable {
    /** Scans every keychain until [stopGap] unused addresses in a row. */
    abstract fun fullScan(request: FullScanRequest, stopGap: Int): Update
    abstract fun sync(request: SyncRequest): Update
    abstract fun broadcast(transaction: Transaction)

    /**
     * Whether the server has [txid] (in its mempool or a block). Throws when
     * it can't be asked, which callers treat as "unknown".
     */
    abstract fun hasTransaction(txid: String): Boolean

    /** Confirmation target in blocks → sat/vB. */
    abstract fun feeEstimates(): Map<Int, Double>
    abstract fun height(): Int
    /** Block-0 hash of the chain this server follows. */
    abstract fun genesisHash(): String

    private class Esplora(url: String) : BdkChainClient() {
        private val client = EsploraClient(url, null, RequestTimeoutSeconds.toULong())

        override fun fullScan(request: FullScanRequest, stopGap: Int): Update =
            client.fullScan(request, stopGap.toULong(), EsploraParallelRequests.toULong())

        override fun sync(request: SyncRequest): Update =
            client.sync(request, EsploraParallelRequests.toULong())

        override fun broadcast(transaction: Transaction) = client.broadcast(transaction)

        override fun hasTransaction(txid: String): Boolean = Txid.fromString(txid).use { id ->
            try {
                client.getTx(id)?.use { true } ?: false
            } catch (error: EsploraException.TransactionNotFound) {
                false
            } catch (error: EsploraException.HttpResponse) {
                if (error.status.toInt() == 404) false else throw error
            }
        }

        override fun feeEstimates(): Map<Int, Double> =
            client.getFeeEstimates().mapKeys { (target, _) -> target.toInt() }

        override fun height(): Int = client.getHeight().toInt()

        override fun genesisHash(): String = client.getBlockHash(0u).use { it.toString() }

        override fun close() = client.destroy()
    }

    private class Electrum(url: String) : BdkChainClient() {
        private val client = ElectrumClient(url, null, RequestTimeoutSeconds.toUByte(), null, true)

        override fun fullScan(request: FullScanRequest, stopGap: Int): Update =
            client.fullScan(request, stopGap.toULong(), ElectrumBatchSize.toULong(), true)

        override fun sync(request: SyncRequest): Update =
            client.sync(request, ElectrumBatchSize.toULong(), true)

        override fun broadcast(transaction: Transaction) {
            client.transactionBroadcast(transaction).destroy()
        }

        override fun hasTransaction(txid: String): Boolean = Txid.fromString(txid).use { id ->
            try {
                client.transactionGetRaw(id).isNotEmpty()
            } catch (error: ElectrumException.Protocol) {
                // Only treat explicit missing-tx replies as "not found";
                // rate limits or server-busy replies remain unknown.
                if (OnchainBroadcastPolicy.isElectrumTransactionNotFound(error.message)) false else throw error
            }
        }

        override fun feeEstimates(): Map<Int, Double> = listOf(1, 2, 6, 144).mapNotNull { target ->
            // Electrum answers in BTC/kvB, or -1 when it has no estimate.
            val btcPerKvb = runCatching { client.estimateFee(target.toULong()) }.getOrNull()
            btcPerKvb?.takeIf { it > 0 }?.let { target to it * SatsPerBtc / 1000.0 }
        }.toMap()

        override fun height(): Int = client.blockHeadersSubscribe().use { it.height.toInt() }

        override fun genesisHash(): String = client.serverFeatures().genesisHash.use { it.toString() }

        override fun close() = client.destroy()
    }

    companion object {
        private const val EsploraParallelRequests = 4
        private const val ElectrumBatchSize = 10
        private const val RequestTimeoutSeconds = 30
        private const val SatsPerBtc = 100_000_000.0

        fun open(server: OnchainChainServer): BdkChainClient = when (server) {
            is OnchainChainServer.Esplora -> Esplora(server.url.trimEnd('/'))
            is OnchainChainServer.Electrum -> try {
                Electrum(server.url)
            } catch (error: ElectrumException) {
                AppLogger.network.error("Electrum connection failed", error.sanitized())
                throw OnchainWalletException.ServerUnreachable()
            }
        }
    }
}

/**
 * BDK error text can quote addresses, scripts or keys. Log only the error's
 * type, which is enough to tell failures apart.
 */
private fun Throwable.sanitized(): Throwable = RuntimeException(this::class.java.name).also {
    it.stackTrace = stackTrace
}
