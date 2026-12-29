package com.cashu.me.Core.CDK

import com.cashu.me.Core.toDomainUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.cashudevkit.ActiveSubscription
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.FinalizedMelt
import org.cashudevkit.MeltConfirmOptions
import org.cashudevkit.MeltConfirmOutcome
import org.cashudevkit.MeltQuote
import org.cashudevkit.MintQuote
import org.cashudevkit.MintUrl
import org.cashudevkit.NoHandle
import org.cashudevkit.NotificationPayload
import org.cashudevkit.NwcService
import org.cashudevkit.PaymentMethod
import org.cashudevkit.PendingMelt
import org.cashudevkit.PreparedMelt
import org.cashudevkit.Proof
import org.cashudevkit.ProofInfo
import org.cashudevkit.ProofState
import org.cashudevkit.RecoveryReport
import org.cashudevkit.SpendingConditions
import org.cashudevkit.Transaction
import org.cashudevkit.TransactionDirection
import org.cashudevkit.Wallet
import org.cashudevkit.WalletRepository
import org.cashudevkit.WalletSqliteDatabase

/**
 * An in-memory CDK behind the production [CdkWalletGatewayImpl]. Every call the
 * fakes answer is recorded with the thread it ran on; calls they do not
 * override fail, because no CDK library is loaded in a unit test.
 */
internal class FakeCdk {
    data class Call(val name: String, val thread: Thread)

    val calls = CopyOnWriteArrayList<Call>()

    /** Runs inside the named call before it answers: suspend to stay in it, throw to fail it. */
    val hooks = ConcurrentHashMap<String, suspend () -> Unit>()

    /** As [hooks], for every suspending call. */
    @Volatile var everyCall: suspend () -> Unit = {}

    val mintQuotes = ConcurrentHashMap<String, MintQuote>()
    val meltQuotes = ConcurrentHashMap<String, MeltQuote>()
    val sagas = ConcurrentHashMap<String, String>()
    val proofs = CopyOnWriteArrayList<ProofInfo>()
    val wallets = CopyOnWriteArrayList<FakeWallet>()

    val database = allocate<FakeDatabase>().also { it.cdk = this }
    val repository = allocate<FakeRepository>().also { it.cdk = this }
    val nwcService = allocate<FakeNwcService>().also { it.cdk = this }
    val subscription = allocate<FakeSubscription>().also {
        it.cdk = this
        it.updates = Channel(Channel.UNLIMITED)
    }
    val preparedMelt = allocate<FakePreparedMelt>().also { it.cdk = this }
    val pendingMelt = allocate<FakePendingMelt>()

    /** What confirming [preparedMelt] produces. */
    lateinit var confirmOutcome: MeltConfirmOutcome
    lateinit var confirmResult: FinalizedMelt

    fun names(): List<String> = calls.map { it.name }

    fun addWallet(mintUrl: String, unit: CurrencyUnit = CurrencyUnit.Sat) = allocate<FakeWallet>().also {
        it.cdk = this
        it.url = MintUrl(mintUrl)
        it.currency = unit
        wallets += it
    }

    suspend fun openGateway(): CdkWalletGatewayImpl = CdkWalletGatewayImpl(
        openRepository = { _, _ -> repository },
        openNwcService = { _, _, _, _, _ -> nwcService },
        openDatabase = { database },
    ).also {
        it.openWalletRepository("seed", "wallet.sqlite")
        calls.clear()
    }

    /**
     * Parks a real operation inside its database read, so it holds the
     * gateway's lane until the returned handle completes.
     */
    suspend fun holdLane(gateway: CdkWalletGateway, scope: CoroutineScope): CompletableDeferred<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        hooks["getMeltQuotes"] = {
            entered.complete(Unit)
            release.await()
        }
        scope.launch { gateway.listMeltQuotes() }
        withTimeout(10_000) { entered.await() }
        calls.clear()
        return release
    }

    suspend fun <T> call(name: String, answer: () -> T): T {
        calls += Call(name, Thread.currentThread())
        everyCall()
        hooks[name]?.invoke()
        return answer()
    }

    fun <T> callNow(name: String, answer: () -> T): T {
        calls += Call(name, Thread.currentThread())
        return answer()
    }
}

/**
 * Even CDK's `NoHandle` constructors load the native library, so instances are
 * made without running any constructor. Their state is assigned afterwards.
 */
private inline fun <reified T : Any> allocate(): T {
    val unsafe = Class.forName("sun.misc.Unsafe")
    val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    return unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, T::class.java) as T
}

internal class FakeDatabase private constructor() : WalletSqliteDatabase(NoHandle) {
    lateinit var cdk: FakeCdk

    override suspend fun getMintQuotes() = cdk.call("getMintQuotes") { cdk.mintQuotes.values.toList() }
    override suspend fun getUnissuedMintQuotes() =
        cdk.call("getUnissuedMintQuotes") { cdk.mintQuotes.values.toList() }
    override suspend fun getMintQuote(quoteId: String) = cdk.call("getMintQuote") { cdk.mintQuotes[quoteId] }
    override suspend fun getMeltQuotes() = cdk.call("getMeltQuotes") { cdk.meltQuotes.values.toList() }
    override suspend fun getMeltQuote(quoteId: String) = cdk.call("getMeltQuote") { cdk.meltQuotes[quoteId] }
    override suspend fun getSaga(id: String) = cdk.call("getSaga") { cdk.sagas[id] }
    override suspend fun getIncompleteSagas() = cdk.call("getIncompleteSagas") { cdk.sagas.values.toList() }

    override suspend fun getProofs(
        mintUrl: MintUrl?,
        unit: CurrencyUnit?,
        state: List<ProofState>?,
        spendingConditions: List<SpendingConditions>?,
    ) = cdk.call("getProofs") { cdk.proofs.filter { state == null || it.state in state } }

