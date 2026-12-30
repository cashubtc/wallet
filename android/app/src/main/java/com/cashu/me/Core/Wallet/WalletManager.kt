package com.cashu.me.Core

import com.cashu.me.Models.MintUrlIdentity
import java.net.URL
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.cashudevkit.PendingMelt
import org.cashudevkit.QuoteState as CdkQuoteState
import org.cashudevkit.npubcashDeriveSecretKeyFromSeed
import com.cashu.me.Core.CDK.CdkWalletGateway
import com.cashu.me.Core.Platform.WalletDatabasePathManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.cashu.me.Core.Protocols.SecureStorage
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Wallet.isInsufficientBalance
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltProofSelection
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.MintTransferOutcome
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.Models.MintTransferStage
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.RestoreMintResult
import com.cashu.me.Models.SagaTransactionId
import com.cashu.me.Models.SendTokenResult
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.Models.awaitingIssuanceMintQuoteIds
import com.cashu.me.Models.draftMintQuoteIds
import com.cashu.me.Models.hasUnfinishedTransfer
import com.cashu.me.Models.ownedMintQuoteIds
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter

class WalletManager(
    private val secureStorage: SecureStorage,
    private val walletStore: WalletStore,
    private val cashuRequestStore: CashuRequestStore,
    private val settingsManager: SettingsManager,
    private val nostrService: NostrService,
    private val npcService: NPCService,
    private val nwcManager: NwcManager,
    private val nostrMintBackupService: NostrMintBackupService,
    private val databasePathManager: WalletDatabasePathManager,
    private val gateway: CdkWalletGateway,
    private val runStartupMaintenance: Boolean = true,
    private val startNwc: Boolean = true,
    private val pollQuotesInForeground: Boolean = true,
    private val externalServicesEnabled: Boolean = true,
    private val allowCleartextLocalTestMints: Boolean = false,
) : NPCQuoteClaimHandler {
    @Serializable
    private data class WalletReplacementSnapshot(
        val mnemonic: String?,
        val nostrPrivateKey: String?,
        val wallet: PreferenceSnapshot,
        val settings: SettingsWalletScopedSnapshot,
        val nwc: NwcWalletScopedSnapshot,
        val npc: PreferenceSnapshot,
    )

    internal var cashuRequestListener: CashuRequestListener? = null

    /**
     * Wired by AppContainer: closes the on-chain rail's wallet before this
     * wallet's seed or files change (delete, restore, new wallet), so its
     * database moves or goes with the rest of the wallet.
     */
    internal var walletBoundaryHandler: (suspend () -> Unit)? = null
    internal var walletBoundaryResumeHandler: (suspend () -> Unit)? = null

    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        AppLogger.wallet.error("Unhandled wallet coroutine error", error)
        update { copy(isLoading = false, errorMessage = error.message ?: error::class.simpleName) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private val mutableState = MutableStateFlow(WalletState())
    val state: StateFlow<WalletState> = mutableState.asStateFlow()
    private val mutableReceivedPayments = MutableSharedFlow<ReceivedPaymentEvent>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val receivedPayments: SharedFlow<ReceivedPaymentEvent> = mutableReceivedPayments.asSharedFlow()
    private val initializationMutex = Mutex()
    private val replacement = DurableWalletReplacement(secureStorage, databasePathManager.replacementBoundaryFiles())
    private val mintQuoteSyncService = WalletMintQuoteSyncService(gateway, walletStore)
    private val mintTransferService = WalletMintTransferService(
        gateway = gateway,
        walletStore = walletStore,
        mints = { mutableState.value.mints },
        melt = { quoteId, mintUrl, selection -> meltForMintTransfer(quoteId, mintUrl, selection) },
        issue = { quoteId -> issueMintTransferQuote(quoteId) },
    )
    private val focusedMintQuoteMonitor = FocusedMintQuoteMonitor()
    private val mintInfoRefresher = MintInfoRefresher()
    private val transactionLoader = WalletTransactionLoader(
        walletStore = walletStore,
        gateway = gateway,
        probeQuoteIds = { settingsManager.state.value.onchainProbeQuoteIds },
    )
    private val npcQuotesInFlight = mutableSetOf<String>()
    private var processedNPCQuotes = walletStore.loadProcessedNPCQuotes().toMutableSet()

    // Throttle state for passive mint-quote syncs (app start, resume, History
    // open, the foreground poll). Collapses overlapping triggers and
    // rate-limits how often we re-poll the mint so reusable BOLT12 offers
    // don't hammer it (iOS WalletManager+MintQuoteSync parity). Pull-to-refresh
    // calls [syncPendingMintQuotes] directly to bypass the cooldown.
    // Atomic: startup maintenance runs on Dispatchers.IO while the foreground
    // poll runs on the main-scoped job.
    private val mintQuoteSweepMutex = Mutex()
    // 0 = never synced. Written/read across the IO + Main poll jobs.
    private val lastMintQuoteSyncAtMs = AtomicLong(0L)

    // In-process waiters for melts a mint accepted asynchronously (NUT-05),
    // keyed by quote ID. These die with the process; CDK's durable melt sagas
    // plus [syncPendingMeltQuotes] are the relaunch backstop (iOS
    // WalletManager+PendingMelts parity).
    private val pendingMeltWaiters = mutableMapOf<String, Job>()

    // Transfers between mints that are executing right now. Maintenance reads
    // their quotes as untouched until the melt begins, so it leaves them be.
    // Concurrent: the startup sweep runs on Dispatchers.IO.
    private val mintTransfersInFlight = ConcurrentHashMap.newKeySet<String>()
    // When this process began managing the wallet. A transfer draft older than
    // this belongs to a review screen that no longer exists.
    private val startedAtEpochMillis = System.currentTimeMillis()

    // Foreground quote poll (started/stopped on ProcessLifecycle ON_START/ON_STOP
    // so M3 ModalBottomSheet dialog windows don't kill it). Re-checks pending
    // mint + melt quotes while the app is active so a payment lands without
    // pull-to-refresh (iOS parity).
    private var pendingQuotePollJob: Job? = null
    private var startupMaintenanceJob: Job? = null

    suspend fun initialize() {
        initializationMutex.withLock {
            if (mutableState.value.isRuntimeReady) return@withLock

            withContext(Dispatchers.IO) {
                try {
                    recoverWalletReplacement()
                } catch (error: Exception) {
                    AppLogger.wallet.error("Wallet replacement recovery failed", error)
                    update { copy(isInitialized = true, isRuntimeReady = false, isLoading = false,
                        startupFailure = walletStartupFailure(true),
                        errorMessage = "Wallet recovery could not finish. Restart to try again.") }
                    return@withContext
                }
                val hasStoredWallet = secureStorage.contains(StorageKeys.secureWalletMnemonic)

                // Publish the complete cached home model before opening SQLite,
                // decrypting the seed, deriving keys, or starting background services.
                // This is the same cache-first boundary used by iOS.
                if (hasStoredWallet) {
                    // Wallets installed before the completion marker existed
                    // are treated as fully onboarded; only installs from this
                    // version on can be incomplete (e.g. process death before
                    // the first-mint step was passed).
                    if (!settingsManager.hasOnboardingCompletionMarker) {
                        settingsManager.onboardingCompleted = true
                    }
                    loadCachedState(needsOnboarding = !settingsManager.onboardingCompleted || settingsManager.walletRestoreIncomplete)
                } else {
                    update {
                        copy(
                            isInitialized = true,
                            isLoading = false,
                            needsOnboarding = true,
                            mints = walletStore.loadMints(),
                        )
                    }
                }

                runCatching {
                    gateway.initializeLogging()
                    if (hasStoredWallet) {
                        val mnemonic = checkNotNull(secureStorage.loadString(StorageKeys.secureWalletMnemonic)) {
                            "Stored wallet seed could not be decrypted."
                        }
                        walletStore.purgeRetiredKeys()
                        openWalletRepositoryWithRecovery(mnemonic)
                        deriveNostrKey(mnemonic)
                        // Publish local SQLite balance and transaction history
                        // before opening the gateway to background network work
                        // (saga recovery, quote polling, pending-token checks).
                        runCatching { refreshBalance() }
                            .onFailure { AppLogger.wallet.error("Initial local balance refresh failed", it) }
                        runCatching { loadTransactions(includeRemoteObservations = false) }
                            .onFailure { AppLogger.wallet.error("Initial local transaction load failed", it) }
                    }
                    update {
                        copy(
                            isRuntimeReady = true,
                            errorMessage = null,
                            startupFailure = null,
                        )
                    }
                    if (runStartupMaintenance) {
                        startDeferredStartupMaintenance(hasStoredWallet)
                    }
                }.onFailure { error ->
                    AppLogger.wallet.error("Wallet runtime initialization failed", error)
                    val startupFailure = walletStartupFailure(hasStoredWallet)
                    update {
                        copy(
                            isInitialized = true,
                            isRuntimeReady = false,
                            isLoading = false,
                            errorMessage = startupFailure.message,
                            startupFailure = startupFailure,
                        )
                    }
                }
            }
        }
    }

    /**
     * Retries only the prerequisites needed by Lightning-address settings.
     *
     * A wallet runtime startup failure is retried first. If the runtime is
     * already healthy but npub.cash key derivation previously failed, avoid
     * reopening the repository and derive that identity again from the stored
     * wallet seed.
     */
    suspend fun retryLightningAddressSetup() {
        if (!mutableState.value.isRuntimeReady) initialize()
        check(mutableState.value.isRuntimeReady) { "Wallet runtime is not ready." }
        if (npcService.state.value.isInitialized) return

        val mnemonic = withContext(Dispatchers.IO) {
            checkNotNull(secureStorage.loadString(StorageKeys.secureWalletMnemonic)) {
                "Stored wallet seed could not be decrypted."
            }
        }
        withContext(Dispatchers.IO) {
            npcService.initializeWithSeed(walletBip39Seed(mnemonic))
        }
    }

    private fun startDeferredStartupMaintenance(hasStoredWallet: Boolean) {
        startupMaintenanceJob?.cancel()
        startupMaintenanceJob = scope.launch(Dispatchers.IO) {
            // Give Compose a scheduling opportunity to render cached state before
            // background maintenance contends for CDK's operation mutex.
            kotlinx.coroutines.yield()
            if (hasStoredWallet) {
                // Ensure wallets that entered without initialize()'s local pass
                // publish local balance and history before network recovery starts.
                if (mutableState.value.transactionUpdateVersion == 0L) {
                    runCatching { refreshBalance() }
                        .onFailure { AppLogger.wallet.error("Deferred balance refresh failed", it) }
                    runCatching { loadTransactions(includeRemoteObservations = false) }
                        .onFailure { AppLogger.wallet.error("Deferred local transaction load failed", it) }
                }
                reconcileReceivedAccounts()

                // iOS startup maintenance parity: complete/compensate wallet
                // sagas interrupted by a process death (e.g. mid-melt), then
                // settle any melt/mint quotes that moved while the app was gone.
                var recoveredAnySaga = false
                mutableState.value.mints.forEach { mint ->
                    runCatching { gateway.recoverIncompleteSagas(mint.url) }
                        .onSuccess { report ->
                            if (report.recovered > 0L || report.compensated > 0L) {
                                recoveredAnySaga = true
                            }
                            if (report.hasActivity) {
                                AppLogger.wallet.info(
                                    "Recovered wallet sagas for mint ${mint.url}: " +
                                        "recovered=${report.recovered} compensated=${report.compensated} " +
                                        "skipped=${report.skipped} failed=${report.failed}",
                                )
                            }
                        }
                        .onFailure { AppLogger.wallet.error("Wallet saga recovery failed for mint ${mint.url}", it) }
                }
                if (recoveredAnySaga) {
                    runCatching { refreshBalance() }
                        .onFailure { AppLogger.wallet.error("Post-recovery balance refresh failed", it) }
                    runCatching { loadTransactions(includeRemoteObservations = false) }
                        .onFailure { AppLogger.wallet.error("Post-recovery transaction refresh failed", it) }
                }
                // After saga recovery, so a transfer interrupted mid-melt is
                // judged on its recovered state rather than mistaken for one
                // that never started.
                runCatching { mintTransferService.discardAbandonedDrafts(startedAtEpochMillis) }
                    .onFailure { AppLogger.wallet.error("Abandoned transfer draft cleanup failed", it) }
                runCatching { syncPendingMeltQuotes() }
                    .onFailure { AppLogger.wallet.error("Startup pending melt sync failed", it) }
                runCatching { syncPendingMintQuotes() }
                    .onFailure { AppLogger.wallet.error("Startup pending mint quote sync failed", it) }
            }
            if (startNwc) {
                runCatching { nwcManager.startIfEnabled() }
                    .onFailure { AppLogger.wallet.error("Deferred NWC startup failed", it) }
            }

            // Arm quote detection from the runtime-ready path as well: Process
            // lifecycle ON_START may have already fired before isRuntimeReady
            // flipped true. Guard-protected — no-op if the poll is running.
            onAppEnteredForeground()
        }
    }

    suspend fun generateMnemonicForOnboarding(): String =
        withLoadingResult { gateway.generateMnemonic() }

    /**
     * BIP-39 checksum check, without installing anything. Seed entry needs to
     * ask *before* committing to a restore so a mistyped word lands on the
     * review grid rather than on an install failure. iOS twin:
     * `WalletManager.validateMnemonic`.
     */
    suspend fun validateMnemonic(mnemonic: String): Boolean {
        val normalized = MnemonicInput.normalize(mnemonic)
        if (!MnemonicInput.hasSupportedWordCount(normalized)) return false
        return gateway.validateMnemonic(normalized)
    }

    suspend fun createNewWalletFromMnemonic(mnemonic: String) {
        val normalized = MnemonicInput.normalize(mnemonic)
        require(MnemonicInput.hasSupportedWordCount(normalized)) {
            "Seed phrase must be ${MnemonicInput.supportedWordCountLabel} words."
        }
        require(gateway.validateMnemonic(normalized)) { "Invalid seed phrase." }
        withLoading { installCleanWallet(normalized, needsOnboarding = false) }
    }

    suspend fun initializeNewWalletForOnboarding(mnemonic: String) {
        val normalized = MnemonicInput.normalize(mnemonic)
        require(MnemonicInput.hasSupportedWordCount(normalized)) {
            "Seed phrase must be ${MnemonicInput.supportedWordCountLabel} words."
        }
        require(gateway.validateMnemonic(normalized)) { "Invalid seed phrase." }
        // Onboarding resumed after process death: the same seed is already
        // installed — reinstalling would wipe its partially added mints.
        if (mutableState.value.isRuntimeReady &&
            secureStorage.loadString(StorageKeys.secureWalletMnemonic) == normalized
        ) {
            return
        }
        withLoading { installCleanWallet(normalized, needsOnboarding = true) }
    }

    /**
     * Seed persisted by an onboarding run that never completed (process death
     * before the first-mint step was passed). A resumed onboarding must re-show
     * these same words — the user may have written them down already — instead
     * of silently regenerating a new seed.
     */
    suspend fun persistedOnboardingMnemonic(): String? = withContext(Dispatchers.IO) {
        if (settingsManager.onboardingCompleted && !settingsManager.walletRestoreIncomplete) {
            null
        } else {
            secureStorage.loadString(StorageKeys.secureWalletMnemonic)
        }
    }

    /**
     * Phase 1 of seed restore: reuse this seed's ledger or stage another seed's
     * isolated repository. Does **not** force first-launch onboarding
     * — [needsOnboarding] is preserved so:
     *   - first-launch onboarding stays on its restore faces, and
     *   - Settings → Restore keeps the in-app shell (mint staging) instead of
     *     cross-fading to the welcome splash.
     * Phase 3 [completeRestore] clears onboarding when finishing first launch.
     */
    suspend fun initializeRestoredWallet(mnemonic: String) {
        val normalized = MnemonicInput.normalize(mnemonic)
        require(MnemonicInput.hasSupportedWordCount(normalized)) {
            "Seed phrase must be ${MnemonicInput.supportedWordCountLabel} words."
        }
        require(gateway.validateMnemonic(normalized)) { "Invalid seed phrase." }
        val keepOnboarding = mutableState.value.needsOnboarding
        withLoading { installCleanWallet(normalized, needsOnboarding = keepOnboarding, restoring = true) }
    }

    suspend fun deleteWallet() {
        withLoading {
            initializationMutex.withLock {
                cashuRequestListener?.pauseForWalletBoundary()
                nwcManager.stop()
                walletBoundaryHandler?.invoke()
                try {
                    gateway.closeWalletRepository()
                    recoverWalletReplacement()
                    withContext(Dispatchers.IO) { replacement.finishRestore() }
                    recoverWalletReplacement()
                    nwcManager.resetForWalletBoundary()
                    secureStorage.delete(StorageKeys.secureWalletMnemonic)
                    secureStorage.delete(StorageKeys.secureNostrPrivateKey)
                    databasePathManager.removeWalletDatabaseFiles()
                    cashuRequestStore.resetForWalletBoundary()
                    walletStore.removeAllWalletData()
                    settingsManager.resetWalletScopedData()
                    npcService.resetForWalletBoundary()
                    nostrMintBackupService.resetForWalletBoundary()
                    cashuRequestListener?.resetForWalletBoundary(restart = false)
                    mintInfoRefresher.clear()
                    MintLogoBitmapCache.clear()
                    update {
                        WalletState(
                            isInitialized = true,
                            isRuntimeReady = true,
                            needsOnboarding = true,
                        )
                    }
                } catch (error: Throwable) {
                    walletBoundaryResumeHandler?.invoke()
                    throw error
                }
            }
        }
    }

    /**
     * Runs on the manager's scope: the sheet that asked can be swiped away
     * mid-add, and the mint still joins the list. That caller is cancelled
     * as it goes, so nothing it would do with the result runs.
     */
    suspend fun addMint(url: String) {
        scope.async {
            var addedMintUrl: String? = null
            withLoading {
                val normalized = MintUrlIdentity.withDefaultScheme(url)
                MintUrlIdentity.validationError(normalized, allowCleartextLocalTestMints)?.let { throw IllegalArgumentException(it) }
                if (mutableState.value.mints.any { it.url == normalized }) {
                    throw IllegalArgumentException("Mint already exists.")
                }
                // Connect and commit first so the Mints view responds promptly.
                // NUT-09 recovery starts below on the app-lifetime scope and
                // refreshes balances/history after it completes.
                gateway.ensureWallet(normalized)
                val fetched = gateway.fetchMintInfo(normalized)
                    ?: throw IllegalStateException("Mint did not return info via CDK.")
                // An add outlives its sheet, so a second add of the same mint
                // can start while this one is still connecting, and both pass
                // the check above. Whichever commits second finds the mint
                // already there and has nothing left to do: the mint the user
                // asked for is in the list. Nothing suspends between this
                // check and the save, so the two cannot interleave here.
                if (mutableState.value.mints.any { it.url == normalized || it.url == fetched.url }) {
                    return@withLoading
                }
                val updated = mutableState.value.mints + fetched
                walletStore.setMintRemoved(normalized, removed = false)
                mintInfoRefresher.recordChecked(fetched.url)
                walletStore.saveMints(updated)
                if (mutableState.value.activeMint == null) walletStore.activeMintURL = fetched.url
                // Adding a mint never ends onboarding by itself: the first-mint
                // step hands off through the ASCII curtain, which calls
                // completeOnboarding() once it has full cover. Flipping the gate
                // here let the wallet show through for the curtain's first frames.
                loadCachedState(needsOnboarding = mutableState.value.needsOnboarding)
                addedMintUrl = fetched.url
            }

            addedMintUrl?.let { mintUrl ->
                scope.launch {
                    if (mutableState.value.mints.none { it.url == mintUrl }) return@launch

                    runCatching {
                        restoreProofsForAddedMint(
                            mintUrl = mintUrl,
                            restoreMint = { withContext(Dispatchers.IO) { gateway.restoreMint(it) } },
                        )
                        if (mutableState.value.mints.none { it.url == mintUrl }) return@runCatching
                        refreshBalance()
                        loadTransactions(includeRemoteObservations = false)
                    }.onSuccess {
                        AppLogger.wallet.info("Background restore completed for added mint $mintUrl")
                    }.onFailure { error ->
                        AppLogger.wallet.error("Background restore failed for added mint $mintUrl", error)
                    }
                }
            }
            if (externalServicesEnabled) {
                scope.launch { nostrMintBackupService.backupCurrentMintsIfEnabled() }
            }
        }.await()
    }

    suspend fun removeMint(mint: MintInfo) {
        withLoading {
            val trackedMint = mutableState.value.mints.firstOrNull { it.url == mint.url }
                ?: throw IllegalArgumentException("Mint is no longer tracked.")
            // An unfinished transfer stays recorded and resumes when the mint
            // is added again; the remove sheet says so.
            removeMintWalletBeforeCommit(
                mintUrl = trackedMint.url,
                removeWallets = gateway::removeWallets,
            ) {
                // Persist the exclusion before deleting metadata so retained
                // CDK proofs cannot reconnect this mint after a relaunch.
                walletStore.setMintRemoved(trackedMint.url, removed = true)
                mintInfoRefresher.forget(trackedMint.url)
                val updated = mutableState.value.mints.filterNot { it.url == trackedMint.url }
                walletStore.saveMints(updated)
                if (walletStore.activeMintURL == trackedMint.url) {
                    walletStore.activeMintURL = updated.firstOrNull()?.url
                }
                loadCachedState(needsOnboarding = false)
            }
            refreshBalance()
        }
        if (externalServicesEnabled) {
            scope.launch { nostrMintBackupService.backupCurrentMintsIfEnabled() }
        }
    }

    /** A transfer into or out of the mint has been paid for and not finished. */
    fun hasUnfinishedMintTransfer(mintUrl: String): Boolean =
        walletStore.loadMintTransfers().hasUnfinishedTransfer(referencing = mintUrl)

    suspend fun setActiveMint(mint: MintInfo) {
        walletStore.activeMintURL = mint.url
        loadCachedState(needsOnboarding = false)
    }

    suspend fun restoreFromMint(url: String): RestoreMintResult =
        withLoadingResult {
            val normalized = MintUrlIdentity.withDefaultScheme(url)
            MintUrlIdentity.validationError(normalized, allowCleartextLocalTestMints)?.let { throw IllegalArgumentException(it) }
            val trackedMintUrl = ensureMintTracked(normalized)
            val result = withContext(Dispatchers.IO) { gateway.restoreMint(trackedMintUrl) }
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
            result
        }

    suspend fun refreshBalance() {
        val mints = mutableState.value.mints
        val accounts = try { gateway.storedAccounts() } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            AppLogger.wallet.error("Unable to discover stored currency accounts", error)
            return
        }
        val projection = projectStoredBalances(
            accounts = accounts.filter { account -> mints.any { com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.url, account.mintUrl) } },
            previousTotals = mutableState.value.balancesByUnit,
            read = gateway::storedAccountBalance,
        )
        val unitTotals = projection.totals
        val total = unitTotals["sat"] ?: 0L
        // Native balance reads suspend. Preserve mints added or removed while
        // they were in flight instead of writing the old membership back.
        val updated = mutableState.value.mints.map { mint ->
            val account = accounts.firstOrNull { it.unit == "sat" && com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.mintUrl, mint.url) }
            mint.copy(balance = if (account == null) 0L else projection.balances[account] ?: mint.balance)
        }
        walletStore.saveMints(updated)
        walletStore.saveBalancesByUnit(unitTotals)
        update {
            copy(
                balance = total,
                balancesByUnit = unitTotals.toMap(),
                mints = updated,
                activeMint = activeMintFrom(updated),
            )
        }
    }

    /**
     * Refresh NUT-06 mint metadata for tracked mints. Does not toggle
     * [WalletState.isLoading] — call from the Mints screen so the list stays
     * interactive while names/icons update in place (iOS `refreshMintInfo`).
     *
     * Passive calls (`force = false`) skip mints refreshed or checked within
     * [MintInfoRefresher.DEFAULT_TTL_MILLIS]; explicit pull-to-refresh passes
     * `force = true`.
     */
    suspend fun refreshMintInfo(force: Boolean = false) {
        val current = mutableState.value.mints
        if (current.isEmpty()) return

        val updatesByUrl = mintInfoRefresher.refresh(
            mints = current,
            force = force,
            fetchMintInfo = { url ->
                gateway.ensureWallet(url)
                gateway.fetchMintInfo(url)
            },
            onFetchFailed = { url, error ->
                AppLogger.wallet.error("Failed to refresh mint info for $url", error)
            },
        )
        if (updatesByUrl.isEmpty()) return

        val updated = mutableState.value.mints.map { liveMint ->
            updatesByUrl[liveMint.url]?.copy(
                balance = liveMint.balance,
                isActive = liveMint.isActive,
            ) ?: liveMint
        }
        walletStore.saveMints(updated)
        update {
            copy(
                mints = updated,
                activeMint = activeMintFrom(updated),
            )
        }
    }

    /** Mints whose on-chain confirmation requirement was read this session. */
    private val onchainConfirmationsChecked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Read the confirmations a mint needs before it credits an on-chain
     * deposit, once per session, when a deposit at that mint is on screen.
     * The number stored when the mint was added could otherwise go stale. A
     * failed read keeps what is stored; the next deposit on screen tries again.
     */
    fun refreshOnchainConfirmations(mintUrl: String) {
        val key = MintUrlIdentity.normalized(mintUrl)
        if (key in onchainConfirmationsChecked) return
        val mint = mutableState.value.mints.firstOrNull { MintUrlIdentity.normalized(it.url) == key } ?: return
        scope.launch {
            val required = OnchainMintConfirmations.fetch(mint.url) ?: return@launch
            onchainConfirmationsChecked.add(key)
            val current = mutableState.value.mints.firstOrNull { MintUrlIdentity.normalized(it.url) == key }
            if (current?.onchainMintConfirmations == required) return@launch
            val updated = mutableState.value.mints.map {
                if (MintUrlIdentity.normalized(it.url) == key) it.copy(onchainMintConfirmations = required) else it
            }
            walletStore.saveMints(updated)
            update { copy(mints = updated, activeMint = activeMintFrom(updated)) }
        }
    }

    /** Existing units for balance displays; payment options still use metadata. */
    suspend fun storedAccountUnits(mintUrl: String): List<String> = withContext(Dispatchers.IO) {
        gateway.storedAccounts().filter { com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.mintUrl, mintUrl) }.map { it.unit }.distinct().sorted()
    }

    /** Balance of one durable account. Null when storage is unavailable. */
    suspend fun unitBalance(mintUrl: String, unit: String): Long? {
        if (unit.equals("sat", ignoreCase = true)) {
            return mutableState.value.mints.firstOrNull { it.url == mintUrl }?.balance
        }
        return runCatching {
            withContext(Dispatchers.IO) { gateway.unitBalance(mintUrl, unit) }
        }.getOrNull()
    }

    /**
     * Best-effort mint identity for staging / discovery (iOS `fetchMintPreviewInfo`
     * / detail reachability). Creates a CDK wallet entry if needed so logos and
     * names can load, but does not add the mint to the app's saved list.
     * Throws when the mint is unreachable so callers can map Checking → Offline.
     */
    suspend fun fetchLiveMintInfo(mintUrl: String): MintInfo? {
        val normalized = MintUrlIdentity.withDefaultScheme(mintUrl)
        return gateway.fetchMintInfo(normalized)
    }

    suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, unit: String = "sat", description: String? = null, targetMintUrl: String? = null): MintQuoteInfo {
        val mintUrl = targetMintUrl ?: mutableState.value.activeMint?.url ?: throw IllegalStateException("No active mint.")
        val offerDescription = normalizedOfferDescription(description)
        return withLoadingResult {
            gateway.createMintQuote(
                amount, method, mintUrl, unit,
                if (method == PaymentMethodKind.Bolt12) offerDescription else description,
            ).also {
                mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
            }.let { quote ->
                // CDK drops the description from the returned quote (write-only),
                // so re-attach it for callers that persist or display it (iOS
                // `info.description` parity). Offers are immutable, so this
                // matches what was embedded.
                if (method == PaymentMethodKind.Bolt12) quote.copy(description = offerDescription) else quote
            }
        }
    }

    /**
     * Returns the active mint's reusable amountless BOLT12 offer matching
     * [description] (null → the plain, description-less offer). CDK never
     * returns the offer description, so the match joins quotes with the
     * locally stored quote-intent memos keyed by quote id.
     */
    suspend fun existingAmountlessBolt12Offer(unit: String, description: String? = null, targetMintUrl: String? = null): MintQuoteInfo? {
        val mintUrl = targetMintUrl ?: mutableState.value.activeMint?.url ?: return null
        val memosByQuoteId = LinkedHashMap<String, String?>()
        cashuRequestStore.state.value.requests.forEach { request ->
            // First-wins matches offer immutability (iOS `uniquingKeysWith`
            // parity) — a quote's memo is set once and never changes.
            request.quoteId?.let { memosByQuoteId.putIfAbsent(it, request.memo) }
        }
        val quotes = gateway.listUnissuedMintQuotes().map { quote ->
            if (quote.paymentMethod == PaymentMethodKind.Bolt12) {
                quote.copy(description = memosByQuoteId[quote.id])
            } else {
                quote
            }
        }
        return findExistingAmountlessBolt12Offer(
            quotes = quotes,
            mintUrl = mintUrl,
            unit = unit,
            description = description,
        )
    }

    /** The active mint's deposit address to hand out again, if any (iOS parity). */
    suspend fun existingOnchainMintQuote(targetMintUrl: String? = null): MintQuoteInfo? {
        val mintUrl = targetMintUrl ?: mutableState.value.activeMint?.url ?: return null
        return findReusableOnchainAddress(
            quotes = gateway.listUnissuedMintQuotes(),
            mintUrl = mintUrl,
            nowEpochSeconds = System.currentTimeMillis() / 1000,
        )?.also { quote ->
            // Receive shows it now: a network probe becomes an ordinary
            // deposit address, listed and polled from here on (§1).
            val wasProbe = quote.id in settingsManager.state.value.onchainProbeQuoteIds
            settingsManager.releaseOnchainProbeQuote(quote.id)
            if (wasProbe) loadTransactions(includeRemoteObservations = false)
        }
    }

    /**
     * The address of an unpaid on-chain mint quote at [mintUrl], for reading
     * the mint's network (docs/product/onchain-wallet.md §1 "Network"). Reuses
     * the address Receive would hand out; creates one only when there is none,
     * which Receive then reuses. No loading state: this runs in the background.
     */
    suspend fun onchainDepositAddressForNetwork(mintUrl: String): String {
        val existing = findReusableOnchainAddress(
            quotes = gateway.listUnissuedMintQuotes(),
            mintUrl = mintUrl,
            nowEpochSeconds = System.currentTimeMillis() / 1000,
        )
        val quote = existing ?: gateway.createMintQuote(null, PaymentMethodKind.Onchain, mintUrl, "sat", null).also {
            // Created only to learn the network: a probe, invisible in
            // History, pending payments and polling until Receive shows it.
            settingsManager.markOnchainProbeQuote(it.id)
            mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
        }
        return quote.request
    }

    /**
     * One explorer look at the deposit address on screen. Never touches CDK,
     * only the block explorer and local evidence.
     */
    suspend fun observeOnchainDeposit(quote: MintQuoteInfo): OnchainPaymentObservation? =
        transactionLoader.observeOnchainDeposit(quote)

    /** The current seed is never replaced. Approval precedes import so normal
     * quote reconciliation may safely finish this deposit after a restart. */
    suspend fun recoverDeposit(request: DepositRecoveryRequest): DepositRecoveryResult = initializationMutex.withLock {
        check(state.value.isRuntimeReady && !state.value.needsOnboarding) { "Restore or unlock your wallet first." }
        val input = request.validated()
        // Once import begins, retain the repository until native work and local
        // bookkeeping finish, even if the owning screen is disposed.
        withContext(kotlinx.coroutines.NonCancellable) {
            withLoadingResult {
                walletStore.setMintRemoved(input.mintUrl, removed = false)
                val result = try {
                    mintQuoteSyncService.recoverDeposit(
                        importQuote = { gateway.recoverDepositKey(input) },
                        adopt = { quote ->
                            trackReceivedMintLocally(input.mintUrl, quote.unit)
                            mintQuoteSyncService.rememberMintQuoteTimestamp(quote.id)
                        },
                    )
                } finally {
                    // Keep any proofs already committed by NUT-09 or an issue
                    // saga visible even if a later request fails.
                    reconcileReceivedAccounts()
                    refreshBalance()
                    loadTransactions(includeRemoteObservations = false)
                    scope.launch { nostrMintBackupService.backupCurrentMintsIfEnabled() }
                }
                result
            }
        }
    }

    suspend fun checkMintQuote(quoteId: String): MintQuoteInfo =
        withLoadingResult {
            gateway.checkMintQuote(quoteId).also {
                mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
            }
        }

    suspend fun pollMintQuote(quoteId: String): MintQuoteInfo =
        gateway.checkMintQuote(quoteId).also {
            mintQuoteSyncService.rememberMintQuoteTimestamp(it.id)
        }

    fun subscribeToMintQuote(quoteId: String): Flow<MintQuoteInfo> =
        gateway.subscribeToMintQuote(quoteId) { mintQuoteSyncService.shouldAttempt(quoteId) }

    suspend fun mintTokens(quoteId: String): Long =
        mintTokens(
            quoteId = quoteId,
            unit = "sat",
            confirmationOwner = ReceiveConfirmationOwner.InFlow,
        )

    suspend fun mintTokens(
        quoteId: String,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ): Long {
        val amount = withLoadingResult {
            gateway.mintTokens(quoteId).also {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            }
        }
        publishMintQuoteReceipt(quoteId, amount, unit, confirmationOwner)
        return amount
    }

    /**
     * Silent single-quote check + mint if paid. Used by Receive (per-quote
     * poll) and transaction detail open — must not flip the global loading
     * flag (passive UX).
     */
    internal suspend fun refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner,
        force: Boolean = false,
        observingQuoteId: String? = null,
    ): MintQuoteSyncResult {
        val result = reconcileMintQuote(quoteId, force)
        // A prior status poll or websocket check may already have recovered
        // the issue saga. Re-read balances for an already-settled receive too.
        if (result.minted || result.hasSettledPayment) refreshBalance()
        loadTransactions(includeRemoteObservations = false)
        if (observingQuoteId != null &&
            (result.quote == null || result.quote.paymentMethod == PaymentMethodKind.Onchain)
        ) {
            refreshOnchainDepositObservations(observingQuoteId = observingQuoteId)
        }
        result.receivedAmount?.let { amount ->
            publishMintQuoteReceipt(quoteId, amount, result.unit, confirmationOwner)
        }
        return result
    }

    /**
     * The one place a quote is reconciled against its mint, so a transfer's
     * issuance is recorded however it was reached — the transfer itself, a
     * sweep, or a screen showing the quote.
     */
    private suspend fun reconcileMintQuote(quoteId: String, force: Boolean): MintQuoteSyncResult {
        val result = mintQuoteSyncService.syncPendingMintQuote(quoteId, force)
        if (result.hasSettledPayment) mintTransferService.noteIssued(quoteId)
        return result
    }

    /** The detail's lifecycle owns this job; every tick reconciles only its quote. */
    internal suspend fun monitorDisplayedMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ) {
        focusedMintQuoteMonitor.monitor(quoteId, refresh = { id ->
            try {
                refreshPendingMintQuote(
                    id,
                    confirmationOwner = confirmationOwner,
                    observingQuoteId = id,
                ).quote
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("Displayed mint quote sync failed", error)
                null
            }
        })
    }

    /** Advisory UI state only; NUT-25 paid/issued counters remain authoritative. */
    internal fun mintQuoteRetryStatus(quoteId: String) =
        mintQuoteSyncService.retryStatus(quoteId)

    internal fun shouldAttemptMintQuote(quoteId: String): Boolean =
        mintQuoteSyncService.shouldAttempt(quoteId)

    /**
     * Cooldown-gated sync for passive triggers (app start, resume, History
     * open, the foreground poll). Skips when a sync ran within
     * [MINT_QUOTE_SYNC_COOLDOWN_MS]. Pull-to-refresh calls
     * [syncPendingMintQuotes] with `force = true` (explicit user intent).
     * iOS `syncPendingMintQuotesIfStale` parity.
     */
    suspend fun syncPendingMintQuotesIfStale() {
        val last = lastMintQuoteSyncAtMs.get()
        if (last != 0L && System.currentTimeMillis() - last < MINT_QUOTE_SYNC_COOLDOWN_MS) return
        syncPendingMintQuotes(force = false)
    }

    /**
     * Reconcile every persisted mint quote individually. CDK's unissued list
     * deliberately retains all BOLT12 quotes forever, so a reusable offer is
     * checked after dismissal, suspension, and relaunch as well as while its QR
     * is visible. Every path uses [WalletMintQuoteSyncService]'s single lane and
     * verifies `amountPaid` against `amountIssued` before reporting success.
     * Silent by design (iOS parity): must never flip the global loading flag.
     *
     * @param force when false (poll / startup / History open), the pass only
     *   runs when the gateway lane is idle enough; when true (pull-to-refresh),
     *   it preempts cooldown gating (explicit user intent).
     */
    suspend fun syncPendingMintQuotes(force: Boolean = false): Int {
        if (!force && focusedMintQuoteMonitor.isActive) return 0
        // Passive triggers collapse while an existing pass is active. An
        // explicit user refresh waits its turn instead of being silently
        // discarded — this makes `force` real rather than a documentation-only
        // parameter and matches iOS's coordinated forced lane.
        if (force) {
            mintQuoteSweepMutex.lock()
        } else if (!mintQuoteSweepMutex.tryLock()) {
            return 0
        }
        lastMintQuoteSyncAtMs.set(System.currentTimeMillis())
        var recoveredAny = false
        var mintedQuotes = 0
        var selectedQuoteCount = 0
        var completedNormally = false
        var shouldObserveOnchain = false
        try {
            if (force) {
                mutableState.value.mints.forEach { mint ->
                    val report = runCatching { gateway.recoverIncompleteSagas(mint.url) }
                        .onFailure { AppLogger.wallet.error("Mint quote refresh saga recovery failed for ${mint.url}", it) }
                        .getOrNull()
                    if (report != null && (report.recovered > 0L || report.compensated > 0L)) {
                        recoveredAny = true
                    }
                }
            }
            mintTransferService.failEndedTransfers(excluding = mintTransfersInFlight)
            val databaseQuotes = runCatching { gateway.listUnissuedMintQuotes() }
                .onFailure { AppLogger.wallet.error("Mint quote ledger scan failed", it) }
                .getOrDefault(emptyList())
            // Read after the ledger, so a transfer quote created a moment ago
            // already has its record.
            val transfers = walletStore.loadMintTransfers()
            val awaitingIssuanceQuoteIds = transfers.awaitingIssuanceMintQuoteIds
            // App intents are a second durable index. Usually these IDs are
            // already in CDK's list; the union also surfaces a missing local
            // quote instead of silently dropping an older/migrated offer.
            val intentQuoteIds = cashuRequestStore.state.value.requests.mapNotNull { it.quoteId }
            // CDK drops a quote from its unissued list the moment it issues,
            // which saga recovery can do without passing through this sweep.
            // A committed transfer's quote stays listed until it is seen issued.
            val unfundedProbeIds = databaseQuotes
                .filter {
                    it.id in settingsManager.state.value.onchainProbeQuoteIds &&
                        it.amountPaid == 0L &&
                        it.amountIssued == 0L &&
                        it.state == com.cashu.me.Models.MintQuoteState.Unpaid
                }
                .mapTo(HashSet()) { it.id }
            val quoteIds = (databaseQuotes.map { it.id } + intentQuoteIds + awaitingIssuanceQuoteIds)
                .distinct()
                // A transfer still under review has an invoice nothing will
                // pay until the user confirms.
                .minus(transfers.draftMintQuoteIds)
                // An unfunded network-detection probe nobody was shown stays quiet (§1),
                // but a funded one is always reconciled so money is never stranded.
                .minus(unfundedProbeIds)
                .sorted()
            if (!force && focusedMintQuoteMonitor.isActive) return 0
            val selectedQuoteIds = mintQuoteSyncService.selectQuoteIdsForSync(
                quoteIds,
                force,
                reopenedQuoteIds = databaseQuotes.filter {
                    it.paymentMethod == PaymentMethodKind.Onchain && it.amountIssued == 0L
                }.map { it.id }.toSet() +
                    // A transfer's payment can settle after its invoice expired.
                    awaitingIssuanceQuoteIds,
            )
            selectedQuoteCount = selectedQuoteIds.size

            for (quoteId in selectedQuoteIds) {
                if (!force && focusedMintQuoteMonitor.isActive) break
                val result = reconcileMintQuote(quoteId, force)
                result.receivedAmount?.let { amount ->
                    mintedQuotes += 1
                    publishMintQuoteReceipt(
                        quoteId = quoteId,
                        amount = amount,
                        unit = result.unit,
                        confirmationOwner = ReceiveConfirmationOwner.Home,
                    )
                }
                // Each gateway call releases its native mutex. Yield between
                // rows so foreground user work can acquire it before the next
                // maintenance quote; the passive batch itself is capped at two.
                if (!force) yield()
            }
            completedNormally = true
        } finally {
            try {
                val decision = mintQuoteSweepRefreshDecision(
                    force = force,
                    mintedAny = mintedQuotes > 0,
                    recoveredAny = recoveredAny,
                    selectedQuoteCount = if (completedNormally) selectedQuoteCount else 0,
                )
                shouldObserveOnchain = decision.shouldReloadTransactions && !focusedMintQuoteMonitor.isActive
                if (decision.shouldRefreshBalance || decision.shouldReloadTransactions) {
                    // Protect the post-sync balance & history tail from caller
                    // cancellation (e.g. leaving the screen mid-mint) — iOS parity.
                    withContext(NonCancellable) {
                        if (decision.shouldRefreshBalance) refreshBalance()
                        if (decision.shouldReloadTransactions) {
                            loadTransactions(includeRemoteObservations = false)
                        }
                    }
                }
            } finally {
                mintQuoteSweepMutex.unlock()
            }
        }
        if (shouldObserveOnchain) {
            refreshOnchainDepositObservations()
        }
        return mintedQuotes
    }

    override fun isNPCQuoteProcessed(quoteId: String): Boolean =
        quoteId in processedNPCQuotes || quoteId in walletStore.loadProcessedNPCQuotes()

    override suspend fun claimNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Boolean {
        if (isNPCQuoteProcessed(quote.id) || quote.id in npcQuotesInFlight) return true
        npcQuotesInFlight += quote.id
        val address = npcService.state.value.lightningAddress
        return try {
            val mintUrl = quote.mintUrl ?: mutableState.value.activeMint?.url
                ?: throw IllegalStateException("npub.cash quote ${quote.id} has no mint URL.")
            val normalizedMintUrl = ensureMintTracked(mintUrl)
            val amount = gateway.mintNPCQuote(quote.copy(mintUrl = normalizedMintUrl), p2pkPubkey)
            markNPCQuoteProcessed(quote.id)
            p2pkPubkey?.let(settingsManager::markP2PKKeyUsed)
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
            val confirmationOwner = npcService.publishReceivedPayment(com.cashu.me.Core.NPCPaymentReceipt(
                quoteId = quote.id,
                address = address,
                amount = amount,
                paidAtEpochSeconds = quote.paidAtEpochSeconds,
            ))
            publishReceivedPayment(
                amount = amount,
                unit = "sat",
                confirmationOwner = confirmationOwner,
            )
            amount > 0 || isNPCQuoteProcessed(quote.id)
        } catch (error: Throwable) {
            if (mintQuoteSyncService.isAlreadyIssuedMintError(error)) {
                markNPCQuoteProcessed(quote.id)
                true
            } else {
                AppLogger.wallet.error("Failed to mint NPC quote ${quote.id}", error)
                false
            }
        } finally {
            npcQuotesInFlight -= quote.id
        }
    }

    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo =
        withLoadingResult { gateway.createMeltQuote(request, amountSats, preferredMintURL) }

    /** An on-chain melt quote at the mint's fee option for [feeTier] (§8); null is the mint's first. */
    suspend fun createOnchainMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        feeTier: com.cashu.me.Core.Rails.FeeTier?,
    ): MeltQuoteInfo =
        withLoadingResult { gateway.createOnchainMeltQuote(request, amountSats, preferredMintURL, feeTier) }

    /**
     * The input and swap fees melting [quoteId] would charge on top of its fee
     * reserve, learned by preparing the melt and releasing it again; nothing
     * is sent. Pass them back to [meltTokens] so it pays only what was reviewed.
     */
    suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): com.cashu.me.Models.MeltPreparationFees =
        withLoadingResult { gateway.reviewMeltPreparation(quoteId, mintUrl) }

    suspend fun meltTokens(
        quoteId: String,
        mintUrl: String? = null,
        reviewedFees: com.cashu.me.Models.MeltPreparationFees? = null,
    ): MeltPaymentResult =
        withLoadingResult {
            val confirmation = try {
                gateway.meltTokens(quoteId, mintUrl, reviewedFees)
            } catch (failure: com.cashu.me.Core.CDK.MeltPaymentRecoveryException) {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
                throw failure
            }
            val result = confirmation.result
            val pendingMelt = confirmation.pendingMelt
            if (pendingMelt != null) {
                // Mint accepted the payment for asynchronous NUT-05 settlement
                // (the usual case for on-chain melts). CDK persists the melt as
                // a Pending transaction backed by a durable saga, so no local
                // bookkeeping is needed; the in-process waiter below completes
                // the fast path and startup/foreground recovery the slow one.
                watchPendingMelt(pendingMelt, quoteId)
            }
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
            result
        }

    // MARK: - Asynchronous melt settlement (NUT-05, iOS WalletManager+PendingMelts parity)

    /**
     * Wait in the background for an async-accepted melt that is still pending
     * after the gateway's in-lane lightning wait gave up (or is on-chain,
     * which never waits in-lane). Re-`wait()`ing the same handle creates a
     * fresh Rust future, so re-arming after the capped wait is sound. One
     * waiter per quote; the waiter dies with the process and
     * [syncPendingMeltQuotes] takes over after relaunch. Settlement facts
     * (preimage, actual fee) persist on the CDK transaction itself — no
     * app-side metadata to write.
     */
    private fun watchPendingMelt(pendingMelt: PendingMelt, quoteId: String) {
        if (pendingMeltWaiters[quoteId]?.isActive == true) return
        pendingMeltWaiters[quoteId] = scope.launch {
            try {
                withContext(Dispatchers.IO) { pendingMelt.wait() }
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            } catch (error: Throwable) {
                // Recovery polling retries the reconciliation later.
                AppLogger.wallet.error("Pending melt wait failed for quote $quoteId", error)
            } finally {
                pendingMeltWaiters.remove(quoteId)
            }
        }
    }

    /**
     * Reconcile melts still recorded as pending — e.g. after a relaunch killed
     * the in-process waiter. CDK's saga recovery re-checks in-flight melts
     * with their mints and flips the transactions to completed/failed when
     * settlement resolves. Cheap no-op when no saga is incomplete.
     */
    suspend fun syncPendingMeltQuotes() {
        if (!mutableState.value.isRuntimeReady) return

        var settledAny = false
        mutableState.value.mints.forEach { mint ->
            runCatching { gateway.recoverIncompleteSagas(mint.url) }
                .onSuccess { report ->
                    if (report.recovered > 0 || report.compensated > 0) settledAny = true
                }
                .onFailure { AppLogger.wallet.error("Pending melt reconciliation failed for ${mint.url}", it) }
        }

        if (settledAny) {
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
        }
    }

    // MARK: - Foreground quote polling

    /**
     * iOS `scenePhase == .active` parity: one-shot stale mint/melt sync, then
     * arm the repeating poll. Safe to call repeatedly (poll start is
     * idempotent; mint sync is cooldown-gated).
     */
    fun onAppEnteredForeground() {
        if (!pollQuotesInForeground) return
        startPendingQuoteForegroundPolling()
        if (!mutableState.value.isRuntimeReady) return
        npcService.initializeIfEnabled()
        scope.launch {
            try {
                syncPendingMintQuotesIfStale()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("Foreground mint quote sync failed", error)
            }
            try {
                syncPendingMeltQuotes()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLogger.wallet.error("Foreground melt quote sync failed", error)
            }
        }
    }

    /**
     * While the app is active, re-check pending quotes every
     * [PENDING_QUOTE_POLL_INTERVAL_MS] so a payment lands on its own — e.g. a
     * BOLT12 offer paid from another wallet while Home sits open — instead of
     * waiting for pull-to-refresh. The mint sync stays cooldown-gated (the
     * poll interval equals [MINT_QUOTE_SYNC_COOLDOWN_MS], so this never
     * exceeds one pass per interval); the melt sync is a cheap no-op unless a
     * NUT-05 async melt is tracked and its in-process waiter died.
     * Started/stopped from `CashuApp` via [ProcessLifecycleOwner] ON_START /
     * ON_STOP (not the Activity — ModalBottomSheet dialogs must not stop it).
     */
    fun startPendingQuoteForegroundPolling() {
        if (!pollQuotesInForeground) return
        if (pendingQuotePollJob?.isActive == true) return
        pendingQuotePollJob = scope.launch {
            while (isActive) {
                // Delay first: [onAppEnteredForeground] already did the immediate
                // pass (iOS poll-loop + scenePhase one-shot shape).
                delay(PENDING_QUOTE_POLL_INTERVAL_MS)
                if (!isActive) break
                if (!mutableState.value.isRuntimeReady) continue
                try {
                    syncPendingMintQuotesIfStale()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Foreground mint quote sync failed", error)
                }
                try {
                    syncPendingMeltQuotes()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    AppLogger.wallet.error("Foreground melt quote sync failed", error)
                }
            }
        }
    }

    fun stopPendingQuoteForegroundPolling() {
        pendingQuotePollJob?.cancel()
        pendingQuotePollJob = null
    }

    suspend fun sendTokens(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String?, unit: String = "sat"): SendTokenResult {
        val selectedMint = mintUrl ?: mutableState.value.activeMint?.url ?: throw IllegalStateException("No active mint.")
        val normalizedP2PKPubkey = SettingsManager.normalizeP2PKPublicKeyForSend(p2pkPubkey)
        return withLoadingResult {
            val result = gateway.sendEcashToken(
                amount,
                memo,
                normalizedP2PKPubkey,
                selectedMint,
                unit,
                // Full signing set so proofs already locked to our keys can be
                // swapped into the outgoing token (iOS TokenService parity).
                settingsManager.allP2PKSigningKeyHexes(),
            )
            // Keep the token string under its (stable, saga-derived) CDK
            // transaction id so History can re-display it and claim checks can
            // resolve the send operation. Lifecycle state lives in CDK itself.
            try {
                result.transactionId?.let { transactionId ->
                    walletStore.saveSavedTokens(walletStore.loadSavedTokens() + (transactionId to result.token))
                }
                normalizedP2PKPubkey?.let(settingsManager::markP2PKKeyUsed)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                AppLogger.wallet.error("Unable to cache confirmed send", error)
            }
            refreshAfterConfirmedSend({ refreshBalance() }, { loadTransactions(includeRemoteObservations = false) })
            result
        }
    }

    suspend fun sendContactlessToken(amount: Long, mintUrl: String,
        callbacks: com.cashu.me.Core.Services.ContactlessSendCallbacks): SendTokenResult = withLoadingResult {
        try {
            gateway.sendContactlessToken(amount, mintUrl, settingsManager.allP2PKSigningKeyHexes(), callbacks)
                .also { result ->
                    try {
                        result.transactionId?.let { id ->
                            walletStore.saveSavedTokens(walletStore.loadSavedTokens() + (id to result.token))
                        }
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        AppLogger.wallet.error("Unable to cache confirmed send", error)
                    }
                }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                refreshAfterConfirmedSend({ refreshBalance() }, { loadTransactions(includeRemoteObservations = false) })
            }
        }
    }

    suspend fun receiveTokens(tokenString: String): Long =
        receiveTokens(
            tokenString = tokenString,
            confirmationOwner = ReceiveConfirmationOwner.InFlow,
        )

    private suspend fun receiveTokens(
        tokenString: String,
        confirmationOwner: ReceiveConfirmationOwner?,
    ): Long {
        val tokenInfo = com.cashu.me.Models.TokenInfo.parse(tokenString)
        val unit = tokenInfo?.unit ?: "sat"
        val amount = withLoadingResult {
            val p2pkPubkeys = TokenParser.p2pkPubkeys(tokenString)
            val signingKeys = settingsManager.p2pkSigningKeysFor(p2pkPubkeys)
            // This receive has passed approval. Its receipt may reconnect a
            // removed mint, including when the swap response is lost.
            tokenInfo?.mint?.let { walletStore.setMintRemoved(it, removed = false) }
            val received = try {
                gateway.receiveEcashToken(tokenString, signingKeys)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                // The mint may have accepted the swap before the response was
                // lost. Resume CDK's saga; never submit the original token again.
                reconcileReceivedAccounts()
                throw error
            }
            received.also {
                p2pkPubkeys.forEach(settingsManager::markP2PKKeyUsed)
                // iOS parity (WalletManager+Tokens.receiveTokens): track the
                // token's mint only after a successful receive, so an
                // unredeemed token never adds the mint. Without this,
                // refreshBalance/loadTransactions skip the unknown mint and
                // the claimed funds stay invisible.
                trackMintForReceivedToken(
                    tokenString = tokenString,
                    onTrackingFailed = {
                        AppLogger.wallet.error("Failed to track mint for received token", it)
                    },
                    ensureMintTracked = {
                        trackReceivedMintLocally(it, unit)
                        ensureMintTracked(it)
                    },
                )
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            }
        }
        confirmationOwner?.let { publishReceivedPayment(amount, unit, it) }
        return amount
    }

    suspend fun receiveCashuRequestPayment(
        tokenString: String,
        requestId: String?,
        processedId: String? = requestId,
        confirmationOwner: ReceiveConfirmationOwner = ReceiveConfirmationOwner.InFlow,
    ): Long {
        val normalizedProcessedId = processedId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedProcessedId != null && normalizedProcessedId in walletStore.loadProcessedCashuRequests()) {
            return 0
        }
        val amount = receiveTokens(tokenString, confirmationOwner)
        normalizedProcessedId?.let { id ->
            walletStore.saveProcessedCashuRequests((walletStore.loadProcessedCashuRequests() + id).distinct().sorted())
        }
        return amount
    }

    fun isMintKnown(url: String): Boolean {
        val normalized = normalizedMintUrlForSelection(url) ?: return false
        return state.value.mints.any {
            normalizedMintUrlForSelection(it.url) == normalized
        }
    }

    suspend fun receiveNfcCashuRequestPayment(
        tokenString: String,
        processedId: String,
    ): com.cashu.me.Core.CDK.NfcReceiveReceipt {
        val tokenInfo = com.cashu.me.Models.TokenInfo.parse(tokenString)
        val unit = tokenInfo?.unit ?: "sat"
        val receipt = withLoadingResult {
            require(processedId !in walletStore.loadProcessedCashuRequests()) { "This payment was already received." }
            val p2pkPubkeys = TokenParser.p2pkPubkeys(tokenString)
            val signingKeys = settingsManager.p2pkSigningKeysFor(p2pkPubkeys)
            tokenInfo?.mint?.let { walletStore.setMintRemoved(it, removed = false) }
            gateway.receiveNfcEcashToken(tokenString, signingKeys).also {
                p2pkPubkeys.forEach(settingsManager::markP2PKKeyUsed)
                trackMintForReceivedToken(
                    tokenString = tokenString,
                    onTrackingFailed = { AppLogger.wallet.error("Failed to track mint for received NFC token", it) },
                    ensureMintTracked = { ensureMintTracked(it) },
                )
                walletStore.saveProcessedCashuRequests(
                    (walletStore.loadProcessedCashuRequests() + processedId).distinct().sorted(),
                )
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            }
        }
        publishReceivedPayment(
            receipt.amountReceived,
            unit,
            ReceiveConfirmationOwner.InFlow,
        )
        return receipt
    }

    suspend fun settleForeignNfcToken(
        tokenString: String,
        settlementMintUrl: String,
        processedId: String,
    ): com.cashu.me.Core.CDK.ForeignNfcSettlement {
        val unit = com.cashu.me.Models.TokenInfo.parse(tokenString)?.unit ?: "sat"
        val settlement = withLoadingResult {
            require(processedId !in walletStore.loadProcessedCashuRequests()) { "This payment was already received." }
            val source = requireNotNull(com.cashu.me.Models.TokenInfo.parse(tokenString)) { "Invalid token." }
            com.cashu.me.Core.NfcReceive.validateForeignMintUrl(
                url = com.cashu.me.Core.NfcReceive.normalizeNfcMint(source.mint),
                allowLocalTestHost = com.cashu.me.Core.NfcReceive.isLocalTestMintUrl(
                    com.cashu.me.Core.NfcReceive.normalizeNfcMint(settlementMintUrl),
                ),
            )
            // Persist discovery before CDK may consume proofs. Source change and
            // compensated funds must remain visible and participate in startup recovery.
            ensureMintTracked(source.mint)
            ensureMintTracked(settlementMintUrl)
            try {
                gateway.settleForeignNfcToken(tokenString, settlementMintUrl).also {
                    walletStore.saveProcessedCashuRequests(
                        (walletStore.loadProcessedCashuRequests() + processedId).distinct().sorted(),
                    )
                }
            } finally {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            }
        }
        publishReceivedPayment(
            settlement.amountReceived,
            unit,
            ReceiveConfirmationOwner.InFlow,
        )
        return settlement
    }

    fun savePendingReceiveToken(token: PendingReceiveToken) {
        val current = walletStore.loadPendingReceiveTokens()
        val updated = PendingReceiveToken.upsert(current, token)
        walletStore.savePendingReceiveTokens(updated)
        update { copy(pendingReceiveTokens = updated) }
    }

    fun removePendingReceiveToken(tokenId: String) {
        val updated = walletStore.loadPendingReceiveTokens().filterNot { it.tokenId == tokenId }
        walletStore.savePendingReceiveTokens(updated)
        update { copy(pendingReceiveTokens = updated) }
    }

    suspend fun claimPendingReceiveToken(token: PendingReceiveToken): Long {
        val amount = if (token.cashuRequestId != null || token.processedId != null) {
            receiveCashuRequestPayment(
                tokenString = token.token,
                requestId = token.cashuRequestId,
                processedId = token.processedId,
            ).also { received ->
                if (received > 0 && !token.cashuRequestId.isNullOrBlank()) {
                    cashuRequestStore.attachPayment(
                        requestId = token.cashuRequestId,
                        transactionId = token.processedId ?: token.cashuRequestId,
                        amount = received,
                        mintUrl = com.cashu.me.Models.TokenInfo.parse(token.token)?.mint,
                    )
                }
            }
        } else {
            receiveTokens(token.token, ReceiveConfirmationOwner.InFlow)
        }
        removePendingReceiveToken(token.tokenId)
        return amount
    }

    suspend fun checkPendingTokenStatus(transaction: WalletTransaction): Boolean =
        withLoadingResult {
            val claimed = checkPendingSendClaimInternal(transaction)
            if (claimed) {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            }
            claimed
        }

    /**
     * The receipt's Details sheet. Reads the stored quote behind the row from
     * the CDK database only — no mint or explorer traffic — so it opens offline
     * and never changes wallet state. Incoming rows carry a mint quote; outgoing
     * Lightning and on-chain rows a melt quote (iOS parity).
     */
    suspend fun requestMintQuoteSnapshot(request: CashuRequest): MintQuoteInfo? =
        request.quoteId?.let { storedMintQuoteSnapshot(it) }

    /** Reopen the stored request without creating a replacement or selecting another mint. */
    suspend fun storedReceiveQuote(quoteID: String?): MintQuoteInfo? =
        resolveStoredReceiveQuote(quoteID, ::storedMintQuoteSnapshot)

    private suspend fun storedMintQuoteSnapshot(quoteID: String): MintQuoteInfo? {
        return try {
            gateway.storedMintQuote(quoteID)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.wallet.error("Request details quote read failed", error)
            null
        }
    }

    suspend fun transactionTechnicalDetails(
        transaction: WalletTransaction,
        useBitcoinSymbol: Boolean = false,
    ): List<TechnicalDetailSection> {
        val quoteId = transaction.quoteId
        if (quoteId == null || transaction.kind == TransactionKind.Ecash) {
            return TransactionTechnicalDetails.sections(transaction, useBitcoinSymbol = useBitcoinSymbol)
        }
        return try {
            if (transaction.type == TransactionType.Incoming) {
                TransactionTechnicalDetails.sections(
                    transaction,
                    mintQuote = gateway.storedMintQuote(quoteId),
                    useBitcoinSymbol = useBitcoinSymbol,
                )
            } else {
                TransactionTechnicalDetails.sections(
                    transaction,
                    meltQuote = gateway.listMeltQuotes().firstOrNull { it.id == quoteId },
                    useBitcoinSymbol = useBitcoinSymbol,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppLogger.wallet.error("Transaction details quote read failed", error)
            TransactionTechnicalDetails.sections(transaction, useBitcoinSymbol = useBitcoinSymbol)
        }
    }

    private suspend fun checkPendingSendClaimInternal(transaction: WalletTransaction): Boolean {
        val mintUrl = transaction.mintUrl ?: return false
        val sagaId = transaction.sagaId
        if (sagaId != null) {
            return gateway.checkPendingSendClaimed(mintUrl, sagaId, transaction.unit)
        }
        // App-synthesized rows carry no operation; fall back to a direct
        // proof-state probe against the mint.
        val token = transaction.token ?: return false
        return gateway.checkTokenSpendable(token, mintUrl)
    }

    /** Manual claim check for a just-created send, where the caller only holds
     * the token string (Send flow success screen). iOS parity. */
    suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String = "sat"): Boolean =
        withLoadingResult {
            val txId = walletStore.loadSavedTokens().entries.firstOrNull { it.value == token }?.key
            val operationId = txId?.let(SagaTransactionId::operationId)
            if (operationId != null) {
                return@withLoadingResult runCatching {
                    gateway.checkPendingSendClaimed(mintUrl, operationId, unit)
                }.getOrDefault(false)
            }
            // The token predates transaction-id-keyed storage (or came from
            // elsewhere): probe the proofs directly.
            gateway.checkTokenSpendable(token, mintUrl)
        }

    /**
     * Checks pending sent tokens across tracked mints.
     *
     * Passive startup/foreground sweeps keep `showLoading = false` so they
     * never toggle global [WalletState.isLoading] across the UI.
     */
    suspend fun checkAllPendingTokens(showLoading: Boolean = false): Int {
        if (!mutableState.value.isRuntimeReady) return 0

        val runCheck: suspend () -> Int = {
            var claimedCount = 0
            var foundPending = false
            transactionUnitsByMint(mutableState.value.mints).forEach { (mintUrl, units) ->
                units.forEach { unit ->
                    val operationIds = try {
                        gateway.listPendingSendOperationIds(mintUrl, unit)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        AppLogger.wallet.error("Pending send maintenance failed for $mintUrl ($unit)", error)
                        emptyList()
                    }
                    operationIds.forEach { operationId ->
                        foundPending = true
                        val claimed = try {
                            gateway.checkPendingSendClaimed(mintUrl, operationId, unit)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Throwable) {
                            AppLogger.wallet.error("Pending send status check failed for $mintUrl ($unit)", error)
                            false
                        }
                        if (claimed) claimedCount += 1
                    }
                }
            }
            // No local rows to merge anymore: only a claim changes history.
            if (claimedCount > 0) {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            } else if (foundPending) {
                loadTransactions(includeRemoteObservations = false)
            }
            claimedCount
        }

        return if (showLoading) withLoadingResult(runCheck) else runCheck()
    }

    /**
     * Reclaim an unclaimed sent token: CDK swaps the proofs back and marks the
     * transaction failed/revoked, so no local bookkeeping remains.
     */
    suspend fun checkSendRecovery(context: PendingSendRecovery): PendingSendRecovery = withLoadingResult {
        val result = gateway.checkSendRecovery(context)
        refreshBalance()
        loadTransactions(includeRemoteObservations = false)
        result
    }

    suspend fun reclaimPendingSend(operationId: String, mintUrl: String, unit: String): Long = withLoadingResult {
        val amount = gateway.revokePendingSend(mintUrl, operationId, unit)
        refreshBalance()
        loadTransactions(includeRemoteObservations = false)
        amount
    }

    suspend fun reclaimPendingSend(transaction: WalletTransaction): Long {
        val sagaId = transaction.sagaId
            ?: throw IllegalStateException("Transaction has no send operation to revoke.")
        val mintUrl = transaction.mintUrl
            ?: throw IllegalStateException("Transaction has no mint to revoke from.")
        return reclaimPendingSend(sagaId, mintUrl, transaction.unit)
    }

    suspend fun previewReceiveToken(tokenString: String): com.cashu.me.Models.ReceiveTokenPreview =
        gateway.previewReceiveToken(tokenString)

    suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long =
        gateway.estimateCashuPaymentRequestFee(amountSats, mintUrl)

    suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) {
        withLoading {
            payCashuPaymentRequestAndRefresh(
                encoded = encoded,
                customAmountSats = customAmountSats,
                preferredMintURL = preferredMintURL,
                payCashuPaymentRequest = { request, amount, mintUrl ->
                    gateway.payCashuPaymentRequest(request, amount, mintUrl)
                },
                refreshBalance = { refreshBalance() },
                loadTransactions = { loadTransactions(includeRemoteObservations = false) },
            )
        }
    }

    /**
     * Acquire ecash at the requested mint, then pay the Cashu Request.
     *
     * A different held mint funds the target over BOLT11 when possible. If no
     * held mint can cover the transfer and its fee reserve, return the already
     * created target quote so the UI can collect an explicit external top-up.
     */
    internal suspend fun acquireAndPayCashuPaymentRequest(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
    ): CashuRequestAcquireResult = withLoadingResult {
        val trackedTargetMintUrl = ensureMintTracked(targetMintUrl)
        // Refresh live balances before computing the shortfall so we neither
        // under-fund from a stale-high cache nor mint an unnecessary 1 sat if
        // the target mint already holds enough balance.
        refreshBalance()
        val inputFeePpk = try {
            gateway.activeMintInputFeePpk(trackedTargetMintUrl)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }
        // Only the shortfall: a held target's balance counts toward the request.
        val normalizedTarget = normalizedMintUrlForSelection(trackedTargetMintUrl)
        val heldBalance = mutableState.value.mints
            .firstOrNull { normalizedMintUrlForSelection(it.url) == normalizedTarget }
            ?.balance ?: 0L
        val shortfall = cashuRequestTopUpShortfall(amountSats, inputFeePpk, heldBalanceSats = heldBalance)
        if (shortfall == 0L) {
            payCashuPaymentRequestAndRefresh(
                encoded, amountSats, trackedTargetMintUrl,
                payCashuPaymentRequest = { request, amount, mint -> gateway.payCashuPaymentRequest(request, amount, mint) },
                refreshBalance = { refreshBalance() },
                loadTransactions = { loadTransactions(includeRemoteObservations = false) },
            )
            return@withLoadingResult CashuRequestAcquireResult.Paid(null)
        }
        val mintAmount = shortfall
        val targetQuote = gateway.createMintQuote(
            amount = mintAmount,
            method = PaymentMethodKind.Bolt11,
            mintUrl = trackedTargetMintUrl,
            unit = "sat",
        ).also { mintQuoteSyncService.rememberMintQuoteTimestamp(it.id) }

        val source = selectCashuRequestFundingSource(
            mints = mutableState.value.mints,
            targetMintUrl = trackedTargetMintUrl,
            requiredAmountSats = mintAmount,
        ) ?: return@withLoadingResult CashuRequestAcquireResult.NeedsExternalTopUp(
            quote = targetQuote,
            targetMintUrl = trackedTargetMintUrl,
            requestedAmountSats = amountSats,
        )

        val sourceMeltQuote = try {
            gateway.createMeltQuote(
                request = targetQuote.request,
                amountSats = null,
                preferredMintURL = source.url,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            if (failure.isInsufficientBalance) {
                return@withLoadingResult CashuRequestAcquireResult.NeedsExternalTopUp(
                    quote = targetQuote,
                    targetMintUrl = trackedTargetMintUrl,
                    requestedAmountSats = amountSats,
                )
            }
            throw failure
        }

        if (sourceMeltQuote.totalAmount > source.balance) {
            return@withLoadingResult CashuRequestAcquireResult.NeedsExternalTopUp(
                quote = targetQuote,
                targetMintUrl = trackedTargetMintUrl,
                requestedAmountSats = amountSats,
            )
        }

        val fundingConfirmation = gateway.meltTokens(sourceMeltQuote.id, source.url)
        fundingConfirmation.pendingMelt?.let { watchPendingMelt(it, sourceMeltQuote.id) }
        refreshBalance()
        loadTransactions(includeRemoteObservations = false)

        try {
            finishCashuRequestTopUpAndPayInternal(
                encoded = encoded,
                amountSats = amountSats,
                targetMintUrl = trackedTargetMintUrl,
                quoteId = targetQuote.id,
            )
        } catch (_: CashuRequestMintSettling) {
            throw CashuRequestMintSettling(fundingConfirmation.result)
        }
        CashuRequestAcquireResult.Paid(fundingConfirmation.result)
    }

    /** Finish an externally-paid target quote, then pay the pending request. */
    internal suspend fun finishCashuRequestTopUpAndPay(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    ) {
        withLoading {
            finishCashuRequestTopUpAndPayInternal(encoded, amountSats, targetMintUrl, quoteId)
        }
    }

    private suspend fun finishCashuRequestTopUpAndPayInternal(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    ) {
        // Throws CashuRequestMintSettling if issuance hasn't completed yet.
        // Once this returns, proofs are issued — do not mislabel a subsequent
        // insufficient-balance error as still settling (retrying would double-melt).
        mintCashuRequestTopUpWithRetries(quoteId)
        payCashuPaymentRequestAndRefresh(
            encoded, amountSats, targetMintUrl,
            payCashuPaymentRequest = { request, amount, mint -> gateway.payCashuPaymentRequest(request, amount, mint) },
            refreshBalance = { refreshBalance() },
            loadTransactions = { loadTransactions(includeRemoteObservations = false) },
        )
    }

    private suspend fun mintCashuRequestTopUpWithRetries(quoteId: String) {
        repeat(8) { attempt ->
            val quote = try {
                gateway.checkMintQuote(quoteId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
            when (quote?.state) {
                MintQuoteState.Issued -> return
                MintQuoteState.Paid -> {
                    try {
                        gateway.mintTokens(quoteId)
                        return
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Throwable) {
                        if (mintQuoteSyncService.isAlreadyIssuedMintError(failure)) return
                    }
                }
                else -> Unit
            }
            if (attempt < 7) delay(2_500)
        }
        throw CashuRequestMintSettling()
    }

    // MARK: - Transfers between held mints (iOS WalletManager+MintTransfer parity)

    /**
     * Quote moving [amount] from one held mint to another. [amount] is what
     * arrives; the source pays it plus the fee reserve.
     *
     * The quotes exist at both mints from here on. Pass the plan to
     * [executeMintTransfer], or to [discardMintTransferPlan] if the user backs
     * out — never just drop it.
     */
    suspend fun prepareMintTransfer(
        sourceMintUrl: String,
        destinationMintUrl: String,
        amount: Long,
    ): MintTransferPlan = prepareMintTransferPlan {
        mintTransferService.prepare(sourceMintUrl, destinationMintUrl, amount)
    }

    /**
     * Quote the largest amount the source can move to the destination in one
     * payment. Makes several quotes at both mints to find it, so call it for
     * an explicit request only.
     */
    suspend fun prepareMaxMintTransfer(
        sourceMintUrl: String,
        destinationMintUrl: String,
    ): MintTransferPlan = prepareMintTransferPlan {
        mintTransferService.prepareMax(sourceMintUrl, destinationMintUrl)
    }

    /**
     * Run a prepared transfer: pay the destination's invoice from the source,
     * then issue the ecash at the destination.
     *
     * Returns [MintTransferOutcome.Settling] when either leg is slow. Nothing
     * more is needed from the caller then: the pending-quote sweeps finish it,
     * across relaunches.
     */
    suspend fun executeMintTransfer(
        plan: MintTransferPlan,
        onStage: (MintTransferStage) -> Unit = {},
    ): MintTransferOutcome =
        // On the manager's scope: a caller that goes away (the screen closing)
        // must not cancel a transfer between its legs.
        scope.async {
            mintTransfersInFlight += plan.id
            try {
                mintTransferService.execute(plan, onStage).also {
                    AppLogger.wallet.info("Mint transfer ${it.logLabel}")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                // A failed transfer may have removed its quotes or changed its row.
                runCatching { loadTransactions(includeRemoteObservations = false) }
                throw error
            } finally {
                mintTransfersInFlight -= plan.id
            }
        }.await()

    /**
     * Forget a plan the user backed out of. Safe to call at any point: once
     * the melt has started it removes nothing.
     */
    suspend fun discardMintTransferPlan(plan: MintTransferPlan) {
        // On the manager's scope: backing out usually tears the caller down.
        scope.launch { mintTransferService.discard(plan) }.join()
    }

    /**
     * Quoting creates state at both mints, so it runs on the manager's scope
     * and always reaches the draft record. A caller that left meanwhile has
     * nobody to hand the plan to, so the plan is discarded here.
     */
    private suspend fun prepareMintTransferPlan(prepare: suspend () -> MintTransferPlan): MintTransferPlan {
        val preparation = scope.async { prepare() }
        try {
            return preparation.await()
        } catch (cancellation: CancellationException) {
            scope.launch {
                val orphaned = runCatching { preparation.await() }.getOrNull() ?: return@launch
                mintTransferService.discard(orphaned)
            }
            throw cancellation
        }
    }

    private suspend fun meltForMintTransfer(
        quoteId: String,
        mintUrl: String,
        selection: MeltProofSelection,
    ): MeltPaymentResult = when (selection) {
        MeltProofSelection.Automatic -> meltTokens(quoteId, mintUrl)
        is MeltProofSelection.AllUnspentSkippingSwap -> withLoadingResult {
            val confirmation = try {
                gateway.meltAllUnspentSkippingSwap(quoteId, mintUrl, selection.expectedInputFee)
            } catch (failure: com.cashu.me.Core.CDK.MeltPaymentRecoveryException) {
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
                throw failure
            }
            confirmation.residualSettlement?.let { watchResidualMeltSettlement(it, quoteId) }
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
            confirmation.result
        }
    }

    /**
     * The destination leg goes through the shared check → mint → verify lane,
     * so it cannot race a sweep into a second issuance attempt. The quote is a
     * transfer's, so no receipt is published for it.
     */
    private suspend fun issueMintTransferQuote(quoteId: String): Boolean = try {
        refreshPendingMintQuote(
            quoteId = quoteId,
            confirmationOwner = ReceiveConfirmationOwner.InFlow,
            force = true,
            // Keeps each attempt's history reload off the on-chain explorer.
            observingQuoteId = quoteId,
        ).hasSettledPayment
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        // The payment already went out; a failed refresh is just a slow issue.
        AppLogger.wallet.error("Mint transfer issuance check failed", error)
        false
    }

    /**
     * A skip-swap melt that outlived the gateway's settlement cap keeps its
     * native confirmation running. Observe it so balance and history refresh
     * the moment the payment lands, as [watchPendingMelt] does for a handle;
     * [syncPendingMeltQuotes] takes over after a relaunch.
     */
    private fun watchResidualMeltSettlement(settlement: Deferred<*>, quoteId: String) {
        if (pendingMeltWaiters[quoteId]?.isActive == true) return
        pendingMeltWaiters[quoteId] = scope.launch {
            try {
                settlement.await()
                refreshBalance()
                loadTransactions(includeRemoteObservations = false)
            } catch (error: Throwable) {
                // Recovery polling retries the reconciliation later.
                AppLogger.wallet.error("Residual melt settlement failed for quote $quoteId", error)
            } finally {
                pendingMeltWaiters.remove(quoteId)
            }
        }
    }

    suspend fun loadTransactions(
        includeRemoteObservations: Boolean = true,
        observingQuoteId: String? = null,
    ) {
        val result = transactionLoader.load(
            mints = mutableState.value.mints,
            includeRemoteObservations = false,
        )
        // Quote-backed requests (notably the long-lived BOLT12 offer) own their
        // received payments in history. Reconcile before publishing so the UI
        // shows the one reusable-invoice row rather than duplicate payments.
        cashuRequestStore.reconcileIncomingQuotePayments(result.transactions)
        update {
            withLoadedTransactions(
                loadedTransactions = result.transactions,
                loadedPendingReceiveTokens = result.pendingReceiveTokens,
            )
        }
        if (includeRemoteObservations) {
            refreshOnchainDepositObservations(observingQuoteId = observingQuoteId)
        }
    }

    /**
     * Observe unissued on-chain deposit addresses against the block explorer
     * without holding the sweep mutex or blocking the local ledger read.
     * Re-projects local history only when an explorer sighting returned data.
     */
    suspend fun refreshOnchainDepositObservations(observingQuoteId: String? = null) {
        if (!mutableState.value.isRuntimeReady) return
        val observations = transactionLoader.observeUnissuedOnchainDeposits(
            mints = mutableState.value.mints,
            observingQuoteId = observingQuoteId,
        )
        if (observations.isEmpty() || !mutableState.value.isRuntimeReady) return
        val result = transactionLoader.load(
            mints = mutableState.value.mints,
            includeRemoteObservations = false,
            precomputedObservations = observations,
        )
        cashuRequestStore.reconcileIncomingQuotePayments(result.transactions)
        update {
            withLoadedTransactions(
                loadedTransactions = result.transactions,
                loadedPendingReceiveTokens = result.pendingReceiveTokens,
            )
        }
    }

    fun clearError() = update { copy(errorMessage = null, startupFailure = null) }

    fun reportRestoreCompletionFailure() = update {
        copy(errorMessage = "Couldn't finish restore. Your recovered wallet is still available. Try again.")
    }

    fun backupMnemonic(): String? = secureStorage.loadString(StorageKeys.secureWalletMnemonic)

    suspend fun completeOnboarding() {
        settingsManager.onboardingCompleted = true
        settingsManager.walletRestoreIncomplete = false
        loadCachedState(needsOnboarding = false)
        refreshBalance()
        loadTransactions(includeRemoteObservations = false)
    }

    /** Restore complete (iOS completeRestore): dismiss onboarding, then refresh the Nostr backup. */
    suspend fun completeRestore() {
        initializationMutex.withLock {
            withContext(Dispatchers.IO) { replacement.finishRestore() }
            recoverWalletReplacement()
            completeOnboarding()
        }
        // The restored mint list is final now — refresh the Nostr backup with it.
        // (Must not run earlier: publishing while the repository is still empty
        // would replace the addressable backup event with an empty list.)
        if (externalServicesEnabled) {
            scope.launch { nostrMintBackupService.backupCurrentMintsIfEnabled() }
        }
    }

    private fun decodeReplacementSnapshot(encoded: String): WalletReplacementSnapshot = try {
        Json.decodeFromString<WalletReplacementSnapshot>(encoded)
    } catch (_: Exception) {
        // Serialization diagnostics can include input values; this payload contains secrets.
        throw IllegalStateException("Wallet recovery state could not be decoded.")
    }

    private suspend fun recoverWalletReplacement() = withContext(Dispatchers.IO) {
        replacement.recover(
            restoreState = { encoded ->
                val snapshot = decodeReplacementSnapshot(encoded)
                if (snapshot.mnemonic == null) secureStorage.delete(StorageKeys.secureWalletMnemonic)
                else secureStorage.saveString(StorageKeys.secureWalletMnemonic, snapshot.mnemonic)
                walletStore.restoreWalletScopedData(snapshot.wallet)
                settingsManager.restoreWalletScopedData(snapshot.settings)
                nwcManager.restoreWalletScopedData(snapshot.nwc)
                npcService.restoreWalletScopedData(snapshot.npc)
                cashuRequestStore.reload()
                nostrMintBackupService.reloadStoredState()
            },
            cleanupCommittedState = { encoded ->
                val snapshot = decodeReplacementSnapshot(encoded)
                settingsManager.deleteWalletScopedSecrets(snapshot.settings, deleteNostrPrivateKey = false)
                // Cleanup may be retried on a later launch. Do not delete a new
                // imported key the user saved after this replacement committed.
                if (snapshot.nostrPrivateKey != null &&
                    secureStorage.loadString(StorageKeys.secureNostrPrivateKey) == snapshot.nostrPrivateKey
                ) secureStorage.delete(StorageKeys.secureNostrPrivateKey)
            },
        )
    }

    private suspend fun installCleanWallet(mnemonic: String, needsOnboarding: Boolean, restoring: Boolean = false) = initializationMutex.withLock {
        // Finish any previous recovery before starting another replacement.
        recoverWalletReplacement()
        val previousMnemonic = secureStorage.loadString(StorageKeys.secureWalletMnemonic)
        if (restoring && reusesExistingWallet(
                previousMnemonic?.let { gateway.mnemonicEntropy(MnemonicInput.normalize(it)) },
                gateway.mnemonicEntropy(mnemonic),
            )) {
            // Same identity: restore missing proofs into the durable ledger.
            // Do not reset services/preferences or erase quote keys and sagas.
            if (!mutableState.value.isRuntimeReady) {
                openWalletRepositoryWithRecovery(mnemonic)
                deriveNostrKey(mnemonic)
                loadCachedState(needsOnboarding = needsOnboarding)
                update { copy(isRuntimeReady = true) }
            }
            return@withLock
        }
        replacement.requireNoStagedRestore()
        cashuRequestListener?.pauseForWalletBoundary()
        npcService.pauseForWalletBoundary()
        pendingQuotePollJob?.cancelAndJoin()
        startupMaintenanceJob?.cancelAndJoin()
        pendingMeltWaiters.values.toList().forEach { it.cancelAndJoin() }
        pendingMeltWaiters.clear()
        nwcManager.stop()
        walletBoundaryHandler?.invoke()
        gateway.closeWalletRepository()
        mintInfoRefresher.clear()
        update { copy(isRuntimeReady = false) }

        runWalletReplacementCommit(
            installAndCommit = {
                withContext(Dispatchers.IO) { databasePathManager.checkpointBeforeReplacement() }
                val snapshot = WalletReplacementSnapshot(
                    mnemonic = previousMnemonic,
                    nostrPrivateKey = secureStorage.loadString(StorageKeys.secureNostrPrivateKey),
                    wallet = walletStore.snapshotWalletScopedData(),
                    settings = settingsManager.snapshotWalletScopedData(),
                    nwc = nwcManager.snapshotWalletScopedData(),
                    npc = npcService.snapshotWalletScopedData(),
                )
                withContext(Dispatchers.IO) { replacement.begin(Json.encodeToString(snapshot)) }
                nwcManager.resetForWalletBoundary()
                cashuRequestStore.resetForWalletBoundary()
                walletStore.removeAllWalletData()
                settingsManager.prepareForWalletReplacement()
                settingsManager.walletRestoreIncomplete = restoring
                nostrService.resetForWalletBoundary(deleteStoredKey = false)
                npcService.resetForWalletBoundary()
                openWalletRepositoryWithRecovery(mnemonic)
                deriveNostrKey(mnemonic)
                secureStorage.saveString(StorageKeys.secureWalletMnemonic, mnemonic)
                nostrMintBackupService.resetForWalletBoundary()
                settingsManager.onboardingCompleted = !needsOnboarding
                withContext(Dispatchers.IO) {
                    if (restoring) replacement.stageRestore() else replacement.commit()
                }
            },
            rollback = {
                gateway.closeWalletRepository()
                recoverWalletReplacement()
                val recoveredMnemonic = secureStorage.loadString(StorageKeys.secureWalletMnemonic)
                if (recoveredMnemonic != null) {
                    npcService.reloadStoredSettings()
                    openWalletRepositoryWithRecovery(recoveredMnemonic)
                    deriveNostrKey(recoveredMnemonic)
                    loadCachedState(needsOnboarding = !settingsManager.onboardingCompleted || settingsManager.walletRestoreIncomplete)
                    update { copy(isRuntimeReady = true) }
                    if (startNwc) nwcManager.startIfEnabled()
                } else {
                    update { WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = true) }
                }
                cashuRequestListener?.resetForWalletBoundary(restart = externalServicesEnabled && previousMnemonic != null)
            },
            cleanupSteps = listOf(WalletReplacementCleanupStep("wallet recovery journal") { recoverWalletReplacement() }),
            onCleanupFailure = { description, error -> AppLogger.wallet.error("Post-commit $description cleanup failed", error) },
        )
        loadCachedState(needsOnboarding = needsOnboarding)
        if (!needsOnboarding) {
            runCatching { loadTransactions(includeRemoteObservations = false) }
                .onFailure { AppLogger.wallet.error("Initial clean wallet transaction load failed", it) }
        }
        update { copy(isRuntimeReady = true) }
        cashuRequestListener?.resetForWalletBoundary(restart = externalServicesEnabled && !needsOnboarding)
    }

    private fun loadCachedState(needsOnboarding: Boolean) {
        val mints = walletStore.loadMints()
        val cachedBalance = mints.sumOf { it.balance }
        val cachedBalancesByUnit = walletStore.loadBalancesByUnit().toMutableMap().apply {
            this["sat"] = cachedBalance
        }
        val active = activeMintFrom(mints)
        val transactions = transactionLoader.cached(mints)
        val pendingReceiveTokens = walletStore.loadPendingReceiveTokens()
        processedNPCQuotes = walletStore.loadProcessedNPCQuotes().toMutableSet()
        update {
            copy(
                balance = cachedBalance,
                balancesByUnit = cachedBalancesByUnit,
                isInitialized = true,
                isLoading = false,
                needsOnboarding = needsOnboarding,
                mints = mints,
                activeMint = active,
                transactions = transactions,
                pendingReceiveTokens = pendingReceiveTokens,
            )
        }
    }

    private fun markNPCQuoteProcessed(quoteId: String) {
        processedNPCQuotes += quoteId
        walletStore.saveProcessedNPCQuotes(processedNPCQuotes.sorted())
    }

    private fun activeMintFrom(mints: List<MintInfo>): MintInfo? {
        val saved = walletStore.activeMintURL
        return mints.firstOrNull { it.url == saved } ?: mints.firstOrNull()
    }

    /** Publish the durable mint before any online reconciliation can fail. */
    private fun trackReceivedMintLocally(url: String, unit: String) {
        val normalized = MintUrlIdentity.withDefaultScheme(url)
        if (walletStore.isMintRemoved(normalized)) return
        val current = walletStore.loadMints()
        val existing = current.firstOrNull { com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.url, normalized) }
        if (existing != null && unit in existing.units) return
        val updated = if (existing == null) {
            current + MintInfo(url = normalized, name = "Unknown Mint", units = listOf(unit))
        } else {
            current.map { if (it == existing) it.copy(units = (it.units + unit).distinct()) else it }
        }
        walletStore.saveMints(updated)
        if (walletStore.activeMintURL == null) walletStore.activeMintURL = normalized
        update { copy(mints = updated, activeMint = activeMintFrom(updated)) }
    }

    internal suspend fun reconcileReceivedAccounts() {
        val candidates = try {
            gateway.receiveRecoveryCandidates().filterNot { walletStore.isMintRemoved(it.mintUrl) }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            AppLogger.wallet.error("Unable to discover interrupted receipts", error)
            return
        }
        // Track every candidate before network recovery of any one account.
        candidates.forEach { trackReceivedMintLocally(it.mintUrl, it.unit) }
        for (candidate in candidates) {
            if (walletStore.isMintRemoved(candidate.mintUrl)) continue
            try { gateway.recoverReceiveAccount(candidate) } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                AppLogger.wallet.error("Receipt recovery remains pending", error)
            }
        }
        if (candidates.isNotEmpty()) {
            refreshBalance()
            loadTransactions(includeRemoteObservations = false)
        }
        // Deliberately no receive confirmation or token redemption here.
    }

    private suspend fun ensureMintTracked(url: String): String {
        val normalized = MintUrlIdentity.withDefaultScheme(url)
        walletStore.setMintRemoved(normalized, removed = false)
        runCatching { gateway.ensureWallet(normalized) }
            .onFailure { AppLogger.wallet.error("CDK wallet preparation is not available yet for $normalized", it) }
        val existing = walletStore.loadMints().firstOrNull {
            com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.url, normalized)
        }
        if (existing != null && existing.name != "Unknown Mint") return existing.url

        val fetched = runCatching { gateway.fetchMintInfo(normalized) }.onFailure {
            AppLogger.wallet.error("Failed to fetch CDK mint info for $normalized", it)
        }.getOrNull()
        // Re-read after the network suspension so enrichment preserves balances
        // and every currency recovered into the locally persisted placeholder.
        val current = walletStore.loadMints()
        val placeholder = current.firstOrNull {
            com.cashu.me.Core.CDK.mintRemovalUrlsMatch(it.url, normalized)
        }
        if (walletStore.isMintRemoved(normalized)) return normalized
        val enriched = fetched?.copy(
            url = placeholder?.url ?: normalized,
            units = (placeholder?.units.orEmpty() + fetched.units).distinct(),
            balance = placeholder?.balance ?: 0,
            isActive = placeholder?.isActive ?: fetched.isActive,
        ) ?: placeholder ?: MintInfo(
            url = normalized,
            name = runCatching { URL(normalized).host }.getOrNull() ?: "Unknown Mint",
        )
        val updated = if (placeholder == null) current + enriched else
            current.map { if (it == placeholder) enriched else it }
        if (fetched != null) mintInfoRefresher.recordChecked(enriched.url)
        walletStore.saveMints(updated)
        if (walletStore.activeMintURL == null) walletStore.activeMintURL = enriched.url
        update {
            copy(
                mints = updated,
                activeMint = activeMintFrom(updated),
                balance = updated.sumOf { it.balance },
            )
        }
        return enriched.url
    }

    private suspend fun deriveNostrKey(mnemonic: String) {
        // The app's Nostr identity is the NIP-06 key (m/44'/1237'/0'/0/0)
        // derived from the same 64-byte BIP39 seed as the wallet — identical
        // to the npub.cash identity and reproducible by any NIP-06 client.
        // This matches iOS WalletManager+NPC exactly.
        runCatching {
            val seed = walletBip39Seed(mnemonic)
            nostrService.deriveKeypairFromSeed(
                NostrService.hexToBytes(npubcashDeriveSecretKeyFromSeed(seed)),
            )
        }.onFailure { AppLogger.wallet.error("Nostr key derivation failed", it) }

        runCatching {
            npcService.initializeWithSeed(walletBip39Seed(mnemonic))
        }.onFailure { AppLogger.wallet.error("npub.cash key derivation failed", it) }
    }

    private suspend fun openWalletRepositoryWithRecovery(mnemonic: String) {
        val databasePath = databasePathManager.databasePathAfterLegacyMigration()
        val initialResult = runCatching { gateway.openWalletRepository(mnemonic, databasePath) }
        val error = initialResult.exceptionOrNull() ?: return
        if (!shouldAttemptWalletDatabaseRecovery(error)) throw error
        val backup = databasePathManager.backupCorruptedDatabase() ?: throw error
        AppLogger.wallet.info("Wallet DB recovery: moved corrupted database to ${backup.absolutePath}")
        gateway.openWalletRepository(mnemonic, databasePath)
    }

    private suspend fun withLoading(block: suspend () -> Unit) {
        withLoadingResult { block() }
    }

    private suspend fun <T> withLoadingResult(block: suspend () -> T): T {
        update { copy(isLoading = true, errorMessage = null) }
        return try {
            block().also { update { copy(isLoading = false) } }
        } catch (cancellation: CancellationException) {
            update { copy(isLoading = false) }
            throw cancellation
        } catch (error: Throwable) {
            AppLogger.wallet.error("Wallet operation failed", error)
            update { copy(isLoading = false, errorMessage = error.message) }
            throw error
        }
    }

    private fun update(transform: WalletState.() -> WalletState) {
        mutableState.update { it.transform() }
    }

    private fun publishReceivedPayment(
        amount: Long,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ) {
        confirmedReceivedPaymentEvent(amount, unit, confirmationOwner)?.let {
            mutableReceivedPayments.tryEmit(it)
        }
    }

    /**
     * Receipt for ecash issued from a mint quote. A transfer's destination
     * quote is the user's own money arriving, never a payment received.
     */
    private fun publishMintQuoteReceipt(
        quoteId: String,
        amount: Long,
        unit: String,
        confirmationOwner: ReceiveConfirmationOwner,
    ) {
        if (isMintTransferQuote(quoteId)) return
        publishReceivedPayment(amount, unit, confirmationOwner)
    }

    private fun isMintTransferQuote(quoteId: String): Boolean =
        quoteId in walletStore.loadMintTransfers().ownedMintQuoteIds

    internal val deletionAction by lazy {
        WalletDeletionAction(::launch, ::deleteWallet)
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) {
        scope.launch { block() }
    }

    private companion object {
        // Minimum gap between passive mint-quote sync passes. Equal to the
        // foreground poll interval so the poll drives one pass per interval
        // (iOS `mintQuoteSyncCooldown` parity).
        const val MINT_QUOTE_SYNC_COOLDOWN_MS = 10_000L

        // How often the foreground poll re-checks pending quotes while the
        // app is active (iOS `pendingQuotePollInterval` parity).
        const val PENDING_QUOTE_POLL_INTERVAL_MS = 10_000L
    }
}

