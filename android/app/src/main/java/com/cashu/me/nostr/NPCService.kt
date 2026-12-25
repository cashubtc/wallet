package com.cashu.me.nostr

import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsState
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.storage.restore
import com.cashu.me.storage.snapshot
import com.cashu.me.wallet.ActionErrorMessages
import com.cashu.me.wallet.ReceiveConfirmationOwner

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.cashu.me.storage.StorageKeys
import org.cashudevkit.NpubCashQuote
import org.cashudevkit.npubcashDeriveSecretKeyFromSeed
import org.cashudevkit.npubcashGetPubkey
import java.util.UUID

data class NPCPaymentReceipt(
    val quoteId: String,
    val address: String,
    val amount: Long,
    val paidAtEpochSeconds: Long?,
) {
    fun belongsToReceiveSession(session: NPCReceiveSession): Boolean =
        amount > 0 && address == session.address &&
            session.priorPaidQuoteIds.value?.let { quoteId !in it } == true
}

/** A baseline is captured asynchronously on the first check while the QR is visible and retained across foreground changes. */
class NPCReceiveSession(val address: String) {
    private val mutablePriorPaidQuoteIds = MutableStateFlow<Set<String>?>(null)
    val priorPaidQuoteIds = mutablePriorPaidQuoteIds.asStateFlow()

    internal fun prepare(paidQuoteIds: Set<String>) {
        if (mutablePriorPaidQuoteIds.value == null) mutablePriorPaidQuoteIds.value = paidQuoteIds.toSet()
    }
}

data class NPCQuote(
    val id: String,
    val amount: Long,
    val mintUrl: String?,
    val state: String?,
    val locked: Boolean,
    val createdAtEpochSeconds: Long?,
    val paidAtEpochSeconds: Long?,
    val cdkQuote: NpubCashQuote? = null,
) {
    val isPaid: Boolean get() = state.equals("PAID", ignoreCase = true)
}

data class NPCState(
    val isEnabled: Boolean = false,
    val automaticClaim: Boolean = true,
    val selectedMintUrl: String? = null,
    val lastCheckEpochMillis: Long? = null,
    val lightningAddress: String = "",
    val configuredMintUrl: String = "",
    val isInitialized: Boolean = false,
    val isConnected: Boolean = false,
    val isLoading: Boolean = false,
    val isChangingMint: Boolean = false,
    val isCheckingPayments: Boolean = false,
    val errorMessage: String? = null,
    val pendingPaidQuotes: List<NPCQuote> = emptyList(),
    val claimingQuotes: List<NPCQuote> = emptyList(),
)

interface NPCQuoteClaimHandler {
    fun isNPCQuoteProcessed(quoteId: String): Boolean
    suspend fun claimNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Boolean
}

