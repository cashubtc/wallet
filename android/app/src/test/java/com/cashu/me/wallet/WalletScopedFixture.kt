package com.cashu.me.wallet

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import com.cashu.me.cdk.CdkWalletGateway
import com.cashu.me.cdk.NwcServiceGateway
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsStore
import com.cashu.me.storage.DataStorePreferenceStore
import com.cashu.me.storage.InMemorySharedPreferences
import com.cashu.me.storage.PreferenceSnapshot
import com.cashu.me.storage.SecureStorage
import com.cashu.me.storage.StorageKeys
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import com.cashu.me.storage.restore
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The production registry over real stores in [directory]. Nothing reaches the network or CDK. */
internal class WalletScopedFixture(private val directory: File) {
    /** Steps that leave no trace on disk, in the order they ran. */
    val events = mutableListOf<String>()
    val secrets = MemorySecrets()
    private val preferences = mutableMapOf<String, SharedPreferences>()

    private val context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory
        override fun getApplicationInfo() = ApplicationInfo().apply { dataDir = directory.path }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            preferences.getOrPut(name) { InMemorySharedPreferences() }
    }

    private val dataStores = listOf("wallet_store", "settings_store").associateWith { DataStorePreferenceStore(context, it) }

    val registry: WalletScopedRegistry by lazy {
        val walletStore = WalletStore(context)
        val settingsStore = SettingsStore(context)
        val settingsManager = SettingsManager(settingsStore)
        walletScopedRegistry(
            closeRepository = { events += "close repository" },
            nwcManager = NwcManager(settingsStore, secrets, unusedGateway<NwcServiceGateway>(), { null }, { emptyList() }),
            stopWalletJobs = { events += "stop wallet jobs" },
            secureStorage = secrets,
            databasePathManager = WalletDatabasePathManager(context),
            cashuRequestStore = CashuRequestStore(walletStore),
            walletStore = walletStore,
            settingsManager = settingsManager,
            p2pkKeyStore = P2PKKeyStore(settingsStore, secrets),
            nostrService = NostrService(secrets, settingsStore),
            npcService = NPCService(
                prefs = context.getSharedPreferences("npc_store", Context.MODE_PRIVATE),
                settingsState = settingsManager.state,
                scope = CoroutineScope(Dispatchers.Unconfined),
            ),
            nostrMintBackupService = NostrMintBackupService(settingsManager, settingsStore, unusedGateway<CdkWalletGateway>()),
            cashuRequestListener = null,
        )
    }

    /** Puts a value in every store, before the services read them. */
    fun fill(stores: List<PersistentStore>) = stores.forEach { store -> write(store, VALUES[store.name] ?: "before") }

    fun values(stores: List<PersistentStore>): Map<PersistentStore, Any> =
        stores.mapNotNull { store -> read(store)?.let { store to it } }.toMap()

    private fun write(store: PersistentStore, value: Any) {
        when (store.kind) {
            PersistentStore.Kind.File -> File(directory, store.name).writeText("$value")
            PersistentStore.Kind.PreferenceFile -> preferences(store.name).edit().putString("key", "$value").commit()
            PersistentStore.Kind.Key -> when (val file = store.preferenceFile) {
                PersistentStore.SECURE_FILE -> secrets.values[store.concreteName] = "$value"
                in dataStores -> dataStores.getValue(file!!).restore(
                    PreferenceSnapshot(setOf(store.concreteName), mapOf(store.concreteName to value)),
                )
                else -> preferences(file!!).restore(
                    PreferenceSnapshot(setOf(store.concreteName), mapOf(store.concreteName to value)),
                )
            }
            PersistentStore.Kind.DerivedFile, PersistentStore.Kind.KeystoreKey -> Unit
        }
    }

    private fun read(store: PersistentStore): Any? = when (store.kind) {
        PersistentStore.Kind.File -> File(directory, store.name).takeIf(File::exists)?.readText()
        PersistentStore.Kind.PreferenceFile -> preferences(store.name).all["key"]
        PersistentStore.Kind.Key -> when (val file = store.preferenceFile) {
            PersistentStore.SECURE_FILE -> secrets.values[store.concreteName]
            in dataStores -> dataStores.getValue(file!!).all()[store.concreteName]
            else -> preferences(file!!).all[store.concreteName]
        }
        PersistentStore.Kind.DerivedFile, PersistentStore.Kind.KeystoreKey -> null
    }

    private fun preferences(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    class MemorySecrets : SecureStorage {
        val values = mutableMapOf<String, String>()
        var failingDelete: String? = null
        override fun loadString(key: String): String? = values[key]
        override fun saveString(key: String, value: String) { values[key] = value }
        override fun delete(key: String) {
            check(key != failingDelete) { "Could not delete." }
            values.remove(key)
        }
        override fun contains(key: String): Boolean = key in values
    }

    companion object {
        private const val KEY_ID = "key-1"

        /** A name that a registered prefix covers. */
        private val PersistentStore.concreteName: String
            get() = if (isPrefix) "$name$KEY_ID.privateKey" else name

        /** Stores whose services parse them. */
        private val VALUES: Map<String, Any> = mapOf(
            StorageKeys.settingsP2PKKeys to
                """[{"id":"$KEY_ID","publicKey":"02ab","label":"Key","createdAtEpochMillis":1,"used":false,"usedCount":0}]""",
            StorageKeys.settingsP2PKPendingDeletionIds to "[]",
            StorageKeys.settingsEnablePaymentRequests to false,
            StorageKeys.settingsReceivePaymentRequestsAutomatically to false,
            StorageKeys.settingsNostrMintBackupEnabled to false,
            StorageKeys.walletNostrMintBackupLastBackupDate to 1L,
            StorageKeys.onboardingCompleted to true,
            StorageKeys.walletRestoreIncomplete to true,
            StorageKeys.nwcEnabled to true,
            StorageKeys.nwcSelectedMint to "https://mint.example",
            StorageKeys.nwcBudgetSats to 21L,
            StorageKeys.npcEnabled to true,
            StorageKeys.npcAutomaticClaim to false,
            StorageKeys.npcLastCheck to 1L,
            StorageKeys.cashuRequests to """[{"id":"before","encoded":"creqA"}]""",
            StorageKeys.settingsUseBitcoinSymbol to false,
            StorageKeys.settingsShowFiatBalance to true,
            StorageKeys.settingsHideBalances to true,
            StorageKeys.settingsAppLockEnabled to true,
            StorageKeys.settingsSentryEnabled to true,
            StorageKeys.settingsShowP2PKButtonInDrawer to true,
            StorageKeys.settingsCheckPendingOnStartup to false,
            StorageKeys.settingsCheckSentTokens to false,
            StorageKeys.settingsCheckIncomingInvoices to false,
            StorageKeys.settingsPeriodicallyCheckIncomingInvoices to false,
            StorageKeys.settingsUseWebsockets to false,
            StorageKeys.settingsNostrRelays to "[]",
            StorageKeys.priceEnabled to true,
        )

        private inline fun <reified T> unusedGateway(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ -> error("${method.name} must not be called.") } as T
    }
}
