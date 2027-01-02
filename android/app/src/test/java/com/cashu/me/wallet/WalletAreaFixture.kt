package com.cashu.me.wallet

import android.content.Context
import com.cashu.me.model.MintInfo
import com.cashu.me.model.MintTransferRecord
import com.cashu.me.nostr.NPCService
import com.cashu.me.nostr.NostrMintBackupService
import com.cashu.me.nostr.NostrService
import com.cashu.me.nostr.NwcManager
import com.cashu.me.quotes.OnchainPaymentObservation
import com.cashu.me.requests.CashuRequestStore
import com.cashu.me.settings.P2PKKeyStore
import com.cashu.me.settings.SettingsManager
import com.cashu.me.settings.SettingsStore
import com.cashu.me.storage.BusyDisk
import com.cashu.me.storage.DataStorePreferenceStore
import com.cashu.me.storage.WalletDatabasePathManager
import com.cashu.me.storage.WalletStore
import com.cashu.me.test.fixtures.FakeWalletGateway
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * What an area of the wallet is made from, for a test that builds that area
 * without a [WalletManager]: real stores in memory, the fake gateway, and a
 * wallet that is open and holds [StartingBalance] at [MintUrl]. Everything
 * runs on the test's own thread.
 */
internal class WalletAreaFixture private constructor(root: File, val scope: CoroutineScope) {
    private val context = TestContext(root)
    /** The wallet store the next launch finds if the app is killed now. */
    val walletStoreAfterKill get() = WalletStore(context.killed())
    fun breakWalletDisk() = context.breakDisk("wallet_store")
    fun repairWalletDisk() = context.repairDisk("wallet_store")
    fun busyWalletDisk() = BusyDisk(DataStorePreferenceStore(context, "wallet_store"))
    val secureStorage = MemorySecureStorage()
    val gateway = FakeWalletGateway(initialBalances = mapOf(MintUrl to StartingBalance))
    val walletStore = WalletStore(context)
    val cashuRequestStore = CashuRequestStore(walletStore)
    private val settingsStore = SettingsStore(context)
    val settingsManager = SettingsManager(settingsStore)
    val p2pkKeyStore = P2PKKeyStore(settingsStore, secureStorage)
    val nostrService = NostrService(secureStorage, settingsStore)
    val npcService = NPCService(
        prefs = context.getSharedPreferences("npc_store", Context.MODE_PRIVATE),
        settingsState = settingsManager.state,
        scope = scope,
        deriveKeys = { error("The JVM has no CDK to derive a key with.") },
    )
    val nwcManager = NwcManager(settingsStore, secureStorage, gateway, { null }, { emptyList() })
    val mintBackup = NostrMintBackupService(settingsManager, settingsStore, gateway)
    val databasePathManager = WalletDatabasePathManager(context)

    val operations = WalletOperations(scope, walletStore::awaitSaved)
    val lane = WalletStateLane(walletStore)
    /** Stands in for the block explorer. */
    var onchainSighting: OnchainPaymentObservation? = null
    val ledger = LedgerProjection(
        lane = lane,
        walletStore = walletStore,
        cashuRequestStore = cashuRequestStore,
        gateway = gateway,
        transactionLoader = WalletTransactionLoader(walletStore, gateway) { _, _, _, _ -> onchainSighting },
    )
    var mintBackups = 0
    val mints = MintRegistry(lane, ledger, operations, walletStore, gateway, backUpMints = { mintBackups++ })
    val receivedPayments = ReceivedPayments()
    val published = mutableListOf<ReceivedPaymentEvent>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { receivedPayments.events.collect { published += it } }
    }

    val state: WalletState get() = lane.current

    /** Puts [url] in the list as the wallet holds it, without asking the mint. */
    suspend fun hold(url: String, balance: Long) {
        gateway.ensureWallet(url)
        gateway.setBalance(url, balance)
        lane.change {
            walletStore.saveMints(walletStore.loadMints() + MintInfo(url = url, name = "Held mint", balance = balance))
            ledger.loadCachedState(needsOnboarding = false)
        }
    }

    /** For work that nobody hands back, such as a poll. */
    suspend fun eventually(condition: () -> Boolean) = withTimeout(TimeoutMs) { while (!condition()) delay(1) }

    fun saveTransfer(id: String, mintQuoteId: String, meltQuoteId: String? = null, createdAtEpochMillis: Long = System.currentTimeMillis()) =
        walletStore.saveMintTransfers(
            walletStore.loadMintTransfers() + MintTransferRecord(
                id = id,
                sourceMintUrl = MintUrl,
                destinationMintUrl = OtherMintUrl,
                mintQuoteId = mintQuoteId,
                meltQuoteId = meltQuoteId,
                amount = 21,
                createdAtEpochMillis = createdAtEpochMillis,
            ),
        )

    private suspend fun close() {
        scope.cancel()
        walletStore.awaitSaved()
        settingsStore.awaitSaved()
    }

    companion object {
        const val MintUrl = FakeWalletGateway.TestMintUrl
        const val OtherMintUrl = "https://second.test"
        const val StartingBalance = 500L
        private const val TimeoutMs = 30_000L

        fun withArea(test: suspend WalletAreaFixture.() -> Unit) = runBlocking {
            val root = Files.createTempDirectory("wallet-area-test").toFile()
            val scope = CoroutineScope(SupervisorJob() + checkNotNull(coroutineContext[ContinuationInterceptor]))
            val fixture = WalletAreaFixture(root, scope)
            try {
                fixture.gateway.openWalletRepository(FakeWalletGateway.FixedMnemonic, "")
                fixture.hold(MintUrl, StartingBalance)
                fixture.lane.update { copy(isRuntimeReady = true) }
                android.util.Log.ERRORS.clear()
                withTimeout(TimeoutMs) { fixture.test() }
            } finally {
                fixture.close()
                root.deleteRecursively()
            }
        }
    }
}
