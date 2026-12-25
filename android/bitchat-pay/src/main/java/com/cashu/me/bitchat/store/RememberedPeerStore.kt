package com.cashu.me.bitchat.store

import com.cashu.me.bitchat.crypto.BitchatIdentity
import com.cashu.me.bitchat.protocol.BitchatHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

@Serializable
data class RememberedBitchatPeer(
    val noisePublicKeyHex: String,
    val signingPublicKeyHex: String,
    val savedLabel: String,
    val lastSeenNickname: String,
    val createdAtEpochMs: Long,
    val lastPaidAtEpochMs: Long? = null,
) {
    val peerId: String
        get() = BitchatHex.decode(noisePublicKeyHex)
            ?.takeIf { it.size == 32 }
            ?.let(BitchatIdentity::derivePeerId)
            ?: noisePublicKeyHex.take(16)

    val shortFingerprint: String
        get() = BitchatIdentity.formatShortFingerprint(noisePublicKeyHex)
}

sealed interface PeerTrustState {
    /** Never remembered before, and advertised nickname does not collide with any saved contact. */
    data object New : PeerTrustState

    /** Exact Noise static public key matches a saved receiver. */
    data class Remembered(val peer: RememberedBitchatPeer) : PeerTrustState

    /** Unknown Noise static public key is advertising a name that matches a remembered contact. */
    data class PossibleImpersonation(val conflictingLabel: String) : PeerTrustState
}

interface RememberedPeerPersistence {
    fun loadJson(): String?
    fun saveJson(json: String)
}

class FileRememberedPeerPersistence(private val file: File) : RememberedPeerPersistence {
    override fun loadJson(): String? = runCatching {
        if (file.exists()) file.readText(Charsets.UTF_8) else null
    }.getOrNull()

    override fun saveJson(json: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                    out.flush()
                    runCatching { out.fd.sync() }
                }
                tmp.delete()
            }
        }
    }
}

class InMemoryRememberedPeerPersistence : RememberedPeerPersistence {
    @Volatile private var data: String? = null
    override fun loadJson(): String? = data
    override fun saveJson(json: String) { data = json }
}

/**
 * Persistent store of remembered bitchat receivers keyed strictly by their 32-byte Noise static key.
 * Provides anti-spoofing recognition and nickname-collision impersonation warnings.
 */
