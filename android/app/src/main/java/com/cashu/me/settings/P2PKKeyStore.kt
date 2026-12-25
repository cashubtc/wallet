package com.cashu.me.settings

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import com.cashu.me.diagnostics.AppLogger
import com.cashu.me.model.P2PKKeyInfo
import com.cashu.me.nostr.Bech32
import com.cashu.me.nostr.CdkNostrKeys
import com.cashu.me.nostr.NostrService
import com.cashu.me.storage.SecureStorage

/** The device keys to show. Never the private keys. */
data class P2PKKeyStoreState(
    val p2pkKeys: List<P2PKKeyInfo> = emptyList(),
    val p2pkUnavailableKeyIds: Set<String> = emptySet(),
)

internal data class LegacySettingsSecretMigration(
    val p2pkKeysToPersist: List<P2PKKeyInfo>?,
    val pendingLegacySecrets: Map<String, String>,
) {
    /** Leaves the private keys out of logs and crash reports. */
    override fun toString(): String = "LegacySettingsSecretMigration(p2pkKeysToPersist=$p2pkKeysToPersist)"
}

internal interface P2PKMetadataStore {
    val keys: List<P2PKKeyInfo>
    var pendingDeletionIds: Set<String>
    fun saveKeys(keys: List<P2PKKeyInfo>, preservingLegacySecrets: Map<String, String> = emptyMap())
}

private class SettingsP2PKMetadataStore(
    private val settingsStore: SettingsStore,
) : P2PKMetadataStore {
    override val keys: List<P2PKKeyInfo> get() = settingsStore.p2pkKeys
    override var pendingDeletionIds: Set<String>
        get() = settingsStore.p2pkPendingDeletionIds
        set(value) { settingsStore.p2pkPendingDeletionIds = value }

    override fun saveKeys(
        keys: List<P2PKKeyInfo>,
        preservingLegacySecrets: Map<String, String>,
    ) {
        settingsStore.saveP2PKKeys(keys, preservingLegacySecrets)
    }
}

private class P2PKStorageException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/** The wallet's seed-derived P2PK identity: compressed 02-prefixed pubkey + private hex. */
data class PrimaryP2PKKey(
    val publicKey: String,
    val privateKeyHex: String,
) {
    /** Leaves the private key out of logs and crash reports. */
    override fun toString(): String = "PrimaryP2PKKey(publicKey=$publicKey)"
}

internal object LegacySettingsSecretMigrator {
    fun migrate(
        p2pkRecords: List<LegacyP2PKKeyRecord>,
        loadSecret: (String) -> String?,
        saveSecret: (String, String) -> Unit,
        isUsableSecret: (P2PKKeyInfo, String) -> Boolean,
    ): LegacySettingsSecretMigration {
        var shouldPersistP2PK = false
        val pendingLegacySecrets = mutableMapOf<String, String>()
        val p2pkMetadata = p2pkRecords.map { record ->
            val storageKey = secureP2PKPrivateKey(record.metadata.id)
            val storedSecret = runCatching { loadSecret(storageKey) }.getOrNull()
            val hasUsableStoredSecret = storedSecret != null &&
                isUsableSecret(record.metadata, storedSecret)

            if (!hasUsableStoredSecret && record.privateKey.isNotBlank()) {
                if (isUsableSecret(record.metadata, record.privateKey)) {
                    runCatching { saveSecret(storageKey, record.privateKey) }
                        .onFailure {
                            pendingLegacySecrets[record.metadata.id] = record.privateKey
                        }
                }
            }
            shouldPersistP2PK = shouldPersistP2PK || record.shouldRewriteMetadata || record.hasLegacySecret
            record.metadata
        }

        return LegacySettingsSecretMigration(
            p2pkKeysToPersist = p2pkMetadata.takeIf { shouldPersistP2PK },
            pendingLegacySecrets = pendingLegacySecrets,
        )
    }

    fun secureP2PKPrivateKey(id: String): String = "settings.p2pk.$id.privateKey"
}

