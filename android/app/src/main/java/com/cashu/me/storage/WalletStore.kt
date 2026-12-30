package com.cashu.me.storage

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintQuoteScheduleRecord
import com.cashu.me.model.MintTransferRecord
import com.cashu.me.model.SavingsMoveRecord
import com.cashu.me.model.PendingReceiveToken
import com.cashu.me.model.WalletTransaction
import com.cashu.me.requests.CashuRequestPersistence

class WalletStore(
    context: Context,
    storeName: String = "wallet_store",
) : CashuRequestPersistence {
    private val store = DataStorePreferenceStore(context.applicationContext, storeName)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** What the stored text of a key was last read as. */
    private class Decoded(val raw: String, val value: Any)
    private val decoded = ConcurrentHashMap<String, Decoded>()

    /**
     * Returns once everything written until now is on disk, and throws when
     * that fails. Call it before anything that relies on a write: a write
     * itself does not wait.
     */
    internal suspend fun awaitSaved() = store.awaitSaved()

    var activeMintURL: String?
        get() = store.string(StorageKeys.walletActiveMintUrl)
        set(value) = store.putString(StorageKeys.walletActiveMintUrl, value)

    fun loadMints(): List<MintInfo> {
        val removed = loadList(StorageKeys.walletRemovedMintUrls, String.serializer())
        return loadList(StorageKeys.walletMints, MintInfo.serializer()).filterNot { mint ->
            removed.any { com.cashu.me.cdk.mintRemovalUrlsMatch(it, mint.url) }
        }
    }
    fun saveMints(mints: List<MintInfo>) = saveList(StorageKeys.walletMints, MintInfo.serializer(), mints)

    /** CDK retains proofs after removal; they must not implicitly reconnect a mint. */
    fun isMintRemoved(url: String): Boolean =
        loadList(StorageKeys.walletRemovedMintUrls, String.serializer())
            .any { com.cashu.me.cdk.mintRemovalUrlsMatch(it, url) }

    @Synchronized
    fun setMintRemoved(url: String, removed: Boolean) {
        val current = loadList(StorageKeys.walletRemovedMintUrls, String.serializer())
        val updated = current.filterNot { com.cashu.me.cdk.mintRemovalUrlsMatch(it, url) } +
            if (removed) listOf(url) else emptyList()
        if (updated != current) saveList(StorageKeys.walletRemovedMintUrls, String.serializer(), updated)
    }

    fun loadBalancesByUnit(): Map<String, Long> =
        loadMap(StorageKeys.walletBalancesByUnit, Long.serializer())
    fun saveBalancesByUnit(balances: Map<String, Long>) =
        saveMap(StorageKeys.walletBalancesByUnit, Long.serializer(), balances)

    fun loadPendingReceiveTokens(): List<PendingReceiveToken> = loadList(StorageKeys.walletPendingReceiveTokens, PendingReceiveToken.serializer())
    fun savePendingReceiveTokens(tokens: List<PendingReceiveToken>) =
        saveList(StorageKeys.walletPendingReceiveTokens, PendingReceiveToken.serializer(), tokens)

    /** txId → encoded token (re-display/reclaim of sent tokens, receive receipts). */
    fun loadSavedTokens(): Map<String, String> =
        loadMap(StorageKeys.walletSavedTokens, String.serializer())
    fun saveSavedTokens(tokens: Map<String, String>) =
        saveMap(StorageKeys.walletSavedTokens, String.serializer(), tokens)

    fun loadTransactions(): List<WalletTransaction> = loadList(StorageKeys.walletTransactions, WalletTransaction.serializer())
    fun saveTransactions(transactions: List<WalletTransaction>) =
        saveList(StorageKeys.walletTransactions, WalletTransaction.serializer(), transactions)

    fun loadPaymentPreimages(): Map<String, String> =
        loadMap(StorageKeys.walletPaymentPreimages, String.serializer())
    fun savePaymentPreimages(preimages: Map<String, String>) =
        saveMap(StorageKeys.walletPaymentPreimages, String.serializer(), preimages)

    fun loadMintQuoteTimestamps(): Map<String, Long> =
        loadMap(StorageKeys.walletMintQuoteTimestamps, Long.serializer())
    fun saveMintQuoteTimestamps(timestamps: Map<String, Long>) =
        saveMap(StorageKeys.walletMintQuoteTimestamps, Long.serializer(), timestamps)

    fun loadMintQuoteSchedules(): Map<String, MintQuoteScheduleRecord> =
        loadMap(StorageKeys.walletMintQuoteSchedules, MintQuoteScheduleRecord.serializer())
    fun saveMintQuoteSchedules(schedules: Map<String, MintQuoteScheduleRecord>) =
        saveMap(StorageKeys.walletMintQuoteSchedules, MintQuoteScheduleRecord.serializer(), schedules)

    /** Links between the two quotes of each transfer between held mints. */
    fun loadMintTransfers(): List<MintTransferRecord> =
        loadList(StorageKeys.walletMintTransfers, MintTransferRecord.serializer())
    fun saveMintTransfers(records: List<MintTransferRecord>) =
        saveList(StorageKeys.walletMintTransfers, MintTransferRecord.serializer(), records)

    /**
     * Moves between Savings and Spending: each links a mint quote or melt
     * quote to its Savings transaction.
     */
    fun loadSavingsMoves(): List<SavingsMoveRecord> =
        loadList(StorageKeys.walletSavingsMoves, SavingsMoveRecord.serializer())
    fun saveSavingsMoves(records: List<SavingsMoveRecord>) =
        saveList(StorageKeys.walletSavingsMoves, SavingsMoveRecord.serializer(), records)

    fun loadProcessedNPCQuotes(): List<String> = loadList(StorageKeys.walletProcessedNPCQuotes, String.serializer())
    fun saveProcessedNPCQuotes(quotes: List<String>) =
        saveList(StorageKeys.walletProcessedNPCQuotes, String.serializer(), quotes)

    fun loadProcessedCashuRequests(): List<String> =
        loadList(StorageKeys.walletProcessedCashuRequests, String.serializer())
    fun saveProcessedCashuRequests(requestIds: List<String>) =
        saveList(StorageKeys.walletProcessedCashuRequests, String.serializer(), requestIds)

    fun loadProcessedNip17GiftWraps(): List<String> =
        loadList(StorageKeys.walletProcessedNip17GiftWraps, String.serializer())
    fun saveProcessedNip17GiftWraps(eventIds: List<String>) =
        saveList(StorageKeys.walletProcessedNip17GiftWraps, String.serializer(), eventIds)

    override fun loadCashuRequests(): List<CashuRequest> =
        loadList(StorageKeys.cashuRequests, CashuRequest.serializer()).map { it.withLegacyPaymentFallback() }
    override fun saveCashuRequests(requests: List<CashuRequest>) =
        saveList(StorageKeys.cashuRequests, CashuRequest.serializer(), requests.map { it.withLegacyPaymentFallback() })

    override var currentCashuRequestId: String?
        get() = store.string(StorageKeys.cashuRequestsCurrentId)
        set(value) = store.putString(StorageKeys.cashuRequestsCurrentId, value)

    internal fun snapshotWalletScopedData(): PreferenceSnapshot {
        val prefixKeys = store.keys().filter {
            it.startsWith(StorageKeys.walletDataPrefix)
        }
        return store.snapshot(StorageKeys.walletBoundaryKeys + prefixKeys)
    }

    internal fun restoreWalletScopedData(snapshot: PreferenceSnapshot) {
        store.restore(snapshot)
    }

    fun removeAllWalletData() {
        store.removeKeys(StorageKeys.walletBoundaryKeys)
        store.removePrefix(listOf(StorageKeys.walletDataPrefix))
    }

    /**
     * One-way cleanup for stores obsoleted by the CDK 0.18 transaction
     * lifecycle upgrade (local pending/claimed send records, async-melt
     * tracking, melt fee notes). Idempotent.
     */
    fun purgeRetiredKeys() {
        store.removeKeys(StorageKeys.retiredWalletKeys)
    }

    private fun <T> loadList(key: String, serializer: KSerializer<T>): List<T> =
        load(key, ListSerializer(serializer), emptyList())

    private fun <T> saveList(key: String, serializer: KSerializer<T>, values: List<T>) {
        store.putString(key, json.encodeToString(ListSerializer(serializer), values))
    }

    private fun <T> loadMap(key: String, serializer: KSerializer<T>): Map<String, T> =
        load(key, MapSerializer(String.serializer(), serializer), emptyMap())

    /** Decodes the text of a key once. Another text, whoever wrote it, is decoded again. */
    private fun <T : Any> load(key: String, serializer: KSerializer<T>, absent: T): T {
        val raw = store.string(key) ?: return absent
        decoded[key]?.takeIf { it.raw === raw }?.let {
            @Suppress("UNCHECKED_CAST") // A key is always read with the same serializer.
            return it.value as T
        }
        return runCatching { json.decodeFromString(serializer, raw) }.getOrDefault(absent)
            .also { decoded[key] = Decoded(raw, it) }
    }

    private fun <T> saveMap(key: String, serializer: KSerializer<T>, values: Map<String, T>) {
        store.putString(key, json.encodeToString(MapSerializer(String.serializer(), serializer), values))
    }
}
