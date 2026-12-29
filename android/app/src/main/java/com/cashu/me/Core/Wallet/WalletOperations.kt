package com.cashu.me.Core

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Runs everything that changes the wallet, on the wallet's own [scope] and through its gate. */
internal class WalletOperations(val scope: CoroutineScope) {
    /**
     * Held while the wallet is opened, restored, deleted or replaced. An
     * operation must never wait for it: see [walletOperation].
     */
    val initializationMutex = Mutex()
    val gate = WalletOperationGate()

    // Money going out of the wallet at a screen's request. The operation
    // outlives the screen, so the screen's own in-progress flag cannot stop a
    // second payment once it has been reopened.
    private val outgoingPaymentInFlight = AtomicBoolean(false)

    /**
     * Runs a state-changing operation on the wallet's own scope, where nothing
     * a screen does can interrupt it.
     *
     * The caller only awaits it. When the caller is cancelled, because its
     * screen closed or the Activity was recreated, it stops waiting and the
     * operation still runs to its end, once, with whatever refreshes the
     * wallet state after it. A failure is logged here and thrown to the caller
     * if one is left; it stays in the [Deferred], so it neither reaches the
     * scope's exception handler nor disturbs other operations.
     *
     * The operation keeps the caller's dispatcher: a caller that stays off the
     * main thread keeps its storage reads off it too. An operation called from
     * another one is part of it. Deleting or replacing the wallet holds
     * [initializationMutex] while it waits for running operations, so an
     * operation must never wait for that mutex. One that arrives meanwhile is
     * held back, and ends in [WalletReplaced] if this wallet is gone after.
     */
    suspend fun <T> walletOperation(block: suspend () -> T): T =
        if (currentCoroutineContext()[OwnedWalletOperation] != null) block() else startWalletOperation(block).await()

    /** [walletOperation] for a caller that has to know what became of it after leaving. */
    suspend fun <T> startWalletOperation(block: suspend () -> T): Deferred<T> {
        gate.enter()
        val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        return scope.async(callerDispatcher + OwnedWalletOperation) { loggingFailures(block) }
            .also { it.invokeOnCompletion { gate.leave() } }
    }

    /** A [walletOperation] that pays someone. Only one runs at a time; another is refused, not queued. */
    suspend fun <T> outgoingPayment(block: suspend () -> T): T = walletOperation {
        if (!outgoingPaymentInFlight.compareAndSet(false, true)) throw PaymentInProgress()
        try {
            block()
        } finally {
            outgoingPaymentInFlight.set(false)
        }
    }

    /** Deletes or replaces the wallet once no operation is running on it. */
    suspend fun <T> walletBoundary(block: suspend () -> T): T =
        initializationMutex.withLock { gate.whileIdle(block) }

    /** Log a failed operation and hand the error to the caller, which decides what to show. */
    suspend fun <T> loggingFailures(block: suspend () -> T): T =
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            AppLogger.wallet.error("Wallet operation failed", error)
            throw error
        }
}
