package com.cashu.me.wallet

import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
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
        settle()
        val late = screen.async { runCatching { manager.meltTokens(quote.id, MintUrl) }.exceptionOrNull() }
        settle()
        assertEquals(emptyList<String>(), events)
        held.release()

        withTimeout(WalletManagerHarness.TimeoutMs) {
            replaced.await()
            assertTrue("A payment held back must not run on the next wallet.", late.await() is WalletReplaced)
        }
        assertEquals(listOf("paid", "closed"), events.take(2))
        assertEquals(1, held.calls.get())
        // Nothing of the old wallet was written back after it was cleared.
        assertTrue(manager.state.value.mints.isEmpty())
        assertTrue(walletStore.loadMints().isEmpty())
    }

    @Test
    fun `a payment that arrives while the wallet is being deleted never starts`() =
        neverPaysFromBetweenWallets { deleteWallet() }

    @Test
    fun `a payment that arrives while the wallet is being replaced never starts`() =
        neverPaysFromBetweenWallets { createNewWalletFromMnemonic(FakeWalletGateway.FixedMnemonic) }

    private fun neverPaysFromBetweenWallets(boundary: suspend WalletManager.() -> Unit) = withWallet {
        val quote = manager.createMeltQuote("lnbc21n1invoice")
        val held = HeldCall()
        gateway.beforeMeltPayment = held::invoke
        val late = CompletableDeferred<Throwable?>()
        gateway.onRepositoryClosed = {
            gateway.onRepositoryClosed = {}
            screen.launch(start = CoroutineStart.UNDISPATCHED) {
                late.complete(runCatching { manager.meltTokens(quote.id, MintUrl) }.exceptionOrNull())
            }
        }

        manager.boundary()

        withTimeout(WalletManagerHarness.TimeoutMs) { assertTrue(late.await() is WalletReplaced) }
        assertEquals(0, held.calls.get())
    }

    /** The restore turned out to be of the wallet already open, which stays as it is. */
    @Test
    fun `an operation held back by a restore of the same seed goes ahead`() = withWallet {
        val held = HeldCall()
        gateway.beforeSend = held::invoke
        val send = screen.async { manager.sendTokens(100, null, null, MintUrl) }
        held.awaitEntered()
        val restore = screen.async { manager.initializeRestoredWallet(FakeWalletGateway.FixedMnemonic) }
        settle()
        val receive = screen.async { manager.receiveTokens("token") }
        settle()
        assertTrue(receive.isActive)
        held.release()

        withTimeout(WalletManagerHarness.TimeoutMs) {
            send.await()
            restore.await()
            assertEquals(25L, receive.await())
        }
        // 500, less 100 and a fee of 1, plus the 25 received.
        awaitState { balance == 424L }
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
        settle()
        held.release()

        withTimeout(WalletManagerHarness.TimeoutMs) {
            sweep.await()
            deletion.await()
        }
        assertEquals(1, gateway.sagaRecoveryCalls.get() - before)
    }
}