class NPCService internal constructor(
    private val prefs: SharedPreferences,
    private val settingsState: StateFlow<SettingsState>,
    private val scope: CoroutineScope,
    private val refreshIntervalMillis: Long = 120_000L,
    private val receiveRefreshIntervalMillis: Long = 2_000L,
    private val makeClient: (String, String) -> NPCClient = ::CdkNPCClient,
    private val deriveKeys: (ByteArray) -> Pair<String, String> = { seed ->
        val secret = npubcashDeriveSecretKeyFromSeed(seed)
        secret to npubcashGetPubkey(secret)
    },
) {
    constructor(context: Context, settingsManager: SettingsManager) : this(
        prefs = context.applicationContext.getSharedPreferences("npc_store", Context.MODE_PRIVATE),
        settingsState = settingsManager.state,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )
    private val baseUrl = "https://npubx.cash"
    private val domain = "npubx.cash"
    private var refreshJob: Job? = null
    private var paymentCheckJob: Job? = null
    private var connectionAttempt: Deferred<List<NPCQuote>?>? = null
    private var sessionGeneration = 0L
    private var mintChangeGeneration = 0L
    @Volatile
    private var isBackgroundRefreshPaused = false
    private var client: NPCClient? = null
    private var nostrSecretKey: String? = null
    private var nostrPublicKey: String? = null
    var quoteClaimHandler: NPCQuoteClaimHandler? = null

    private val mutableState = MutableStateFlow(loadInitialState())
    val state: StateFlow<NPCState> = mutableState.asStateFlow()
    private val receiveSessions = mutableMapOf<UUID, NPCReceiveSession>()
    private val observedPaidQuoteIds = mutableSetOf<String>()
    private val mutableReceivedPayments = MutableSharedFlow<NPCPaymentReceipt>(extraBufferCapacity = 16)
    val receivedPayments = mutableReceivedPayments.asSharedFlow()

    init {
        scope.launch {
            settingsState.collect {
                applyPollingPreferences()
            }
        }
    }

    /**
     * Initializes the npub.cash identity exactly as CDK does on iOS: derive the
     * NIP-06 key from the 64-byte BIP39 seed, not from the wallet's legacy
     * Nostr/P2PK key.
     */
    // Wallet setup also calls this from IO; publish keys and session changes
    // on the same dispatcher that owns connection and polling jobs.
    suspend fun initializeWithSeed(seed: ByteArray) = withContext(scope.coroutineContext.minusKey(Job)) {
        val (secretKey, publicKey) = deriveKeys(seed)
        val npub = Bech32.encode("npub", NostrService.hexToBytes(publicKey))

        if (nostrSecretKey != secretKey) disconnect()
        nostrSecretKey = secretKey
        nostrPublicKey = publicKey
        update {
            copy(
                lightningAddress = "$npub@$domain",
                isInitialized = true,
                errorMessage = null,
            )
        }
        initializeIfEnabled()
    }

    fun setEnabled(value: Boolean) {
        if (mutableState.value.isEnabled == value) return
        prefs.edit().putBoolean(StorageKeys.npcEnabled, value).apply()
        update { copy(isEnabled = value, errorMessage = null) }
        if (value) {
            initializeIfEnabled()
        } else {
            disconnect()
        }
    }

    /** Recover an enabled address on startup, foreground, or settings entry. */
    fun initializeIfEnabled() {
        scope.launch {
            connectReturningInitialQuotes()
            applyPollingPreferences()
        }
    }

    fun setAutomaticClaim(value: Boolean) {
        prefs.edit().putBoolean(StorageKeys.npcAutomaticClaim, value).apply()
        update { copy(automaticClaim = value) }
    }

    fun changeMint(mintUrl: String) {
        scope.launch {
            if (!mutableState.value.isEnabled) return@launch
            val session = sessionGeneration
            val generation = ++mintChangeGeneration
            update { copy(isLoading = true, isChangingMint = true, errorMessage = null) }
            val result = runCatching {
                connect()
                if (!isCurrentSession(session)) throw CancellationException()
                setRemoteMint(mintUrl)
            }
            if (!isCurrentSession(session)) return@launch
            val isLatest = mintChangeGeneration == generation
            result.onSuccess { selected ->
                prefs.edit().putString(StorageKeys.npcSelectedMint, selected).apply()
                update {
                    copy(
                        selectedMintUrl = selected,
                        configuredMintUrl = selected,
                        isLoading = if (isLatest) false else isLoading,
                        isChangingMint = if (isLatest) false else isChangingMint,
                        isConnected = true,
                        errorMessage = null,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) {
                    if (isLatest) update { copy(isLoading = false, isChangingMint = false) }
                    throw error
                }
                update {
                    copy(
                        isLoading = if (isLatest) false else isLoading,
                        isChangingMint = if (isLatest) false else isChangingMint,
                        errorMessage = ActionErrorMessages.message(error, ActionErrorMessages.Context.LightningMint),
                    )
                }
            }
        }
    }

    fun checkAndClaimPayments() {
        checkAndClaimPayments(prefetchedQuotes = null)
    }

    /** The same check, returning when it ends, so pull to refresh can hold its spinner. */
    suspend fun refreshPayments() {
        checkAndClaimPayments()
        paymentCheckJob?.join()
    }

    private fun checkAndClaimPayments(prefetchedQuotes: List<NPCQuote>?) {
        if (paymentCheckJob?.isActive == true) return
        paymentCheckJob = scope.launch { checkAndClaimPaymentsNow(prefetchedQuotes) }
    }

    /** The visible sheet owns this job; an already-started claim keeps its app lifetime. */
    suspend fun monitorPayments(receiveSession: NPCReceiveSession) =
        withContext(scope.coroutineContext.minusKey(Job)) {
            val address = receiveSession.address
            val current = mutableState.value
            if (!current.isEnabled || !current.isInitialized || current.lightningAddress != address) return@withContext
            val session = sessionGeneration
            val receiver = UUID.randomUUID()
            receiveSessions[receiver] = receiveSession
            try {
                while (isActive && isCurrentSession(session) && mutableState.value.lightningAddress == address) {
                    checkAndClaimPayments()
                    paymentCheckJob?.join()
                    delay(receiveRefreshIntervalMillis)
                }
            } finally {
                receiveSessions.remove(receiver)
            }
        }

    /** Called after issuance and the wallet's balance/history refresh. */
    internal fun publishReceivedPayment(receipt: NPCPaymentReceipt): ReceiveConfirmationOwner {
        val current = mutableState.value
        if (!current.isEnabled || receipt.address != current.lightningAddress || receipt.amount <= 0) {
            return ReceiveConfirmationOwner.Home
        }
        val inFlow = receiveSessions.values.any {
            receipt.belongsToReceiveSession(it)
        }
        mutableReceivedPayments.tryEmit(receipt)
        return if (inFlow) ReceiveConfirmationOwner.InFlow else ReceiveConfirmationOwner.Home
    }

    suspend fun resetForWalletBoundary() = withContext(scope.coroutineContext.minusKey(Job)) {
        disconnect()
        val committed = prefs.edit()
            .apply { walletScopedKeys.forEach(::remove) }
            .commit()
        check(committed) { "npub.cash settings could not be cleared." }
        mutableState.value = NPCState()
        nostrSecretKey = null
        nostrPublicKey = null
    }

    internal fun snapshotWalletScopedData(): PreferenceSnapshot = prefs.snapshot(walletScopedKeys)

    internal suspend fun pauseForWalletBoundary() = withContext(scope.coroutineContext.minusKey(Job)) {
        val jobs = listOfNotNull(refreshJob, paymentCheckJob, connectionAttempt)
        disconnect()
        mutableState.value = mutableState.value.copy(isEnabled = false)
        jobs.forEach { it.cancelAndJoin() }
    }

    internal suspend fun restoreWalletScopedData(snapshot: PreferenceSnapshot) {
        prefs.restore(snapshot, synchronous = true)
        reloadStoredSettings()
    }

    internal suspend fun reloadStoredSettings() = withContext(scope.coroutineContext.minusKey(Job)) {
        disconnect()
        mutableState.value = loadInitialState()
    }

    internal suspend fun connect() {
        connectReturningInitialQuotes()
    }

    private suspend fun connectReturningInitialQuotes(): List<NPCQuote>? {
        val current = mutableState.value
        val secretKey = nostrSecretKey
        if (!current.isEnabled || !current.isInitialized || secretKey == null) return null
        if (current.isConnected && client != null) return null
        connectionAttempt?.let { return it.await() }

        val session = sessionGeneration
        update { copy(isConnected = false, isLoading = true, errorMessage = null) }
        // Install the handle before execution, including on Main.immediate.
        val attempt = scope.async(start = CoroutineStart.LAZY) {
            establishConnection(secretKey, session)
        }
        connectionAttempt = attempt
        return attempt.await()
    }

    private suspend fun establishConnection(secretKey: String, session: Long): List<NPCQuote>? {
        var candidate: NPCClient? = null
        var fetchedQuotes: List<NPCQuote>? = null
        try {
            val connectedClient = makeClient(baseUrl, secretKey)
            candidate = connectedClient
            val quotes = connectedClient.getQuotes()
            currentCoroutineContext().ensureActive()
            if (!isCurrentSession(session)) return null
            val selected = mutableState.value.selectedMintUrl
            val configured = if (selected != null) {
                try {
                    connectedClient.setMintUrl(selected)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    selected
                }
            } else {
                quotes.firstNotNullOfOrNull { it.mintUrl }.orEmpty()
            }
            currentCoroutineContext().ensureActive()
            if (!isCurrentSession(session)) return null
            client = connectedClient
            candidate = null // Ownership passes to the active session.
            fetchedQuotes = quotes
            update {
                copy(configuredMintUrl = configured, isConnected = true, errorMessage = null)
            }
            return quotes
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!isCurrentSession(session)) return null
            update {
                copy(isConnected = false, errorMessage = ActionErrorMessages.message(error, ActionErrorMessages.Context.LightningConnection))
            }
            return null
        } finally {
            candidate?.close()
            if (isCurrentSession(session)) {
                connectionAttempt = null
                update { copy(isLoading = false) }
                applyPollingPreferences(initialQuotes = fetchedQuotes)
            }
        }
    }

    private fun isCurrentSession(session: Long): Boolean =
        mutableState.value.isEnabled && sessionGeneration == session

    private fun disconnect() {
        sessionGeneration += 1
        mintChangeGeneration += 1
        receiveSessions.clear()
        observedPaidQuoteIds.clear()
        connectionAttempt?.cancel()
        connectionAttempt = null
        paymentCheckJob?.cancel()
        paymentCheckJob = null
        cancelBackgroundRefreshJob()
        client?.close()
        client = null
        update {
            copy(
                isConnected = false,
                isLoading = false,
                isChangingMint = false,
                isCheckingPayments = false,
                errorMessage = null,
                pendingPaidQuotes = emptyList(),
                claimingQuotes = emptyList(),
            )
        }
    }

    private suspend fun checkAndClaimPaymentsNow(prefetchedQuotes: List<NPCQuote>? = null) {
        val settings = settingsState.value
        if (!mutableState.value.isEnabled || !settings.checkIncomingInvoices) return
        val session = sessionGeneration
        val initialQuotes = if (prefetchedQuotes != null) {
            prefetchedQuotes
        } else if (!mutableState.value.isConnected || client == null) {
            connectReturningInitialQuotes()
        } else {
            null
        }
        if (!isCurrentSession(session) || !mutableState.value.isConnected) return

        update { copy(isCheckingPayments = true, errorMessage = null) }
        val result = if (initialQuotes != null) {
            Result.success(initialQuotes)
        } else {
            runCatching { fetchQuotes() }
        }
        if (!isCurrentSession(session)) return
        result.onSuccess { quotes ->
            observedPaidQuoteIds += quotes.filter { it.isPaid || it.state.equals("ISSUED", ignoreCase = true) }.map { it.id }
            // Establish new receivers before issuing any old, unclaimed payments.
            receiveSessions.values.forEach { it.prepare(observedPaidQuoteIds) }
            val now = System.currentTimeMillis()
            prefs.edit().putLong(StorageKeys.npcLastCheck, now).apply()
            val handler = quoteClaimHandler
            val processedQuoteIds = handler?.let { claimHandler ->
                quotes.mapNotNull { quote -> quote.id.takeIf(claimHandler::isNPCQuoteProcessed) }.toSet()
            }.orEmpty()
            val paidQuotes = paidQuotesForProcessing(
                quotes = quotes,
                processedQuoteIds = processedQuoteIds,
            )
            val claimFailures = if (mutableState.value.automaticClaim) {
                claimPaidQuotes(paidQuotes, handler, session)
            } else {
                paidQuotes
            }
            if (!isCurrentSession(session)) return
            update {
                copy(
                    lastCheckEpochMillis = now,
                    isCheckingPayments = false,
                    pendingPaidQuotes = claimFailures,
                    errorMessage = if (claimFailures.isNotEmpty() && mutableState.value.automaticClaim) {
                        "Some received payments could not be added to your wallet. Check for payments again shortly."
                    } else {
                        null
                    },
                )
            }
        }.onFailure { error ->
            if (error is CancellationException) {
                update { copy(isCheckingPayments = false) }
                throw error
            }
            client?.close()
            client = null
            update {
                copy(
                    isConnected = false,
                    isCheckingPayments = false,
                    errorMessage = ActionErrorMessages.message(error, ActionErrorMessages.Context.LightningPayments),
                )
            }
        }
    }

    suspend fun retryPayments() = withContext(scope.coroutineContext.minusKey(Job)) {
        if (paymentCheckJob?.isActive != true) {
            update { copy(pendingPaidQuotes = emptyList()) }
            checkAndClaimPayments()
        }
        paymentCheckJob?.join()
    }

    private suspend fun claimPaidQuotes(
        paidQuotes: List<NPCQuote>,
        handler: NPCQuoteClaimHandler?,
        session: Long,
    ): List<NPCQuote> {
        if (handler == null) return paidQuotes
        return paidQuotes.filterNot { quote ->
            currentCoroutineContext().ensureActive()
            if (!isCurrentSession(session)) return emptyList()
            update { copy(claimingQuotes = listOf(quote)) }
            val claimed = try {
                handler.claimNPCQuote(quote, p2pkPublicKeyFor(quote))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            } finally {
                if (isCurrentSession(session)) update { copy(claimingQuotes = emptyList()) }
            }
            claimed || handler.isNPCQuoteProcessed(quote.id)
        }
    }

    private fun p2pkPublicKeyFor(quote: NPCQuote): String? {
        if (!quote.locked) return null
        val publicKey = nostrPublicKey?.takeIf { it.length == 64 } ?: return null
        return "02$publicKey"
    }

    private fun applyPollingPreferences(initialQuotes: List<NPCQuote>? = null) {
        val settings = settingsState.value
        val state = mutableState.value
        val shouldRun = !isBackgroundRefreshPaused && shouldRunPeriodicInvoiceChecks(
            isEnabled = state.isEnabled,
            isInitialized = state.isInitialized,
            checkIncomingInvoices = settings.checkIncomingInvoices,
            periodicallyCheckIncomingInvoices = settings.periodicallyCheckIncomingInvoices,
        )
        if (!shouldRun) {
            cancelBackgroundRefreshJob()
            return
        }
        if (refreshJob?.isActive == true) {
            // If periodic polling started before the initial connection finished,
            // it skipped the immediate check and went to sleep; consume the fresh
            // connection snapshot now instead of waiting a full interval.
            if (initialQuotes != null && mutableState.value.isConnected) {
                checkAndClaimPayments(prefetchedQuotes = initialQuotes)
            }
            return
        }
        refreshJob = scope.launch {
            // Delay after failure so recovery never recursively retries.
            if (mutableState.value.isConnected) {
                checkAndClaimPayments(prefetchedQuotes = initialQuotes)
            }
            while (isActive) {
                delay(refreshIntervalMillis)
                checkAndClaimPayments()
            }
        }
    }

    /**
     * Resume periodic npub.cash polling when the app enters the foreground
     * (iOS `NPCService.initializeIfEnabled` foreground parity). Safe and idempotent.
     */
    fun startBackgroundRefresh() {
        isBackgroundRefreshPaused = false
        initializeIfEnabled()
    }

    /**
     * Pause periodic npub.cash polling while the app is backgrounded
     * (iOS `NPCService.stopBackgroundRefresh` parity). Safe and idempotent.
     */
    fun stopBackgroundRefresh() {
        isBackgroundRefreshPaused = true
        cancelBackgroundRefreshJob()
    }

    private fun cancelBackgroundRefreshJob() {
        refreshJob?.cancel()
        refreshJob = null
    }

    private suspend fun fetchQuotes(): List<NPCQuote> {
        val connectedClient = client ?: error("Not connected to npub.cash.")
        return connectedClient.getQuotes()
    }

    private suspend fun setRemoteMint(mintUrl: String): String {
        val connectedClient = client ?: error("Not connected to npub.cash.")
        return connectedClient.setMintUrl(mintUrl)
    }

    private fun loadInitialState(): NPCState {
        val selectedMint = prefs.getString(StorageKeys.npcSelectedMint, null)
        val lastCheck = prefs.getLong(StorageKeys.npcLastCheck, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
        return NPCState(
            isEnabled = prefs.getBoolean(StorageKeys.npcEnabled, false),
            automaticClaim = prefs.getBoolean(StorageKeys.npcAutomaticClaim, true),
            selectedMintUrl = selectedMint,
            lastCheckEpochMillis = lastCheck,
            configuredMintUrl = selectedMint.orEmpty(),
        )
    }

    private fun update(transform: NPCState.() -> NPCState) {
        mutableState.value = mutableState.value.transform()
    }

    companion object {
        /** Reset with the wallet. */
        internal val walletScopedKeys = setOf(
            StorageKeys.npcEnabled,
            StorageKeys.npcAutomaticClaim,
            StorageKeys.npcSelectedMint,
            StorageKeys.npcLastCheck,
        )

        internal fun fromCdkQuote(quote: NpubCashQuote): NPCQuote = NPCQuote(
            id = quote.id,
            amount = quote.amount.toLong(),
            mintUrl = quote.mintUrl,
            state = quote.state,
            locked = quote.locked == true,
            createdAtEpochSeconds = quote.createdAt.toLong(),
            paidAtEpochSeconds = quote.paidAt?.toLong(),
            cdkQuote = quote.copy(),
        )

        fun paidQuotesForProcessing(
            quotes: List<NPCQuote>,
            processedQuoteIds: Set<String>,
        ): List<NPCQuote> =
            quotes
                .filter { it.isPaid && it.id !in processedQuoteIds }
                .sortedBy { it.paidAtEpochSeconds ?: it.createdAtEpochSeconds ?: Long.MAX_VALUE }

        internal fun shouldRunPeriodicInvoiceChecks(
            isEnabled: Boolean,
            isInitialized: Boolean,
            checkIncomingInvoices: Boolean,
            periodicallyCheckIncomingInvoices: Boolean,
        ): Boolean = isEnabled && isInitialized && checkIncomingInvoices && periodicallyCheckIncomingInvoices

    }
}
