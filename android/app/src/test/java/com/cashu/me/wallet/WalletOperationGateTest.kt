package com.cashu.me.wallet

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletOperationGateTest {
    private val gate = WalletOperationGate()

    @Test
    fun `a boundary waits for the running operations and holds back new ones`() = runBlocking {
        val events = mutableListOf<String>()
        gate.enter()
        val boundary = launch {
            gate.whileIdle { events += "boundary" }
        }
        yield()
        assertTrue(gate.isClosed)
        val late = launch {
            gate.enter()
            events += "late operation"
            gate.leave()
        }
        yield()
        assertEquals(emptyList<String>(), events)

        gate.leave()
        boundary.join()
        late.join()

        assertEquals(listOf("boundary", "late operation"), events)
        assertFalse(gate.isClosed)
    }

    @Test
    fun `an operation held back for a wallet that goes away never starts`() = runBlocking {
        val replacing = CompletableDeferred<Unit>()
        val boundary = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.whileIdle {
                replacing.await()
                gate.retireWallet()
            }
        }
        val late = async(start = CoroutineStart.UNDISPATCHED) { runCatching { gate.enter() }.exceptionOrNull() }
        replacing.complete(Unit)
        boundary.join()

        assertTrue(late.await() is WalletReplaced)
        // The wallet that follows is used as usual.
        gate.enter()
        gate.leave()
        gate.whileIdle { }
    }

    @Test
    fun `an operation that arrives between two wallets never starts`() = runBlocking {
        val installing = CompletableDeferred<Unit>()
        val finishing = CompletableDeferred<Unit>()
        val boundary = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.whileIdle {
                gate.retireWallet()
                installing.await()
                gate.admitNextWallet()
                finishing.await()
            }
        }
        val forOldWallet = async(start = CoroutineStart.UNDISPATCHED) { runCatching { gate.enter() }.exceptionOrNull() }
        installing.complete(Unit)
        // It ends now rather than waiting for the boundary to finish.
        assertTrue(withTimeout(5_000) { forOldWallet.await() } is WalletReplaced)

        // The next wallet's own work, such as its request listener, may already ask.
        val forNextWallet = async(start = CoroutineStart.UNDISPATCHED) { gate.enter() }
        yield()
        assertTrue(forNextWallet.isActive)
        finishing.complete(Unit)
        boundary.join()
        forNextWallet.await()
        gate.leave()
    }

    @Test
    fun `a failed or cancelled boundary opens the gate again`() = runBlocking {
        runCatching { gate.whileIdle { error("not deleted") } }
        assertFalse(gate.isClosed)

        gate.enter()
        val boundary = launch(start = CoroutineStart.UNDISPATCHED) { gate.whileIdle { } }
        assertTrue(gate.isClosed)
        boundary.cancelAndJoin()
        assertFalse(gate.isClosed)
    }

    @Test
    fun `a caller cancelled while it waits never enters`() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        val boundary = launch(start = CoroutineStart.UNDISPATCHED) { gate.whileIdle { finish.await() } }
        val caller = async(start = CoroutineStart.UNDISPATCHED) { gate.enter() }
        caller.cancelAndJoin()
        finish.complete(Unit)
        boundary.join()

        // Would wait for ever if the cancelled caller were counted inside.
        gate.whileIdle { }
    }
}
