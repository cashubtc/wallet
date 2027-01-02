package com.cashu.me.wallet

import com.cashu.me.wallet.PersistentStore.Kind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Every store the app writes belongs to the wallet or to the device, and says
 * which. The stores are read from the sources, so a new one fails here until a
 * component in `WalletScopedComponents.kt` claims it, or it is listed there in
 * `deviceScopedStores`.
 */
class WalletScopedStoresTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val scanner = PersistentStoreScanner(
        listOf("app", "bitchat-pay").flatMap { module ->
            val root = sequenceOf(File("../$module/src/main/java"), File("$module/src/main/java")).first(File::isDirectory)
            root.walkTopDown().filter { it.extension == "kt" }.map { it.path to it.readText() }
        }.toMap(),
    )
    private val walletScoped by lazy {
        WalletScopedFixture(temporaryFolder.root).registry.components.flatMap(WalletScopedComponent::stores)
    }
    private val deviceScoped = deviceScopedStores.map(DeviceScopedStore::store)

    @Test
    fun everyStoreTheAppWritesIsWalletScopedOrDeviceScoped() {
        assertEquals("Teach PersistentStoreScanner about:", emptyList<String>(), scanner.problems)
        assertEquals(
            "Neither registered nor device-scoped:",
            emptyList<PersistentStore>(),
            unclaimed(scanner.stores, walletScoped + deviceScoped),
        )
    }

    @Test
    fun noStoreIsBothWalletScopedAndDeviceScoped() {
        assertEquals(
            emptyList<PersistentStore>(),
            deviceScoped.filter { device -> walletScoped.any { it.covers(device) || device.covers(it) } },
        )
    }

    @Test
    fun everyDeviceScopedStoreIsStillWritten() {
        assertEquals(
            emptyList<PersistentStore>(),
            deviceScoped.filter { device -> scanner.stores.none { device.covers(it) } },
        )
    }

    @Test
    fun theScanSeesTheStoresOfEveryKind() {
        val expected = listOf(
            PersistentStore.key("wallet_store", "wallet.mints"),
            PersistentStore.key("npc_store", "npc.enabled"),
            PersistentStore.keyPrefix("settings_store", "price.cachedBTC."),
            PersistentStore.secret("wallet_mnemonic"),
            PersistentStore.secretPrefix("settings.p2pk."),
            PersistentStore.file("cashu-kotlin"),
            PersistentStore.derivedFile(".replacement-backup-v1"),
            PersistentStore.derivedFile("-wal"),
            PersistentStore.keystoreKey("cashu_wallet_secure_storage"),
            PersistentStore.preferenceFile("contactless_spend_policy"),
        )
        assertEquals(emptyList<PersistentStore>(), expected - scanner.stores)
    }

    @Test
    fun aNewStoreOfAnyKindIsUnclaimed() {
        val snippets = mapOf(
            "context.getSharedPreferences(\"new_prefs\", 0)" to PersistentStore.preferenceFile("new_prefs"),
            "DataStorePreferenceStore(context, \"new_store\")" to PersistentStore.preferenceFile("new_store"),
            "File(context.filesDir, \"new.json\")" to PersistentStore.file("new.json"),
            "File(database.path + \".new\")" to PersistentStore.derivedFile(".new"),
            "listOf(\".new\").map { File(database.absolutePath + it) }" to PersistentStore.derivedFile(".new"),
            "File(database.parentFile, \"${'$'}{database.name}.new.${'$'}{id()}\")" to PersistentStore.derivedFilePrefix(".new."),
            "File(database.parentFile, \"new.json\")" to PersistentStore.file("new.json"),
            "KeyGenParameterSpec.Builder(\"new_alias\", 0)" to PersistentStore.keystoreKey("new_alias"),
        )
        snippets.forEach { (code, store) ->
            val found = PersistentStoreScanner(mapOf("New.kt" to "class New(context: Context) { val new = $code }"))
            assertEquals(emptyList<String>(), found.problems)
            assertEquals(listOf(store), unclaimed(found.stores, walletScoped + deviceScoped))
        }
    }

    @Test
    fun aNewKeyInAKnownStoreIsUnclaimed() {
        val found = PersistentStoreScanner(
            mapOf(
                "SettingsStore.kt" to """
                    class SettingsStore(context: Context, storeName: String = "settings_store") {
                        // store.putString("commented.out", "")
                        private val store = DataStorePreferenceStore(context, storeName)
                        fun direct() = store.putString(StorageKeys.direct, "")
                        fun local(id: String) { val key = StorageKeys.perId(id); store.putLong(key, 1) }
                        fun helped() = save(StorageKeys.helped, "")
                        fun edited() = store.edit { putString(StorageKeys.edited, "") }
                        fun changed(to: State) = store.putChanges(State.serializer(), State(), to)
                        private fun save(key: String, value: String) = store.putString(key, value)
                    }
                """,
                "State.kt" to """
                    @Serializable
                    data class State(
                        @SerialName(StorageKeys.property)
                        val property: Boolean = false,
                        @SerialName(StorageKeys.list)
                        @Serializable(with = Stored::class)
                        val list: List<String> = defaults(1, 2),
                    )
                """,
                "StorageKeys.kt" to """
                    object StorageKeys {
                        const val direct = "settings.direct"
                        const val helped = "settings.helped"
                        const val edited = "settings.edited"
                        const val property = "settings.property"
                        const val list = "settings.list"
                        fun perId(id: String) = "${'$'}direct.${'$'}{id.lowercase()}"
                    }
                """,
                "AndroidSecureStorage.kt" to """
                    class AndroidSecureStorage(context: Context) : SecureStorage {
                        private val prefs = context.getSharedPreferences("secure_store", 0)
                        override fun saveString(key: String, value: String) { prefs.edit().putString(key, value).commit() }
                    }
                """,
                "New.kt" to "class New(storage: SecureStorage) { init { storage.saveString(\"new_secret\", \"\") } }",
            ),
        )
        assertEquals(emptyList<String>(), found.problems)
        assertEquals(
            setOf(
                PersistentStore.key("settings_store", "settings.direct"),
                PersistentStore.key("settings_store", "settings.helped"),
                PersistentStore.key("settings_store", "settings.edited"),
                PersistentStore.key("settings_store", "settings.property"),
                PersistentStore.key("settings_store", "settings.list"),
                PersistentStore.keyPrefix("settings_store", "settings.direct."),
                PersistentStore.secret("new_secret"),
            ),
            unclaimed(found.stores, walletScoped + deviceScoped).toSet(),
        )
    }

    @Test
    fun theScanReportsWhatItCannotName() {
        listOf(
            "class New(context: Context) { val new = context.getSharedPreferences(names.first(), 0) }",
            "class New(context: Context) { val new = File(context.cacheDir, \"new.json\") }",
            "class New(context: Context) { val new = context.filesDir.resolve(\"new.json\") }",
            "class New(context: Context) { val new = Room.databaseBuilder(context) }",
            "class New(context: Context) { val new = File(context.getFileStreamPath(\"new.json\"), \"new\") }",
            "class New(directory: File) { val new = File(directory, \"new.json\") }",
            "class New(path: String) { val new = File(path) }",
            "class New(prefs: SharedPreferences) { init { prefs.edit().putString(\"new\", \"\").apply() } }",
            "class New(prefs: SharedPreferences) { init { prefs.edit { putString(\"new\", \"\") } } }",
            "class New(store: DataStorePreferenceStore) { init { store.putString(\"new\", \"\") } }",
            "class New(context: Context) { val new = DataStorePreferenceStore(context, \"settings_store\") " +
                "fun save(to: State) = new.putChanges(State.serializer(), State(), to) } class State(val unnamed: Boolean)",
        ).forEach { code ->
            assertTrue(code, PersistentStoreScanner(mapOf("New.kt" to code)).problems.isNotEmpty())
        }
    }

    /** A preference file counts as claimed when its keys are claimed one by one. */
    private fun unclaimed(found: Iterable<PersistentStore>, claims: List<PersistentStore>) = found.filterNot { store ->
        claims.any { claim ->
            claim.covers(store) ||
                store.kind == Kind.Key && claim == PersistentStore.preferenceFile(store.preferenceFile!!) ||
                store.kind == Kind.PreferenceFile && claim.preferenceFile == store.name
        }
    }
}
