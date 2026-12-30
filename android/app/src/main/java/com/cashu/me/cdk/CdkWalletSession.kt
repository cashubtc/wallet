package com.cashu.me.cdk

import com.cashu.me.rails.onchain.OnchainNetwork
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.cashudevkit.CurrencyUnit as CdkCurrencyUnit
import org.cashudevkit.MintUrl as CdkMintUrl
import org.cashudevkit.Wallet as CdkWallet
import org.cashudevkit.WalletRepository as CdkWalletRepository
import org.cashudevkit.WalletSqliteDatabase as CdkWalletSqliteDatabase

/**
 * The one lane every CDK operation of a gateway runs in. CDK shares a single
 * repository and database between them, so the gateway's delegates share a
 * single session and never lock anything themselves.
 *
 * The lane is not reentrant: calling [cdkCall] from inside [cdkCall] deadlocks.
 * Work that several operations need is a function on [CdkWalletLane] instead.
 */
internal class CdkWalletSession(
    openDatabase: (String) -> CdkWalletSqliteDatabase,
    openRepository: (String, CdkWalletSqliteDatabase) -> CdkWalletRepository,
) {
    private val operationMutex = Mutex()
    private val lane = CdkWalletLane(openDatabase, openRepository)

    /**
     * Each mint's network as read from its own deposit address
     * (docs/product/onchain-wallet.md §1 "Network"), for the mint calls that
     * name a network. Wired by AppContainer; null before detection.
     */
    @Volatile
    var detectedMintNetwork: (mintUrl: String) -> OnchainNetwork? = { null }

    suspend fun <T> cdkCall(block: suspend CdkWalletLane.() -> T): T =
        withContext(Dispatchers.IO) {
            operationMutex.withLock { lane.block() }
        }
}

/** The open wallet and what outlives a single operation. Only [CdkWalletSession.cdkCall] hands it out. */
internal class CdkWalletLane(
    private val openDatabase: (String) -> CdkWalletSqliteDatabase,
    private val openRepository: (String, CdkWalletSqliteDatabase) -> CdkWalletRepository,
) {
    var database: CdkWalletSqliteDatabase? = null
        private set
    private var repository: CdkWalletRepository? = null

    // Admit owners before wallet services start, or after preparation has returned a failure.
    var abandonedOwners: Set<String> = emptySet()

    // Confirmations that outlived their cap. They hold the native wallet and
    // store, so the repository must not close under them.
    val settlementScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val residualSettlements = ConcurrentHashMap.newKeySet<Deferred<*>>()

    suspend fun openWallet(mnemonic: String, databasePath: String) {
        closeWallet()
        val db = openDatabase(databasePath)
        abandonedOwners = runCatching { abandonedReservationOwners(db) }.getOrDefault(emptySet())
        database = db
        repository = openRepository(mnemonic, db)
    }

    suspend fun closeWallet() {
        residualSettlements.toList().joinAll()
        runCatching { repository?.close() }
        runCatching { database?.close() }
        repository = null
        database = null
        abandonedOwners = emptySet()
    }

    fun requireRepository(): CdkWalletRepository =
        repository ?: throw CdkGatewayUnavailable("Wallet repository is not initialized.")

    suspend fun ensureWalletUnlocked(
        mintUrl: String,
        unit: CdkCurrencyUnit = CdkCurrencyUnit.Sat,
    ) {
        requireRepository().createWallet(CdkMintUrl(mintUrl), unit, null)
    }

    suspend fun walletFor(
        mintUrl: String,
        unit: CdkCurrencyUnit = CdkCurrencyUnit.Sat,
    ): CdkWallet = requireRepository().getWallet(CdkMintUrl(mintUrl), unit)

    suspend fun firstWallet(): CdkWallet =
        requireRepository().getWallets().firstOrNull()
            ?: throw CdkGatewayUnavailable("No mint wallet is available.")
}
