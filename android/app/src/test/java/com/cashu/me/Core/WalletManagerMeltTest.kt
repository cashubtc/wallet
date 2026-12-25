package com.cashu.me.Core

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Core.Wallet.walletMessage
import com.cashu.me.Core.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.Core.WalletManagerHarness.Companion.withWallet
import com.cashu.me.Models.MeltSettlement
import com.cashu.me.Models.TransactionType
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.cashudevkit.Amount
import org.cashudevkit.FinalizedMelt
import org.cashudevkit.NoHandle
import org.cashudevkit.PendingMelt
import org.cashudevkit.QuoteState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletManagerMeltTest {
    @Test
    fun `a payment whose screen closes settles once and refreshes the wallet`() = withWallet {
        val quote = manager.createMeltQuote(Invoice)

        val payments = leaveDuring({ beforeMeltPayment = it }) { meltTokens(quote.id, MintUrl) }

        val settled = awaitState { balance == 477L && transactions.any { it.quoteId == quote.id } }
        assertEquals(1, payments.get())
        assertEquals(1, settled.transactions.count { it.type == TransactionType.Outgoing })
    }

    @Test
    fun `a payment the mint settles later is still watched after its screen closed`() = withWallet {
        val quote = manager.createMeltQuote(Invoice)
        val settlement = HeldCall()
        gateway.pendingMelt = FakePendingMelt.create(settlement::invoke)

        leaveDuring({ beforeMeltPayment = it }) { meltTokens(quote.id, MintUrl) }

        awaitState { balance == 477L }
        settlement.awaitEntered()
        gateway.setBalance(MintUrl, 478)
        settlement.release()
        awaitState { balance == 478L }
        assertEquals(1, settlement.calls.get())
    }

    @Test
    fun `a reopened screen cannot pay again while the first payment runs`() = withWallet {
        val first = manager.createMeltQuote(Invoice)
        val second = manager.createMeltQuote(Invoice)
        val held = HeldCall()
        gateway.beforeMeltPayment = held::invoke
        val closed = screen.async { manager.meltTokens(first.id, MintUrl) }
        held.awaitEntered()
        closed.cancel()

        val refused = runCatching { manager.meltTokens(second.id, MintUrl) }.exceptionOrNull()

        assertTrue("$refused", refused is PaymentInProgress)
        assertTrue(checkNotNull(refused).walletMessage.isTerminal)
        assertEquals(1, held.calls.get())
        held.release()
        awaitState { balance == 477L }

        // The refusal covers only the time the first one runs.
        eventually { runCatching { manager.meltTokens(second.id, MintUrl) }.isSuccess }
        assertEquals(454L, balance)
    }

    @Test
    fun `a failure nobody waits for is logged and leaves the wallet working`() = withWallet {
        val quote = manager.createMeltQuote(Invoice)
        val held = HeldCall()
        gateway.beforeMeltPayment = {
            held.invoke()
            gateway.setBalance(MintUrl, 490)
            throw MeltPaymentRecoveryException(quote.id, null, unresolved = true)
        }
        val closed = screen.async { manager.meltTokens(quote.id, MintUrl) }
        held.awaitEntered()
        closed.cancel()
        held.release()

        // The funds the mint still holds are shown as gone from the balance.
        awaitState { balance == 490L }
        eventually { loggedErrors.any { "Wallet operation failed" in it } }
        assertTrue(loggedErrors.none { "Unhandled" in it })

        gateway.beforeMeltPayment = {}
        assertEquals(MeltSettlement.Settled, manager.meltTokens(quote.id, MintUrl).settlement)
    }

    @Test
    fun `a payment asked for by a closed screen never starts`() = withWallet {
        val quote = manager.createMeltQuote(Invoice)
        val held = HeldCall().apply { release() }
        gateway.beforeMeltPayment = held::invoke

        val payment = screen.async {
            screen.cancel()
            manager.meltTokens(quote.id, MintUrl)
        }

        payment.join()
        assertTrue(payment.isCancelled)
        assertEquals(0, held.calls.get())
        assertEquals(500L, balance)
    }

    private companion object {
        const val Invoice = "lnbc21n1invoice"
    }
}

/**
 * CDK's handle loads its native library when it is constructed, which the JVM
 * does not have. This one is allocated without running that constructor.
 */
private class FakePendingMelt private constructor() : PendingMelt(NoHandle) {
    override suspend fun wait(): FinalizedMelt {
        settlement()
        return FinalizedMelt("melt", QuoteState.PAID, null, null, Amount(21u), Amount(1u))
    }

    companion object {
        private var settlement: suspend () -> Unit = {}

        fun create(settlement: suspend () -> Unit): PendingMelt {
            this.settlement = settlement
            val unsafe = Class.forName("sun.misc.Unsafe")
            val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            return unsafe.getMethod("allocateInstance", Class::class.java)
                .invoke(instance, FakePendingMelt::class.java) as PendingMelt
        }
    }
}
