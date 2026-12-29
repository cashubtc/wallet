package com.cashu.me.wallet

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Keeps wallet operations and the wallet's own replacement apart.
 *
 * An operation outlives the screen that asked for it, so deleting or replacing
 * the wallet cannot rely on that screen being gone. It closes the gate, waits
 * for the operations already running, and holds back the ones that arrive
 * meanwhile. Those never start if the wallet they were meant for is gone by
 * then. Unlike iOS `WalletOperationCoordinator` this does not
 * serialize operations with each other; the gateway does that per call.
 */
internal class WalletOperationGate {
    private data class State(val running: Int = 0, val closed: Boolean = false, val wallet: Int = 0)

    private val state = MutableStateFlow(State())

    /** A boundary is waiting. A sweep stops at its next item instead of making it wait. */
    val isClosed: Boolean get() = state.value.closed

    /** Every successful [enter] is matched by one [leave]. A cancelled caller never enters. */
    suspend fun enter() {
        val wallet = state.value.wallet
        while (true) {
            currentCoroutineContext().ensureActive()
            val now = state.first { !it.closed || it.wallet != wallet }
            if (now.wallet != wallet) throw WalletReplaced()
            if (state.compareAndSet(now, now.copy(running = now.running + 1))) return
        }
    }

    fun leave() = state.update { it.copy(running = it.running - 1) }

    /**
     * Called by a boundary once it is certain that the wallet goes away. A
     * boundary that leaves the wallet alone does not, and the operations it
     * held back then go ahead.
     */
    fun retireWallet() = nextWallet()

    /**
     * Called by a boundary that retired the wallet, once the next one is in
     * place and before anything starts on it. Whatever arrived in between was
     * still meant for the old wallet and ends too. What arrives from here on
     * waits for the boundary to finish and then goes ahead.
     */
    fun admitNextWallet() = nextWallet()

    private fun nextWallet() = state.update { it.copy(wallet = it.wallet + 1) }

    /** Runs [boundary] with no operation inside the gate. One boundary at a time. */
    suspend fun <T> whileIdle(boundary: suspend () -> T): T {
        state.update { it.copy(closed = true) }
        try {
            state.first { it.running == 0 }
            return boundary()
        } finally {
            state.update { it.copy(closed = false) }
        }
    }
}

/** Marks the coroutine of a running wallet operation, so an operation it calls joins it. */
internal object OwnedWalletOperation : CoroutineContext.Element, CoroutineContext.Key<OwnedWalletOperation> {
    override val key: CoroutineContext.Key<*> get() = this
}

/**
 * The operation was held back by a boundary, and its wallet is gone. A
 * cancellation, because whoever asked was part of that wallet's screens and
 * has nothing left to show.
 */
internal class WalletReplaced : CancellationException("The wallet this was meant for was deleted or replaced.")

/** A payment was asked for while an earlier one, possibly from a closed screen, is still running. */
internal class PaymentInProgress : Exception(
    "Another payment is still going through. Check History before paying again.",
)
