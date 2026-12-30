package com.cashu.me.rails.onchain

import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.rails.Bip21
import com.cashu.me.rails.FeeRateRules
import com.cashu.me.rails.FeeSelection
import com.cashu.me.rails.FeeTier
import com.cashu.me.rails.FeeTierRates
import com.cashu.me.rails.PaymentDestination
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.PaymentRailID
import com.cashu.me.rails.PendingKind
import com.cashu.me.rails.RailActivity
import com.cashu.me.rails.RailActivityDirection
import com.cashu.me.rails.RailActivityStatus
import com.cashu.me.rails.RailBalance
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.rails.RailQuote
import com.cashu.me.rails.RailQuoteDetail
import com.cashu.me.rails.RailQuoteOptions
import com.cashu.me.rails.RailQuoteRequest
import com.cashu.me.rails.RailQuoteResult
import com.cashu.me.rails.RailReceiveRequest
import com.cashu.me.rails.RailSendQuote
import com.cashu.me.rails.RailSendRequest
import com.cashu.me.rails.RailSendResult
import com.cashu.me.rails.ReceiveKind
import com.cashu.me.rails.ReceivingRail
import com.cashu.me.settings.SettingsState
import com.cashu.me.wallet.WalletState
import com.cashu.me.model.MintInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the on-chain rail stands, for Home, History, Send, Receive and Settings → Bitcoin. */
data class OnchainRailState(
    val decision: OnchainRailActivation.Decision = OnchainRailActivation.Decision(
        reason = OnchainRailActivation.Reason.WalletNotReady,
        network = null,
        server = null,
    ),
    val phase: Phase = Phase.Idle,
    val balance: OnchainBalance = OnchainBalance.Zero,
    /** Newest first. */
    val transactions: List<OnchainTransaction> = emptyList(),
    val tipHeight: Int = 0,
    val lastSyncEpochMillis: Long? = null,
    /** The last sync's failure, in words; cleared by the next success. */
    val syncError: String? = null,
) {
    enum class Phase { Idle, Opening, Scanning, Syncing, Ready, Failed }

    val isAvailable: Boolean get() = decision.isAvailable
    val network: OnchainNetwork? get() = decision.network
    val server: OnchainChainServer? get() = decision.server
    val hasUnconfirmed: Boolean get() = transactions.any { !it.isConfirmed }
    val isBusy: Boolean get() = phase == Phase.Opening || phase == Phase.Scanning || phase == Phase.Syncing
}

/** An incoming on-chain payment first seen by a sync: Home's arrival beat and haptic. */
data class OnchainArrival(val txid: String, val amountSat: Long)

/** The on-chain rail's quote options: Review's fee and coins (§5). */
data class OnchainQuoteOptions(
    val fee: FeeSelection = FeeSelection.Tier(FeeTier.Normal),
    /** Null spends automatically. */
    val coins: List<OnchainOutpoint>? = null,
    /** Bumped by "Try again" on the fee estimates: fetches them afresh. */
    val ratesAttempt: Int = 0,
) : RailQuoteOptions

/**
 * What the on-chain review shows, priced or not: the fee tiers (and whether
 * they are standard rates because estimates failed), the options they were
 * priced with, and the unsigned transaction whose inputs [OnchainPaymentRail.pay]
 * signs exactly.
 */
data class OnchainQuoteDetail(
    val address: String,
    val options: OnchainQuoteOptions,
    val rates: FeeTierRates,
    val ratesFailed: Boolean,
    val sendMax: Boolean,
    val spendableSat: Long,
    val sendQuote: RailSendQuote? = null,
) : RailQuoteDetail

/**
 * The on-chain rail (§3, §7): a [ReceivingRail] that quotes and pays over
 * [OnchainWalletService]. It decides availability with
 * [OnchainRailActivation], opens one BDK wallet per network, and keeps
 * [state] current. Savings is on by default; turned off (and empty) it stays
 * idle: no wallet opens and no chain server is contacted.
 */
