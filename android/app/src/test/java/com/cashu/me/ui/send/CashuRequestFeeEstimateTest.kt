package com.cashu.me.ui.send

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class CashuRequestFeeEstimateTest {
    private val key = CashuRequestFeeEstimateKey(
        request = "creqA",
        amountSats = 21L,
        mintUrl = "https://mint.example",
    )

    private fun CashuRequestFeeEstimate.cost(usesNetworkRoute: Boolean = false, amountSats: Long = 21) =
        cost(usesNetworkRoute, amountSats) { "$it sat" }

    @Test
    fun aFeeBeingWorkedOutIsSaidOverTheButton() {
        assertEquals(
            PaymentCost("Checking the fee…", isPending = true),
            CashuRequestFeeEstimate.Loading(key).cost(),
        )
    }

    @Test
    fun nothingIsSaidBeforeThereIsAnAmountToPrice() {
        assertEquals(PaymentCost(text = null), CashuRequestFeeEstimate.Unrequested.cost())
    }

    @Test
    fun fundingTheMintFirstAlwaysSaysThereWillBeANetworkFee() {
        // It is known only once the money has moved, whatever the estimate says.
        for (estimate in listOf(
            CashuRequestFeeEstimate.Unrequested,
            CashuRequestFeeEstimate.Loading(key),
            CashuRequestFeeEstimate.NoFee(key),
            CashuRequestFeeEstimate.Amount(key, sats = 3L),
        )) {
            assertEquals(PaymentCost("Plus a network fee"), estimate.cost(usesNetworkRoute = true))
        }
    }

    @Test
    fun onlyAFeeKnownToBeZeroIsLeftOut() = runBlocking {
        val none = resolveCashuRequestFeeEstimate(key) { _, _ -> 0L }

        assertEquals(CashuRequestFeeEstimate.NoFee(key), none)
        assertEquals(PaymentCost(text = null), none.cost())
        assertEquals(PaymentCost("Fee unavailable"), CashuRequestFeeEstimate.Unavailable(key).cost())
    }

    @Test
    fun aRealFeeIsSaidWithItsTotal() = runBlocking {
        val result = resolveCashuRequestFeeEstimate(key) { amount, mintUrl ->
            assertEquals(21L, amount)
            assertEquals("https://mint.example", mintUrl)
            3L
        }

        assertEquals(CashuRequestFeeEstimate.Amount(key, 3L), result)
        // The mint's own charge, so not a network fee.
        assertEquals(PaymentCost("3 sat fee, 24 sat in total"), result.cost())
        // A total that can't be added up isn't invented.
        assertEquals(PaymentCost("3 sat fee"), result.cost(amountSats = Long.MAX_VALUE))
    }

    @Test
    fun estimationFailureIsUnavailableAndNeverZero() = runBlocking {
        val result = resolveCashuRequestFeeEstimate(key) { _, _ ->
            throw IOException("mint unavailable")
        }

        assertEquals(CashuRequestFeeEstimate.Unavailable(key), result)
        assertEquals(SendPaymentFee.Unavailable, result.paymentFee(usesNetworkRoute = false))
    }

    @Test
    fun staleResultCannotReplaceNewRequestLoadingState() {
        val nextKey = key.copy(request = "creqB", amountSats = 34L)
        val current = CashuRequestFeeEstimate.Loading(nextKey)
        val stale = CashuRequestFeeEstimate.Amount(key, 3L)

        assertEquals(current, current.acceptIfCurrent(stale))
    }

    @Test
    fun cancellationIsPropagatedInsteadOfBecomingUnavailable() {
        try {
            runBlocking {
                resolveCashuRequestFeeEstimate(key) { _, _ ->
                    throw CancellationException("route changed")
                }
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // Expected: LaunchedEffect owns cancellation and starts the new key.
        }
    }
}
