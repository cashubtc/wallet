package com.cashu.me.Core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