/**
 * The keys that ecash can be locked to: the device keys kept here, and the
 * wallet's own key from its seed. Private keys are kept encrypted; what a screen
 * shows of a key is in the settings store.
 *
 * A key counts as saved, and is published in [state], once both are on disk.
 * Everything that changes a key waits for that, so none of it is for the main
 * thread.
 */
class P2PKKeyStore internal constructor(
    private val settingsStore: SettingsStore,
    private val secureStorage: SecureStorage,
    private val p2pkStore: P2PKMetadataStore,
) {
    private val changes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    // Read while a payment is claimed and changed when a key is saved.
    private val pendingLegacyP2PKSecrets = ConcurrentHashMap<String, String>()

    constructor(settingsStore: SettingsStore, secureStorage: SecureStorage) : this(
        settingsStore = settingsStore,
        secureStorage = secureStorage,
        p2pkStore = SettingsP2PKMetadataStore(settingsStore),
    )

    init {
        recoverInterruptedP2PKRemovals()
        migrateLegacyStoredSecrets()
    }

    private val mutableState = MutableStateFlow(loadState())
    val state: StateFlow<P2PKKeyStoreState> = mutableState.asStateFlow()

    // Wired by AppContainer: the seed-derived primary P2PK key (iOS
    // primaryP2PKPublicKey/PrivateKeyHex). Null until the wallet seed is loaded.
    var primaryP2PKKeyProvider: (() -> PrimaryP2PKKey?)? = null

    private fun primaryP2PKKey(): PrimaryP2PKKey? = primaryP2PKKeyProvider?.invoke()

    /** The seed-derived primary P2PK key, if the wallet seed is loaded (iOS primaryP2PKPublicKey). */
    fun primaryP2PKKeyInfo(): PrimaryP2PKKey? = primaryP2PKKey()

    /** Stored private key hex for a device key — used only for nsec backup/reveal. */
    fun p2pkPrivateKeyHex(id: String): String? {
        val key = p2pkStore.keys.firstOrNull { it.id == id } ?: return null
        return availableP2PKPrivateKey(key)
    }

    /**
     * Starts a change off the main thread. Changes run one after another, each
     * to its end, even if the screen that asked for it has closed.
     */
    fun <T> change(block: P2PKKeyStore.() -> T): Deferred<Result<T>> = changes.async { runCatching { block() } }

    /** Rename a device key (iOS setP2PKKeyNickname). */
    @Synchronized
    fun setP2PKKeyNickname(id: String, label: String) {
        val updated = p2pkStore.keys.map {
            if (it.id == id) it.copy(label = label.trim()) else it
        }
        persistP2PKMetadata(updated)
    }

    fun generateP2PKKey(): P2PKKeyInfo =
        addP2PKPrivateKey(NostrService.hexToBytes(CdkNostrKeys.generateSecretKeyHex()))

    fun importP2PKNsec(nsec: String) {
        val trimmed = nsec.trim()
        require(trimmed.startsWith("nsec1", ignoreCase = true)) { "Invalid nsec format." }
        val privateKey = Bech32.decode("nsec", trimmed)
        require(privateKey.size == 32) { "Invalid nsec format." }
        addP2PKPrivateKey(privateKey)
    }

    @Synchronized
    fun removeP2PKKey(id: String) {
        val key = p2pkStore.keys.firstOrNull { it.id == id } ?: return
        val privateKey = availableP2PKPrivateKey(key)
        val primaryStorageKey = secureP2PKPrivateKey(id)
        val fallbackStorageKey = secureP2PKRemovalFallback(id)
        val previousPendingIds = p2pkStore.pendingDeletionIds
        val pendingIdsAfterCleanup = previousPendingIds - id
        val pendingIds = previousPendingIds + id

        try {
            p2pkStore.pendingDeletionIds = pendingIds
        } catch (error: Throwable) {
            throw P2PKStorageException("Could not prepare the key removal.", error)
        }

        try {
            if (privateKey != null) {
                secureStorage.saveString(fallbackStorageKey, privateKey)
            }
            secureStorage.delete(primaryStorageKey)
        } catch (error: Throwable) {
            val fallbackWasRemoved = runCatching { secureStorage.delete(fallbackStorageKey) }.isSuccess
            if (fallbackWasRemoved) {
                runCatching { p2pkStore.pendingDeletionIds = pendingIdsAfterCleanup }
            }
            throw P2PKStorageException("Could not remove the encrypted key.", error)
        }

        val previousLegacySecret = pendingLegacyP2PKSecrets.remove(id)
        try {
            p2pkStore.saveKeys(
                keys = p2pkStore.keys.filterNot { it.id == id },
                preservingLegacySecrets = pendingLegacyP2PKSecrets,
            )
            mutableState.value = loadState()
        } catch (error: Throwable) {
            if (previousLegacySecret != null) pendingLegacyP2PKSecrets[id] = previousLegacySecret
            val primaryWasRestored = privateKey == null || runCatching {
                secureStorage.saveString(primaryStorageKey, privateKey)
            }.isSuccess
            if (primaryWasRestored) {
                val fallbackWasRemoved = runCatching { secureStorage.delete(fallbackStorageKey) }.isSuccess
                if (fallbackWasRemoved) {
                    runCatching { p2pkStore.pendingDeletionIds = pendingIdsAfterCleanup }
                }
            }
            throw P2PKStorageException("Could not save the key removal.", error)
        }

        val fallbackWasRemoved = runCatching { secureStorage.delete(fallbackStorageKey) }.isSuccess
        if (fallbackWasRemoved) {
            runCatching { p2pkStore.pendingDeletionIds = pendingIdsAfterCleanup }
        }
    }

    fun p2pkSigningKeysFor(pubkeys: List<String>): List<String> {
        if (pubkeys.isEmpty()) return emptyList()
        val tokenPubkeys = pubkeys.map(::normalizeP2PKForComparison).toSet()
        val primary = primaryP2PKKey()
        val primaryMatches = primary != null &&
            normalizeP2PKForComparison(primary.publicKey) in tokenPubkeys
        val availableKeys = p2pkStore.keys
        val matching = availableKeys.filter { normalizeP2PKForComparison(it.publicKey) in tokenPubkeys }
        require(primaryMatches || matching.isNotEmpty()) {
            "This token is locked to a P2PK key that is not stored on this device."
        }
        require(primaryMatches || matching.any { availableP2PKPrivateKey(it) != null }) {
            "Missing encrypted P2PK private key."
        }
        // Pass the full signing set (primary + device keys) and let CDK pick,
        // mirroring iOS allP2PKSigningKeyHexes().
        return allP2PKSigningKeyHexes()
    }

    /** Primary seed-derived key + every device key with a stored secret, deduped (iOS parity). */
    fun allP2PKSigningKeyHexes(): List<String> {
        val stored = p2pkStore.keys.mapNotNull(::availableP2PKPrivateKey)
        return (listOfNotNull(primaryP2PKKey()?.privateKeyHex) + stored).distinct()
    }

    /** Not cut short by its caller, who still has the payment to record. */
    suspend fun markP2PKKeysUsed(publicKeys: List<String>) {
        if (publicKeys.isEmpty()) return
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { publicKeys.forEach(::markP2PKKeyUsed) }
        }
    }

    @Synchronized
    fun markP2PKKeyUsed(publicKey: String) {
        val comparable = normalizeP2PKForComparison(publicKey)
        val updated = p2pkStore.keys.map {
            if (availableP2PKPrivateKey(it) != null &&
                normalizeP2PKForComparison(it.publicKey) == comparable
            ) {
                it.copy(used = true, usedCount = it.usedCount + 1)
            } else {
                it
            }
        }
        persistP2PKMetadata(updated)
    }

    internal val storedKeys: List<P2PKKeyInfo> get() = p2pkStore.keys
    internal val pendingDeletionIds: Set<String> get() = p2pkStore.pendingDeletionIds

    /** Deletes every device key of the wallet that is going away. */
    @Synchronized
    internal fun resetForWalletBoundary() {
        deleteSecrets(storedKeys, pendingDeletionIds)
        clearMetadata()
    }

    /** Leaves the private keys, which a rolled back replacement needs again. */
    @Synchronized
    internal fun clearMetadata() {
        pendingLegacyP2PKSecrets.clear()
        settingsStore.clearP2PKData()
        mutableState.value = loadState()
    }

    internal fun deleteSecrets(keys: List<P2PKKeyInfo>, pendingDeletionIds: Set<String>) {
        (keys.map { it.id } + pendingDeletionIds).distinct().forEach {
            secureStorage.delete(secureP2PKPrivateKey(it))
            secureStorage.delete(secureP2PKRemovalFallback(it))
        }
    }

    /** Reads the restored keys, also a private key that could not leave the metadata yet. */
    @Synchronized
    internal fun reload() {
        migrateLegacyStoredSecrets()
        mutableState.value = loadState()
    }

    private fun loadState(): P2PKKeyStoreState = settingsStore.withReadSnapshot {
        val keys = p2pkStore.keys
        P2PKKeyStoreState(
            p2pkKeys = keys,
            p2pkUnavailableKeyIds = keys
                .filter { availableP2PKPrivateKey(it) == null }
                .mapTo(mutableSetOf()) { it.id },
        )
    }

    private fun migrateLegacyStoredSecrets() {
        val migration = LegacySettingsSecretMigrator.migrate(
            p2pkRecords = settingsStore.loadP2PKKeysWithLegacySecrets(),
            loadSecret = secureStorage::loadString,
            saveSecret = secureStorage::saveString,
            isUsableSecret = ::isUsableP2PKSecret,
        )
        pendingLegacyP2PKSecrets.clear()
        pendingLegacyP2PKSecrets.putAll(migration.pendingLegacySecrets)
        migration.p2pkKeysToPersist?.let { keys ->
            runCatching {
                p2pkStore.saveKeys(keys, pendingLegacyP2PKSecrets)
            }.onFailure {
                AppLogger.security.error("Failed to sanitize legacy P2PK metadata", it)
            }
        }
    }

    private fun normalizeP2PKForComparison(pubkey: String): String {
        return normalizeP2PKPublicKeyForComparison(pubkey)
    }

    @Synchronized
    private fun addP2PKPrivateKey(privateKey: ByteArray): P2PKKeyInfo {
        require(privateKey.size == 32) { "Invalid nsec format." }
        val privateKeyHex = privateKey.toHex()
        val publicKey = "02${NostrService.publicKeyHex(privateKeyHex)}"
        val comparable = normalizeP2PKForComparison(publicKey)
        val existingKey = p2pkStore.keys.firstOrNull {
            normalizeP2PKForComparison(it.publicKey) == comparable
        }
        require(existingKey == null || availableP2PKPrivateKey(existingKey) == null) {
            "Key already exists."
        }
        val key = existingKey ?: P2PKKeyInfo(
            id = UUID.randomUUID().toString(),
            publicKey = publicKey,
            label = "P2PK key",
        )
        val isRepair = existingKey != null

        try {
            secureStorage.saveString(secureP2PKPrivateKey(key.id), privateKeyHex)
        } catch (error: Throwable) {
            throw P2PKStorageException("Could not save the encrypted key.", error)
        }

        try {
            if (isRepair) {
                persistP2PKMetadata(p2pkStore.keys)
            } else {
                persistP2PKMetadata(p2pkStore.keys + key)
            }
        } catch (error: Throwable) {
            if (!isRepair) {
                runCatching { secureStorage.delete(secureP2PKPrivateKey(key.id)) }
            }
            throw P2PKStorageException("Could not save the key metadata.", error)
        }
        return key
    }

    private fun persistP2PKMetadata(keys: List<P2PKKeyInfo>) {
        retryPendingLegacyP2PKSecrets(keys)
        p2pkStore.saveKeys(keys, pendingLegacyP2PKSecrets)
        mutableState.value = loadState()
    }

    private fun retryPendingLegacyP2PKSecrets(keys: List<P2PKKeyInfo>) {
        val metadataById = keys.associateBy { it.id }
        val iterator = pendingLegacyP2PKSecrets.iterator()
        while (iterator.hasNext()) {
            val (id, secret) = iterator.next()
            val metadata = metadataById[id]
            if (metadata == null || !isUsableP2PKSecret(metadata, secret)) {
                iterator.remove()
                continue
            }
            if (runCatching { secureStorage.saveString(secureP2PKPrivateKey(id), secret) }.isSuccess) {
                iterator.remove()
            }
        }
    }

    private fun availableP2PKPrivateKey(key: P2PKKeyInfo): String? {
        val secureSecret = runCatching {
            secureStorage.loadString(secureP2PKPrivateKey(key.id))
        }.getOrNull()
        if (secureSecret != null && isUsableP2PKSecret(key, secureSecret)) return secureSecret

        pendingLegacyP2PKSecrets[key.id]?.let { legacySecret ->
            if (isUsableP2PKSecret(key, legacySecret)) return legacySecret
        }

        if (key.id in runCatching { p2pkStore.pendingDeletionIds }.getOrDefault(emptySet())) {
            val fallbackSecret = runCatching {
                secureStorage.loadString(secureP2PKRemovalFallback(key.id))
            }.getOrNull()
            if (fallbackSecret != null && isUsableP2PKSecret(key, fallbackSecret)) return fallbackSecret
        }
        return null
    }

    private fun isUsableP2PKSecret(key: P2PKKeyInfo, secret: String): Boolean {
        val normalizedSecret = secret.trim().lowercase()
        if (normalizedSecret.length != 64 || normalizedSecret.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            return false
        }
        val derivedPublicKey = runCatching {
            "02${NostrService.publicKeyHex(normalizedSecret)}"
        }.getOrNull() ?: return false
        return normalizeP2PKForComparison(derivedPublicKey) ==
            normalizeP2PKForComparison(key.publicKey)
    }

    private fun recoverInterruptedP2PKRemovals() {
        val pendingIds = runCatching { p2pkStore.pendingDeletionIds }.getOrDefault(emptySet())
        if (pendingIds.isEmpty()) return
        val metadataById = p2pkStore.keys.associateBy { it.id }
        val unresolvedIds = pendingIds.toMutableSet()

        pendingIds.forEach { id ->
            val key = metadataById[id]
            val primaryStorageKey = secureP2PKPrivateKey(id)
            val fallbackStorageKey = secureP2PKRemovalFallback(id)
            if (key == null) {
                val primaryRemoved = runCatching { secureStorage.delete(primaryStorageKey) }.isSuccess
                val fallbackRemoved = runCatching { secureStorage.delete(fallbackStorageKey) }.isSuccess
                if (primaryRemoved && fallbackRemoved) unresolvedIds.remove(id)
                return@forEach
            }

            val primarySecret = runCatching { secureStorage.loadString(primaryStorageKey) }.getOrNull()
            val primaryIsUsable = primarySecret != null && isUsableP2PKSecret(key, primarySecret)
            val fallbackSecret = runCatching { secureStorage.loadString(fallbackStorageKey) }.getOrNull()
            val fallbackIsUsable = fallbackSecret != null && isUsableP2PKSecret(key, fallbackSecret)
            val restored = primaryIsUsable || (fallbackIsUsable && runCatching {
                secureStorage.saveString(primaryStorageKey, fallbackSecret)
            }.isSuccess)
            if (restored && runCatching { secureStorage.delete(fallbackStorageKey) }.isSuccess) {
                unresolvedIds.remove(id)
            }
        }

        if (unresolvedIds != pendingIds) {
            runCatching { p2pkStore.pendingDeletionIds = unresolvedIds }
        }
    }

    private fun secureP2PKPrivateKey(id: String): String =
        LegacySettingsSecretMigrator.secureP2PKPrivateKey(id)

    private fun secureP2PKRemovalFallback(id: String): String =
        "${secureP2PKPrivateKey(id)}.removalFallback"

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
