package com.cashu.me.Core

import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.cashudevkit.npubcashDeriveSecretKeyFromSeed
import com.cashu.me.Core.CDK.CdkWalletGateway
import com.cashu.me.Core.CDK.ForeignNfcSettlement
import com.cashu.me.Core.CDK.NfcReceiveReceipt
import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.Models.ReceiveTokenPreview
import com.cashu.me.Core.Platform.WalletDatabasePathManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.cashu.me.Core.Protocols.SecureStorage
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Core.Wallet.WalletFailureClassifier
import com.cashu.me.Core.Wallet.WalletFailureKind
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintTransferOutcome
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.Models.MintTransferStage
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.PendingReceiveToken
import com.cashu.me.Models.RestoreMintResult
import com.cashu.me.Models.SendTokenResult
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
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
    allowCleartextLocalTestMints: Boolean = false,
) : NPCQuoteClaimHandler {
    @Serializable
    internal data class WalletReplacementSnapshot(
        val mnemonic: String?,
        val nostrPrivateKey: String?,
        val wallet: PreferenceSnapshot,
        val settings: SettingsWalletScopedSnapshot,
        val nwc: NwcWalletScopedSnapshot,
        val npc: PreferenceSnapshot,
    )

    internal var cashuRequestListener: CashuRequestListener? = null

    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        AppLogger.wallet.error("Unhandled wallet coroutine error", error)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private val operations = WalletOperations(scope)
    private val lane = WalletStateLane(walletStore)
    val state: StateFlow<WalletState> = lane.state
    private val receivedPaymentEvents = ReceivedPayments()
    val receivedPayments: SharedFlow<ReceivedPaymentEvent> = receivedPaymentEvents.events
    private val replacement = DurableWalletReplacement(secureStorage, databasePathManager.replacementBoundaryFiles())
    private val ledger = LedgerProjection(
        lane = lane,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        gateway = gateway,
        transactionLoader = WalletTransactionLoader(walletStore, gateway),
    )
    private val mintRegistry = MintRegistry(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        gateway = gateway,
        backUpMints = ::backUpMints,
        allowCleartextLocalTestMints = allowCleartextLocalTestMints,
    )
    private val ecash = EcashTokenCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        settingsManager = settingsManager,
        receivedPayments = receivedPaymentEvents,
        gateway = gateway,
        mints = mintRegistry,
    )
    private val melts = MeltCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        gateway = gateway,
    )
    private val mintTransfers = MintTransferCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        mintQuotes = gateway,
        melts = gateway,
        melt = melts::meltForMintTransfer,
        issueMintQuote = { quoteId -> mintQuotes.issueOwnMintQuote(quoteId, force = true)?.hasSettledPayment == true },
    )
    private val mintQuotes: MintQuoteCoordinator = MintQuoteCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        receivedPayments = receivedPaymentEvents,
        gateway = gateway,
        recoverIncompleteSagas = gateway::recoverIncompleteSagas,
        useWebsockets = { settingsManager.state.value.useWebsockets },
        trackReceivedMint = mintRegistry::trackReceivedMintLocally,
        reconcileReceivedAccounts = ecash::reconcileReceivedAccounts,
        noteTransferIssued = { quoteId -> mintTransfers.noteIssued(quoteId) },
        failEndedTransfers = { mintTransfers.failEndedTransfers() },
        backUpMints = ::backUpMints,
    )
    private val lightningAddressClaims = LightningAddressClaims(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        settingsManager = settingsManager,
        npcService = npcService,
        receivedPayments = receivedPaymentEvents,
        gateway = gateway,
        mints = mintRegistry,
    )
    private val cashuRequestTopUps = CashuRequestTopUpEngine(
        shortfall = ::cashuRequestShortfall,
        createTopUpQuote = mintQuotes::createTopUpQuote,
        fundingSource = { amountSats, targetMintUrl ->
            selectCashuRequestFundingSource(
                mints = lane.current.mints,
                targetMintUrl = targetMintUrl,
                requiredAmountSats = amountSats,
            )
        },
        createFundingQuote = { request, sourceMintUrl ->
            gateway.createMeltQuote(request = request, amountSats = null, preferredMintURL = sourceMintUrl)
        },
        fund = melts::melt,
        fundingEndedUnpaid = gateway::meltEndedUnpaid,
        issue = mintQuotes::issueOwnMintQuote,
        pay = { encoded, amountSats, targetMintUrl ->
            payCashuPaymentRequestAndRefresh(
                encoded, amountSats, targetMintUrl,
                payCashuPaymentRequest = { request, amount, mint -> gateway.payCashuPaymentRequest(request, amount, mint) },
                refreshBalance = { ledger.refreshBalance() },
                loadTransactions = { ledger.loadTransactions(includeRemoteObservations = false) },
            )
        },
    )

    // Foreground quote poll (started and stopped by `AppRuntime`). Re-checks pending
    // mint + melt quotes while the app is active so a payment lands without
    // pull-to-refresh (iOS parity).
    private var pendingQuotePollJob: Job? = null
    private var startupMaintenanceJob: Job? = null

    suspend fun initialize() {
        operations.initializationMutex.withLock {
            if (lane.current.isRuntimeReady) return@withLock

            withContext(Dispatchers.IO) {
                try {
                    recoverWalletReplacement()
                } catch (error: Exception) {
                    AppLogger.wallet.error("Wallet replacement recovery failed", error)
                    lane.update { copy(isInitialized = true, isRuntimeReady = false,
                        startupFailure = walletStartupFailure(true)) }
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
                    ledger.loadCachedState(needsOnboarding = !settingsManager.onboardingCompleted || settingsManager.walletRestoreIncomplete)
                } else {
                    lane.update {
                        copy(
                            isInitialized = true,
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
                        runCatching { ledger.refreshBalance() }
                            .onFailure { AppLogger.wallet.error("Initial local balance refresh failed", it) }
                        runCatching { ledger.loadTransactions(includeRemoteObservations = false) }
                            .onFailure { AppLogger.wallet.error("Initial local transaction load failed", it) }
                    }
                    lane.update {
                        copy(
                            isRuntimeReady = true,
                            startupFailure = null,
                        )
                    }
                    if (runStartupMaintenance) {
                        startDeferredStartupMaintenance(hasStoredWallet)
                    }
                }.onFailure { error ->
                    AppLogger.wallet.error("Wallet runtime initialization failed", error)
                    lane.update {
                        copy(
                            isInitialized = true,
                            isRuntimeReady = false,
                            startupFailure = walletStartupFailure(hasStoredWallet),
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
        if (!lane.current.isRuntimeReady) initialize()
        check(lane.current.isRuntimeReady) { "Wallet runtime is not ready." }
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
                if (lane.current.transactionUpdateVersion == 0L) {
                    maintenanceStep("Deferred balance refresh") { operations.walletOperation { ledger.refreshBalance() } }
                    maintenanceStep("Deferred local transaction load") {
                        operations.walletOperation { ledger.loadTransactions(includeRemoteObservations = false) }
                    }
                }
                maintenanceStep("Receipt recovery") { operations.walletOperation { ecash.reconcileReceivedAccounts() } }

                // iOS startup maintenance parity: complete/compensate wallet
                // sagas interrupted by a process death (e.g. mid-melt), then
                // settle any melt/mint quotes that moved while the app was gone.
                var recoveredAnySaga = false
                lane.current.mints.forEach { mint ->
                    maintenanceStep("Wallet saga recovery for mint ${mint.url}") {
                        val report = operations.walletOperation { gateway.recoverIncompleteSagas(mint.url) }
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
                }
                if (recoveredAnySaga) {
                    maintenanceStep("Post-recovery balance refresh") { operations.walletOperation { ledger.refreshBalance() } }
                    maintenanceStep("Post-recovery transaction refresh") {
                        operations.walletOperation { ledger.loadTransactions(includeRemoteObservations = false) }
                    }
                }
                // After saga recovery, so a transfer interrupted mid-melt is
                // judged on its recovered state rather than mistaken for one
                // that never started.
                maintenanceStep("Abandoned transfer draft cleanup") {
                    operations.walletOperation { mintTransfers.discardAbandonedDrafts() }
                }
                maintenanceStep("Startup pending melt sync") { syncPendingMeltQuotes() }
                maintenanceStep("Startup pending mint quote sync") { syncPendingMintQuotes() }
            }
            if (startNwc) maintenanceStep("Deferred NWC startup") { operations.walletOperation { nwcManager.startIfEnabled() } }
        }
    }

    /**
     * Each step is a wallet operation of its own. It writes to the wallet, so
     * deleting or replacing the wallet has to wait for it, but only for the
     * step that is running. The steps left over were meant for the wallet that
     * is gone, so they end with it. Any other failure leaves the next step to run.
     */
    private suspend fun maintenanceStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (replaced: WalletReplaced) {
            throw replaced
        } catch (error: Throwable) {
            currentCoroutineContext().ensureActive()
            AppLogger.wallet.error("$name failed", error)
        }
    }

    suspend fun generateMnemonicForOnboarding(): String =
        operations.loggingFailures { gateway.generateMnemonic() }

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
        operations.loggingFailures { installCleanWallet(normalized, needsOnboarding = false) }
    }

    suspend fun initializeNewWalletForOnboarding(mnemonic: String) {
        val normalized = MnemonicInput.normalize(mnemonic)
        require(MnemonicInput.hasSupportedWordCount(normalized)) {
            "Seed phrase must be ${MnemonicInput.supportedWordCountLabel} words."
        }
        require(gateway.validateMnemonic(normalized)) { "Invalid seed phrase." }
        // Onboarding resumed after process death: the same seed is already
        // installed — reinstalling would wipe its partially added mints.
        if (lane.current.isRuntimeReady &&
            secureStorage.loadString(StorageKeys.secureWalletMnemonic) == normalized
        ) {
            return
        }
        operations.loggingFailures { installCleanWallet(normalized, needsOnboarding = true) }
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
        val keepOnboarding = lane.current.needsOnboarding
        operations.loggingFailures { installCleanWallet(normalized, needsOnboarding = keepOnboarding, restoring = true) }
    }

    suspend fun deleteWallet() {
        operations.loggingFailures {
            operations.walletBoundary {
                operations.gate.retireWallet()
                ledger.dropReadsInFlight()
                val walletScoped = walletScopedRegistry()
                walletScoped.pause(WalletBoundary.Delete)
                recoverWalletReplacement()
                withContext(Dispatchers.IO) { replacement.finishRestore() }
                recoverWalletReplacement()
                walletScoped.delete()
                ledger.dropReadsInFlight()
                mintRegistry.forgetCheckedMints()
                operations.gate.admitNextWallet()
                lane.update {
                    WalletState(
                        isInitialized = true,
                        isRuntimeReady = true,
                        needsOnboarding = true,
                    )
                }
            }
        }
    }

    /**
     * Change a Wallet Connect setting. That restarts a service on this wallet,
     * so it is finished even if Settings has closed; progress and problems
     * show in [NwcManager.state].
     */
    fun updateWalletConnect(change: suspend NwcManager.() -> Unit) {
        scope.launch { runCatching { operations.walletOperation { nwcManager.change() } } }
    }

    // MARK: - Mints

    suspend fun addMint(url: String) = mintRegistry.addMint(url)

    suspend fun removeMint(mint: MintInfo) = mintRegistry.removeMint(mint)

    suspend fun setActiveMint(mint: MintInfo) = mintRegistry.setActiveMint(mint)

    suspend fun restoreFromMint(url: String): RestoreMintResult = mintRegistry.restoreFromMint(url)

    suspend fun refreshMintInfo(force: Boolean = false) = mintRegistry.refreshMintInfo(force)

    fun refreshOnchainConfirmations(mintUrl: String) = mintRegistry.refreshOnchainConfirmations(mintUrl)

    suspend fun storedAccountUnits(mintUrl: String): List<String> = mintRegistry.storedAccountUnits(mintUrl)

    suspend fun unitBalance(mintUrl: String, unit: String): Long? = mintRegistry.unitBalance(mintUrl, unit)

    suspend fun fetchLiveMintInfo(mintUrl: String): MintInfo? = mintRegistry.fetchLiveMintInfo(mintUrl)

    fun isMintKnown(url: String): Boolean = mintRegistry.isMintKnown(url)

    // MARK: - Mint quotes

    suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, unit: String = "sat", description: String? = null, targetMintUrl: String? = null): MintQuoteInfo =
        mintQuotes.createMintQuote(amount, method, unit, description, targetMintUrl)

    suspend fun existingAmountlessBolt12Offer(unit: String, description: String? = null, targetMintUrl: String? = null): MintQuoteInfo? =
        mintQuotes.existingAmountlessBolt12Offer(unit, description, targetMintUrl)

    suspend fun existingOnchainMintQuote(targetMintUrl: String? = null): MintQuoteInfo? =
        mintQuotes.existingOnchainMintQuote(targetMintUrl)

    suspend fun recoverDeposit(request: DepositRecoveryRequest): DepositRecoveryResult = mintQuotes.recoverDeposit(request)

    suspend fun checkMintQuote(quoteId: String): MintQuoteInfo = mintQuotes.checkMintQuote(quoteId)

    suspend fun mintTokens(quoteId: String): Long = mintQuotes.mintTokens(quoteId)

    suspend fun mintTokens(quoteId: String, unit: String, confirmationOwner: ReceiveConfirmationOwner): Long =
        mintQuotes.mintTokens(quoteId, unit, confirmationOwner)

    internal suspend fun refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Boolean = false,
    ): MintQuoteSyncResult = mintQuotes.refreshPendingMintQuote(quoteId, confirmationOwner, force)

    internal fun watchMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
    ): Flow<WatchedMintQuote> = mintQuotes.watchMintQuote(quoteId, confirmationOwner)

    internal fun mintQuoteRetryStatus(quoteId: String) = mintQuotes.mintQuoteRetryStatus(quoteId)

    suspend fun syncPendingMintQuotesIfStale() = mintQuotes.syncPendingMintQuotesIfStale()

    suspend fun syncPendingMintQuotes(force: Boolean = false): Int = mintQuotes.syncPendingMintQuotes(force)

    override fun isNPCQuoteProcessed(quoteId: String): Boolean = lightningAddressClaims.isNPCQuoteProcessed(quoteId)

    override suspend fun claimNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Boolean =
        lightningAddressClaims.claimNPCQuote(quote, p2pkPubkey)

    // MARK: - Melts

    suspend fun createMeltQuote(request: String, amountSats: Long? = null, preferredMintURL: String? = null): MeltQuoteInfo =
        melts.createMeltQuote(request, amountSats, preferredMintURL)

    suspend fun meltTokens(quoteId: String, mintUrl: String? = null): MeltPaymentResult = melts.meltTokens(quoteId, mintUrl)

    suspend fun syncPendingMeltQuotes() = melts.syncPendingMeltQuotes()

    // MARK: - Foreground quote polling

    /**
     * iOS `scenePhase == .active` parity: one-shot stale mint/melt sync, then
     * arm the repeating poll. Safe to call repeatedly (poll start is
     * idempotent; mint sync is cooldown-gated).
     */
    fun onAppEnteredForeground() {
        if (!pollQuotesInForeground) return
        startPendingQuoteForegroundPolling()
        if (!lane.current.isRuntimeReady) return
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
     * Started and stopped by `AppRuntime`: foreground is the process's, not the
     * Activity's, since ModalBottomSheet dialogs must not stop it.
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
                if (!lane.current.isRuntimeReady) continue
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

    suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long =
        gateway.estimateCashuPaymentRequestFee(amountSats, mintUrl)

    suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) {
        operations.outgoingPayment {
            payCashuPaymentRequestAndRefresh(
                encoded = encoded,
                customAmountSats = customAmountSats,
                preferredMintURL = preferredMintURL,
                payCashuPaymentRequest = { request, amount, mintUrl ->
                    gateway.payCashuPaymentRequest(request, amount, mintUrl)
                },
                refreshBalance = { ledger.refreshBalance() },
                loadTransactions = { ledger.loadTransactions(includeRemoteObservations = false) },
            )
        }
    }

    /** Fund the requested mint with what it is missing, then pay the request: [CashuRequestTopUpEngine]. */
    internal suspend fun acquireAndPayCashuPaymentRequest(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
    ): CashuRequestAcquireResult = operations.outgoingPayment {
        cashuRequestTopUps.acquireAndPay(encoded, amountSats, mintRegistry.ensureMintTracked(targetMintUrl))
    }

    /** Finish an externally-paid target quote, then pay the pending request. */
    internal suspend fun finishCashuRequestTopUpAndPay(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    ) = operations.outgoingPayment { cashuRequestTopUps.finishAndPay(encoded, amountSats, targetMintUrl, quoteId) }

    private suspend fun cashuRequestShortfall(amountSats: Long, targetMintUrl: String): Long {
        // Refresh live balances before computing the shortfall so we neither
        // under-fund from a stale-high cache nor mint an unnecessary 1 sat if
        // the target mint already holds enough balance.
        ledger.refreshBalance()
        val inputFeePpk = try {
            gateway.activeMintInputFeePpk(targetMintUrl)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }
        // Only the shortfall: a held target's balance counts toward the request.
        val normalizedTarget = normalizedMintUrlForSelection(targetMintUrl)
        val heldBalance = lane.current.mints
            .firstOrNull { normalizedMintUrlForSelection(it.url) == normalizedTarget }
            ?.balance ?: 0L
        return cashuRequestTopUpShortfall(amountSats, inputFeePpk, heldBalanceSats = heldBalance)
    }

    // MARK: - Ecash tokens

    suspend fun sendTokens(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String?, unit: String = "sat"): SendTokenResult =
        ecash.sendTokens(amount, memo, p2pkPubkey, mintUrl, unit)

    /** The one payment that stays with its caller: see [EcashTokenCoordinator.sendContactlessToken]. */
    suspend fun sendContactlessToken(amount: Long, mintUrl: String, callbacks: ContactlessSendCallbacks): SendTokenResult =
        ecash.sendContactlessToken(amount, mintUrl, callbacks)

    suspend fun checkPendingTokenStatus(transaction: WalletTransaction): Boolean = ecash.checkPendingTokenStatus(transaction)

    suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String = "sat"): Boolean =
        ecash.checkSentTokenClaim(token, mintUrl, unit)

    suspend fun checkAllPendingTokens(): Int = ecash.checkAllPendingTokens()

    suspend fun checkSendRecovery(context: PendingSendRecovery): PendingSendRecovery = ecash.checkSendRecovery(context)

    suspend fun reclaimPendingSend(operationId: String, mintUrl: String, unit: String): Long =
        ecash.reclaimPendingSend(operationId, mintUrl, unit)

    suspend fun previewReceiveToken(tokenString: String): ReceiveTokenPreview = ecash.previewReceiveToken(tokenString)

    suspend fun receiveTokens(tokenString: String): Long = ecash.receiveTokens(tokenString)

    suspend fun receiveCashuRequestPayment(
        tokenString: String,
        requestId: String?,
        processedId: String? = requestId,
        confirmationOwner: ReceiveConfirmationOwner = ReceiveConfirmationOwner.InFlow,
    ): Long = ecash.receiveCashuRequestPayment(tokenString, requestId, processedId, confirmationOwner)

    suspend fun receiveNfcCashuRequestPayment(tokenString: String, processedId: String): NfcReceiveReceipt =
        ecash.receiveNfcCashuRequestPayment(tokenString, processedId)

    suspend fun settleForeignNfcToken(tokenString: String, settlementMintUrl: String, processedId: String): ForeignNfcSettlement =
        ecash.settleForeignNfcToken(tokenString, settlementMintUrl, processedId)

    fun savePendingReceiveToken(token: PendingReceiveToken) = ecash.savePendingReceiveToken(token)

    fun removePendingReceiveToken(tokenId: String) = ecash.removePendingReceiveToken(tokenId)

    suspend fun claimPendingReceiveToken(token: PendingReceiveToken): Long = ecash.claimPendingReceiveToken(token)

    internal suspend fun reconcileReceivedAccounts() = ecash.reconcileReceivedAccounts()

    // MARK: - Transfers between held mints

    fun hasUnfinishedMintTransfer(mintUrl: String): Boolean = mintTransfers.hasUnfinishedMintTransfer(mintUrl)

    suspend fun prepareMintTransfer(sourceMintUrl: String, destinationMintUrl: String, amount: Long): MintTransferPlan =
        mintTransfers.prepareMintTransfer(sourceMintUrl, destinationMintUrl, amount)

    suspend fun prepareMaxMintTransfer(sourceMintUrl: String, destinationMintUrl: String): MintTransferPlan =
        mintTransfers.prepareMaxMintTransfer(sourceMintUrl, destinationMintUrl)

    suspend fun executeMintTransfer(plan: MintTransferPlan, onStage: (MintTransferStage) -> Unit = {}): MintTransferOutcome =
        mintTransfers.executeMintTransfer(plan, onStage)

    fun discardMintTransferPlan(plan: MintTransferPlan) = mintTransfers.discardMintTransferPlan(plan)

    // MARK: - Balances and history

    suspend fun refreshBalance() = ledger.refreshBalance()

    suspend fun loadTransactions(includeRemoteObservations: Boolean = true) =
        ledger.loadTransactions(includeRemoteObservations)

    suspend fun refreshOnchainDepositObservations() = ledger.refreshOnchainDepositObservations()

    fun clearStartupFailure() = lane.update { copy(startupFailure = null) }

    fun backupMnemonic(): String? = secureStorage.loadString(StorageKeys.secureWalletMnemonic)

    suspend fun completeOnboarding() {
        settingsManager.onboardingCompleted = true
        settingsManager.walletRestoreIncomplete = false
        ledger.loadCachedState(needsOnboarding = false)
        ledger.ledgerChanged()
    }

    /** Restore complete (iOS completeRestore): dismiss onboarding, then refresh the Nostr backup. */
    suspend fun completeRestore() {
        operations.initializationMutex.withLock {
            withContext(Dispatchers.IO) { replacement.finishRestore() }
            recoverWalletReplacement()
            completeOnboarding()
        }
        // The restored mint list is final now — refresh the Nostr backup with it.
        // (Must not run earlier: publishing while the repository is still empty
        // would replace the addressable backup event with an empty list.)
        backUpMints()
    }

    private fun decodeReplacementSnapshot(encoded: String): WalletReplacementSnapshot = try {
        Json.decodeFromString<WalletReplacementSnapshot>(encoded)
    } catch (_: Exception) {
        // Serialization diagnostics can include input values; this payload contains secrets.
        throw IllegalStateException("Wallet recovery state could not be decoded.")
    }

    private fun backUpMints() {
        if (externalServicesEnabled) scope.launch { nostrMintBackupService.backupCurrentMintsIfEnabled() }
    }

    private fun walletScopedRegistry() = walletScopedRegistry(
        closeRepository = gateway::closeWalletRepository,
        nwcManager = nwcManager,
        stopWalletJobs = ::stopWalletJobs,
        secureStorage = secureStorage,
        databasePathManager = databasePathManager,
        cashuRequestStore = cashuRequestStore,
        walletStore = walletStore,
        settingsManager = settingsManager,
        nostrService = nostrService,
        npcService = npcService,
        nostrMintBackupService = nostrMintBackupService,
        cashuRequestListener = cashuRequestListener,
    )

    private suspend fun stopWalletJobs() {
        pendingQuotePollJob?.cancelAndJoin()
        startupMaintenanceJob?.cancelAndJoin()
        melts.stopWaiting()
        cashuRequestTopUps.reset()
    }

    private suspend fun recoverWalletReplacement() = withContext(Dispatchers.IO) {
        val walletScoped = walletScopedRegistry()
        replacement.recover(
            restoreState = { encoded -> walletScoped.restore(decodeReplacementSnapshot(encoded)) },
            cleanupCommittedState = { encoded -> walletScoped.discard(decodeReplacementSnapshot(encoded)) },
        )
    }

    private suspend fun installCleanWallet(mnemonic: String, needsOnboarding: Boolean, restoring: Boolean = false) = operations.walletBoundary {
        // Finish any previous recovery before starting another replacement.
        recoverWalletReplacement()
        val previousMnemonic = secureStorage.loadString(StorageKeys.secureWalletMnemonic)
        if (restoring && reusesExistingWallet(
                previousMnemonic?.let { gateway.mnemonicEntropy(MnemonicInput.normalize(it)) },
                gateway.mnemonicEntropy(mnemonic),
            )) {
            // Same identity: restore missing proofs into the durable ledger.
            // Do not reset services/preferences or erase quote keys and sagas.
            if (!lane.current.isRuntimeReady) {
                openWalletRepositoryWithRecovery(mnemonic)
                deriveNostrKey(mnemonic)
                ledger.loadCachedState(needsOnboarding = needsOnboarding)
                lane.update { copy(isRuntimeReady = true) }
            }
            return@walletBoundary
        }
        replacement.requireNoStagedRestore()
        operations.gate.retireWallet()
        ledger.dropReadsInFlight()
        val walletScoped = walletScopedRegistry()
        walletScoped.pause(WalletBoundary.Replace)
        mintRegistry.forgetCheckedMints()
        lane.update { copy(isRuntimeReady = false) }

        runWalletReplacementCommit(
            installAndCommit = {
                withContext(Dispatchers.IO) { databasePathManager.checkpointBeforeReplacement() }
                val snapshot = walletScoped.snapshot(previousMnemonic)
                withContext(Dispatchers.IO) { replacement.begin(Json.encodeToString(snapshot)) }
                walletScoped.clearBeforeInstall(restoring)
                openWalletRepositoryWithRecovery(mnemonic)
                deriveNostrKey(mnemonic)
                secureStorage.saveString(StorageKeys.secureWalletMnemonic, mnemonic)
                walletScoped.clearAfterInstall()
                settingsManager.onboardingCompleted = !needsOnboarding
                withContext(Dispatchers.IO) {
                    if (restoring) replacement.stageRestore() else replacement.commit()
                }
            },
            rollback = {
                gateway.closeWalletRepository()
                recoverWalletReplacement()
                val recoveredMnemonic = secureStorage.loadString(StorageKeys.secureWalletMnemonic)
                operations.gate.admitNextWallet()
                ledger.dropReadsInFlight()
                if (recoveredMnemonic != null) {
                    walletScoped.unpause()
                    openWalletRepositoryWithRecovery(recoveredMnemonic)
                    deriveNostrKey(recoveredMnemonic)
                    ledger.loadCachedState(needsOnboarding = !settingsManager.onboardingCompleted || settingsManager.walletRestoreIncomplete)
                    lane.update { copy(isRuntimeReady = true) }
                } else {
                    lane.update { WalletState(isInitialized = true, isRuntimeReady = true, needsOnboarding = true) }
                }
                walletScoped.resume(
                    startNwc = startNwc && recoveredMnemonic != null,
                    startListener = externalServicesEnabled && previousMnemonic != null,
                )
            },
            cleanupSteps = listOf(WalletReplacementCleanupStep("wallet recovery journal") { recoverWalletReplacement() }),
            onCleanupFailure = { description, error -> AppLogger.wallet.error("Post-commit $description cleanup failed", error) },
        )
        operations.gate.admitNextWallet()
        ledger.dropReadsInFlight()
        ledger.loadCachedState(needsOnboarding = needsOnboarding)
        if (!needsOnboarding) {
            runCatching { ledger.loadTransactions(includeRemoteObservations = false) }
                .onFailure { AppLogger.wallet.error("Initial clean wallet transaction load failed", it) }
        }
        lane.update { copy(isRuntimeReady = true) }
        walletScoped.resume(startNwc = false, startListener = externalServicesEnabled && !needsOnboarding)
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
        if (WalletFailureClassifier.databaseOpenKind(error) != WalletFailureKind.DatabaseCorrupt) throw error
        val backup = databasePathManager.backupCorruptedDatabase() ?: throw error
        AppLogger.wallet.info("Wallet DB recovery: moved corrupted database to ${backup.absolutePath}")
        gateway.openWalletRepository(mnemonic, databasePath)
    }

    internal val deletionAction by lazy {
        WalletDeletionAction({ block -> scope.launch(block = block) }, ::deleteWallet)
    }

    private companion object {
        // How often the foreground poll re-checks pending quotes while the
        // app is active (iOS `pendingQuotePollInterval` parity).
        const val PENDING_QUOTE_POLL_INTERVAL_MS = 10_000L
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