class OnchainPaymentRail(
    private val walletState: StateFlow<WalletState>,
    private val settings: StateFlow<SettingsState>,
    private val retainNetwork: (OnchainNetwork) -> Unit,
    private val factory: OnchainWalletServiceFactory,
    private val databaseFile: (OnchainNetwork) -> File?,
    private val mnemonic: () -> String?,
    private val scope: CoroutineScope,
    /** Debug builds only: honours developer network overrides and cleartext servers. */
    private val allowDebugForce: Boolean = false,
    /** Savings' network without an on-chain mint (mainnet in release). */
    private val defaultNetwork: OnchainNetwork = OnchainNetwork.Bitcoin,
    /** What an untouched Savings switch means: on, except in deterministic UI tests. */
    private val savingsOnByDefault: Boolean = true,
    /** False in deterministic UI tests: the wallet opens but never reaches a server. */
    private val syncEnabled: Boolean = true,
    private val now: () -> Long = System::currentTimeMillis,
    private val unconfirmedPollMillis: Long = 60_000,
    private val feeCacheMillis: Long = 60_000,
    /** Background checks after a possibly sent payment. */
    private val possiblySentRetryMillis: List<Long> = listOf(5_000, 20_000, 60_000),
    /**
     * Records whether this wallet holds funds on a network, so activation
     * never hides them behind another network's mint (§1, "funds are never
     * hidden"). Called with true whenever the balance is above zero, and with
     * false only after a successful sync finds it empty.
     */
    private val recordFunds: (OnchainNetwork, Boolean) -> Unit = { _, _ -> },
    /**
     * Reads each on-chain mint's network from its deposit address (§1
     * "Network"); null leaves the cached networks as they are (tests).
     */
    private val networkDetector: OnchainMintNetworkDetector? = null,
    /**
     * Persists unresolved ("possibly sent") broadcast txids per network across
     * restarts so sync and rescan never evict a still-propagating transaction.
     */
    private val loadPendingBroadcasts: ((OnchainNetwork) -> Set<String>)? = null,
    private val recordPendingBroadcast: ((OnchainNetwork, String, Boolean) -> Unit)? = null,
) : ReceivingRail {

    override val id: PaymentRailID = PaymentRailID.Onchain
    override val privacy: PaymentPrivacy = PaymentPrivacy.Standard
    override val sourceLabel: String = "Savings"

    private val mutableState = MutableStateFlow(OnchainRailState())
    val state: StateFlow<OnchainRailState> = mutableState.asStateFlow()

    private val mutableAvailable = MutableStateFlow(false)
    override val isAvailable: StateFlow<Boolean> = mutableAvailable.asStateFlow()
    private val mutableBalance = MutableStateFlow(RailBalance.Zero)
    override val balance: StateFlow<RailBalance> = mutableBalance.asStateFlow()
    private val mutableActivity = MutableStateFlow<List<RailActivity>>(emptyList())
    override val activity: StateFlow<List<RailActivity>> = mutableActivity.asStateFlow()

    private val mutableArrivals = MutableSharedFlow<OnchainArrival>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val arrivals: SharedFlow<OnchainArrival> = mutableArrivals.asSharedFlow()

    /**
     * True for a receive that is the wallet's own money arriving (a move to
     * Savings, onchain-wallet.md §10): it is no arrival. Set by
     * `SavingsMoveService`, which knows the moves (iOS `isOwnMoneyArrival`).
     */
    @Volatile
    var isOwnMoneyArrival: (OnchainTransaction) -> Boolean = { false }

    /** The open wallet, for Settings → Bitcoin (coins, descriptor export). Null while unavailable. */
    @Volatile
    var service: OnchainWalletService? = null
        private set

    private val lifecycleMutex = Mutex()
    private val syncMutex = Mutex()
    /** One payment (or Speed up) is signed and broadcast at a time. */
    private val sendMutex = Mutex()
    /**
     * Set at a wallet boundary while the old wallet is still marked ready, so
     * nothing reopens it before its files move; cleared once it is not ready.
     */
    private val suspendedForBoundary = MutableStateFlow(false)
    private val announced = HashSet<String>()
    private val inMemoryPendingBroadcasts = LinkedHashMap<OnchainNetwork, LinkedHashSet<String>>()
    private var pollJob: Job? = null
    private var cachedFees: Pair<Long, FeeTierRates>? = null

    @Volatile
    private var lastRatesAttempt = 0

    init {
        if (networkDetector != null) {
            scope.launch {
                combine(walletState, settings) { wallet, prefs ->
                    val ready = wallet.isRuntimeReady && !wallet.needsOnboarding
                    if (!ready) {
                        emptyList()
                    } else {
                        wallet.mints.filter(OnchainRailActivation::isOnchainMint).map { it.url }
                            .filter { OnchainRailActivation.mintKey(it) !in prefs.onchainMintNetworks }
                    }
                }
                    .distinctUntilChanged()
                    .collect { undetected -> if (undetected.isNotEmpty()) detectNetworks(undetected) }
            }
        }
        scope.launch {
            combine(walletState, settings, suspendedForBoundary) { wallet, prefs, suspended ->
                Triple(wallet.isRuntimeReady && !wallet.needsOnboarding, suspended, activationInput(wallet, prefs))
            }
                .distinctUntilChanged()
                .collect { (ready, suspended, input) ->
                    // The wallet went away (deleted, or being replaced): the
                    // next ready wallet may open, with whatever seed it has.
                    if (!ready && suspended) suspendedForBoundary.value = false
                    apply(OnchainRailActivation.decide(input.copy(walletReady = ready && !suspended)))
                }
        }
    }

    private fun activationInput(wallet: WalletState, prefs: SettingsState) = OnchainRailActivation.Input(
        walletReady = true,
        savingsEnabled = prefs.onchainSavingsEnabled,
        savingsOnByDefault = savingsOnByDefault,
        // Only what activation reads, so balance refreshes don't re-decide.
        mints = wallet.mints.filter(OnchainRailActivation::isOnchainMint).map {
            MintInfo(
                url = it.url,
                supportedMintMethods = it.supportedMintMethods,
                supportedMeltMethods = it.supportedMeltMethods,
                lastUpdatedEpochMillis = 0,
            )
        },
        mintNetworks = prefs.onchainMintNetworks.mapNotNull { (mint, raw) ->
            OnchainNetwork.fromRaw(raw)?.let { mint to it }
        }.toMap(),
        networkOverride = if (allowDebugForce) OnchainNetwork.fromRaw(prefs.onchainNetworkOverride) else null,
        defaultNetwork = if (allowDebugForce) defaultNetwork else OnchainNetwork.Bitcoin,
        retainedNetworks = prefs.onchainRetainedNetworks.mapNotNullTo(HashSet(), OnchainNetwork::fromRaw),
        fundedNetworks = prefs.onchainFundedNetworks.mapNotNullTo(HashSet(), OnchainNetwork::fromRaw),
        customServers = prefs.onchainServers.mapNotNull { (network, encoded) ->
            val parsedNetwork = OnchainNetwork.fromRaw(network) ?: return@mapNotNull null
            val server = OnchainChainServer.decode(encoded) ?: return@mapNotNull null
            if (!server.isAllowed(parsedNetwork, allowCleartext = allowDebugForce)) return@mapNotNull null
            parsedNetwork to server
        }.toMap(),
    )

    // --- Lifecycle -------------------------------------------------------------

    private suspend fun apply(decision: OnchainRailActivation.Decision) {
        val opened = lifecycleMutex.withLock {
            val current = service
            if (!decision.isAvailable) {
                if (current == null && state.value.decision == decision) return
                current?.closeQuietly()
                service = null
                publish(OnchainRailState(decision = decision))
                return
            }
            val network = checkNotNull(decision.network)
            // A network with no server (regtest) still opens, so its coins
            // show; it just can't reach the chain until one is set.
            val server = decision.server ?: NoServer
            if (current != null && current.network == network && current.server == server) {
                mutableState.update { it.copy(decision = decision) }
                publishAvailability()
                return
            }
            current?.closeQuietly()
            service = null
            announced.clear()
            cachedFees = null
            publish(OnchainRailState(decision = decision, phase = OnchainRailState.Phase.Opening))
            val created = factory.create(
                network = network,
                server = server,
                databaseFile = databaseFile(network),
                mnemonic = mnemonic,
            )
            created.setOnBroadcastReserved { txid -> markPendingBroadcast(network, txid, true) }
            val needsFullScan = try {
                created.open()
            } catch (error: CancellationException) {
                created.closeQuietly()
                throw error
            } catch (error: Throwable) {
                created.closeQuietly()
                AppLogger.wallet.error("On-chain rail could not open its wallet", error)
                mutableState.update {
                    it.copy(phase = OnchainRailState.Phase.Failed, syncError = error.userMessage())
                }
                return
            }
            service = created
            publishSnapshot(created, phase = OnchainRailState.Phase.Ready)
            needsFullScan
        }
        if (decision.server == null) {
            mutableState.update { it.copy(syncError = OnchainWalletException.NoServer().message) }
            return
        }
        // Outside the decision's collector, so a settings change never waits on a scan.
        scope.launch { sync(fullScan = opened) }
    }

    /**
     * Closes the wallet before the seed and the wallet files change (delete,
     * restore, new wallet). The next ready state opens the new seed's wallet;
     * a restored seed starts with a full scan.
     */
    suspend fun resetForWalletBoundary() {
        lifecycleMutex.withLock {
            stopPolling()
            service?.closeQuietly()
            service = null
            announced.clear()
            inMemoryPendingBroadcasts.clear()
            cachedFees = null
            publish(OnchainRailState())
            suspendedForBoundary.value = true
        }
    }

    /** Re-enables activation if a wallet boundary operation failed before replacing state. */
    suspend fun resumeAfterFailedBoundary() {
        lifecycleMutex.withLock {
            suspendedForBoundary.value = false
        }
    }

    // --- Sync ----------------------------------------------------------------

    override suspend fun refresh() {
        sync(fullScan = false)
    }

    /** Reads the networks of [mintUrls] off their deposit addresses, outside the collector. */
    private fun detectNetworks(mintUrls: List<String>) {
        val detector = networkDetector ?: return
        scope.launch { detector.detect(mintUrls) }
    }

    /**
     * Foreground: sync now, then every minute while a transaction is
     * unconfirmed. An on-chain mint whose network couldn't be read yet (it
     * was offline) is asked again.
     */
    fun onAppForeground() {
        scope.launch { refresh() }
        if (networkDetector != null && walletState.value.isRuntimeReady && !walletState.value.needsOnboarding) {
            val known = settings.value.onchainMintNetworks
            walletState.value.mints.filter(OnchainRailActivation::isOnchainMint).map { it.url }
                .filter { OnchainRailActivation.mintKey(it) !in known }
                .takeIf { it.isNotEmpty() }
                ?.let(::detectNetworks)
        }
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                delay(unconfirmedPollMillis)
                if (state.value.isAvailable && state.value.hasUnconfirmed) refresh()
            }
        }
    }

    fun onAppBackground() = stopPolling()

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun sync(fullScan: Boolean) {
        val target = service ?: return
        if (!syncEnabled || state.value.server == null) return
        syncMutex.withLock {
            if (service !== target) return
            // Resolve any persisted "possibly sent" transactions before syncing;
            // if any remain unresolved, skip sync so BDK cannot evict them and
            // unlock their coins while they may still be propagating.
            if (!resolvePendingBroadcasts(target)) return
            mutableState.update {
                it.copy(phase = if (fullScan) OnchainRailState.Phase.Scanning else OnchainRailState.Phase.Syncing)
            }
            try {
                val report = target.sync(fullScan)
                announceArrivals(target, report)
                publishSnapshot(target, phase = OnchainRailState.Phase.Ready, syncedAt = now())
            } catch (error: CancellationException) {
                throw error
            } catch (error: OnchainWalletException.Closed) {
                // The wallet changed under the sync; the new one syncs itself.
            } catch (error: Throwable) {
                AppLogger.wallet.error("On-chain sync failed", error)
                if (service === target) {
                    mutableState.update {
                        it.copy(phase = OnchainRailState.Phase.Ready, syncError = error.userMessage())
                    }
                }
            }
        }
    }

    /**
     * Checks and rebroadcasts every persisted pending transaction on [target].
     * Returns true once none remain unresolved; false if at least one is still
     * possibly sent (so normal sync must wait instead of evicting it).
     */
    private suspend fun resolvePendingBroadcasts(target: OnchainWalletService): Boolean {
        val pending = pendingBroadcastsFor(target.network)
        if (pending.isEmpty()) return true
        var allResolved = true
        for (txid in pending) {
            if (service !== target) return false
            try {
                sendMutex.withLock { target.confirmBroadcast(txid) }
                markPendingBroadcast(target.network, txid, false)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (possiblySent: OnchainWalletException.PossiblySent) {
                allResolved = false
            } catch (released: OnchainWalletException.BroadcastRejected) {
                markPendingBroadcast(target.network, txid, false)
                publishSnapshotQuietly(target)
            } catch (_: Throwable) {
                allResolved = false
            }
        }
        return allResolved
    }

    /** Broadcasts on the open network still without a definite answer ("possibly sent"). */
    val pendingBroadcastTxids: Set<String>
        get() = state.value.network?.let(::pendingBroadcastsFor).orEmpty()

    private fun pendingBroadcastsFor(network: OnchainNetwork): Set<String> =
        loadPendingBroadcasts?.invoke(network) ?: synchronized(inMemoryPendingBroadcasts) {
            inMemoryPendingBroadcasts[network]?.toSet().orEmpty()
        }

    private fun markPendingBroadcast(network: OnchainNetwork, txid: String, pending: Boolean) {
        if (recordPendingBroadcast != null) {
            recordPendingBroadcast.invoke(network, txid, pending)
        } else {
            synchronized(inMemoryPendingBroadcasts) {
                if (pending) {
                    inMemoryPendingBroadcasts.getOrPut(network) { LinkedHashSet() }.add(txid)
                } else {
                    inMemoryPendingBroadcasts[network]?.remove(txid)
                }
            }
        }
    }

    private suspend fun announceArrivals(target: OnchainWalletService, report: OnchainSyncReport) {
        // A full scan replays the wallet's whole history: nothing new arrived.
        if (report.wasFullScan) {
            report.events.forEach { announced += it.txid }
            return
        }
        val arrived = report.events
            .filter { it.isNew && it.isIncoming && it.kind != OnchainWalletEvent.Kind.Dropped }
            .filter { announced.add(it.txid) }
        if (arrived.isEmpty()) return
        // A move to Savings is the user's own money, not a payment received.
        val transactions = target.transactions().associateBy { it.txid }
        arrived
            .filterNot { event -> transactions[event.txid]?.let(isOwnMoneyArrival) == true }
            .forEach { mutableArrivals.tryEmit(OnchainArrival(it.txid, it.netSat)) }
    }

    private suspend fun publishSnapshot(
        target: OnchainWalletService,
        phase: OnchainRailState.Phase,
        syncedAt: Long? = null,
    ) {
        if (service != null && service !== target) return
        val balance = target.balance()
        val transactions = target.transactions()
        val tip = target.tipHeight()
        if (balance.totalSat > 0 || transactions.isNotEmpty()) retainNetwork(target.network)
        // A wallet not yet synced (a fresh database before its scan) may just
        // not know its coins yet: only a completed sync clears the mark.
        if (balance.totalSat > 0) {
            recordFunds(target.network, true)
        } else if (syncedAt != null) {
            recordFunds(target.network, false)
        }
        mutableState.update {
            it.copy(
                phase = phase,
                balance = balance,
                transactions = transactions,
                tipHeight = tip,
                lastSyncEpochMillis = syncedAt ?: it.lastSyncEpochMillis,
                syncError = if (syncedAt != null) null else it.syncError,
            )
        }
        publishAvailability()
    }

    private fun publish(newState: OnchainRailState) {
        mutableState.value = newState
        publishAvailability()
    }

    private fun publishAvailability() {
        val current = mutableState.value
        mutableAvailable.value = current.isAvailable
        mutableBalance.value = if (current.isAvailable) current.railBalance() else RailBalance.Zero
        mutableActivity.value = if (current.isAvailable) current.railActivity(now()) else emptyList()
    }

    // --- Routing -----------------------------------------------------------------

    override fun canPay(destination: PaymentDestination): Boolean {
        if (destination !is PaymentDestination.BitcoinAddress) return false
        if (!destination.unit.equals("sat", ignoreCase = true)) return false
        val current = state.value
        val network = current.network ?: return false
        return current.isAvailable && network.accepts(destination.address)
    }

    override fun canReceive(kind: ReceiveKind): Boolean = kind == ReceiveKind.Onchain && state.value.isAvailable

    // --- Sending -----------------------------------------------------------------

    /** Slow / Normal / Fast from the server, cached for a minute. */
    suspend fun feeTierRates(forceRefresh: Boolean = false): FeeTierRates {
        val cached = cachedFees
        if (!forceRefresh && cached != null && now() - cached.first < feeCacheMillis) return cached.second
        val rates = FeeTierRates.from(requireService().feeEstimates())
        cachedFees = now() to rates
        return rates
    }

    /**
     * §7: prices a payment to a Bitcoin address from an unsigned transaction
     * at Review's fee and coins. A shortfall is [RailQuoteResult.Unaffordable];
     * every result carries the fee tiers so Review can show its picker. Fee
     * estimates that fail fall back to [FeeTierRates.Fallback], said on Review.
     */
    override suspend fun quote(request: RailQuoteRequest): RailQuoteResult {
        val destination = request.destination as? PaymentDestination.BitcoinAddress
            ?: return RailQuoteResult.Failed("This isn't a Bitcoin address.")
        val options = request.options as? OnchainQuoteOptions ?: OnchainQuoteOptions()
        val forceRefresh = options.ratesAttempt > lastRatesAttempt
        lastRatesAttempt = maxOf(lastRatesAttempt, options.ratesAttempt)
        var ratesFailed = false
        val rates = try {
            feeTierRates(forceRefresh = forceRefresh)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            ratesFailed = true
            FeeTierRates.Fallback
        }
        val spendable = state.value.balance.spendableSat
        val amount = request.amountSat ?: destination.amountSat ?: 0L
        val detail = OnchainQuoteDetail(
            address = destination.address,
            options = options,
            rates = rates,
            ratesFailed = ratesFailed,
            sendMax = request.sendMax,
            spendableSat = spendable,
        )
        val sendRequest = RailSendRequest(
            destination = destination,
            amountSat = amount,
            sendMax = request.sendMax,
            fee = options.fee,
            coins = options.coins,
        )
        return try {
            val priced = prepareSend(sendRequest, rates)
            RailQuoteResult.Quoted(
                RailQuote(
                    railId = id,
                    privacy = privacy,
                    amountSat = priced.amountSat,
                    feeSat = priced.feeSat,
                    feeIsUpperBound = false,
                    totalSat = priced.totalSat,
                    detail = detail.copy(sendQuote = priced),
                ),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (shortfall: OnchainWalletException.InsufficientFunds) {
            RailQuoteResult.Unaffordable(availableSat = spendable, neededSat = amount, detail = detail)
        } catch (error: Throwable) {
            RailQuoteResult.Failed(error.userMessage(), detail)
        }
    }

    /**
     * Signs and broadcasts the reviewed transaction ([send]). An unclear
     * broadcast is [PendingKind.PossiblySent]: never re-quoted, rechecked by
     * its transaction id.
     */
    override suspend fun pay(quote: RailQuote): RailPaymentResult {
        val reviewed = (quote.detail as? OnchainQuoteDetail)?.sendQuote
            ?: return RailPaymentResult.Failed(id, OnchainWalletException.Failed())
        return try {
            val result = send(reviewed)
            RailPaymentResult.Settled(id, result.amountSat, result.feeSat, result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (possiblySent: OnchainWalletException.PossiblySent) {
            RailPaymentResult.Pending(
                railId = id,
                kind = PendingKind.PossiblySent,
                amountSat = reviewed.amountSat,
                feeSat = reviewed.feeSat,
                reference = possiblySent.txid,
                explorerUrl = state.value.network?.explorerTransactionUrl(possiblySent.txid),
            )
        } catch (error: Throwable) {
            RailPaymentResult.Failed(
                railId = id,
                error = error,
                requiresFreshQuote = error is OnchainWalletException.QuoteChanged,
            )
        }
    }

    /**
     * A possibly sent payment, by its transaction id: sent once the server
     * has it (the same transaction is broadcast again when it doesn't), failed
     * only on a definite refusal, otherwise still pending.
     */
    override suspend fun recheck(pending: RailPaymentResult.Pending): RailPaymentResult {
        val txid = pending.reference ?: return pending
        return try {
            val result = confirmBroadcast(txid)
            RailPaymentResult.Settled(id, result.amountSat, result.feeSat, result)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (released: OnchainWalletException.BroadcastRejected) {
            RailPaymentResult.Failed(id, released)
        } catch (stillUnclear: Throwable) {
            pending
        }
    }

    /**
     * Prices [request] from an unsigned transaction. The quote records the
     * coins it spends, so [send] signs exactly what was reviewed.
     */
    suspend fun prepareSend(request: RailSendRequest): RailSendQuote = prepareSend(request, feeTierRates())

    private suspend fun prepareSend(request: RailSendRequest, rates: FeeTierRates): RailSendQuote {
        val rate = rates.rate(request.fee)
        val preview = requireService().preview(request.draft(rate))
        return RailSendQuote(
            request = request,
            amountSat = preview.amountSat,
            feeSat = preview.feeSat,
            feeRateSatPerVb = preview.feeRateSatPerVb,
            inputs = preview.inputs,
        )
    }

    /**
     * Signs and broadcasts [quote]: the same coins, the same amount, and never
     * more than the reviewed fee (otherwise [OnchainWalletException.QuoteChanged]
     * and nothing is signed). One send at a time; a quote whose coins a
     * previous send already spent can't be sent again.
     *
     * [OnchainWalletException.PossiblySent] means the payment may be on its
     * way: its coins stay reserved, the rail keeps checking in the background,
     * and [confirmBroadcast] resends the same transaction. Never re-quote it.
     */
    suspend fun send(quote: RailSendQuote): RailSendResult {
        val target = requireServiceWithServer()
        val broadcast = sendMutex.withLock {
            try {
                target.send(quote.pinnedDraft())
            } catch (possiblySent: OnchainWalletException.PossiblySent) {
                markPendingBroadcast(target.network, possiblySent.txid, true)
                publishSnapshotQuietly(target)
                keepConfirming(target, possiblySent.txid)
                throw possiblySent
            } catch (refused: OnchainWalletException.BroadcastRejected) {
                clearUnreservedPendingBroadcasts(target)
                publishSnapshotQuietly(target)
                throw refused
            }
        }
        markPendingBroadcast(target.network, broadcast.txid, false)
        return sent(target, broadcast)
    }

    /**
     * Checks a possibly sent payment by its transaction id and, when the
     * server doesn't have it, broadcasts the same signed transaction again.
     */
    suspend fun confirmBroadcast(txid: String): RailSendResult {
        val target = requireServiceWithServer()
        val broadcast = sendMutex.withLock {
            try {
                target.confirmBroadcast(txid)
            } catch (released: OnchainWalletException.BroadcastRejected) {
                markPendingBroadcast(target.network, txid, false)
                publishSnapshotQuietly(target)
                throw released
            }
        }
        markPendingBroadcast(target.network, txid, false)
        return sent(target, broadcast)
    }

    private suspend fun sent(target: OnchainWalletService, broadcast: OnchainBroadcast): RailSendResult {
        scope.launch {
            // The broadcast is already recorded locally; the sync confirms it.
            refresh()
        }
        publishSnapshotQuietly(target)
        return RailSendResult(
            railId = id,
            amountSat = broadcast.amountSat,
            feeSat = broadcast.feeSat,
            txid = broadcast.txid,
            explorerUrl = target.network.explorerTransactionUrl(broadcast.txid),
        )
    }

    /** A few background checks after an unclear broadcast, so closing Send doesn't strand it. */
    private fun keepConfirming(target: OnchainWalletService, txid: String) {
        scope.launch {
            for (wait in possiblySentRetryMillis) {
                delay(wait)
                if (service !== target) return@launch
                try {
                    sendMutex.withLock { target.confirmBroadcast(txid) }
                    markPendingBroadcast(target.network, txid, false)
                    publishSnapshotQuietly(target)
                    return@launch
                } catch (error: CancellationException) {
                    throw error
                } catch (released: OnchainWalletException.BroadcastRejected) {
                    markPendingBroadcast(target.network, txid, false)
                    publishSnapshotQuietly(target)
                    return@launch
                } catch (error: Throwable) {
                    // Still unclear: try again later; a sync also settles it.
                }
            }
        }
    }

    private suspend fun clearUnreservedPendingBroadcasts(target: OnchainWalletService) {
        val knownTxids = runCatching { target.transactions().mapTo(HashSet()) { it.txid } }.getOrNull() ?: return
        pendingBroadcastsFor(target.network)
            .filter { it !in knownTxids }
            .forEach { markPendingBroadcast(target.network, it, false) }
    }

    /**
     * The lowest rate that can replace [txid], from the rate it paid; null
     * when the rail doesn't know that rate.
     */
    fun minimumSpeedUpRate(txid: String): Double? =
        FeeRateRules.minimumSpeedUpRate(state.value.transactions.firstOrNull { it.txid == txid }?.feeRateSatPerVb)

    /** The replacement fee for Speed up, unsigned. */
    suspend fun previewSpeedUp(txid: String, feeRateSatPerVb: Double): OnchainSendPreview =
        requireService().previewSpeedUp(txid, speedUpRate(txid, feeRateSatPerVb))

    suspend fun speedUp(txid: String, feeRateSatPerVb: Double, maxFeeSat: Long? = null): RailSendResult {
        val target = requireServiceWithServer()
        val rate = speedUpRate(txid, feeRateSatPerVb)
        val broadcast = sendMutex.withLock {
            try {
                target.speedUp(txid, rate, maxFeeSat)
            } catch (refused: OnchainWalletException.BroadcastRejected) {
                // The original payment is untouched and still on its way.
                clearUnreservedPendingBroadcasts(target)
                publishSnapshotQuietly(target)
                throw OnchainWalletException.SpeedUpRejected()
            } catch (possiblySent: OnchainWalletException.PossiblySent) {
                markPendingBroadcast(target.network, possiblySent.txid, true)
                publishSnapshotQuietly(target)
                keepConfirming(target, possiblySent.txid)
                throw possiblySent
            }
        }
        markPendingBroadcast(target.network, broadcast.txid, false)
        return sent(target, broadcast)
    }

    /** Refuses a rate that can't replace [txid] before BDK is asked. */
    private fun speedUpRate(txid: String, feeRateSatPerVb: Double): Double {
        val rate = FeeTierRates.normalizedRate(feeRateSatPerVb)
        val floor = minimumSpeedUpRate(txid)
        if (floor != null && rate < floor) throw OnchainWalletException.FeeTooLow(floor)
        return rate
    }

    private suspend fun publishSnapshotQuietly(target: OnchainWalletService) {
        runCatching { publishSnapshot(target, phase = state.value.phase) }
            .onFailure { if (it is CancellationException) throw it }
    }

    // --- Receiving -----------------------------------------------------------------

    override suspend fun receiveRequest(amountSat: Long?): RailReceiveRequest {
        val address = requireService().nextReceiveAddress()
        return RailReceiveRequest(address = address, uri = Bip21.build(address, amountSat), amountSat = amountSat)
    }

    // --- Settings → Bitcoin ----------------------------------------------------------

    suspend fun utxos(): List<OnchainUtxo> = requireService().utxos()

    suspend fun setFrozen(outpoint: OnchainOutpoint, frozen: Boolean) {
        requireService().setFrozen(outpoint, frozen)
    }

    suspend fun publicDescriptors(): OnchainPublicDescriptors = requireService().publicDescriptors()

    suspend fun testConnection(server: OnchainChainServer): Int =
        factory.testConnection(server, expectedNetwork = state.value.network)

    /**
     * Drops this network's chain data and scans again from the seed, up to
     * [stopGap] unused addresses ([OnchainStopGap.Deep] for a deep rescan).
     */
    suspend fun rescan(stopGap: Int = OnchainStopGap.Standard) {
        val target = requireServiceWithServer()
        syncMutex.withLock {
            // Never wipe the SQLite DB while an unresolved signed transaction
            // lives only in it: try to settle it first, otherwise refuse.
            if (!resolvePendingBroadcasts(target)) {
                throw OnchainWalletException.PendingBroadcastsExist()
            }
            mutableState.update { it.copy(phase = OnchainRailState.Phase.Scanning) }
            try {
                val report = target.rescan(stopGap)
                report.events.forEach { announced += it.txid }
                publishSnapshot(target, phase = OnchainRailState.Phase.Ready, syncedAt = now())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                mutableState.update {
                    it.copy(phase = OnchainRailState.Phase.Ready, syncError = error.userMessage())
                }
                throw error
            }
        }
    }

    private fun requireService(): OnchainWalletService = service ?: throw OnchainWalletException.Closed()

    private fun requireServiceWithServer(): OnchainWalletService {
        val target = requireService()
        if (state.value.server == null) throw OnchainWalletException.NoServer()
        return target
    }

    private suspend fun OnchainWalletService.closeQuietly() {
        runCatching { close() }.onFailure { if (it is CancellationException) throw it }
    }

    private fun Throwable.userMessage(): String =
        (this as? OnchainWalletException)?.message ?: OnchainWalletException.Failed().message.orEmpty()

    /** The reviewed quote as a draft: its coins, its amount, its fee at most. */
    private fun RailSendQuote.pinnedDraft() = request.draft(feeRateSatPerVb).copy(
        coins = inputs.takeIf { it.isNotEmpty() } ?: request.coins,
        maxFeeSat = feeSat,
        expectedAmountSat = amountSat,
    )

    private fun RailSendRequest.draft(feeRateSatPerVb: Double) = OnchainSendDraft(
        address = destination.address,
        amountSat = amountSat,
        sendMax = sendMax,
        feeRateSatPerVb = feeRateSatPerVb,
        coins = coins,
    )
}

/** Whether Speed up still applies to a transaction, as the rail last saw it. */
enum class SpeedUpAvailability {
    Available,

    /** It confirmed: nothing left to speed up. */
    Confirmed,

    /** Replaced, dropped, or no longer replaceable. */
    Unavailable,
}

fun OnchainRailState.speedUpAvailability(txid: String): SpeedUpAvailability {
    val transaction = transactions.firstOrNull { it.txid == txid } ?: return SpeedUpAvailability.Unavailable
    return when {
        transaction.isConfirmed -> SpeedUpAvailability.Confirmed
        transaction.canSpeedUp -> SpeedUpAvailability.Available
        else -> SpeedUpAvailability.Unavailable
    }
}

/** The rail's balance: confirmed plus own unconfirmed change; incoming unconfirmed is pending. */
fun OnchainRailState.railBalance(): RailBalance {
    val pendingOutgoing = transactions
        .filter { !it.isConfirmed && it.direction == OnchainDirection.Outgoing }
        .sumOf { it.amountSat + (it.feeSat ?: 0) }
    return RailBalance(
        spendableSat = balance.spendableSat,
        pendingIncomingSat = balance.untrustedPendingSat,
        pendingOutgoingSat = pendingOutgoing,
    )
}

fun OnchainRailState.railActivity(nowEpochMillis: Long): List<RailActivity> = transactions.map { tx ->
    val confirmations = tx.confirmations(tipHeight)
    RailActivity(
        id = onchainActivityId(tx.txid),
        railId = PaymentRailID.Onchain,
        direction = if (tx.direction == OnchainDirection.Incoming) {
            RailActivityDirection.Incoming
        } else {
            RailActivityDirection.Outgoing
        },
        amountSat = tx.amountSat,
        feeSat = tx.feeSat ?: 0,
        timestampEpochMillis = tx.timestampEpochMillis(nowEpochMillis),
        status = if (tx.isConfirmed) RailActivityStatus.Completed else RailActivityStatus.Pending,
        confirmations = confirmations,
        blockHeight = tx.confirmationHeight,
        counterparty = tx.counterpartyAddress,
        txid = tx.txid,
        feeRateSatPerVb = tx.feeRateSatPerVb,
        canSpeedUp = tx.canSpeedUp,
    )
}

/** Stands in for a missing server; the rail never syncs against it. */
private val NoServer = OnchainChainServer.Esplora("")

/** History id of an on-chain rail transaction; distinct from every CDK id. */
fun onchainActivityId(txid: String): String = "onchain:$txid"
