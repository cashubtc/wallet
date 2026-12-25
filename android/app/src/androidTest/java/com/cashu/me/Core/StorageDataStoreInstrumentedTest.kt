package com.cashu.me.Core

import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.cashu.me.Core.Platform.AndroidSecureStorage
import com.cashu.me.Core.Protocols.StorageKeys
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteScheduleRecord
import com.cashu.me.Models.MintTransferRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageDataStoreInstrumentedTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val json = Json { encodeDefaults = true }

    @Test
    fun removeClearsEverySupportedPreferenceType() {
        val store = DataStorePreferenceStore(context, uniqueStoreName("dynamic_removal"))
        val values = mapOf<String, Any>(
            "text" to "value", "flag" to true, "long" to 2L,
            "int" to 3, "float" to 4f, "set" to setOf("a", "b"),
        )
        store.restore(PreferenceSnapshot(values.keys, values))
        values.keys.forEach(store::remove)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun settingsReadSnapshotIsStableAndReleasedAfterFailure() {
        val store = DataStorePreferenceStore(context, uniqueStoreName("read_snapshot"))
        store.putString("value", "before")
        runCatching {
            store.withReadSnapshot {
                store.putString("value", "after")
                assertEquals("before", store.string("value"))
                store.withReadSnapshot { assertEquals("before", store.string("value")) }
                error("leave the snapshot")
            }
        }
        assertEquals("after", store.string("value"))
    }

    @Test
    fun mintRemovalSurvivesReloadAndWalletRollbackButNotWalletDeletion() {
        val storeName = uniqueStoreName("removed_mints")
        val store = WalletStore(context, storeName)
        val mint = MintInfo(url = "https://mint.example/Mint", balance = 21)
        store.saveMints(listOf(mint))
        // Model interruption after recording removal but before deleting the
        // old metadata. Reload must still hide the retained mint and proofs.
        store.setMintRemoved("https://MINT.example/Mint/", removed = true)
        val reloaded = WalletStore(context, storeName)
        assertTrue(reloaded.isMintRemoved(mint.url))
        assertFalse(reloaded.isMintRemoved("https://mint.example/mint"))
        assertTrue(reloaded.loadMints().isEmpty())
        val snapshot = reloaded.snapshotWalletScopedData()
        reloaded.removeAllWalletData()
        assertFalse(reloaded.isMintRemoved(mint.url))
        reloaded.restoreWalletScopedData(snapshot)
        assertTrue(reloaded.isMintRemoved(mint.url))
        assertTrue(reloaded.loadMints().isEmpty())
        reloaded.removeAllWalletData()
    }

    /** iOS parity: `testRecordsSurvivePersistenceAndAreWipedWithTheWallet`. */
    @Test
    fun mintTransfersSurviveReloadAndAreWipedWithTheWallet() {
        val storeName = uniqueStoreName("mint_transfers")
        val committed = MintTransferRecord(
            id = "b",
            sourceMintUrl = "https://source.example",
            destinationMintUrl = "https://destination.example",
            mintQuoteId = "mint-b",
            meltQuoteId = "melt-b",
            amount = 40,
            createdAtEpochMillis = 0,
            state = MintTransferRecord.State.Committed,
        )
        val halfQuoted = committed.copy(
            id = "a",
            mintQuoteId = "mint-a",
            meltQuoteId = null,
            state = MintTransferRecord.State.Draft,
        )
        WalletStore(context, storeName).saveMintTransfers(listOf(halfQuoted, committed))

        val reloaded = WalletStore(context, storeName)
        assertEquals(listOf(halfQuoted, committed), reloaded.loadMintTransfers())
        // A wallet replacement that rolls back must bring in-flight transfers
        // back with the wallet they belong to.
        val snapshot = reloaded.snapshotWalletScopedData()
        reloaded.removeAllWalletData()
        assertTrue(reloaded.loadMintTransfers().isEmpty())
        reloaded.restoreWalletScopedData(snapshot)
        assertEquals(listOf(halfQuoted, committed), reloaded.loadMintTransfers())
        reloaded.removeAllWalletData()
    }

    @Test
    fun restoreBackupBarrierSurvivesReloadAndWalletRollback() {
        val storeName = uniqueStoreName("restore_barrier")
        val store = SettingsStore(context, storeName)
        store.walletRestoreIncomplete = true
        val snapshot = store.snapshotWalletScopedData()
        store.clearWalletScopedData()
        assertFalse(SettingsStore(context, storeName).walletRestoreIncomplete)
        store.restoreWalletScopedData(snapshot)
        assertTrue(SettingsStore(context, storeName).walletRestoreIncomplete)
    }

    @Test
    fun replacementCheckpointPreservesSqliteWalContents() {
        val root = java.io.File(context.cacheDir, "replacement-checkpoint-" + UUID.randomUUID()).apply { mkdirs() }
        val isolatedContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): java.io.File = root
        }
        val paths = com.cashu.me.Core.Platform.WalletDatabasePathManager(isolatedContext)
        try {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(paths.databaseFile, null).use { db ->
                db.enableWriteAheadLogging()
                db.execSQL("CREATE TABLE recovery_test (value TEXT NOT NULL)")
                db.execSQL("INSERT INTO recovery_test VALUES ('proofs before replacement')")
                paths.checkpointBeforeReplacement()
            }
            android.database.sqlite.SQLiteDatabase.openDatabase(paths.databaseFile.path, null, 0).use { reopened ->
                reopened.rawQuery("SELECT value FROM recovery_test", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("proofs before replacement", cursor.getString(0))
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test
    fun replacementCheckpointNeverDeletesAnUnreadableDatabase() {
        val root = java.io.File(context.cacheDir, "replacement-corrupt-" + UUID.randomUUID()).apply { mkdirs() }
        val isolatedContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): java.io.File = root
        }
        val paths = com.cashu.me.Core.Platform.WalletDatabasePathManager(isolatedContext)
        try {
            paths.databaseFile.writeText("unreadable original database")
            try {
                paths.checkpointBeforeReplacement()
                org.junit.Assert.fail("Unreadable database must block preparation")
            } catch (_: Exception) { }
            assertEquals("unreadable original database", paths.databaseFile.readText())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun walletStoreMigratesSharedPreferencesAndClearsWalletBoundary() {
        val storeName = uniqueStoreName("wallet_store")
        val mint = MintInfo(url = "https://mint.example.com", name = "Example", balance = 21)
        val schedule = MintQuoteScheduleRecord(
            firstObservedAtEpochMillis = 1_000,
            nextAttemptAtEpochMillis = 2_000,
            consecutiveFailures = 2,
            hadOutstandingPayment = true,
            isReusable = true,
        )
        context.seedSharedPreferences(storeName) {
            putString(
                StorageKeys.walletMints,
                json.encodeToString(ListSerializer(MintInfo.serializer()), listOf(mint)),
            )
            putString(StorageKeys.walletActiveMintUrl, mint.url)
            putString(StorageKeys.walletProcessedNPCQuotes, json.encodeToString(ListSerializer(String.serializer()), listOf("quote-1")))
            putString(
                StorageKeys.walletMintQuoteSchedules,
                json.encodeToString(
                    MapSerializer(String.serializer(), MintQuoteScheduleRecord.serializer()),
                    mapOf("quote-1" to schedule),
                ),
            )
            putString(
                StorageKeys.cashuRequests,
                json.encodeToString(ListSerializer(CashuRequest.serializer()), listOf(CashuRequest(id = "req-1", encoded = "creqA-test"))),
            )
            putString(StorageKeys.cashuRequestsCurrentId, "req-1")
        }

        val store = WalletStore(context, storeName)

        assertEquals(mint.url, store.activeMintURL)
        assertEquals(listOf(mint), store.loadMints())
        assertEquals(listOf("quote-1"), store.loadProcessedNPCQuotes())
        assertEquals(mapOf("quote-1" to schedule), store.loadMintQuoteSchedules())
        assertEquals("req-1", store.loadCashuRequests().first().id)
        assertEquals("req-1", store.currentCashuRequestId)

        store.removeAllWalletData()

        assertNull(store.activeMintURL)
        assertEquals(emptyList<MintInfo>(), store.loadMints())
        assertEquals(emptyList<String>(), store.loadProcessedNPCQuotes())
        assertEquals(emptyMap<String, MintQuoteScheduleRecord>(), store.loadMintQuoteSchedules())
        assertEquals(emptyList<CashuRequest>(), store.loadCashuRequests())
        assertNull(store.currentCashuRequestId)
    }

    @Test
    fun settingsStoreMigratesSharedPreferencesAndClearsOnlyWalletScopedData() {
        val storeName = uniqueStoreName("settings_store")
        context.seedSharedPreferences(storeName) {
            putBoolean(StorageKeys.settingsUseBitcoinSymbol, true)
            putBoolean(StorageKeys.settingsEnablePaymentRequests, false)
            putBoolean(StorageKeys.settingsReceivePaymentRequestsAutomatically, false)
            putString(StorageKeys.settingsBitcoinPriceCurrency, "EUR")
            putString(StorageKeys.settingsNostrRelays, json.encodeToString(ListSerializer(String.serializer()), listOf("wss://relay.example")))
            putString(
                StorageKeys.cashuRequestsProcessedNip17Ids,
                json.encodeToString(ListSerializer(String.serializer()), listOf("event-1")),
            )
            putString(
                StorageKeys.settingsP2PKKeys,
                """[{"id":"p2pk-1","publicKey":"02${"a".repeat(64)}","label":"P2PK key","createdAtEpochMillis":1,"used":false,"usedCount":0}]""",
            )
        }

        val store = SettingsStore(context, storeName)

        assertEquals(true, store.settings.useBitcoinSymbol)
        assertFalse(store.settings.enablePaymentRequests)
        assertFalse(store.settings.receivePaymentRequestsAutomatically)
        assertEquals("EUR", store.bitcoinPriceCurrency)
        assertEquals(listOf("wss://relay.example"), store.settings.nostrRelays)
        assertEquals(1, store.p2pkKeys.size)
        assertEquals(
            """["event-1"]""",
            DataStorePreferenceStore(context, storeName)
                .string(StorageKeys.cashuRequestsProcessedNip17Ids),
        )

        store.clearWalletScopedData()

        assertEquals(true, store.settings.useBitcoinSymbol)
        assertTrue(store.settings.enablePaymentRequests)
        assertTrue(store.settings.receivePaymentRequestsAutomatically)
        assertEquals("EUR", store.bitcoinPriceCurrency)
        assertEquals(emptyList<Any>(), store.p2pkKeys)
        assertNull(
            DataStorePreferenceStore(context, storeName)
                .string(StorageKeys.cashuRequestsProcessedNip17Ids),
        )
    }

    @Test
    fun cashuRequestPrivacyDefaultsMatchIos() {
        val store = SettingsStore(context, uniqueStoreName("settings_store"))

        assertTrue(store.settings.enablePaymentRequests)
        assertTrue(store.settings.receivePaymentRequestsAutomatically)
    }

    @Test
    fun hiddenBalancesPersistAndSurviveWalletScopedClears() {
        val storeName = uniqueStoreName("settings_store")
        val store = SettingsStore(context, storeName)
        assertFalse(store.settings.hideBalances)

        store.update { copy(hideBalances = true) }
        assertTrue(SettingsStore(context, storeName).settings.hideBalances)

        // A device preference, like the home balance primary: deleting or
        // restoring a wallet keeps it.
        store.clearWalletScopedData()
        assertTrue(SettingsStore(context, storeName).settings.hideBalances)
    }

    @Test
    fun legacyGlobalPriceCacheMigratesOnceToSelectedCurrency() {
        val storeName = uniqueStoreName("settings_store")
        val rawStore = DataStorePreferenceStore(context, storeName)
        rawStore.putString(StorageKeys.priceCachedBTC, "100000.0")
        rawStore.putLong(StorageKeys.priceCachedBTCDate, 1_234L)
        val store = SettingsStore(context, storeName)

        assertEquals(100_000.0, store.cachedPrice("USD") ?: 0.0, 0.0)
        assertEquals(1_234L, store.cachedPriceDate("USD"))
        assertNull(rawStore.string(StorageKeys.priceCachedBTC))
        assertEquals(Long.MIN_VALUE, rawStore.long(StorageKeys.priceCachedBTCDate, Long.MIN_VALUE))
        assertNull(store.cachedPrice("EUR"))
        assertNull(store.cachedPriceDate("EUR"))

        rawStore.putString(StorageKeys.priceCachedBTC, "95000.0")
        rawStore.putLong(StorageKeys.priceCachedBTCDate, 1_999L)
        assertEquals(100_000.0, store.cachedPrice("USD") ?: 0.0, 0.0)
        assertEquals(1_234L, store.cachedPriceDate("USD"))
        assertNull(rawStore.string(StorageKeys.priceCachedBTC))
        assertEquals(Long.MIN_VALUE, rawStore.long(StorageKeys.priceCachedBTCDate, Long.MIN_VALUE))

        store.setCachedPrice(90_000.0, "EUR")
        store.setCachedPriceDate(2_345L, "EUR")

        assertNull(store.cachedPrice("GBP"))
        assertNull(store.cachedPriceDate("GBP"))
    }

    @Test
    fun enablingAutomaticCashuRequestClaimsDrainsEligibleHeldPaymentsOnce() {
        val store = SettingsStore(context, uniqueStoreName("settings_store"))
        store.update { copy(receivePaymentRequestsAutomatically = false) }
        val manager = SettingsManager(store)
        var drainCount = 0
        manager.claimEligibleHeldPayments = { drainCount += 1 }

        manager.setReceivePaymentRequestsAutomatically(true)
        manager.setReceivePaymentRequestsAutomatically(true)

        assertEquals(1, drainCount)
    }

    @Test
    fun androidSecureStorageDeletesStoredSecrets() {
        val storage = AndroidSecureStorage(context)
        val key = "instrumented.secret.${UUID.randomUUID()}"

        storage.saveString(key, "secret-value")

        assertEquals("secret-value", storage.loadString(key))

        storage.delete(key)

        assertFalse(storage.contains(key))
        assertNull(storage.loadString(key))
    }

    private fun uniqueStoreName(prefix: String): String = "$prefix.${UUID.randomUUID()}"

    private fun Context.seedSharedPreferences(
        name: String,
        block: android.content.SharedPreferences.Editor.() -> Unit,
    ) {
        preferencesDataStoreFile(name).delete()
        getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().apply()
        getSharedPreferences(name, Context.MODE_PRIVATE).edit().apply {
            block()
            apply()
        }
    }
}
