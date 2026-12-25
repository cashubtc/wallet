package com.cashu.me.Core

import com.cashu.me.Core.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.Core.WalletManagerHarness.Companion.withWallet
import com.cashu.me.test.fixtures.FakeWalletGateway
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Operations outlive their screens, so the wallet they run on must outlive them. */
class WalletManagerBoundaryTest {
    @Test
    fun `deleting the wallet waits for a payment whose screen is gone`() =
        closesAfterThePayment { deleteWallet() }

    @Test
    fun `replacing the wallet waits for a payment whose screen is gone`() =
        closesAfterThePayment { createNewWalletFromMnemonic(FakeWalletGateway.FixedMnemonic) }

    private fun closesAfterThePayment(boundary: suspend WalletManager.() -> Unit) = withWallet {
        val events = CopyOnWriteArrayList<String>()
        gateway.onRepositoryClosed = { events += "closed" }
        val quote = manager.createMeltQuote("lnbc21n1invoice")
        val held = HeldCall()
        gateway.beforeMeltPayment = {
            held.invoke()
            events += "paid"
        }
        val closed = screen.launch { manager.meltTokens(quote.id, MintUrl) }
        held.awaitEntered()
        closed.cancelAndJoin()

        val replaced = screen.async { manager.boundary() }
        // A payment that arrives meanwhile belongs to the wallet that follows.
        val late = screen.async { runCatching { manager.meltTokens(quote.id, MintUrl) } }
        kotlinx.coroutines.delay(50)
        assertEquals(emptyList<String>(), events)
        held.release()

        withTimeout(WalletManagerHarness.TimeoutMs) {
            replaced.await()
            late.await()
        }
        assertEquals(listOf("paid", "closed"), events.take(2))
        assertEquals("The first payment ran once.", 2, held.calls.get())
        // Nothing of the old wallet was written back after it was cleared.
        assertTrue(manager.state.value.mints.isEmpty())
        assertTrue(walletStore.loadMints().isEmpty())
    }

    @Test
    fun `a sweep stops at its next mint when the wallet is being deleted`() = withWallet {
        addMint("https://second.test")
        val before = gateway.sagaRecoveryCalls.get()
        val held = HeldCall()
        gateway.beforeSagaRecovery = { held.invoke() }
        val sweep = screen.async { manager.syncPendingMeltQuotes() }
        held.awaitEntered()

        val deletion = screen.async { manager.deleteWallet() }
        kotlinx.coroutines.delay(50)
        held.release()

        withTimeout(WalletManagerHarness.TimeoutMs) {
            sweep.await()
            deletion.await()
        }
        assertEquals(1, gateway.sagaRecoveryCalls.get() - before)
    }
}
