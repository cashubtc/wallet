package com.cashu.me.ui.history

import com.cashu.me.Core.HistoryFilter
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryTimelineTest {
    @Test
    fun filtersTransactionsByStatus() {
        val transactions = listOf(
            transaction("pending", TransactionStatus.Pending),
            transaction("completed", TransactionStatus.Completed),
            transaction("failed", TransactionStatus.Failed),
            transaction("expired", TransactionStatus.Expired),
        )

        assertEquals(
            listOf("tx:pending", "tx:completed", "tx:failed", "tx:expired"),
            timeline(transactions, filter = HistoryFilter.All),
        )
        assertEquals(listOf("tx:pending"), timeline(transactions, filter = HistoryFilter.Pending))
        assertEquals(listOf("tx:completed"), timeline(transactions, filter = HistoryFilter.Completed))
    }

    @Test
    fun aRequestIsPendingUntilItsFirstPayment() {
        val requests = listOf(
            request("waiting"),
            request("paid", payments = listOf(payment("payment"))),
        )

        assertEquals(listOf("req:waiting", "req:paid"), timeline(requests = requests))
        assertEquals(listOf("req:waiting"), timeline(requests = requests, filter = HistoryFilter.Pending))
        assertEquals(listOf("req:paid"), timeline(requests = requests, filter = HistoryFilter.Completed))
    }

    @Test
    fun aRequestsPaymentsAreNotListedAgainAsTransactions() {
        val transactions = listOf(transaction("payment"), transaction("other"))
        val requests = listOf(request("paid", payments = listOf(payment("payment"))))

        for (filter in listOf(HistoryFilter.All, HistoryFilter.Completed)) {
            assertEquals(setOf("tx:other", "req:paid"), timeline(transactions, requests, filter).toSet())
        }
    }

    @Test
    fun aRepeatedTransactionIsListedOnce() {
        val transactions = listOf(transaction("same"), transaction("same"))

        assertEquals(listOf("tx:same"), timeline(transactions))
    }

    @Test
    fun ordersTransactionsAndRequestsNewestFirst() {
        val transactions = listOf(
            transaction("oldest", dateEpochMillis = 100),
            transaction("newest", dateEpochMillis = 500),
        )
        val requests = listOf(
            request("waiting", createdAtEpochMillis = 300),
            // Created first, but its latest payment is what dates the row.
            request(
                "paid",
                createdAtEpochMillis = 50,
                payments = listOf(payment("first", 200), payment("second", 400)),
            ),
        )

        assertEquals(
            listOf("tx:newest", "req:paid", "req:waiting", "tx:oldest"),
            timeline(transactions, requests),
        )
    }

    @Test
    fun groupsTheTimelineIntoDateBuckets() {
        // Thursday, so the week began on Monday the 18th.
        val today = LocalDate.of(2026, 5, 21)
        val sections = sections(
            today,
            LocalDate.of(2026, 5, 21),
            LocalDate.of(2026, 5, 20),
            LocalDate.of(2026, 5, 19),
            LocalDate.of(2026, 5, 18),
            LocalDate.of(2026, 5, 17),
            LocalDate.of(2026, 5, 1),
            LocalDate.of(2026, 4, 30),
        )

        assertEquals(
            listOf(
                "Today" to listOf("tx:2026-05-21"),
                "Yesterday" to listOf("tx:2026-05-20"),
                "This Week" to listOf("tx:2026-05-19", "tx:2026-05-18"),
                "This Month" to listOf("tx:2026-05-17", "tx:2026-05-01"),
                "Earlier" to listOf("tx:2026-04-30"),
            ),
            sections,
        )
    }

    @Test
    fun theWeekWinsOverTheMonthItStartedIn() {
        // Wednesday the 1st: Monday belongs to June but still to this week.
        val sections = sections(
            LocalDate.of(2026, 7, 1),
            LocalDate.of(2026, 6, 29),
            LocalDate.of(2026, 6, 28),
        )

        assertEquals(
            listOf("This Week" to listOf("tx:2026-06-29"), "Earlier" to listOf("tx:2026-06-28")),
            sections,
        )
    }

    @Test
    fun yesterdayWinsOverTheWeekAndMonthBeforeIt() {
        // Monday the 1st: yesterday is in neither this week nor this month.
        val sections = sections(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 5, 31), LocalDate.of(2026, 5, 30))

        assertEquals(
            listOf("Yesterday" to listOf("tx:2026-05-31"), "Earlier" to listOf("tx:2026-05-30")),
            sections,
        )
    }

    @Test
    fun aRequestIsGroupedByItsLatestPayment() {
        val today = LocalDate.of(2026, 5, 21)
        val request = request(
            "paid",
            createdAtEpochMillis = noon(LocalDate.of(2026, 1, 1)),
            payments = listOf(payment("payment", noon(today))),
        )
        val items = unifiedFiltered(emptyList(), listOf(request), HistoryFilter.All, query = "")

        assertEquals(listOf("Today"), groupHistoryItems(items, noon(today)).map { it.title })
    }

    @Test
    fun anEmptyTimelineHasNoSections() {
        assertEquals(emptyList<HistorySection>(), groupHistoryItems(emptyList(), nowEpochMillis = 0))
    }

    private fun timeline(
        transactions: List<WalletTransaction> = emptyList(),
        requests: List<CashuRequest> = emptyList(),
        filter: HistoryFilter = HistoryFilter.All,
    ): List<String> = unifiedFiltered(transactions, requests, filter, query = "").map { it.key }

    /** Section titles with the keys they hold, for one transaction at noon on each of [dates]. */
    private fun sections(today: LocalDate, vararg dates: LocalDate): List<Pair<String, List<String>>> {
        val transactions = dates.map { transaction(it.toString(), dateEpochMillis = noon(it)) }
        val items = unifiedFiltered(transactions, emptyList(), HistoryFilter.All, query = "")
        return groupHistoryItems(items, nowEpochMillis = noon(today)).map { section ->
            section.title to section.items.map { it.key }
        }
    }

    /** Noon where the test runs, because grouping reads dates in the device's time zone. */
    private fun noon(date: LocalDate): Long =
        date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun transaction(
        id: String,
        status: TransactionStatus = TransactionStatus.Completed,
        dateEpochMillis: Long = 1_000,
    ) = WalletTransaction(
        id = id,
        amount = 1,
        type = TransactionType.Incoming,
        kind = TransactionKind.Ecash,
        dateEpochMillis = dateEpochMillis,
        status = status,
    )

    private fun request(
        id: String,
        createdAtEpochMillis: Long = 1_000,
        payments: List<CashuRequestPayment> = emptyList(),
    ) = CashuRequest(
        id = id,
        encoded = "creqA-$id",
        createdAtEpochMillis = createdAtEpochMillis,
        receivedPayments = payments,
    )

    private fun payment(transactionId: String, receivedAtEpochMillis: Long = 1_000) = CashuRequestPayment(
        transactionId = transactionId,
        amount = 1,
        receivedAtEpochMillis = receivedAtEpochMillis,
    )
}
