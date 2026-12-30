package com.cashu.me.cdk

import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.nfc.ContactlessSendCallbacks
import com.cashu.me.nostr.NPCQuote
import com.cashu.me.wallet.DepositRecoveryRequest
import com.cashu.me.wallet.PendingSendRecovery
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.cashudevkit.Amount
import org.cashudevkit.CurrencyUnit
import org.cashudevkit.MintQuote
import org.cashudevkit.MintQuoteBolt11Response
import org.cashudevkit.MintUrl
import org.cashudevkit.NotificationPayload
import org.cashudevkit.PaymentMethod
import org.cashudevkit.QuoteState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * CDK shares one repository and database between every operation, so the
 * gateway must run them one at a time, and never on the thread that asked.
 */
class CdkGatewayThreadingTest {
    /** A broken lane shows up as a deadlock, which must fail rather than hang. */
    @get:Rule val deadlock: Timeout = Timeout.seconds(60)

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun stopBackgroundWork() = background.cancel()

    @Test
    fun everyGatewayOperationWaitsItsTurnOffTheCallersThread() {
        val operations = operationsOf(WalletGateway::class.java)
        val names = operations.map { it.name }
        // One per area, so an empty or partial scan cannot pass.
        listOf("openWalletRepository", "storedAccounts", "createMintQuote", "meltTokens", "sendEcashToken").forEach {
            assertTrue("$it was not checked", it in names)
        }
        assertTrue("createOrRestoreNwcService was not checked", names.any { it.startsWith("createOrRestoreNwcService") })
        assertRunsInTheLane(operations) { it }
    }

    @Test
    fun everyNwcServiceCallSharesTheGatewayLane() {
        val operations = operationsOf(NwcServiceHandle::class.java)
        assertEquals(setOf("start", "stop", "isRunning", "close"), operations.map { it.name }.toSet())
        assertRunsInTheLane(operations) { it.openNwc() }
    }

