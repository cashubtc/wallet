package com.cashu.me.Core

import com.cashu.me.Core.CDK.MeltPaymentRecoveryException
import com.cashu.me.Models.MeltPaymentResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Twin of iOS `CashuRequestTopUpEngineTests`. */
class CashuRequestTopUpEngineTest {
    private val wallet = FakeWallet()

    @Test
    fun `a request is funded from another mint, issued and paid`() = runBlocking {
        val result = wallet.pay()

        assertEquals(CashuRequestAcquireResult.Paid(wallet.fundings.single()), result)
        assertEquals(listOf(100L), wallet.payments)
        assertEquals(0L, wallet.targetBalance)
    }

    @Test
    fun `trying again while the mint is still issuing resumes the funded top-up`() = runBlocking {
        wallet.mintIssues = false
        val settling = wallet.failure()
        assertTrue("$settling", settling is CashuRequestMintSettling)
        assertSame(wallet.fundings.single(), (settling as CashuRequestMintSettling).fundingResult)
        assertTrue(wallet.failure() is CashuRequestMintSettling)

        wallet.mintIssues = true
        val result = wallet.pay()

        assertEquals(1, wallet.topUpQuotes.size)
        assertEquals(CashuRequestAcquireResult.Paid(wallet.fundings.single()), result)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `trying again after a sweep issued the top-up pays without funding it again`() = runBlocking {
        wallet.mintIssues = false
        wallet.failure()
        wallet.mintIssues = true
        wallet.issue(wallet.topUpQuotes.keys.single())

        val result = wallet.pay()

        assertEquals(CashuRequestAcquireResult.Paid(wallet.fundings.single()), result)
        assertEquals(listOf(100L), wallet.payments)
    }

    /** The mint took the payment and its answer was lost, so nobody knows yet whether it paid. */
    @Test
    fun `an unresolved funding is waited for, not repeated`() = runBlocking {
        wallet.fundingFailure = MeltPaymentRecoveryException("melt", null, unresolved = true)
        assertSame(wallet.fundingFailure, wallet.failure())
        wallet.fundingFailure = null

        assertTrue(wallet.failure() is CashuRequestMintSettling)
        assertEquals(1, wallet.fundingAttempts)

        wallet.markPaid(wallet.topUpQuotes.keys.single())
        wallet.pay()

        assertEquals(1, wallet.fundingAttempts)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `a funding that ended unpaid is made again for the same invoice`() = runBlocking {
        wallet.fundingFailure = MeltPaymentRecoveryException("melt", null, unresolved = true)
        wallet.failure()
        wallet.fundingFailure = null
        wallet.endedUnpaid = true

        wallet.pay()

        assertEquals(1, wallet.topUpQuotes.size)
        assertEquals(2, wallet.fundingAttempts)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `a funding whose money came back is made again at once`() = runBlocking {
        wallet.fundingFailure = MeltPaymentRecoveryException("melt", null, unresolved = false)
        wallet.failure()
        wallet.fundingFailure = null

        wallet.pay()

        assertEquals(1, wallet.topUpQuotes.size)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `an external top-up keeps its invoice until that is paid or runs out`() = runBlocking {
        wallet.sourceBalance = 0
        val first = wallet.pay() as CashuRequestAcquireResult.NeedsExternalTopUp
        val reopened = wallet.pay() as CashuRequestAcquireResult.NeedsExternalTopUp
        assertEquals(first.quote.id, reopened.quote.id)

        wallet.expire(first.quote.id)
        wallet.mintAnswers = false
        val unknown = wallet.pay() as CashuRequestAcquireResult.NeedsExternalTopUp
        assertEquals("Someone may have paid it in time", first.quote.id, unknown.quote.id)

        wallet.mintAnswers = true
        val renewed = wallet.pay() as CashuRequestAcquireResult.NeedsExternalTopUp
        assertEquals(2, wallet.topUpQuotes.size)

        wallet.markPaid(renewed.quote.id)
        wallet.engine.finishAndPay("request", 100, TARGET, renewed.quote.id)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `an external top-up paid after its sheet closed pays the request`() = runBlocking {
        wallet.sourceBalance = 0
        val topUp = wallet.pay() as CashuRequestAcquireResult.NeedsExternalTopUp
        wallet.markPaid(topUp.quote.id)

        assertEquals(CashuRequestAcquireResult.Paid(null), wallet.pay())
        assertEquals(1, wallet.topUpQuotes.size)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `a resumed top-up leaves only the rest of a larger amount to fund`() = runBlocking {
        wallet.mintIssues = false
        wallet.failure()
        wallet.mintIssues = true

        wallet.engine.acquireAndPay("request", 500, TARGET)

        assertEquals(listOf(100L, 400L), wallet.topUpQuotes.values.map { it.amount })
        assertEquals(listOf(500L), wallet.payments)
    }

    /** Its ecash is spent or still at the mint; either way it is no longer the top-up's failure. */
    @Test
    fun `a payment that fails after issuance is not reported as still settling`() = runBlocking {
        wallet.paymentFailure = IllegalStateException("The recipient refused it.")
        assertSame(wallet.paymentFailure, wallet.failure())
        wallet.paymentFailure = null

        wallet.pay()

        assertEquals(1, wallet.fundingAttempts)
        assertEquals(listOf(100L), wallet.payments)
    }

    @Test
    fun `a second request has a top-up of its own`() = runBlocking {
        wallet.mintIssues = false
        wallet.failure()
        wallet.mintIssues = true

        wallet.engine.acquireAndPay("another request", 100, TARGET)

        assertEquals(2, wallet.topUpQuotes.size)
    }

    @Test
    fun `only the first and the last wait ignore a failing mint's backoff`() = runBlocking {
        wallet.mintIssues = false
        wallet.failure()
        val last = CashuRequestTopUpEngine.ISSUANCE_ATTEMPTS - 1
        assertEquals(List(last + 1) { it == 0 || it == last }, wallet.forced)
        assertEquals(List(last) { CashuRequestTopUpEngine.ISSUANCE_INTERVAL_MS }, wallet.pauses)
    }

    private class FakeWallet {
        val topUpQuotes = linkedMapOf<String, MintQuoteInfo>()
        val fundings = mutableListOf<MeltPaymentResult>()
        val payments = mutableListOf<Long>()
        val forced = mutableListOf<Boolean>()
        val pauses = mutableListOf<Long>()
        var fundingAttempts = 0
        var sourceBalance = 1_000L
        var targetBalance = 0L
        var mintIssues = true
        var mintAnswers = true
        var fundingFailure: Throwable? = null
        var endedUnpaid = false
        var paymentFailure: Throwable? = null

        val engine = CashuRequestTopUpEngine(
            shortfall = { amount, _ -> (amount - targetBalance).coerceAtLeast(0) },
            createTopUpQuote = { amount, mintUrl ->
                MintQuoteInfo(
                    id = "top-up-${topUpQuotes.size}", request = "invoice", amount = amount,
                    paymentMethod = PaymentMethodKind.Bolt11, state = MintQuoteState.Unpaid,
                    expiryEpochSeconds = null, mintUrl = mintUrl,
                ).also { topUpQuotes[it.id] = it }
            },
            fundingSource = { amount, _ ->
                MintInfo(url = SOURCE, name = "Source", balance = sourceBalance).takeIf { it.balance >= amount }
            },
            createFundingQuote = { request, mintUrl ->
                MeltQuoteInfo(
                    id = "funding-$fundingAttempts", mintUrl = mintUrl, amount = 100, feeReserve = 2,
                    paymentMethod = PaymentMethodKind.Bolt11, state = MeltQuoteState.Unpaid,
                    expiryEpochSeconds = null, request = request,
                )
            },
            fund = { _, _ ->
                fundingAttempts++
                fundingFailure?.let { throw it }
                markPaid(topUpQuotes.keys.last())
                MeltPaymentResult(preimage = null, amount = 100, feePaid = 1, mintUrl = SOURCE).also(fundings::add)
            },
            fundingEndedUnpaid = { endedUnpaid },
            issue = { quoteId, force ->
                forced += force
                MintQuoteSyncResult(quote = issue(quoteId), wasChecked = mintAnswers)
            },
            pay = { _, amount, _ ->
                paymentFailure?.let { throw it }
                check(targetBalance >= amount) { "Insufficient balance." }
                targetBalance -= amount
                payments += amount
            },
            pause = { pauses += it },
        )

        suspend fun pay() = engine.acquireAndPay("request", 100, TARGET)
        suspend fun failure(): Throwable? = runCatching { pay() }.exceptionOrNull()

        fun markPaid(quoteId: String) = change(quoteId) { it.copy(state = MintQuoteState.Paid, amountPaid = it.amount!!) }
        fun expire(quoteId: String) = change(quoteId) { it.copy(expiryEpochSeconds = 1) }

        fun issue(quoteId: String): MintQuoteInfo {
            val quote = topUpQuotes.getValue(quoteId)
            if (mintIssues && quote.mintableAmount > 0) {
                targetBalance += quote.mintableAmount
                change(quoteId) { it.copy(state = MintQuoteState.Issued, amountIssued = it.amountPaid) }
            }
            return topUpQuotes.getValue(quoteId)
        }

        private fun change(quoteId: String, transform: (MintQuoteInfo) -> MintQuoteInfo) {
            topUpQuotes[quoteId] = transform(topUpQuotes.getValue(quoteId))
        }
    }

    private companion object {
        const val SOURCE = "https://source.test"
        const val TARGET = "https://target.test"
    }
}
