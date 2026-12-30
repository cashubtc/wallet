package com.cashu.me.quotes

import com.cashu.me.model.MeltPreparationFees
import com.cashu.me.model.MeltQuoteInfo
import com.cashu.me.model.MeltQuoteState
import com.cashu.me.model.PaymentMethodKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fee-aware Max for Lightning and on-chain sends. iOS parity: `SendMaxMeltAmountTests`. */
class MeltMaxAmountTest {
    private val mintUrl = "https://mint.example"

    private fun fakeQuote(
        id: String,
        amount: Long,
        feeReserve: Long,
        mintUrl: String = this.mintUrl,
        state: MeltQuoteState = MeltQuoteState.Unpaid,
        expiryEpochSeconds: Long? = 2_000L,
    ) = MeltQuoteInfo(
        id = id,
        mintUrl = mintUrl,
        amount = amount,
        feeReserve = feeReserve,
        paymentMethod = PaymentMethodKind.Bolt11,
        state = state,
        expiryEpochSeconds = expiryEpochSeconds,
    )

    private fun largest(balance: Long, reserve: (Long) -> Long): Pair<PayableMeltQuote?, Int> = runBlocking {
        var quotes = 0
        val payable = largestPayableMeltAmount(balance) { amount ->
            quotes += 1
            fakeQuote(id = "quote-$quotes-$amount", amount = amount, feeReserve = reserve(amount))
        }
        payable to quotes
    }

    @Test
    fun flatReserveSettlesOnTheSecondQuoteAndReturnsWinningQuote() {
        val (payable, quotes) = largest(1_314) { 13 }
        assertNotNull(payable)
        val winner = checkNotNull(payable)
        assertEquals(1_301L, winner.amount)
        assertEquals("quote-2-1301", winner.quote.id)
        assertEquals(1_301L, winner.quote.amount)
        assertEquals(13L, winner.quote.feeReserve)
        assertEquals(mintUrl, winner.quote.mintUrl)
        assertEquals(2, quotes)
    }

    @Test
    fun percentageReserveWithFloorFitsTheBalanceAndReturnsWinningQuote() {
        // 1% rounded up, at least 2 sat — a common Lightning backend shape.
        val reserve = { amount: Long -> maxOf(2L, (amount + 99) / 100) }
        val (payable, _) = largest(1_314, reserve)
        val winner = checkNotNull(payable)
        assertEquals(1_300L, winner.amount)
        assertEquals(1_300L, winner.quote.amount)
        assertEquals(reserve(1_300L), winner.quote.feeReserve)
        assertTrue(1_300 + reserve(1_300) <= 1_314)
        assertTrue("1,300 is the largest amount that fits", 1_301 + reserve(1_301) > 1_314)
    }

    @Test
    fun noReserveKeepsTheWholeBalanceWithOneQuote() {
        val (payable, quotes) = largest(500) { 0 }
        val winner = checkNotNull(payable)
        assertEquals(500L, winner.amount)
        assertEquals("quote-1-500", winner.quote.id)
        assertEquals(1, quotes)
    }

    @Test
    fun balanceBelowTheReserveFloorPaysNothing() {
        assertNull(largest(1) { 2 }.first)
    }

    @Test(expected = IllegalStateException::class)
    fun inconclusiveQuotesDoNotReportAnEmptyBalance() {
        runBlocking {
            largestPayableMeltAmount(100, rounds = 1) { amount ->
                fakeQuote(id = "q-$amount", amount = amount, feeReserve = 2)
            }
        }
    }

    @Test(expected = IllegalStateException::class)
    fun quoteFailuresReachTheCaller() {
        runBlocking { largestPayableMeltAmount(100) { error("mint down") } }
    }

