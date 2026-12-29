package com.cashu.me.wallet

import com.cashu.me.cdk.MeltPaymentRecoveryException
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.wallet.WalletManagerHarness.Companion.MintUrl
import com.cashu.me.wallet.WalletManagerHarness.Companion.withWallet
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletManagerCashuRequestTest {
    @Test
    fun `a request is paid once after its screen closed`() = withWallet {
        val payments = leaveDuring({ beforePayRequest = it }) { payCashuPaymentRequest("request", 100, MintUrl) }

        awaitState { balance == 400L }
        assertEquals(1, payments.get())
    }

    /** Stopping between the steps would leave the ecash at a mint picked only for this request. */
    @Test
    fun `a request funded from another mint is paid after its screen closed`() = withWallet {
        val payments = countPayments()

        val funding = leaveDuring({ beforeMeltPayment = it }) {
            acquireAndPayCashuPaymentRequest("request", amountSats = 100, targetMintUrl = OtherMintUrl)
        }

        // The source paid 100 and a fee of 2; the other mint passed the 100 on.
        awaitState { balance == 398L }
        eventually { payments.get() == 1 && gateway.totalBalance(OtherMintUrl) == 0L }
        assertEquals(1, funding.get())
    }

    @Test
    fun `an invoice paid from outside completes its request after the sheet closed`() = withWallet {
        val payments = countPayments()
        val quote = manager.createMintQuote(100, PaymentMethodKind.Bolt11)
        gateway.markMintQuotePaid(quote.id)

        val issues = leaveDuring({ beforeMintTokens = it }) {
            finishCashuRequestTopUpAndPay("request", amountSats = 100, targetMintUrl = MintUrl, quoteId = quote.id)
        }

        eventually { payments.get() == 1 && gateway.totalBalance(MintUrl) == 500L }
        assertEquals(1, issues.get())
    }

    @Test
    fun `a reopened screen cannot pay again while the request is being funded`() = withWallet {
        val payments = countPayments()
        val held = HeldCall()
        gateway.beforeMeltPayment = held::invoke
        val closed = screen.async { manager.acquireAndPayCashuPaymentRequest("request", 100, OtherMintUrl) }
        held.awaitEntered()
        closed.cancelAndJoin()

        val refused = runCatching {
            manager.acquireAndPayCashuPaymentRequest("request", 100, OtherMintUrl)
        }.exceptionOrNull()

        assertTrue("$refused", refused is PaymentInProgress)
        held.release()
        awaitState { balance == 398L }
        eventually { payments.get() == 1 }
        assertEquals(1, held.calls.get())
    }

    /** The rules for trying again are in [CashuRequestTopUpEngineTest]; this is the wallet following them. */
    @Test
    fun `trying again after the funding's answer was lost does not fund the request twice`() = withWallet {
        val payments = countPayments()
        val fundings = AtomicInteger()
        gateway.beforeMeltPayment = {
            fundings.incrementAndGet()
            throw MeltPaymentRecoveryException("melt", operationId = null, unresolved = true)
        }
        val lost = runCatching { manager.acquireAndPayCashuPaymentRequest("request", 100, OtherMintUrl) }
        assertTrue("$lost", lost.exceptionOrNull() is MeltPaymentRecoveryException)
        val topUp = checkNotNull(gateway.latestMintQuoteId)
        gateway.markMintQuotePaid(topUp) // It had paid after all.

        val result = manager.acquireAndPayCashuPaymentRequest("request", 100, OtherMintUrl)

        assertTrue("$result", result is CashuRequestAcquireResult.Paid)
        assertEquals(1, fundings.get())
        assertEquals(topUp, gateway.latestMintQuoteId)
        assertEquals(1, payments.get())
        assertEquals(0L, gateway.totalBalance(OtherMintUrl))
    }

    private fun WalletManagerHarness.countPayments(): AtomicInteger {
        val payments = AtomicInteger()
        gateway.beforePayRequest = { payments.incrementAndGet() }
        return payments
    }

    private companion object {
        const val OtherMintUrl = "https://second.test"
    }
}
