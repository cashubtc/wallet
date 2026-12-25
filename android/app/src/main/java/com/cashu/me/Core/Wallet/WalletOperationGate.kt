package com.cashu.me.Core

import kotlin.coroutines.CoroutineContext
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
 * for the operations already running, and lets the ones that arrive meanwhile
 * in when it is done. Unlike iOS `WalletOperationCoordinator` this does not
 * serialize operations with each other; the gateway does that per call.
 */
internal class WalletOperationGate {
    private data class State(val running: Int = 0, val closed: Boolean = false)

    private val state = MutableStateFlow(State())

    /** A boundary is waiting. A sweep stops at its next item instead of making it wait. */
    val isClosed: Boolean get() = state.value.closed

    /** Every successful [enter] is matched by one [leave]. A cancelled caller never enters. */
    suspend fun enter() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val open = state.first { !it.closed }
            if (state.compareAndSet(open, open.copy(running = open.running + 1))) return
        }
    }

    fun leave() = state.update { it.copy(running = it.running - 1) }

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

/** A payment was asked for while an earlier one, possibly from a closed screen, is still running. */
internal class PaymentInProgress : Exception(
    "Another payment is still going through. Check History before paying again.",
)
