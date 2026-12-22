package com.cashu.me.ui.send

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class CashuRequestFeeEstimateTest {
    private val key = CashuRequestFeeEstimateKey(
        request = "creqA",
        amountSats = 21L,
        mintUrl = "https://mint.example",
    )

    @Test
    fun loadingReservesEstimateForTheCurrentPayment() {
        assertEquals(
            CashuRequestFeePresentation(
                value = "",
                loading = true,
                valueMonospaced = true,
            ),
            CashuRequestFeeEstimate.Loading(key).presentation { "$it sat" },
        )
    }

    @Test
    fun amountEntryReservesTheFeeRowBeforeAnAmountExists() {
        assertEquals(
            CashuRequestFeePresentation(value = "—"),
            CashuRequestFeeEstimate.Unrequested.amountEntryPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
    }

    @Test
    fun reviewNamesTheNetworkFeeForAcquireAndPayInsteadOfUnavailable() {
        assertEquals(
            CashuRequestFeePresentation(value = "Network fee"),
            CashuRequestFeeEstimate.Unrequested.reviewPresentation(
                usesNetworkRoute = true,
                formatAmount = { "$it sat" },
            ),
        )
        assertEquals(
            CashuRequestFeePresentation(value = "Unavailable"),
            CashuRequestFeeEstimate.Unavailable(key).reviewPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
        assertEquals(
            CashuRequestFeePresentation(value = "3 sat", valueMonospaced = true),
            CashuRequestFeeEstimate.Amount(key, sats = 3L).reviewPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
    }

    @Test
    fun reviewHasNoFeeRowOnlyOnceTheFeeIsKnownToBeZero() {
        assertNull(
            CashuRequestFeeEstimate.NoFee(key).reviewPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
        // An estimate still loading is not "no fee": its row shows the skeleton.
        assertEquals(
            CashuRequestFeePresentation(value = "", loading = true, valueMonospaced = true),
            CashuRequestFeeEstimate.Loading(key).reviewPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
        assertEquals(
            CashuRequestFeePresentation(value = "3 sat", valueMonospaced = true),
            CashuRequestFeeEstimate.Amount(key, 3).reviewPresentation(
                usesNetworkRoute = false,
                formatAmount = { "$it sat" },
            ),
        )
        // Funding the mint first always carries a Lightning fee, named before it is known.
        assertEquals(
            CashuRequestFeePresentation(value = "Network fee"),
            CashuRequestFeeEstimate.Loading(key).reviewPresentation(
                usesNetworkRoute = true,
                formatAmount = { "$it sat" },
            ),
        )
    }

    @Test
    fun amountEntryDescribesAcquireAndPayAsANetworkFee() {
        assertEquals(
            CashuRequestFeePresentation(value = "Network fee"),
            CashuRequestFeeEstimate.Amount(key, sats = 3L).amountEntryPresentation(
                usesNetworkRoute = true,
                formatAmount = { "$it sat" },
            ),
        )
    }

    @Test
    fun zeroFeeIsPresentedAsNoFeeOverTheKeypad() = runBlocking {
        val result = resolveCashuRequestFeeEstimate(key) { _, _ -> 0L }

        assertEquals(CashuRequestFeeEstimate.NoFee(key), result)
        assertEquals("No fee", result.presentation { "$it sat" }.value)
    }

    @Test
    fun nonzeroFeePreservesTheEstimatedAmount() = runBlocking {
        val result = resolveCashuRequestFeeEstimate(key) { amount, mintUrl ->
            assertEquals(21L, amount)
            assertEquals("https://mint.example", mintUrl)
            3L
        }

        assertEquals(CashuRequestFeeEstimate.Amount(key, 3L), result)
        assertEquals("3 sat", result.presentation { "$it sat" }.value)
    }

    @Test
    fun estimationFailureIsUnavailableAndNeverZero() = runBlocking {
        val result = resolveCashuRequestFeeEstimate(key) { _, _ ->
            throw IOException("mint unavailable")
        }

        assertEquals(CashuRequestFeeEstimate.Unavailable(key), result)
        assertEquals("Unavailable", result.presentation { "$it sat" }.value)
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