private val MintTransferOutcome.logLabel: String
    get() = when (this) {
        is MintTransferOutcome.Completed -> "completed"
        is MintTransferOutcome.Settling -> when (leg) {
            MintTransferOutcome.Leg.Payment -> "payment settling"
            MintTransferOutcome.Leg.Issuance -> "issuance settling"
        }
    }

/** BIP39 PBKDF2-HMAC-SHA512 seed, with the NFKD normalization required by BIP39. */
internal fun walletBip39Seed(mnemonic: String, passphrase: String = ""): ByteArray {
    val password = Normalizer.normalize(mnemonic, Normalizer.Form.NFKD).toByteArray(Charsets.UTF_8)
    val salt = Normalizer.normalize("mnemonic$passphrase", Normalizer.Form.NFKD).toByteArray(Charsets.UTF_8)
    val generator = PKCS5S2ParametersGenerator(SHA512Digest()).apply {
        init(password, salt, 2_048)
    }
    return (generator.generateDerivedParameters(512) as KeyParameter).key
}

internal data class MintQuoteSweepRefreshDecision(
    val shouldRefreshBalance: Boolean,
    val shouldReloadTransactions: Boolean,
)

internal fun mintQuoteSweepRefreshDecision(
    force: Boolean,
    mintedAny: Boolean,
    recoveredAny: Boolean,
    selectedQuoteCount: Int,
): MintQuoteSweepRefreshDecision =
    MintQuoteSweepRefreshDecision(
        shouldRefreshBalance = force || mintedAny || recoveredAny,
        shouldReloadTransactions = force || mintedAny || recoveredAny || selectedQuoteCount > 0,
    )
