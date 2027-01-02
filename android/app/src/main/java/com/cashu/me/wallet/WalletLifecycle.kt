package com.cashu.me.wallet

import com.cashu.me.cdk.WalletRepositoryGateway
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrService
import com.cashu.me.security.MnemonicInput
import com.cashu.me.settings.SettingsManager
import com.cashu.me.storage.SecureStorage
import com.cashu.me.storage.StorageKeys
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import com.cashu.me.wallet.WalletManager.WalletReplacementSnapshot
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import org.cashudevkit.npubcashDeriveSecretKeyFromSeed

/** Opening, creating, restoring, replacing and deleting the wallet. */
internal class WalletLifecycle(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val secureStorage: SecureStorage,
    private val walletStore: WalletStore,
    private val settingsManager: SettingsManager,
    private val nostrService: NostrService,
    private val npcService: NPCService,
    private val databasePathManager: WalletDatabasePathManager,
    private val gateway: WalletRepositoryGateway,
    // Everything a delete or replacement has to stop, clear or put back.
    private val walletScopedRegistry: () -> WalletScopedRegistry,
    private val forgetCheckedMints: () -> Unit,
    private val startMaintenance: (hasStoredWallet: Boolean) -> Unit,
    private val backUpMints: () -> Unit,
    private val runStartupMaintenance: Boolean = true,
    private val startNwc: Boolean = true,
    private val externalServicesEnabled: Boolean = true,
) {
    private val replacement = DurableWalletReplacement(secureStorage, databasePathManager.replacementBoundaryFiles())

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
                        startMaintenance(hasStoredWallet)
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

    fun clearStartupFailure() = lane.update { copy(startupFailure = null) }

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

    suspend fun completeOnboarding() {
        settingsManager.onboardingCompleted = true
        settingsManager.walletRestoreIncomplete = false
        settingsManager.awaitSaved()
        ledger.loadCachedState(needsOnboarding = false)
        ledger.ledgerChanged()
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

    /** True when restoring [mnemonic] would replace the wallet on this device; false for the same seed or no wallet. */
    suspend fun restoreReplacesWallet(mnemonic: String): Boolean = replacesAnotherWallet(
        previousEntropy = backupMnemonic()?.let { gateway.mnemonicEntropy(MnemonicInput.normalize(it)) },
        restoredEntropy = gateway.mnemonicEntropy(MnemonicInput.normalize(mnemonic)),
    )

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

    fun backupMnemonic(): String? = secureStorage.loadString(StorageKeys.secureWalletMnemonic)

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
                awaitSaved()
                ledger.dropReadsInFlight()
                forgetCheckedMints()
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
        forgetCheckedMints()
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
                awaitSaved()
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

    private suspend fun recoverWalletReplacement() = withContext(Dispatchers.IO) {
        val walletScoped = walletScopedRegistry()
        replacement.recover(
            restoreState = { encoded ->
                walletScoped.restore(decodeReplacementSnapshot(encoded))
                awaitSaved()
            },
            cleanupCommittedState = { encoded -> walletScoped.discard(decodeReplacementSnapshot(encoded)) },
        )
    }

    /** The journal of a replacement moves on only when both preference files are on disk. */
    private suspend fun awaitSaved() {
        walletStore.awaitSaved()
        settingsManager.awaitSaved()
    }

    private fun decodeReplacementSnapshot(encoded: String): WalletReplacementSnapshot = try {
        Json.decodeFromString<WalletReplacementSnapshot>(encoded)
    } catch (_: Exception) {
        // Serialization diagnostics can include input values; this payload contains secrets.
        throw IllegalStateException("Wallet recovery state could not be decoded.")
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