class RememberedPeerStore(
    private val persistence: RememberedPeerPersistence,
    private val clockMs: () -> Long = System::currentTimeMillis,
    asyncLoadScope: CoroutineScope? = null,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val peersByKey = LinkedHashMap<String, RememberedBitchatPeer>()
    private val mutablePeers = MutableStateFlow<List<RememberedBitchatPeer>>(emptyList())
    val peers: StateFlow<List<RememberedBitchatPeer>> = mutablePeers.asStateFlow()

    init {
        if (asyncLoadScope != null) {
            asyncLoadScope.launch { loadFromDisk() }
        } else {
            loadFromDisk()
        }
    }

    fun evaluateTrust(
        noisePublicKeyHex: String,
        advertisedNickname: String,
        signingPublicKeyHex: String? = null,
    ): PeerTrustState = synchronized(lock) {
        val normalizedKey = noisePublicKeyHex.trim().lowercase()
        peersByKey[normalizedKey]?.let { saved ->
            val candidateSigning = signingPublicKeyHex?.trim()?.lowercase()
            val savedSigning = saved.signingPublicKeyHex.trim().lowercase()
            if (!candidateSigning.isNullOrEmpty() && savedSigning.isNotEmpty() && candidateSigning != savedSigning) {
                return PeerTrustState.PossibleImpersonation(saved.savedLabel)
            }
            return PeerTrustState.Remembered(saved)
        }

        val candidate = advertisedNickname.trim()
        // Any other key using a saved receiver's name is flagged, including a
        // stranger whose own key happens to generate the same two words: there
        // are only 4096 default names, so finding a key that generates a given
        // one is cheap. The emoji check settles an honest collision.
        if (candidate.isNotEmpty()) {
            val collision = peersByKey.values.firstOrNull { saved ->
                saved.savedLabel.trim().equals(candidate, ignoreCase = true) ||
                    saved.lastSeenNickname.trim().equals(candidate, ignoreCase = true)
            }
            if (collision != null) {
                return PeerTrustState.PossibleImpersonation(collision.savedLabel)
            }
        }
        PeerTrustState.New
    }

    fun findByNoiseKey(noisePublicKeyHex: String): RememberedBitchatPeer? = synchronized(lock) {
        peersByKey[noisePublicKeyHex.trim().lowercase()]
    }

    fun remember(
        noisePublicKeyHex: String,
        signingPublicKeyHex: String,
        label: String,
        lastSeenNickname: String,
        markPaidNow: Boolean = false,
    ): RememberedBitchatPeer = synchronized(lock) {
        val normalizedKey = noisePublicKeyHex.trim().lowercase()
        val normalizedSigning = signingPublicKeyHex.trim().lowercase()
        val cleanLabel = label.trim().ifEmpty { lastSeenNickname.trim().ifEmpty { BitchatIdentity.formatShortFingerprint(normalizedKey) } }
        val now = clockMs()
        val existing = peersByKey[normalizedKey]
        val updated = RememberedBitchatPeer(
            noisePublicKeyHex = normalizedKey,
            signingPublicKeyHex = normalizedSigning,
            savedLabel = cleanLabel,
            lastSeenNickname = lastSeenNickname.trim().ifEmpty { cleanLabel },
            createdAtEpochMs = existing?.createdAtEpochMs ?: now,
            lastPaidAtEpochMs = if (markPaidNow) now else existing?.lastPaidAtEpochMs,
        )
        peersByKey[normalizedKey] = updated
        persistLocked()
        updated
    }

    fun rename(noisePublicKeyHex: String, newLabel: String): RememberedBitchatPeer? = synchronized(lock) {
        val normalizedKey = noisePublicKeyHex.trim().lowercase()
        val existing = peersByKey[normalizedKey] ?: return null
        val clean = newLabel.trim()
        if (clean.isEmpty()) return existing
        val updated = existing.copy(savedLabel = clean)
        peersByKey[normalizedKey] = updated
        persistLocked()
        updated
    }

    fun markPaid(noisePublicKeyHex: String, lastSeenNickname: String? = null) = synchronized(lock) {
        val normalizedKey = noisePublicKeyHex.trim().lowercase()
        val existing = peersByKey[normalizedKey] ?: return
        val updated = existing.copy(
            lastSeenNickname = lastSeenNickname?.trim()?.takeIf { it.isNotEmpty() } ?: existing.lastSeenNickname,
            lastPaidAtEpochMs = clockMs(),
        )
        peersByKey[normalizedKey] = updated
        persistLocked()
    }

    /**
     * Forgets every saved receiver other than [keepNoisePublicKeyHex] whose
     * saved label or last-seen name is [name] (the same match
     * [evaluateTrust] uses to raise an impersonation warning). Called once the
     * payer has compared the emojis with a new key that uses that name, so the
     * warning does not repeat. Returns how many entries were forgotten.
     */
    fun forgetNamesakes(name: String, keepNoisePublicKeyHex: String): Int = synchronized(lock) {
        val candidate = name.trim()
        if (candidate.isEmpty()) return 0
        val keep = keepNoisePublicKeyHex.trim().lowercase()
        val namesakes = peersByKey.filter { (key, saved) ->
            key != keep && (
                saved.savedLabel.trim().equals(candidate, ignoreCase = true) ||
                    saved.lastSeenNickname.trim().equals(candidate, ignoreCase = true)
                )
        }.keys
        if (namesakes.isEmpty()) return 0
        namesakes.forEach(peersByKey::remove)
        persistLocked()
        namesakes.size
    }

    fun forget(noisePublicKeyHex: String) = synchronized(lock) {
        val normalizedKey = noisePublicKeyHex.trim().lowercase()
        if (peersByKey.remove(normalizedKey) != null) {
            persistLocked()
        }
    }

    fun clearAll() = synchronized(lock) {
        if (peersByKey.isNotEmpty()) {
            peersByKey.clear()
            persistLocked()
        }
    }

    private fun loadFromDisk() {
        val raw = persistence.loadJson() ?: return
        val list = runCatching { json.decodeFromString<List<RememberedBitchatPeer>>(raw) }.getOrNull() ?: return
        synchronized(lock) {
            list.forEach { loaded ->
                val key = loaded.noisePublicKeyHex.lowercase()
                if (!peersByKey.containsKey(key)) {
                    peersByKey[key] = loaded
                }
            }
            publishLocked()
        }
    }

    private fun persistLocked() {
        val snapshot = peersByKey.values.sortedByDescending { it.lastPaidAtEpochMs ?: it.createdAtEpochMs }
        mutablePeers.value = snapshot
        persistence.saveJson(json.encodeToString(snapshot))
    }

    private fun publishLocked() {
        mutablePeers.value = peersByKey.values.sortedByDescending { it.lastPaidAtEpochMs ?: it.createdAtEpochMs }
    }
}