    /**
     * An on-chain melt's review adds the input and swap fees of the proofs it
     * spends (the melt hardening): Max fits them too, never a shortfall.
     */
    private fun largestReviewed(
        balance: Long,
        reserve: Long,
        preparationFees: MeltPreparationFees,
        coversFees: (amount: Long) -> Boolean = { true },
    ): Triple<PayableMeltQuote?, Int, Int> = runBlocking {
        var quotes = 0
        var reviews = 0
        val payable = largestPayableMeltAmount(
            balance = balance,
            rounds = REVIEWED_MELT_MAX_ROUNDS,
            review = { quote ->
                reviews += 1
                if (coversFees(quote.amount)) {
                    MeltPreparationProbe.Fees(preparationFees)
                } else {
                    MeltPreparationProbe.Unaffordable
                }
            },
        ) { amount ->
            quotes += 1
            fakeQuote(id = "quote-$quotes-$amount", amount = amount, feeReserve = reserve)
                .copy(paymentMethod = PaymentMethodKind.Onchain)
        }
        Triple(payable, quotes, reviews)
    }

    @Test
    fun reviewedFeesAreTakenOffMax() {
        val fees = MeltPreparationFees(input = 2, swap = 1)
        val (payable, quotes, reviews) = largestReviewed(1_314, reserve = 13, preparationFees = fees)
        val winner = checkNotNull(payable)
        assertEquals(1_298L, winner.amount)
        assertEquals(fees, winner.quote.preparationFees)
        assertEquals(1_314L, winner.quote.amount + winner.quote.maximumFee)
        assertEquals(3, quotes)
        assertEquals(2, reviews)
    }

    @Test
    fun proofsThatCannotCoverTheirFeesStepDownUntilTheyDo() {
        val fees = MeltPreparationFees(input = 3, swap = 0)
        // The wallet refuses to prepare a melt its proofs can't cover with
        // their fees, without saying what they would be.
        val (payable, _, _) = largestReviewed(1_314, reserve = 13, preparationFees = fees) { amount ->
            amount + 13 + 3 <= 1_314
        }
        val winner = checkNotNull(payable)
        assertEquals(1_298L, winner.amount)
        assertTrue(winner.quote.amount + winner.quote.maximumFee <= 1_314)
    }

    @Test
    fun noReviewedFeesKeepTheReserveOnlyMax() {
        val (payable, _, _) = largestReviewed(1_314, reserve = 13, preparationFees = MeltPreparationFees(0, 0))
        assertEquals(1_301L, checkNotNull(payable).amount)
    }

    @Test
    fun cachedMaxMeltQuoteMatchesOnlyFreshMatchingSelection() {
        val quote = fakeQuote(id = "q-498", amount = 498L, feeReserve = 2L, expiryEpochSeconds = 2_000L)
        val cached = CachedMaxMeltQuote(
            request = "alice@example.com",
            amount = 498L,
            mintUrl = "https://mint.example/",
            quote = quote,
        )

        assertTrue(
            cached.matches(
                request = "alice@example.com",
                amount = 498L,
                mintUrl = "https://mint.example",
                nowEpochSeconds = 1_999L,
            ),
        )
        assertFalse(
            "Expired quote must not be reused",
            cached.matches(
                request = "alice@example.com",
                amount = 498L,
                mintUrl = "https://mint.example",
                nowEpochSeconds = 2_001L,
            ),
        )
        assertFalse(
            "Edited or fiat-rounded amount must not reuse a quote for a different amount",
            cached.matches(
                request = "alice@example.com",
                amount = 490L,
                mintUrl = "https://mint.example",
                nowEpochSeconds = 1_999L,
            ),
        )
        assertFalse(
            "Switched mint must not reuse the previous mint's quote",
            cached.matches(
                request = "alice@example.com",
                amount = 498L,
                mintUrl = "https://other-mint.example",
                nowEpochSeconds = 1_999L,
            ),
        )
        assertFalse(
            "Different recipient must not reuse the previous quote",
            cached.matches(
                request = "bob@example.com",
                amount = 498L,
                mintUrl = "https://mint.example",
                nowEpochSeconds = 1_999L,
            ),
        )
        val paidCached = CachedMaxMeltQuote(
            request = "alice@example.com",
            amount = 498L,
            mintUrl = "https://mint.example",
            quote = fakeQuote(
                id = "q-paid",
                amount = 498L,
                feeReserve = 2L,
                state = MeltQuoteState.Paid,
                expiryEpochSeconds = 2_000L,
            ),
        )
        assertFalse(
            "Only unpaid quotes may be reused",
            paidCached.matches(
                request = "alice@example.com",
                amount = 498L,
                mintUrl = "https://mint.example",
                nowEpochSeconds = 1_999L,
            ),
        )
    }
}
