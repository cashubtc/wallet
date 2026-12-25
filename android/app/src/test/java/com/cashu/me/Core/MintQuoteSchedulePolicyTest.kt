package com.cashu.me.Core

import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteRetryState
import com.cashu.me.Models.MintQuoteScheduleRecord
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MintQuoteSchedulePolicyTest {
    @Test
    fun `onchain deposits remain eligible after expiry and old schedules reopen`() {
        val pending = quote(PaymentMethodKind.Onchain, MintQuoteState.Pending, 0, 0)
            .copy(expiryEpochSeconds = 100)
        val record = MintQuoteSchedulePolicy.observed(null, pending, 101_000)
        assertFalse(record.isComplete)
        for (force in listOf(false, true)) {
            val selected = MintQuoteSchedulePolicy.select(
                listOf(pending.id), mapOf(pending.id to record), 700_000, force,
            )
            assertEquals(listOf(pending.id), selected.quoteIds)
        }

        val oldRecord = record.copy(isComplete = true, nextAttemptAtEpochMillis = Long.MAX_VALUE)
        val restored = MintQuoteSchedulePolicy.select(
            listOf(pending.id), mapOf(pending.id to oldRecord), 700_000, false,
            reopenedQuoteIds = setOf(pending.id),
        )
        assertEquals(listOf(pending.id), restored.quoteIds)
    }

    @Test
    fun `selecting a due failed quote does not postpone its retry`() {
        val record = MintQuoteSchedulePolicy.failed(null, 10_000, true, true)
        val selected = MintQuoteSchedulePolicy.select(
            listOf("quote"), mapOf("quote" to record), record.nextAttemptAtEpochMillis, false,
        )
        assertEquals(listOf("quote"), selected.quoteIds)
        assertTrue(MintQuoteSchedulePolicy.shouldAttempt(
            selected.records["quote"], record.nextAttemptAtEpochMillis, false,
        ))
    }

    @Test
    fun `passive sweeps are bounded and rotate fairly`() {
        val ids = (1..5).map { "quote-$it" }
        val first = MintQuoteSchedulePolicy.select(ids, emptyMap(), nowEpochMillis = 1_000, force = false)

        assertEquals(MintQuoteSchedulePolicy.PASSIVE_BATCH_LIMIT, first.quoteIds.size)

        val second = MintQuoteSchedulePolicy.select(ids, first.records, nowEpochMillis = 1_000, force = false)
        assertEquals(MintQuoteSchedulePolicy.PASSIVE_BATCH_LIMIT, second.quoteIds.size)
        assertTrue(first.quoteIds.intersect(second.quoteIds.toSet()).isEmpty())
    }

    @Test
    fun `a sweep leaves out watched quotes and keeps their backoff`() {
        val failed = MintQuoteSchedulePolicy.failed(null, 10_000, hadOutstandingPayment = true, isReusable = false)
        val selection = MintQuoteSchedulePolicy.select(
            listOf("a-watched", "b", "c"), mapOf("a-watched" to failed), failed.nextAttemptAtEpochMillis, false,
            watchedQuoteIds = setOf("a-watched"),
        )
        assertEquals(listOf("b", "c"), selection.quoteIds)
        assertEquals(failed, selection.records["a-watched"])
    }

    @Test
    fun `only a quote nothing more can happen to is complete`() {
        val ranOut = 200_000L
        fun isComplete(method: PaymentMethodKind, state: MintQuoteState, paid: Long, issued: Long) =
            MintQuoteSchedulePolicy.isComplete(quote(method, state, paid, issued).copy(expiryEpochSeconds = 100), ranOut)

        assertTrue(isComplete(PaymentMethodKind.Bolt11, MintQuoteState.Unpaid, 0, 0))
        assertFalse(isComplete(PaymentMethodKind.Bolt11, MintQuoteState.Paid, 21, 0))
        assertTrue(isComplete(PaymentMethodKind.Bolt11, MintQuoteState.Issued, 21, 21))
        assertFalse(isComplete(PaymentMethodKind.Onchain, MintQuoteState.Pending, 0, 0))
        assertFalse(isComplete(PaymentMethodKind.Onchain, MintQuoteState.Paid, 30, 21))
        assertTrue(isComplete(PaymentMethodKind.Onchain, MintQuoteState.Issued, 21, 21))
        assertFalse(isComplete(PaymentMethodKind.Bolt12, MintQuoteState.Issued, 21, 21))

        val open = quote(PaymentMethodKind.Bolt11, MintQuoteState.Unpaid, 0, 0)
        assertFalse(MintQuoteSchedulePolicy.isComplete(open.copy(expiryEpochSeconds = 201), ranOut))
        assertFalse(MintQuoteSchedulePolicy.isComplete(open.copy(expiryEpochSeconds = null), ranOut))
    }

    @Test
    fun `forced sweep bypasses due time but stays bounded`() {
        val ids = (1..30).map { "quote-$it" }
        val future = ids.associateWith {
            MintQuoteScheduleRecord(
                firstObservedAtEpochMillis = 1,
                nextAttemptAtEpochMillis = Long.MAX_VALUE - 1,
            )
        }

        assertTrue(
            MintQuoteSchedulePolicy.select(ids, future, 2_000, force = false).quoteIds.isEmpty(),
        )
        assertEquals(
            MintQuoteSchedulePolicy.FORCED_BATCH_LIMIT,
            MintQuoteSchedulePolicy.select(ids, future, 2_000, force = true).quoteIds.size,
        )
    }

    @Test
    fun `paid issuance failures become truthful needs-attention state`() {
        var record: MintQuoteScheduleRecord? = null
        repeat(3) {
            record = MintQuoteSchedulePolicy.failed(
                previous = record,
                nowEpochMillis = it * 10_000L,
                hadOutstandingPayment = true,
                isReusable = true,
            )
        }
        assertEquals(
            MintQuoteRetryState.RetryScheduled,
            MintQuoteSchedulePolicy.retryStatus(checkNotNull(record)).state,
        )

        record = MintQuoteSchedulePolicy.failed(
            previous = record,
            nowEpochMillis = 40_000,
            hadOutstandingPayment = true,
            isReusable = true,
        )
        assertEquals(
            MintQuoteRetryState.NeedsAttention,
            MintQuoteSchedulePolicy.retryStatus(checkNotNull(record)).state,
        )
        assertEquals(4, record!!.consecutiveFailures)
    }

    @Test
    fun `waiting failures back off without claiming a payment needs attention`() {
        val record = MintQuoteSchedulePolicy.failed(
            previous = null,
            nowEpochMillis = 10_000,
            hadOutstandingPayment = false,
            isReusable = true,
        )

        assertEquals(MintQuoteRetryState.None, MintQuoteSchedulePolicy.retryStatus(record).state)
        assertTrue(record.nextAttemptAtEpochMillis > 10_000)
    }

    @Test
    fun `failure counter saturates without overflowing`() {
        val saturated = MintQuoteSchedulePolicy.failed(
            previous = MintQuoteScheduleRecord(
                firstObservedAtEpochMillis = 1,
                consecutiveFailures = Int.MAX_VALUE,
                hadOutstandingPayment = true,
            ),
            nowEpochMillis = 10_000,
            hadOutstandingPayment = true,
            isReusable = true,
        )

        assertEquals(Int.MAX_VALUE, saturated.consecutiveFailures)
        assertEquals(
            MintQuoteRetryState.NeedsAttention,
            MintQuoteSchedulePolicy.retryStatus(saturated).state,
        )
    }

    @Test
    fun `reusable quote remains scheduled after issuance catches up`() {
        val record = MintQuoteSchedulePolicy.observed(
            previous = null,
            quote = quote(
                method = PaymentMethodKind.Bolt12,
                state = MintQuoteState.Issued,
                paid = 21,
                issued = 21,
            ),
            nowEpochMillis = 1_000,
        )

        assertTrue(record.isReusable)
        assertFalse(record.isComplete)
        assertTrue(record.nextAttemptAtEpochMillis > 1_000)
    }

    @Test
    fun `settled one-shot quote leaves the scheduler`() {
        val record = MintQuoteSchedulePolicy.observed(
            previous = null,
            quote = quote(
                method = PaymentMethodKind.Bolt11,
                state = MintQuoteState.Issued,
                paid = 21,
                issued = 21,
            ),
            nowEpochMillis = 1_000,
        )

        assertTrue(record.isComplete)
        assertEquals(
            emptyList<String>(),
            MintQuoteSchedulePolicy.select(
                quoteIds = listOf("quote"),
                existing = mapOf("quote" to record),
                nowEpochMillis = Long.MAX_VALUE,
                force = true,
            ).quoteIds,
        )
    }

    private fun quote(
        method: PaymentMethodKind,
        state: MintQuoteState,
        paid: Long,
        issued: Long,
    ) = MintQuoteInfo(
        id = "quote",
        request = "request",
        amount = paid,
        paymentMethod = method,
        state = state,
        expiryEpochSeconds = null,
        amountPaid = paid,
        amountIssued = issued,
    )
}
