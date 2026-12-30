package com.cashu.me.wallet

import com.cashu.me.cdk.CdkWalletGateway
import com.cashu.me.cdk.ForeignNfcSettlement
import com.cashu.me.cdk.NfcReceiveReceipt
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.history.TechnicalDetailSection
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MeltPaymentResult
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteInfo
import com.cashu.me.model.MintQuoteRetryStatus
import com.cashu.me.model.MintTransferOutcome
import com.cashu.me.model.MintTransferPlan
import com.cashu.me.model.MintTransferStage
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.model.ReceiveTokenPreview
import com.cashu.me.model.RestoreMintResult
import com.cashu.me.model.SendTokenResult
import com.cashu.me.model.WalletTransaction
import com.cashu.me.nfc.ContactlessSendCallbacks
import com.cashu.me.nostr.NPCQuote
import com.cashu.me.nostr.NPCQuoteClaimHandler
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.nostr.NwcWalletScopedSnapshot
import com.cashu.me.quotes.WatchedMintQuote
import com.cashu.me.requests.CashuRequestListener
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsWalletScopedSnapshot
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.storage.SecureStorage
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

class WalletManager(
    private val secureStorage: SecureStorage,
    private val walletStore: WalletStore,
    private val cashuRequestStore: CashuRequestStore,
    private val settingsManager: SettingsManager,
    private val p2pkKeyStore: P2PKKeyStore,
    private val nostrService: NostrService,
    private val npcService: NPCService,
    private val nwcManager: NwcManager,
    private val nostrMintBackupService: NostrMintBackupService,
    private val databasePathManager: WalletDatabasePathManager,
    private val gateway: CdkWalletGateway,
    runStartupMaintenance: Boolean = true,
    startNwc: Boolean = true,
    pollQuotesInForeground: Boolean = true,
    private val externalServicesEnabled: Boolean = true,
    allowCleartextLocalTestMints: Boolean = false,
) : NPCQuoteClaimHandler, MintTransferFlowWallet, ReceiveRequestFlowWallet, SendEcashFlowWallet, SendFlowWallet {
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

    /**
     * Wired by AppContainer: closes the on-chain rail's wallet before this
     * wallet's seed or files change (delete, restore, new wallet), so its
     * database moves or goes with the rest of the wallet, and lets it open
     * again when a replacement is rolled back.
     */
    internal var walletBoundaryHandler: (suspend () -> Unit)? = null
    internal var walletBoundaryResumeHandler: (suspend () -> Unit)? = null

    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        AppLogger.wallet.error("Unhandled wallet coroutine error", error)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private val operations = WalletOperations(scope, walletStore::awaitSaved)
    private val lane = WalletStateLane(walletStore)
    val state: StateFlow<WalletState> = lane.state
    private val receivedPaymentEvents = ReceivedPayments()
    val receivedPayments: SharedFlow<ReceivedPaymentEvent> = receivedPaymentEvents.events
    private val ledger = LedgerProjection(
        lane = lane,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        gateway = gateway,
        transactionLoader = WalletTransactionLoader(
            walletStore = walletStore,
            gateway = gateway,
            probeQuoteIds = { settingsManager.state.value.onchainProbeQuoteIds },
        ),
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
        p2pkKeyStore = p2pkKeyStore,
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
        probeQuoteIds = { settingsManager.state.value.onchainProbeQuoteIds },
        markProbeQuote = settingsManager::markOnchainProbeQuote,
        releaseProbeQuote = settingsManager::releaseOnchainProbeQuote,
    )
    private val lightningAddressClaims = LightningAddressClaims(
        lane = lane,
        ledger = ledger,
        operations = operations,
        walletStore = walletStore,
        p2pkKeyStore = p2pkKeyStore,
        npcService = npcService,
        receivedPayments = receivedPaymentEvents,
        gateway = gateway,
        mints = mintRegistry,
    )
    private val cashuRequestPayments = CashuRequestPaymentCoordinator(
        lane = lane,
        ledger = ledger,
        operations = operations,
        ecash = gateway,
        melts = gateway,
        activeMintInputFeePpk = gateway::activeMintInputFeePpk,
        mints = mintRegistry,
        createTopUpQuote = mintQuotes::createTopUpQuote,
        issueMintQuote = mintQuotes::issueOwnMintQuote,
        melt = melts::melt,
    )

    private val storedQuotes = StoredQuoteReader(mintQuotes = gateway, melts = gateway)

    private val maintenance = WalletMaintenance(
        lane = lane,
        ledger = ledger,
        operations = operations,
        ecash = ecash,
        melts = melts,
        mintQuotes = mintQuotes,
        mintTransfers = mintTransfers,
        npcService = npcService,
        nwcManager = nwcManager,
        recoverIncompleteSagas = gateway::recoverIncompleteSagas,
        startNwc = startNwc,
        pollQuotesInForeground = pollQuotesInForeground,
    )

    private val lifecycle = WalletLifecycle(
        lane = lane,
        ledger = ledger,
        operations = operations,
        secureStorage = secureStorage,
        walletStore = walletStore,
        settingsManager = settingsManager,
        nostrService = nostrService,
        npcService = npcService,
        databasePathManager = databasePathManager,
        gateway = gateway,
        walletScopedRegistry = ::walletScopedRegistry,
        forgetCheckedMints = mintRegistry::forgetCheckedMints,
        startMaintenance = maintenance::startDeferredStartupMaintenance,
        backUpMints = ::backUpMints,
        runStartupMaintenance = runStartupMaintenance,
        startNwc = startNwc,
        externalServicesEnabled = externalServicesEnabled,
    )

    // MARK: - Lifecycle

    suspend fun initialize() = lifecycle.initialize()

    suspend fun retryLightningAddressSetup() = lifecycle.retryLightningAddressSetup()

    fun clearStartupFailure() = lifecycle.clearStartupFailure()

    suspend fun generateMnemonicForOnboarding(): String = lifecycle.generateMnemonicForOnboarding()

    suspend fun validateMnemonic(mnemonic: String): Boolean = lifecycle.validateMnemonic(mnemonic)

    suspend fun createNewWalletFromMnemonic(mnemonic: String) = lifecycle.createNewWalletFromMnemonic(mnemonic)

    suspend fun initializeNewWalletForOnboarding(mnemonic: String) = lifecycle.initializeNewWalletForOnboarding(mnemonic)

    suspend fun persistedOnboardingMnemonic(): String? = lifecycle.persistedOnboardingMnemonic()

    suspend fun completeOnboarding() = lifecycle.completeOnboarding()

    suspend fun initializeRestoredWallet(mnemonic: String) = lifecycle.initializeRestoredWallet(mnemonic)

    suspend fun restoreReplacesWallet(mnemonic: String): Boolean = lifecycle.restoreReplacesWallet(mnemonic)

    suspend fun completeRestore() = lifecycle.completeRestore()

    fun backupMnemonic(): String? = lifecycle.backupMnemonic()

    suspend fun deleteWallet() = lifecycle.deleteWallet()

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

    override fun refreshOnchainConfirmations(mintUrl: String) = mintRegistry.refreshOnchainConfirmations(mintUrl)

    suspend fun storedAccountUnits(mintUrl: String): List<String> = mintRegistry.storedAccountUnits(mintUrl)

    override suspend fun unitBalance(mintUrl: String, unit: String): Long? = mintRegistry.unitBalance(mintUrl, unit)

    override suspend fun fetchLiveMintInfo(mintUrl: String): MintInfo? = mintRegistry.fetchLiveMintInfo(mintUrl)

    fun isMintKnown(url: String): Boolean = mintRegistry.isMintKnown(url)

    // MARK: - Mint quotes

    override suspend fun createMintQuote(amount: Long?, method: PaymentMethodKind, unit: String, description: String?, targetMintUrl: String?): MintQuoteInfo =
        mintQuotes.createMintQuote(amount, method, unit, description, targetMintUrl)

    /**
     * A new on-chain deposit quote at [mintUrl] for a move from Savings to
     * Spending. [onCreated] runs before anything can list the quote, so the
     * move claims it first.
     */
    suspend fun createOnchainDepositQuote(mintUrl: String, onCreated: (MintQuoteInfo) -> Unit): MintQuoteInfo =
        mintQuotes.createMintQuote(
            amount = null,
            method = PaymentMethodKind.Onchain,
            unit = "sat",
            description = null,
            targetMintUrl = mintUrl,
            onCreated = onCreated,
        )

    override suspend fun existingAmountlessBolt12Offer(unit: String, description: String?, targetMintUrl: String?): MintQuoteInfo? =
        mintQuotes.existingAmountlessBolt12Offer(unit, description, targetMintUrl)

    override suspend fun existingOnchainMintQuote(targetMintUrl: String?): MintQuoteInfo? =
        mintQuotes.existingOnchainMintQuote(targetMintUrl)

    /** A deposit address at [mintUrl] to read its network from (§1 "Network"); see [MintQuoteCoordinator]. */
    suspend fun onchainDepositAddressForNetwork(mintUrl: String): String =
        mintQuotes.onchainDepositAddressForNetwork(mintUrl)

    suspend fun recoverDeposit(request: DepositRecoveryRequest): DepositRecoveryResult = mintQuotes.recoverDeposit(request)

    suspend fun checkMintQuote(quoteId: String): MintQuoteInfo = mintQuotes.checkMintQuote(quoteId)

    suspend fun mintTokens(quoteId: String): Long = mintQuotes.mintTokens(quoteId)

    suspend fun mintTokens(quoteId: String, unit: String, confirmationOwner: ReceiveConfirmationOwner): Long =
        mintQuotes.mintTokens(quoteId, unit, confirmationOwner)

    override suspend fun refreshPendingMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
        force: Boolean,
    ): MintQuoteSyncResult = mintQuotes.refreshPendingMintQuote(quoteId, confirmationOwner, force)

    override fun watchMintQuote(
        quoteId: String,
        confirmationOwner: ReceiveConfirmationOwner?,
    ): Flow<WatchedMintQuote> = mintQuotes.watchMintQuote(quoteId, confirmationOwner)

    override fun mintQuoteRetryStatus(quoteId: String): MintQuoteRetryStatus = mintQuotes.mintQuoteRetryStatus(quoteId)

    suspend fun syncPendingMintQuotesIfStale() = mintQuotes.syncPendingMintQuotesIfStale()

    suspend fun syncPendingMintQuotes(force: Boolean = false): Int = mintQuotes.syncPendingMintQuotes(force)

    override fun isNPCQuoteProcessed(quoteId: String): Boolean = lightningAddressClaims.isNPCQuoteProcessed(quoteId)

    override suspend fun claimNPCQuote(quote: NPCQuote, p2pkPubkey: String?): Boolean =
        lightningAddressClaims.claimNPCQuote(quote, p2pkPubkey)

    // MARK: - Melts

    override suspend fun createMeltQuote(request: String, amountSats: Long?, preferredMintURL: String?): MeltQuoteInfo =
        melts.createMeltQuote(request, amountSats, preferredMintURL)

    override suspend fun meltTokens(quoteId: String, mintUrl: String?): MeltPaymentResult = melts.meltTokens(quoteId, mintUrl)

    /** An on-chain melt quote at the mint's fee option for [feeTier] (§8); null is the mint's first. */
    suspend fun createOnchainMeltQuote(
        request: String,
        amountSats: Long?,
        preferredMintURL: String?,
        feeTier: com.cashu.me.rails.FeeTier?,
    ): MeltQuoteInfo = melts.createOnchainMeltQuote(request, amountSats, preferredMintURL, feeTier)

    /** See [MeltCoordinator.reviewMeltPreparation]. */
    override suspend fun reviewMeltPreparation(quoteId: String, mintUrl: String?): com.cashu.me.model.MeltPreparationFees =
        melts.reviewMeltPreparation(quoteId, mintUrl)

    /** Melts [quoteId], paying only the [reviewedFees] the user saw; see [MeltCoordinator.meltTokens]. */
    suspend fun meltTokens(
        quoteId: String,
        mintUrl: String?,
        reviewedFees: com.cashu.me.model.MeltPreparationFees?,
    ): MeltPaymentResult = melts.meltTokens(quoteId, mintUrl, reviewedFees)

    override suspend fun syncPendingMeltQuotes() = melts.syncPendingMeltQuotes()

    // MARK: - Foreground quote polling

    fun onAppEnteredForeground() = maintenance.onAppEnteredForeground()

    fun startPendingQuoteForegroundPolling() = maintenance.startPendingQuoteForegroundPolling()

    fun stopPendingQuoteForegroundPolling() = maintenance.stopPendingQuoteForegroundPolling()

    // MARK: - Stored quotes

    suspend fun requestMintQuoteSnapshot(request: CashuRequest): MintQuoteInfo? = storedQuotes.requestMintQuoteSnapshot(request)

    suspend fun storedReceiveQuote(quoteID: String?): MintQuoteInfo? = storedQuotes.storedReceiveQuote(quoteID)

    suspend fun transactionTechnicalDetails(
        transaction: WalletTransaction,
        useBitcoinSymbol: Boolean = false,
    ): List<TechnicalDetailSection> = storedQuotes.transactionTechnicalDetails(transaction, useBitcoinSymbol)

    // MARK: - Ecash tokens

    override suspend fun sendTokens(amount: Long, memo: String?, p2pkPubkey: String?, mintUrl: String?, unit: String): SendTokenResult =
        ecash.sendTokens(amount, memo, p2pkPubkey, mintUrl, unit)

    /** The one payment that stays with its caller: see [EcashTokenCoordinator.sendContactlessToken]. */
    suspend fun sendContactlessToken(amount: Long, mintUrl: String, callbacks: ContactlessSendCallbacks): SendTokenResult =
        ecash.sendContactlessToken(amount, mintUrl, callbacks)

    suspend fun checkPendingTokenStatus(transaction: WalletTransaction): Boolean = ecash.checkPendingTokenStatus(transaction)

    override suspend fun checkSentTokenClaim(token: String, mintUrl: String, unit: String): Boolean =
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

    suspend fun savePendingReceiveToken(token: PendingReceiveToken) = ecash.savePendingReceiveToken(token)

    fun removePendingReceiveToken(tokenId: String) = ecash.removePendingReceiveToken(tokenId)

    suspend fun claimPendingReceiveToken(token: PendingReceiveToken): Long = ecash.claimPendingReceiveToken(token)

    internal suspend fun reconcileReceivedAccounts() = ecash.reconcileReceivedAccounts()

    // MARK: - Cashu Request payments

    override suspend fun estimateCashuPaymentRequestFee(amountSats: Long, mintUrl: String): Long =
        cashuRequestPayments.estimateCashuPaymentRequestFee(amountSats, mintUrl)

    override suspend fun payCashuPaymentRequest(encoded: String, customAmountSats: Long?, preferredMintURL: String?) =
        cashuRequestPayments.payCashuPaymentRequest(encoded, customAmountSats, preferredMintURL)

    override suspend fun acquireAndPayCashuPaymentRequest(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
    ): CashuRequestAcquireResult = cashuRequestPayments.acquireAndPayCashuPaymentRequest(encoded, amountSats, targetMintUrl)

    override suspend fun finishCashuRequestTopUpAndPay(
        encoded: String,
        amountSats: Long,
        targetMintUrl: String,
        quoteId: String,
    ) = cashuRequestPayments.finishCashuRequestTopUpAndPay(encoded, amountSats, targetMintUrl, quoteId)

    // MARK: - Transfers between held mints

    fun hasUnfinishedMintTransfer(mintUrl: String): Boolean = mintTransfers.hasUnfinishedMintTransfer(mintUrl)

    override suspend fun prepareMintTransfer(sourceMintUrl: String, destinationMintUrl: String, amount: Long): MintTransferPlan =
        mintTransfers.prepareMintTransfer(sourceMintUrl, destinationMintUrl, amount)

    override suspend fun prepareMaxMintTransfer(sourceMintUrl: String, destinationMintUrl: String): MintTransferPlan =
        mintTransfers.prepareMaxMintTransfer(sourceMintUrl, destinationMintUrl)

    override suspend fun executeMintTransfer(plan: MintTransferPlan, onStage: (MintTransferStage) -> Unit): MintTransferOutcome =
        mintTransfers.executeMintTransfer(plan, onStage)

    override fun discardMintTransferPlan(plan: MintTransferPlan) = mintTransfers.discardMintTransferPlan(plan)

    // MARK: - Balances and history

    suspend fun refreshBalance() = ledger.refreshBalance()

    override suspend fun loadTransactions(includeRemoteObservations: Boolean) =
        ledger.loadTransactions(includeRemoteObservations)

    suspend fun refreshOnchainDepositObservations() = ledger.refreshOnchainDepositObservations()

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
        p2pkKeyStore = p2pkKeyStore,
        nostrService = nostrService,
        npcService = npcService,
        nostrMintBackupService = nostrMintBackupService,
        cashuRequestListener = cashuRequestListener,
        pauseOnchainRail = { walletBoundaryHandler?.invoke() },
        unpauseOnchainRail = { walletBoundaryResumeHandler?.invoke() },
    )

    private suspend fun stopWalletJobs() {
        maintenance.stop()
        melts.stopWaiting()
        cashuRequestPayments.forgetTopUps()
    }

    internal val deletionAction by lazy {
        WalletDeletionAction({ block -> scope.launch(block = block) }, ::deleteWallet)
    }
}
