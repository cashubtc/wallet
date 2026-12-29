package com.cashu.me.Core.NfcReceive

import com.cashu.me.Core.CDK.ForeignNfcSettlement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaimedForeignPaymentTest {
    private val claimed = ClaimedForeignPayment(
        amount = 20L,
        transactionId = "claim-tx",
        fee = 1L,
        sourceMintUrl = SOURCE,
    )

    @Test
    fun `a payment that was moved is reported at the settlement mint`() = runBlocking {
        val moved = ForeignNfcSettlement(19L, "target-tx", 2L, SOURCE, TARGET)

        val settled = settleClaimedForeignPayment(claimed, TARGET) { onSourcePaid ->
            onSourcePaid(19L)
            moved
        }

        assertEquals(moved, settled)
    }

    @Test
    fun `a payment that could not be moved was still received, at its own mint`() = runBlocking {
        val settled = settleClaimedForeignPayment(claimed, TARGET) { error("no route") }

        assertEquals(ForeignNfcSettlement(20L, "claim-tx", 1L, SOURCE, SOURCE), settled)
    }

    @Test
    fun `a payment the settlement mint has not credited yet was still received, and is on its way there`() = runBlocking {
        val settled = settleClaimedForeignPayment(claimed, TARGET) { onSourcePaid ->
            onSourcePaid(18L)
            error("not credited yet")
        }

        assertEquals(ForeignNfcSettlement(18L, "claim-tx", 1L, SOURCE, TARGET), settled)
    }

    @Test
    fun `cancellation is passed on`() = runBlocking {
        val result = runCatching {
            settleClaimedForeignPayment(claimed, TARGET) { throw CancellationException("closed") }
        }

        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    private companion object {
        const val SOURCE = "https://source.example"
        const val TARGET = "https://target.example"
    }
}
