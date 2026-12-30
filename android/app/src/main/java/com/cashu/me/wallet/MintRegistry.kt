package com.cashu.me.wallet

import com.cashu.me.cdk.WalletRepositoryGateway
import com.cashu.me.cdk.mintRemovalUrlsMatch
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.mints.normalizedMintUrlForSelection
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintUrlIdentity
import com.cashu.me.model.RestoreMintResult
import com.cashu.me.quotes.OnchainMintConfirmations
import com.cashu.me.storage.WalletStore
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The mints this wallet holds: adding, removing and choosing them, and what is known about each. */
internal class MintRegistry(
    private val lane: WalletStateLane,
    private val ledger: LedgerProjection,
    private val operations: WalletOperations,
    private val walletStore: WalletStore,
    private val gateway: WalletRepositoryGateway,
    private val backUpMints: () -> Unit,
    private val allowCleartextLocalTestMints: Boolean = false,
) {
    private val mintInfoRefresher = MintInfoRefresher()

    /** Mints whose on-chain confirmation requirement was read this session. */
    private val onchainConfirmationsChecked = ConcurrentHashMap.newKeySet<String>()

    /**
     * The sheet that asked can be swiped away mid-add, and the mint still
     * joins the list. That caller is cancelled as it goes, so nothing it
     * would do with the result runs.
     */
    suspend fun addMint(url: String) = operations.walletOperation {
        val normalized = MintUrlIdentity.withDefaultScheme(url)
        MintUrlIdentity.validationError(normalized, allowCleartextLocalTestMints)?.let { throw IllegalArgumentException(it) }
        if (lane.current.mints.any { it.url == normalized }) {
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
        // asked for is in the list.
        val added = lane.change {
            if (lane.current.mints.any { it.url == normalized || it.url == fetched.url }) return@change false
            val updated = lane.current.mints + fetched
            walletStore.setMintRemoved(normalized, removed = false)
            mintInfoRefresher.recordChecked(fetched.url)
            walletStore.saveMints(updated)
            if (lane.current.activeMint == null) walletStore.activeMintURL = fetched.url
            // Adding a mint never ends onboarding by itself: the first-mint
            // step hands off through the ASCII curtain, which calls
            // completeOnboarding() once it has full cover. Flipping the gate
            // here let the wallet show through for the curtain's first frames.
            ledger.loadCachedState(needsOnboarding = lane.current.needsOnboarding)
            true
        }
        if (!added) return@walletOperation

        val mintUrl = fetched.url
        operations.scope.launch {
            runCatching {
                operations.walletOperation {
                    if (lane.current.mints.none { it.url == mintUrl }) return@walletOperation
                    restoreProofsForAddedMint(
                        mintUrl = mintUrl,
                        restoreMint = { withContext(Dispatchers.IO) { gateway.restoreMint(it) } },
                    )
                    if (lane.current.mints.none { it.url == mintUrl }) return@walletOperation
                    ledger.ledgerChanged()
                }
            }.onSuccess {
                AppLogger.wallet.info("Background restore completed for added mint $mintUrl")
            }.onFailure { error ->
                AppLogger.wallet.error("Background restore failed for added mint $mintUrl", error)
            }
        }
        backUpMints()
    }

    suspend fun removeMint(mint: MintInfo) {
        operations.walletOperation {
            val trackedMint = lane.current.mints.firstOrNull { it.url == mint.url }
                ?: throw IllegalArgumentException("Mint is no longer tracked.")
            // An unfinished transfer stays recorded and resumes when the mint
            // is added again; the remove sheet says so.
            removeMintWalletBeforeCommit(
                mintUrl = trackedMint.url,
                removeWallets = gateway::removeWallets,
            ) {
                lane.change {
                    // Persist the exclusion before deleting metadata so retained
                    // CDK proofs cannot reconnect this mint after a relaunch.
                    walletStore.setMintRemoved(trackedMint.url, removed = true)
                    mintInfoRefresher.forget(trackedMint.url)
                    val updated = lane.current.mints.filterNot { it.url == trackedMint.url }
                    walletStore.saveMints(updated)
                    if (walletStore.activeMintURL == trackedMint.url) {
                        walletStore.activeMintURL = updated.firstOrNull()?.url
                    }
                    ledger.loadCachedState(needsOnboarding = false)
                }
            }
            ledger.refreshBalance()
        }
        backUpMints()
    }

    suspend fun setActiveMint(mint: MintInfo) = lane.change {
        walletStore.activeMintURL = mint.url
        ledger.loadCachedState(needsOnboarding = false)
    }

    suspend fun restoreFromMint(url: String): RestoreMintResult =
        operations.walletOperation {
            val normalized = MintUrlIdentity.withDefaultScheme(url)
            MintUrlIdentity.validationError(normalized, allowCleartextLocalTestMints)?.let { throw IllegalArgumentException(it) }
            val trackedMintUrl = ensureMintTracked(normalized)
            val result = withContext(Dispatchers.IO) { gateway.restoreMint(trackedMintUrl) }
            ledger.ledgerChanged()
            result
        }

    /**
     * Refresh NUT-06 mint metadata for tracked mints. Names/icons update in
     * place while the Mints list stays interactive (iOS `refreshMintInfo`).
     *
     * Passive calls (`force = false`) skip mints refreshed or checked within
     * [MintInfoRefresher.DEFAULT_TTL_MILLIS]; explicit pull-to-refresh passes
     * `force = true`.
     */
    suspend fun refreshMintInfo(force: Boolean = false) {
        val current = lane.current.mints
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

        lane.change {
            val updated = lane.current.mints.map { liveMint ->
                updatesByUrl[liveMint.url]?.copy(
                    balance = liveMint.balance,
                    isActive = liveMint.isActive,
                ) ?: liveMint
            }
            walletStore.saveMints(updated)
            lane.update {
                copy(
                    mints = updated,
                    activeMint = lane.activeMintFrom(updated),
                )
            }
        }
    }

    /**
     * Read the confirmations a mint needs before it credits an on-chain
     * deposit, once per session, when a deposit at that mint is on screen.
     * The number stored when the mint was added could otherwise go stale. A
     * failed read keeps what is stored; the next deposit on screen tries again.
     */
    fun refreshOnchainConfirmations(mintUrl: String) {
        val key = MintUrlIdentity.normalized(mintUrl)
        if (key in onchainConfirmationsChecked) return
        val mint = lane.current.mints.firstOrNull { MintUrlIdentity.normalized(it.url) == key } ?: return
        operations.scope.launch {
            val required = OnchainMintConfirmations.fetch(mint.url) ?: return@launch
            onchainConfirmationsChecked.add(key)
            lane.change {
                val current = lane.current.mints.firstOrNull { MintUrlIdentity.normalized(it.url) == key }
                if (current?.onchainMintConfirmations == required) return@change
                val updated = lane.current.mints.map {
                    if (MintUrlIdentity.normalized(it.url) == key) it.copy(onchainMintConfirmations = required) else it
                }
                walletStore.saveMints(updated)
                lane.update { copy(mints = updated, activeMint = lane.activeMintFrom(updated)) }
            }
        }
    }

    /** Existing units for balance displays; payment options still use metadata. */
    suspend fun storedAccountUnits(mintUrl: String): List<String> = withContext(Dispatchers.IO) {
        gateway.storedAccounts().filter { mintRemovalUrlsMatch(it.mintUrl, mintUrl) }.map { it.unit }.distinct().sorted()
    }

    /** Balance of one durable account. Null when storage is unavailable. */
    suspend fun unitBalance(mintUrl: String, unit: String): Long? {
        if (unit.equals("sat", ignoreCase = true)) {
            return lane.current.mints.firstOrNull { it.url == mintUrl }?.balance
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

    fun isMintKnown(url: String): Boolean {
        val normalized = normalizedMintUrlForSelection(url) ?: return false
        return lane.current.mints.any {
            normalizedMintUrlForSelection(it.url) == normalized
        }
    }

    /** Publish the mint, and wait for it to be saved, before any online reconciliation can fail. */
    fun trackReceivedMintLocally(url: String, unit: String) = lane.change {
        val normalized = MintUrlIdentity.withDefaultScheme(url)
        if (walletStore.isMintRemoved(normalized)) return@change
        val current = walletStore.loadMints()
        val existing = current.firstOrNull { mintRemovalUrlsMatch(it.url, normalized) }
        if (existing != null && unit in existing.units) return@change
        val updated = if (existing == null) {
            current + MintInfo(url = normalized, name = "Unknown Mint", units = listOf(unit))
        } else {
            current.map { if (it == existing) it.copy(units = (it.units + unit).distinct()) else it }
        }
        walletStore.saveMints(updated)
        if (walletStore.activeMintURL == null) walletStore.activeMintURL = normalized
        lane.update { copy(mints = updated, activeMint = lane.activeMintFrom(updated)) }
    }

    /** Money may follow at once, so the mint is on disk when this returns. */
    suspend fun ensureMintTracked(url: String): String = trackMint(url).also { walletStore.awaitSaved() }

    private suspend fun trackMint(url: String): String {
        val normalized = MintUrlIdentity.withDefaultScheme(url)
        walletStore.setMintRemoved(normalized, removed = false)
        runCatching { gateway.ensureWallet(normalized) }
            .onFailure { AppLogger.wallet.error("CDK wallet preparation is not available yet for $normalized", it) }
        val existing = walletStore.loadMints().firstOrNull {
            mintRemovalUrlsMatch(it.url, normalized)
        }
        if (existing != null && existing.name != "Unknown Mint") return existing.url

        val fetched = runCatching { gateway.fetchMintInfo(normalized) }.onFailure {
            AppLogger.wallet.error("Failed to fetch CDK mint info for $normalized", it)
        }.getOrNull()
        return lane.change {
            // Re-read after the network suspension so enrichment preserves balances
            // and every currency recovered into the locally persisted placeholder.
            val current = walletStore.loadMints()
            val placeholder = current.firstOrNull {
                mintRemovalUrlsMatch(it.url, normalized)
            }
            if (walletStore.isMintRemoved(normalized)) return@change normalized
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
            lane.update {
                copy(
                    mints = updated,
                    activeMint = lane.activeMintFrom(updated),
                    balance = updated.sumOf { it.balance },
                )
            }
            enriched.url
        }
    }

    /** The next wallet reads its mints' details itself. */
    fun forgetCheckedMints() = mintInfoRefresher.clear()
}