    override suspend fun getReservedProofs(operationId: String) =
        cdk.call("getReservedProofs") { cdk.proofs.filter { it.usedByOperation == operationId } }

    override suspend fun releaseProofs(operationId: String) = cdk.call("releaseProofs $operationId") {
        val held = cdk.proofs.filter { it.usedByOperation == operationId }
        cdk.proofs.removeAll(held)
        cdk.proofs += held.map { it.copy(state = ProofState.UNSPENT, usedByOperation = null) }
    }

    override suspend fun listTransactions(
        mintUrl: MintUrl?,
        direction: TransactionDirection?,
        unit: CurrencyUnit?,
    ) = cdk.call("listTransactions") { emptyList<Transaction>() }

    override fun close() = cdk.callNow("closeDatabase") {}
}

internal class FakeRepository private constructor() : WalletRepository(NoHandle) {
    lateinit var cdk: FakeCdk

    private fun find(mintUrl: MintUrl, unit: CurrencyUnit) =
        cdk.wallets.firstOrNull { it.url == mintUrl && it.currency == unit }

    override suspend fun getWallets(): List<Wallet> = cdk.call("getWallets") { cdk.wallets.toList() }

    override suspend fun getWallet(mintUrl: MintUrl, unit: CurrencyUnit): Wallet =
        cdk.call("getWallet") { checkNotNull(find(mintUrl, unit)) { "Unknown wallet" } }

    override suspend fun createWallet(mintUrl: MintUrl, unit: CurrencyUnit?, targetProofCount: UInt?) =
        cdk.call("createWallet") {
            val resolved = unit ?: CurrencyUnit.Sat
            if (find(mintUrl, resolved) == null) cdk.addWallet(mintUrl.url, resolved)
            Unit
        }

    override suspend fun removeWallet(mintUrl: MintUrl, currencyUnit: CurrencyUnit) =
        cdk.call("removeWallet ${currencyUnit.toDomainUnit()}") {
            cdk.wallets.remove(checkNotNull(find(mintUrl, currencyUnit)))
            Unit
        }

    override fun close() = cdk.callNow("closeRepository") {}
}

internal class FakeWallet private constructor() : Wallet(NoHandle) {
    lateinit var cdk: FakeCdk
    lateinit var url: MintUrl
    lateinit var currency: CurrencyUnit

    override fun mintUrl() = url
    override fun unit() = currency

    override suspend fun recoverIncompleteSagas() =
        cdk.call("recoverIncompleteSagas") { RecoveryReport(0uL, 0uL, 0uL, 0uL) }

    override suspend fun checkMintQuote(quoteId: String) =
        cdk.call("checkMintQuote") { cdk.mintQuotes.getValue(quoteId) }

    override suspend fun checkMeltQuoteStatus(quoteId: String) =
        cdk.call("checkMeltQuoteStatus") { cdk.meltQuotes.getValue(quoteId) }

    override suspend fun listTransactions(direction: TransactionDirection?) =
        cdk.call("listWalletTransactions") { emptyList<Transaction>() }

    override suspend fun subscribeMintQuoteState(
        quoteIds: List<String>,
        paymentMethod: PaymentMethod,
    ): ActiveSubscription = cdk.call("subscribe") { cdk.subscription }

    override suspend fun getProofsByStates(states: List<ProofState>) =
        cdk.call("getProofsByStates") { emptyList<Proof>() }

    override suspend fun prepareMelt(quoteId: String): PreparedMelt =
        cdk.call("prepareMelt") { cdk.preparedMelt }

    override suspend fun prepareMeltProofs(quoteId: String, proofs: List<Proof>): PreparedMelt =
        cdk.call("prepareMeltProofs") { cdk.preparedMelt }
}

internal class FakePreparedMelt private constructor() : PreparedMelt(NoHandle) {
    lateinit var cdk: FakeCdk

    override fun operationId() = OPERATION
    override fun swapFee() = Amount(SWAP_FEE.toULong())
    override fun totalFee() = Amount(PREPARATION_FEE.toULong())
    override fun inputFeeWithoutSwap() = Amount(INPUT_FEE.toULong())

    override suspend fun confirmPreferAsync() = cdk.call("confirmPreferAsync") { cdk.confirmOutcome }
    override suspend fun confirmWithOptions(options: MeltConfirmOptions) =
        cdk.call("confirmWithOptions") { cdk.confirmResult }
    override suspend fun cancel() = cdk.call("cancelMelt") {}

    companion object {
        const val OPERATION = "7d0c8a52-4f5c-4a53-9d5e-1f3f1c1d2b10"
        const val SWAP_FEE = 1L
        const val PREPARATION_FEE = 3L
        const val INPUT_FEE = 2L
    }
}

internal class FakePendingMelt private constructor() : PendingMelt(NoHandle)

internal class FakeSubscription private constructor() : ActiveSubscription(NoHandle) {
    lateinit var cdk: FakeCdk
    lateinit var updates: Channel<NotificationPayload>

    override suspend fun recv(): NotificationPayload {
        cdk.call("recv") {}
        return updates.receive()
    }

    override fun close() = cdk.callNow("closeSubscription") {}
}

internal class FakeNwcService private constructor() : NwcService(NoHandle) {
    lateinit var cdk: FakeCdk

    override fun connectionUri() = "nostr+walletconnect://test"
    override suspend fun start() = cdk.call("startNwc") {}
    override suspend fun stop() = cdk.call("stopNwc") {}
    override fun isRunning() = cdk.callNow("isNwcRunning") { true }
    override fun close() = cdk.callNow("closeNwc") {}
}
