package com.cashu.me.Core

import com.cashu.me.Core.Services.ContactlessSendCallbacks
import com.cashu.me.Core.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.Core.WalletManagerHarness.Companion.withWallet
import com.cashu.me.test.fixtures.FakeWalletGateway
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletManagerSendTest {
    @Test
    fun `a send whose screen closes keeps the token it made`() = withWallet {
        gateway.sentTransactionId = "sent"

        val sends = leaveDuring({ beforeSend = it }) { sendTokens(100, null, null, MintUrl) }

        awaitState { balance == 399L }
        // The token is the only way back to that ecash.
        assertEquals(mapOf("sent" to FakeWalletGateway.DeterministicToken), walletStore.loadSavedTokens())
        assertEquals(1, sends.get())
    }

    @Test
    fun `a reopened screen cannot send again while the first send runs`() = withWallet {
        val held = HeldCall()
        gateway.beforeSend = held::invoke
        val closed = screen.async { manager.sendTokens(100, null, null, MintUrl) }
        held.awaitEntered()
        closed.cancelAndJoin()

        val refused = runCatching { manager.sendTokens(100, null, null, MintUrl) }.exceptionOrNull()

        assertTrue("$refused", refused is PaymentInProgress)
        held.release()
        awaitState { balance == 399L }
        assertEquals(1, held.calls.get())
    }

    @Test
    fun `a send that fails with nobody waiting still shows what it left behind`() = withWallet {
        val held = HeldCall()
        gateway.beforeSend = {
            held.invoke()
            gateway.setBalance(MintUrl, 400)
            throw PendingSendRecovery(MintUrl, "sat")
        }
        val closed = screen.async { manager.sendTokens(100, null, null, MintUrl) }
        held.awaitEntered()
        closed.cancelAndJoin()
        held.release()

        awaitState { balance == 400L }
        eventually { loggedErrors.any { "Wallet operation failed" in it } }
    }

    @Test
    fun `reclaiming a send finishes after its screen closed`() = withWallet {
        manager.sendTokens(100, null, null, MintUrl)

        val reclaims = leaveDuring({ beforeReclaim = it }) { reclaimPendingSend("operation", MintUrl, "sat") }

        awaitState { balance == 499L }
        assertEquals(1, reclaims.get())
    }

    /** Closing the screen or locking the phone is how a tap payment is stopped. */
    @Test
    fun `leaving a contactless payment stops it and takes the ecash back`() = withWallet {
        val events = CopyOnWriteArrayList<String>()
        gateway.onRepositoryClosed = { events += "closed" }
        val delivery = HeldCall()
        val payment = screen.async {
            manager.sendContactlessToken(100, MintUrl, ContactlessSendCallbacks(
                approve = {},
                deliver = { delivery.invoke() },
            ))
        }
        delivery.awaitEntered()
        val deletion = screen.async { manager.deleteWallet() }
        delay(50)
        assertEquals("The wallet waits for the payment on it.", emptyList<String>(), events)

        payment.cancelAndJoin()

        assertTrue(payment.isCancelled)
        // The change swap cost 1 sat; the 100 came back.
        assertEquals(499L, gateway.totalBalance(MintUrl))
        deletion.await()
        assertEquals(listOf("closed"), events)
    }
}
