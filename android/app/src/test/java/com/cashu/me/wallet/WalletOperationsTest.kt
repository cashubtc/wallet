package com.cashu.me.wallet

import com.cashu.me.wallet.WalletAreaFixture.Companion.withArea
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletOperationsTest {
    @Test
    fun `an operation called from another one is part of it`() = withArea {
        val held = HeldCall()
        val events = mutableListOf<String>()
        val outer = scope.async {
            operations.walletOperation {
                held.invoke()
                // The gate is closed by now, and must not hold back its own operation.
                operations.walletOperation { events += "inner" }
                events += "outer"
            }
        }
        held.awaitEntered()
        val boundary = scope.async { operations.walletBoundary { events += "boundary" } }
        while (!operations.gate.isClosed) yield()
        held.release()

        outer.await()
        boundary.await()
        assertEquals(listOf("inner", "outer", "boundary"), events)
    }

    @Test
    fun `what an operation stored is on disk when it ends`() = withArea {
        operations.walletOperation { walletStore.saveProcessedNPCQuotes(listOf("quote")) }
        assertEquals(listOf("quote"), walletStoreAfterKill.loadProcessedNPCQuotes())

        runCatching {
            operations.walletOperation {
                walletStore.saveProcessedNPCQuotes(listOf("quote", "next"))
                error("offline")
            }
        }
        assertEquals(listOf("quote", "next"), walletStoreAfterKill.loadProcessedNPCQuotes())
    }

    @Test
    fun `a second payment is refused while one runs and allowed once it has failed`() = withArea {
        val held = HeldCall()
        val first = scope.async {
            runCatching {
                operations.outgoingPayment {
                    held.invoke()
                    error("offline")
                }
            }
        }
        held.awaitEntered()

        val second = runCatching { operations.outgoingPayment { "paid" } }
        assertTrue(second.exceptionOrNull() is PaymentInProgress)
        held.release()

        assertTrue(first.await().isFailure)
        assertEquals("paid", operations.outgoingPayment { "paid" })
    }

    @Test
    fun `an operation that waited for a deleted wallet does not run on the next one`() = withArea {
        val held = HeldCall()
        val boundary = scope.async {
            operations.walletBoundary {
                operations.gate.retireWallet()
                held.invoke()
                operations.gate.admitNextWallet()
            }
        }
        held.awaitEntered()
        var ran = false
        val late = scope.async { runCatching { operations.walletOperation { ran = true } } }
        yield()
        held.release()
        boundary.await()

        assertTrue(late.await().exceptionOrNull() is WalletReplaced)
        assertEquals(false, ran)
        assertEquals("next", operations.walletOperation { "next" })
    }
}