    /** A new operation that is not a suspend function needs a threading test of its own. */
    @Test
    fun onlyTheQuoteSubscriptionIsNotASuspendingOperation() {
        val others = WalletGateway::class.java.methods
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic || it.isSuspending() }
            .map { it.name }
        assertEquals(listOf("subscribeToMintQuote"), others)
    }

    @Test
    fun operationsFromDifferentAreasNeverOverlap() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        val nwc = gateway.openNwc()
        cdk.calls.clear()
        val inside = AtomicInteger()
        val peak = AtomicInteger()
        cdk.everyCall = {
            val now = inside.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            delay(1)
            inside.decrementAndGet()
        }
        val rounds = 10
        val operations = listOf<suspend () -> Unit>(
            { gateway.hasWallets() },
            { gateway.listUnissuedMintQuotes() },
            { gateway.listMeltQuotes() },
            { gateway.receiveRecoveryCandidates() },
            { nwc.start() },
        )
        withTimeout(TIMEOUT_MS) {
            List(rounds) { operations }.flatten().map { background.async { it() } }.awaitAll()
        }

        assertEquals(1, peak.get())
        listOf("getWallets", "getUnissuedMintQuotes", "getMeltQuotes", "getIncompleteSagas", "startNwc").forEach { name ->
            assertEquals(name, rounds, cdk.names().count { it == name })
        }
    }

    /** CDK blocks on storage and the network, so it must not depend on, or use up, the CPU pool. */
    @Test
    fun theGatewayRunsWhileTheCpuPoolIsBusy() = runBlocking {
        val poolSize = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val busy = CountDownLatch(poolSize)
        val free = CountDownLatch(1)
        repeat(poolSize) {
            background.launch {
                busy.countDown()
                // Bounded, so a failure here cannot starve the tests after it.
                free.await(2 * TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }
        try {
            assertTrue(busy.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            val cdk = FakeCdk()
            cdk.addWallet(MINT)
            cdk.mintQuotes[QUOTE] = quote(QuoteState.PAID)
            cdk.subscription.updates.send(update(QUOTE))
            withTimeout(TIMEOUT_MS) {
                val gateway = cdk.openGateway()
                assertTrue(gateway.hasWallets())
                assertEquals(1, gateway.subscribeToMintQuote(QUOTE).take(1).toList().size)
            }
        } finally {
            free.countDown()
        }
    }

    @Test
    fun anOperationCancelledWhileWaitingNeverReachesTheWallet() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        val release = cdk.holdLane(gateway, background)
        val waiting = background.launch { gateway.hasWallets() }
        delay(SETTLE_MS)
        waiting.cancel()
        withTimeout(TIMEOUT_MS) { waiting.join() }
        release.complete(Unit)

        withTimeout(TIMEOUT_MS) { gateway.listUnissuedMintQuotes() }
        assertFalse("getWallets" in cdk.names())
    }

    @Test
    fun aFailedOrCancelledOperationFreesTheLane() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        val failure = IllegalStateException("Storage unavailable")
        cdk.hooks["getWallets"] = { throw failure }
        val thrown = runCatching { gateway.hasWallets() }.exceptionOrNull()
        assertEquals(failure.message, thrown?.message)
        withTimeout(TIMEOUT_MS) { gateway.listUnissuedMintQuotes() }

        val entered = CompletableDeferred<Unit>()
        cdk.hooks["getWallets"] = {
            entered.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val running = background.launch { gateway.hasWallets() }
        entered.await()
        running.cancel()
        withTimeout(TIMEOUT_MS) {
            running.join()
            gateway.listUnissuedMintQuotes()
        }
        Unit
    }

    @Test
    fun aQuoteSubscriptionLeavesTheLaneFreeWhileItWaits() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        cdk.addWallet(MINT)
        cdk.mintQuotes[QUOTE] = quote(QuoteState.UNPAID)
        val caller = Thread.currentThread()
        val waiting = CompletableDeferred<Unit>()
        cdk.hooks["recv"] = { waiting.complete(Unit) }

        val update = async { gateway.subscribeToMintQuote(QUOTE).first() }
        withTimeout(TIMEOUT_MS) {
            waiting.await()
            // The subscription is parked in recv(); payments must still go through.
            gateway.hasWallets()
        }
        assertFalse(update.isCompleted)

        cdk.subscription.updates.send(update("another-quote"))
        withTimeout(TIMEOUT_MS) { while (cdk.names().count { it == "recv" } < 2) delay(5) }
        assertFalse(update.isCompleted)
        cdk.subscription.updates.send(update(QUOTE))
        withTimeout(TIMEOUT_MS) { update.await() }

        // It only says that a check is worth it; the caller decides when to make one.
        assertFalse("checkMintQuote" in cdk.names())
        assertEquals("closeSubscription", cdk.names().last())
        assertFalse(caller in cdk.calls.map { it.thread })
    }

    /** Closing the receive screen cancels the coroutine that has to close the native subscription. */
    @Test
    fun aCancelledQuoteSubscriptionIsClosed() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        cdk.addWallet(MINT)
        cdk.mintQuotes[QUOTE] = quote(QuoteState.UNPAID)
        val waiting = CompletableDeferred<Unit>()
        cdk.hooks["recv"] = { waiting.complete(Unit) }

        val screen = background.launch { gateway.subscribeToMintQuote(QUOTE).collect() }
        withTimeout(TIMEOUT_MS) {
            waiting.await()
            screen.cancelAndJoin()
        }

        assertEquals(1, cdk.names().count { it == "closeSubscription" })
    }

    @Test
    fun aQuoteSubscriptionCancelledWhileItOpensIsClosed() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        cdk.addWallet(MINT)
        cdk.mintQuotes[QUOTE] = quote(QuoteState.UNPAID)
        val opening = CompletableDeferred<Unit>()
        val opened = CompletableDeferred<Unit>()
        cdk.hooks["subscribe"] = {
            opening.complete(Unit)
            // CDK finishes opening it whether or not anyone is still waiting.
            withContext(NonCancellable) { opened.await() }
        }

        val screen = background.launch { gateway.subscribeToMintQuote(QUOTE).collect() }
        withTimeout(TIMEOUT_MS) {
            opening.await()
            screen.cancel()
            opened.complete(Unit)
            screen.join()
        }

        assertEquals(1, cdk.names().count { it == "closeSubscription" })
        assertFalse("recv" in cdk.names())
    }

    @Test
    fun removingAMintDropsEveryUnitInOneTurn() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        cdk.addWallet("$MINT/")
        cdk.addWallet(OTHER_MINT)
        cdk.addWallet("$MINT/", CurrencyUnit.Usd)
        val removing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        cdk.hooks["removeWallet sat"] = {
            removing.complete(Unit)
            release.await()
        }

        val removed = background.async { gateway.removeWallets(MINT) }
        removing.await()
        val next = background.async { gateway.listMeltQuotes() }
        delay(SETTLE_MS)
        release.complete(Unit)

        withTimeout(TIMEOUT_MS) {
            assertTrue(removed.await())
            next.await()
        }
        assertEquals(listOf("getWallets", "removeWallet sat", "removeWallet usd", "getMeltQuotes"), cdk.names())
        assertEquals(listOf(OTHER_MINT), cdk.wallets.map { it.url.url })
        assertFalse(gateway.removeWallets(MINT))
    }

    @Test
    fun aRemovalThatFailsPartWayKeepsTheRemainingUnitsRegistered() = runBlocking {
        val cdk = FakeCdk()
        val gateway = cdk.openGateway()
        cdk.addWallet(MINT)
        cdk.addWallet(MINT, CurrencyUnit.Usd)
        cdk.hooks["removeWallet usd"] = { error("Storage unavailable") }

        assertNotNull(runCatching { gateway.removeWallets(MINT) }.exceptionOrNull())
        assertEquals(listOf<CurrencyUnit>(CurrencyUnit.Usd), cdk.wallets.map { it.currency })

        cdk.hooks.remove("removeWallet usd")
        assertTrue(gateway.removeWallets(MINT))
        assertTrue(cdk.wallets.isEmpty())
    }

    private class Operation(val name: String, val invoke: suspend (Any) -> Any?)

    private class Probe(
        val name: String,
        val cdk: FakeCdk,
        val gateway: CdkWalletGatewayImpl,
        val release: CompletableDeferred<Unit>,
        val caller: BusyCaller,
        val job: Job,
    )

    /**
     * Calls each operation while another one is in the lane, from a thread that
     * then stays busy. None may touch CDK or finish before the lane is free;
     * after that, each must finish and hand the lane on without the caller.
     */
    private fun assertRunsInTheLane(
        operations: List<Operation>,
        receiver: suspend (CdkWalletGatewayImpl) -> Any,
    ) = runBlocking {
        val callerThread = Thread.currentThread()
        val probes = operations.map { operation ->
            val cdk = FakeCdk()
            val gateway = cdk.openGateway()
            val target = receiver(gateway)
            val release = cdk.holdLane(gateway, background)
            val caller = BusyCaller()
            val job = background.launch(caller, CoroutineStart.UNDISPATCHED) {
                // Most operations then fail for want of a real wallet, which
                // is as good as succeeding: only where and when they run matters.
                runCatching { operation.invoke(target) }
            }
            Probe(operation.name, cdk, gateway, release, caller, job)
        }
        delay(SETTLE_MS)
        assertEquals(
            "Ran while another operation was in the lane",
            emptyList<String>(),
            probes.filter { it.job.isCompleted || it.caller.isWanted || it.cdk.calls.isNotEmpty() }.map { it.name },
        )

        probes.forEach { it.release.complete(Unit) }
        val finished = probes.map { probe ->
            async {
                withTimeoutOrNull(TIMEOUT_MS) {
                    while (!probe.caller.isWanted) delay(1)
                    probe.gateway.listMeltQuotes()
                }
            }
        }.awaitAll()
        assertEquals(
            "Needed the caller's thread to finish",
            emptyList<String>(),
            probes.filterIndexed { index, _ -> finished[index] == null }.map { it.name },
        )

        probes.forEach { it.caller.run() }
        withTimeout(TIMEOUT_MS) { probes.map { it.job }.joinAll() }
        assertEquals(
            "Called CDK on the caller's thread",
            emptyList<String>(),
            probes.filter { probe -> probe.cdk.calls.any { it.thread === callerThread } }.map { it.name },
        )
    }

    /** Queues whatever is dispatched to it until the test runs the queue. */
    private class BusyCaller : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()
        val isWanted: Boolean get() = queue.isNotEmpty()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue += block
        }

        fun run() {
            while (true) (queue.poll() ?: return).run()
        }
    }

    private fun Method.isSuspending() = parameterTypes.lastOrNull() == Continuation::class.java

    private fun operationsOf(type: Class<*>): List<Operation> = type.methods
        .filter { it.isSuspending() && !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
        .map { method ->
            Operation(method.name) { target ->
                val arguments = method.parameterTypes.dropLast(1).map(::sample)
                suspendCoroutineUninterceptedOrReturn { continuation ->
                    try {
                        method.invoke(target, *arguments.toTypedArray(), continuation)
                    } catch (thrown: InvocationTargetException) {
                        throw thrown.targetException
                    }
                }
            }
        }

    private fun sample(type: Class<*>): Any? = when (type) {
        String::class.java -> MINT
        Long::class.javaPrimitiveType, Long::class.javaObjectType -> 1L
        ULong::class.java -> 1uL
        List::class.java -> emptyList<Any>()
        Map::class.java -> emptyMap<Any, Any>()
        ByteArray::class.java -> ByteArray(64)
        PaymentMethodKind::class.java -> PaymentMethodKind.Bolt11
        WalletAccountReference::class.java -> WalletAccountReference(MINT, "sat")
        ReceiveRecoveryCandidate::class.java -> ReceiveRecoveryCandidate(MINT, "sat")
        DepositRecoveryRequest::class.java -> DepositRecoveryRequest(MINT, QUOTE, PaymentMethodKind.Bolt11)
        PendingSendRecovery::class.java -> PendingSendRecovery(MINT, "sat")
        NPCQuote::class.java -> NPCQuote(QUOTE, 1, MINT, "PAID", false, null, null)
        ContactlessSendCallbacks::class.java -> ContactlessSendCallbacks(approve = {}, deliver = {})
        com.cashu.me.rails.FeeTier::class.java -> com.cashu.me.rails.FeeTier.entries.first()
        com.cashu.me.model.MeltPreparationFees::class.java -> com.cashu.me.model.MeltPreparationFees(input = 0, swap = 0)
        else -> error("Add a sample ${type.name} so its operations are checked.")
    }

    private suspend fun CdkWalletGateway.openNwc(): NwcServiceHandle = (this as NwcServiceGateway)
        .createOrRestoreNwcService(MINT, emptyList(), ByteArray(64), null, null)

    private fun quote(state: QuoteState) = MintQuote(
        id = QUOTE, amount = Amount(10uL), unit = CurrencyUnit.Sat, request = "lnbc1", state = state, expiry = 0uL,
        mintUrl = MintUrl(MINT), amountIssued = Amount(0uL), amountPaid = Amount(0uL), updatedAt = 0uL,
        estimatedBlocks = null, paymentMethod = PaymentMethod.Bolt11, secretKey = null, usedByOperation = null,
        version = 0u,
    )

    private fun update(quoteId: String) = NotificationPayload.MintQuoteUpdate(
        MintQuoteBolt11Response(
            quote = quoteId, request = "lnbc1", method = PaymentMethod.Bolt11, state = QuoteState.PAID, expiry = null,
            amount = Amount(10uL), unit = CurrencyUnit.Sat, amountPaid = Amount(10uL), amountIssued = Amount(0uL),
            updatedAt = 0uL, pubkey = null,
        ),
    )

    private companion object {
        const val MINT = "https://mint.example"
        const val OTHER_MINT = "https://other.example"
        const val QUOTE = "quote"

        /** Long enough for work that does not wait its turn to give itself away. */
        const val SETTLE_MS = 200L
        const val TIMEOUT_MS = 10_000L
    }
}
