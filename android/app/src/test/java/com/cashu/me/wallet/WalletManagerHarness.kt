package com.cashu.me.wallet

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsStore
import com.cashu.me.storage.InMemorySharedPreferences
import com.cashu.me.storage.SecureStorage
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import com.cashu.me.test.fixtures.FakeWalletGateway
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

/**
 * The production [WalletManager] on the JVM: real stores in a temporary
 * directory, the fake gateway in place of CDK, and one thread as Main.
 *
 * [screen] stands for the scope of a screen that called the wallet; cancel its
 * jobs to close that screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WalletManagerHarness private constructor(private val root: File) {
    private val mainExecutor = Executors.newSingleThreadExecutor()
    private val context = TestContext(root)
    private val secureStorage = MemorySecureStorage()

    init {
        Dispatchers.setMain(mainExecutor.asCoroutineDispatcher())
    }

    val screen = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val gateway = FakeWalletGateway(
        initialBalances = mapOf(MintUrl to StartingBalance),
        supportsAmountlessBolt11Melt = true,
    )
    val walletStore = WalletStore(context)
    val cashuRequestStore = CashuRequestStore(walletStore)
    private val settingsStore = SettingsStore(context)
    val settingsManager = SettingsManager(settingsStore)
    private val p2pkKeyStore = P2PKKeyStore(settingsStore, secureStorage)
    private val npcScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val nwcManager = NwcManager(
        settingsStore = settingsStore,
        secureStorage = secureStorage,
        gateway = gateway,
        seedProvider = { ByteArray(64) { 1 } },
        relayProvider = { listOf("wss://relay.test") },
    )
    private val npcService = NPCService(
        prefs = context.getSharedPreferences("npc_store", Context.MODE_PRIVATE),
        settingsState = settingsManager.state,
        scope = npcScope,
        deriveKeys = { error("The JVM has no CDK to derive a key with.") },
    )
    val manager = walletManager()

    /** Another start of the app on the same stores. It has a manager that knows nothing yet. */
    fun relaunched(runStartupMaintenance: Boolean): WalletManager = walletManager(runStartupMaintenance)

    private fun walletManager(runStartupMaintenance: Boolean = false) = WalletManager(
        secureStorage = secureStorage,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        settingsManager = settingsManager,
        p2pkKeyStore = p2pkKeyStore,
        nostrService = NostrService(secureStorage, settingsStore),
        npcService = npcService,
        nwcManager = nwcManager,
        nostrMintBackupService = NostrMintBackupService(settingsManager, settingsStore, gateway),
        databasePathManager = WalletDatabasePathManager(context),
        gateway = gateway,
        runStartupMaintenance = runStartupMaintenance,
        startNwc = false,
        pollQuotesInForeground = false,
        externalServicesEnabled = false,
    )

    val balance: Long get() = manager.state.value.balance

    /** Adds a mint and waits for the restore that follows in the background, whose reload could overlap the test. */
    suspend fun addMint(url: String) {
        android.util.Log.INFOS.clear()
        manager.addMint(url)
        eventually { android.util.Log.INFOS.any { it.startsWith("Background restore completed") } }
    }

    suspend fun awaitState(condition: WalletState.() -> Boolean): WalletState =
        withTimeout(TimeoutMs) { manager.state.first { it.condition() } }

    /** Lets everything already queued on the main thread run, and what that queues in turn or after a save. */
    suspend fun settle() = repeat(20) {
        walletStore.awaitSaved()
        screen.launch { }.join()
    }

    /** For what the wallet state does not show, such as an operation having ended. */
    suspend fun eventually(condition: suspend () -> Boolean) =
        withTimeout(TimeoutMs) { while (!condition()) delay(5) }

    /**
     * Starts [operation] from a screen, closes that screen while the gateway
     * is held inside the operation, then lets the gateway finish. [hold] installs
     * the gateway hook the operation passes through. Returns how often it passed.
     */
    suspend fun leaveDuring(
        hold: FakeWalletGateway.(suspend () -> Unit) -> Unit,
        operation: suspend WalletManager.() -> Unit,
    ): AtomicInteger {
        val held = HeldCall()
        gateway.hold(held::invoke)
        val caller = screen.launch { manager.operation() }
        held.awaitEntered()
        withTimeout(TimeoutMs) { caller.cancelAndJoin() }
        held.release()
        return held.calls
    }

    /** Every error logged since the wallet was set up. */
    val loggedErrors: List<String> get() = android.util.Log.ERRORS

    private suspend fun close() {
        screen.cancel()
        npcScope.cancel()
        walletStore.awaitSaved()
        settingsStore.awaitSaved()
        Dispatchers.resetMain()
        mainExecutor.shutdown()
        root.deleteRecursively()
    }

    companion object {
        const val MintUrl = FakeWalletGateway.TestMintUrl
        const val StartingBalance = 500L
        const val TimeoutMs = 10_000L
        /** For a whole test, so an operation that never ends fails it instead of hanging the run. */
        private const val TestTimeoutMs = 60_000L

        /** Runs [test] against a wallet that holds [StartingBalance] at [MintUrl]. */
        fun withWallet(test: suspend WalletManagerHarness.() -> Unit) = runBlocking {
            val harness = WalletManagerHarness(Files.createTempDirectory("wallet-manager-test").toFile())
            try {
                harness.manager.createNewWalletFromMnemonic(FakeWalletGateway.FixedMnemonic)
                harness.addMint(MintUrl)
                harness.manager.refreshBalance()
                android.util.Log.ERRORS.clear()
                withTimeout(TestTimeoutMs) { harness.test() }
                // Waits for the operations the test left running, so none of them reaches the next one.
                withTimeout(TimeoutMs) { harness.manager.deleteWallet() }
            } finally {
                harness.close()
            }
        }
    }
}

/** A gateway hook that holds every call until [release]. */
internal class HeldCall {
    val calls = AtomicInteger()
    private val entered = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    suspend fun invoke() {
        calls.incrementAndGet()
        entered.complete(Unit)
        released.await()
    }

    suspend fun awaitEntered() = withTimeout(WalletManagerHarness.TimeoutMs) { entered.await() }
    fun release() { released.complete(Unit) }
}

internal class MemorySecureStorage : SecureStorage {
    private val values = ConcurrentHashMap<String, String>()
    override fun loadString(key: String): String? = values[key]
    override fun saveString(key: String, value: String) { values[key] = value }
    override fun delete(key: String) { values.remove(key) }
    override fun contains(key: String) = values.containsKey(key)
}

internal class TestContext(private val root: File) : ContextWrapper(null) {
    private val preferences = ConcurrentHashMap<String, SharedPreferences>()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = root
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        preferences.getOrPut(name) { InMemorySharedPreferences() }

    // DataStore writes to this file and then renames it.
    private fun scratch(store: String) = File(root, "datastore/$store.preferences_pb.tmp")

    /** Nothing can be saved in [store] until [repairDisk]. */
    fun breakDisk(store: String) = check(File(scratch(store), "in the way").mkdirs())
    fun repairDisk(store: String) = check(scratch(store).deleteRecursively())

    /** What the next launch finds if the app is killed now. */
    fun killed(): TestContext {
        val nextRoot = File(root, "killed-${System.nanoTime()}")
        val files = File(nextRoot, "datastore").apply { mkdirs() }
        // DataStore replaces a file as a whole, so what is read here is one of its versions.
        File(root, "datastore").listFiles { file -> file.extension == "preferences_pb" }.orEmpty()
            .forEach { File(files, it.name).writeBytes(it.readBytes()) }
        return TestContext(nextRoot)
    }
}
