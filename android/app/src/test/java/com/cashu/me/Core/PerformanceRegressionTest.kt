package com.cashu.me.Core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cashu.me.Core.Protocols.SecureStorage
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteScheduleRecord
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.onboarding.AsciiFieldTerrain
import com.cashu.me.ui.onboarding.AsciiFieldVault
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Guards against reintroducing high-impact performance regressions across
 * cached DataStore persistence, Nostr pubkey caching, idle mint-quote sweeps,
 * and ASCII vault-morph rendering.
 */
class PerformanceRegressionTest {

    @Test
    fun cachedDataStoreReadsFromMemoryAndSkipsNoOpWrites() {
        val backing = CountingPreferencesDataStore()
        val entry = CachedDataStoreEntry(backing)
        val key = stringPreferencesKey("k")

        // First read hydrates once from DataStore; next 1,000 reads hit memory.
        assertEquals(null, entry.readCached()[key])
        entry.editCached { it[key] = "value-1" }
        repeat(1_000) {
            assertEquals("value-1", entry.readCached()[key])
        }

        // 50 identical writes must not enqueue redundant DataStore edits.
        repeat(50) {
            entry.editCached { it[key] = "value-1" }
        }
        // Give the single-threaded IO writer a brief moment to flush the 1 real write.
        Thread.sleep(100)
        assertEquals(1, backing.updateCount.get())
    }

    @Test
    fun nostrServiceCachesSeedDerivedPublicKeyAcrossRepeatedCalls() {
        val deriveCalls = AtomicInteger(0)
        val service = NostrService(
            settingsStore = object : NostrSignerSettings {
                override var nostrSignerType: String = NostrSignerType.Seed.rawValue
            },
            secureStorage = InMemorySecureStorage(),
            keys = object : NostrKeys {
                override fun generateSecretKeyHex(): String = "1".repeat(64)
                override fun publicKeyHex(secretKeyHex: String): String {
                    deriveCalls.incrementAndGet()
                    return "2".repeat(64)
                }
            },
        )

        service.deriveKeypairFromSeed(ByteArray(32) { 0x11 })
        val callsAfterInit = deriveCalls.get()

        // 200 repeated recomposition lookups must reuse the cached pubkey (0 FFI calls).
        repeat(200) {
            assertEquals("2".repeat(64), service.seedDerivedPublicKeyHex())
        }
        assertEquals(callsAfterInit + 1, deriveCalls.get())
    }

    @Test
    fun idleMintQuoteSweepSkipsNoOpSchedulePersistence() = kotlinx.coroutines.runBlocking {
        var saveCount = 0
        var schedules: Map<String, MintQuoteScheduleRecord> = emptyMap()
        var now = 1_000_000L
        val service = WalletMintQuoteSyncService(
            checkQuote = { id ->
                MintQuoteInfo(
                    id = id,
                    request = "lno1test",
                    amount = null,
                    isAmountless = true,
                    paymentMethod = PaymentMethodKind.Bolt12,
                    state = MintQuoteState.Unpaid,
                    expiryEpochSeconds = null,
                    unit = "sat",
                    mintUrl = "https://mint.example",
                )
            },
            storedQuote = { null },
            mintQuote = { 0L },
            loadSchedules = { schedules },
            saveSchedules = {
                saveCount++
                schedules = it
            },
            nowEpochMillis = { now },
        )

        // First selection + observation sets cooldown schedules.
        val selected = service.selectQuoteIdsForSync(listOf("q1", "q2"), force = false)
        selected.forEach { service.syncPendingMintQuote(it, force = false) }
        val savesAfterInitialObservation = saveCount

        // Subsequent idle sweeps within cooldown must NOT persist unchanged schedules.
        repeat(20) {
            now += 100L
            val next = service.selectQuoteIdsForSync(listOf("q1", "q2"), force = false)
            assertEquals(emptyList<String>(), next)
        }
        assertEquals(savesAfterInitialObservation, saveCount)
    }

    @Test
    fun asciiVaultPrecomputedTerrainMatchesUnoptimizedExactly() {
        val t = 4.25
        val centerX = 195.0
        val centerY = 420.0
        for (row in 0 until 40) {
            val py = (row + 0.5) * AsciiFieldTerrain.CELL_H
            val sy = (row + 0.5) * AsciiFieldTerrain.TERRAIN_SCALE
            for (col in 0 until 32) {
                val px = (col + 0.5) * AsciiFieldTerrain.CELL_W
                val sx = (col + 0.5) * AsciiFieldTerrain.TERRAIN_SCALE
                val terrain = AsciiFieldTerrain.brightness(sx, sy, t).toDouble()
                val direct = AsciiFieldVault.brightness(px, py, centerX, centerY, t)
                val reused = AsciiFieldVault.brightness(
                    px, py, centerX, centerY, t, precomputedTerrain = terrain,
                )
                assertEquals(direct, reused, 1e-12)
            }
        }
    }

    private class CountingPreferencesDataStore : DataStore<Preferences> {
        private val flow = MutableStateFlow(emptyPreferences())
        val updateCount = AtomicInteger(0)

        override val data: Flow<Preferences> = flow

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            updateCount.incrementAndGet()
            val updated = transform(flow.value)
            flow.value = updated
            return updated
        }
    }

    private class InMemorySecureStorage : SecureStorage {
        private val map = mutableMapOf<String, String>()
        override fun loadString(key: String): String? = map[key]
        override fun saveString(key: String, value: String) { map[key] = value }
        override fun delete(key: String) { map.remove(key) }
        override fun deletePrefix(prefix: String) { map.keys.removeAll { it.startsWith(prefix) } }
        override fun contains(key: String): Boolean = key in map
    }
}
