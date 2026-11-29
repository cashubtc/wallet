package com.cashu.me.Core

import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingMintQuoteTransactionsTest {
    @Test
    fun creditedOnchainDepositMatchesEquivalentTrackedMintUrl() {
        val rows = pendingMintQuoteTransactions(
            quotes = listOf(quote(amount = null, method = PaymentMethodKind.Onchain,
                state = MintQuoteState.Paid, amountPaid = 2_100).copy(mintUrl = "https://mint.example.com:443/")),
            trackedMintUrls = setOf("https://mint.example.com"),
            quoteIdsWithTransactions = emptySet(),
            timestamps = mutableMapOf(),
            nowEpochMillis = 1,
        )
        assertEquals(1, rows.size)
        assertEquals(2_100L, rows.single().amount)
        assertEquals(TransactionKind.Onchain, rows.single().kind)
        assertEquals(TransactionStatus.Pending, rows.single().status)
        assertEquals("https://mint.example.com:443/", rows.single().mintUrl)
    }

    @Test
    fun buildsPendingLightningRowsWithStableTimestamp() {
        val timestamps = mutableMapOf<String, Long>()

        val rows = pendingMintQuoteTransactions(
            quotes = listOf(quote(id = "quote-1", amount = 21, unit = "usd")),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(),
            timestamps = timestamps,
            nowEpochMillis = 1_700_000_000_000,
        )

        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals("quote-1", row.id)
        assertEquals(21L, row.amount)
        assertEquals(TransactionType.Incoming, row.type)
        assertEquals(TransactionKind.Lightning, row.kind)
        assertEquals(TransactionStatus.Pending, row.status)
        assertTrue(row.isUnpaidInvoice)
        assertEquals("lnbc1quote", row.invoice)
        assertEquals("usd", row.unit)
        assertEquals(1_700_000_000_000L, row.dateEpochMillis)
        assertEquals(1_700_000_000_000L, timestamps["quote-1"])

        val secondRows = pendingMintQuoteTransactions(
            quotes = listOf(quote(id = "quote-1", amount = 21, unit = "usd")),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(),
            timestamps = timestamps,
            nowEpochMillis = 1_800_000_000_000,
        )
        assertEquals(1_700_000_000_000L, secondRows.single().dateEpochMillis)
    }

    @Test
    fun marksIssuedQuotesCompletedAndUsesPaidAmountFallback() {
        val rows = pendingMintQuoteTransactions(
            quotes = listOf(
                quote(
                    amount = null,
                    state = MintQuoteState.Issued,
                    amountPaid = 42,
                    amountIssued = 42,
                ),
            ),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(),
            timestamps = mutableMapOf(),
            nowEpochMillis = 1,
        )

        assertEquals(42L, rows.single().amount)
        assertEquals(TransactionStatus.Completed, rows.single().status)
        assertFalse(rows.single().isUnpaidInvoice)
    }

    @Test
    fun expiresUnpaidBolt11InvoicesPastExpiry() {
        val nowMillis = 1_700_000_000_000L
        val nowSeconds = nowMillis / 1000

        fun rowFor(quote: MintQuoteInfo) = pendingMintQuoteTransactions(
            quotes = listOf(quote),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(),
            timestamps = mutableMapOf(),
            nowEpochMillis = nowMillis,
        ).single()

        val expired = rowFor(quote(expiryEpochSeconds = nowSeconds - 1))
        assertEquals(TransactionStatus.Expired, expired.status)
        assertTrue(expired.isUnpaidInvoice)

        val live = rowFor(quote(expiryEpochSeconds = nowSeconds + 60))
        assertEquals(TransactionStatus.Pending, live.status)
        assertTrue(live.isUnpaidInvoice)

        // Paid before expiry stays mintable (NUT-04): Pending, titled as received.
        val paid = rowFor(quote(state = MintQuoteState.Paid, amountPaid = 10, expiryEpochSeconds = nowSeconds - 1))
        assertEquals(TransactionStatus.Pending, paid.status)
        assertFalse(paid.isUnpaidInvoice)

        // No expiry recorded (null or 0 sentinel) means the invoice never expires.
        assertEquals(TransactionStatus.Pending, rowFor(quote(expiryEpochSeconds = null)).status)
        assertEquals(TransactionStatus.Pending, rowFor(quote(expiryEpochSeconds = 0)).status)

        // A funded address stays mintable past expiry.
        val onchain = rowFor(quote(method = PaymentMethodKind.Onchain, amountPaid = 10, expiryEpochSeconds = nowSeconds - 1))
        assertEquals(TransactionStatus.Pending, onchain.status)
        assertFalse(onchain.isUnpaidInvoice)

        // An address nothing reached before its expiry lapses like an unpaid invoice.
        val unfunded = rowFor(quote(amount = null, method = PaymentMethodKind.Onchain, expiryEpochSeconds = nowSeconds - 1))
        assertEquals(TransactionStatus.Expired, unfunded.status)
        assertTrue(unfunded.isUnfundedAddress)
        assertFalse(TransactionDisplay.showsQr(unfunded))
        val liveAddress = rowFor(quote(amount = null, method = PaymentMethodKind.Onchain, expiryEpochSeconds = nowSeconds + 60))
        assertEquals(TransactionStatus.Pending, liveAddress.status)
        assertTrue(TransactionDisplay.showsQr(liveAddress))
    }

    @Test
    fun suppressesReusableBolt12QuotesAlreadySurfacedByCdkTransactions() {
        val rows = pendingMintQuoteTransactions(
            quotes = listOf(
                quote(
                    id = "bolt12-quote",
                    method = PaymentMethodKind.Bolt12,
                    amountPaid = 30,
                    amountIssued = 30,
                ),
            ),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = setOf("bolt12-quote"),
            timestamps = mutableMapOf(),
            nowEpochMillis = 1,
        )

        assertTrue(rows.isEmpty())
    }

    @Test
    fun suppressesAnyQuoteOnceCdkOwnsATransactionForIt() {
        // An in-flight mint surfaces a Pending CDK transaction carrying the
        // quote id; the quote-backed row would only duplicate it.
        val rows = pendingMintQuoteTransactions(
            quotes = listOf(
                quote(
                    id = "bolt11-quote",
                    method = PaymentMethodKind.Bolt11,
                    state = MintQuoteState.Paid,
                    amountPaid = 21,
                ),
            ),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = setOf("bolt11-quote"),
            timestamps = mutableMapOf(),
            nowEpochMillis = 1,
        )

        assertTrue(rows.isEmpty())
    }

    @Test
    fun prefersCdkUpdatedAtOverLocalFirstSeenTimestamps() {
        val timestamps = mutableMapOf<String, Long>()

        val rows = pendingMintQuoteTransactions(
            quotes = listOf(
                quote(id = "quote-1", amount = 21).copy(updatedAtEpochSeconds = 1_600_000_000),
            ),
            trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(),
            timestamps = timestamps,
            nowEpochMillis = 1_700_000_000_000,
        )

        assertEquals(1_600_000_000_000L, rows.single().dateEpochMillis)
        // A quote with a CDK timestamp never touches the local fallback map.
        assertTrue(timestamps.isEmpty())
    }

    @Test
    fun detectsPendingMintQuoteRows() {
        assertTrue(
            isPendingMintQuoteTransaction(
                transaction(kind = TransactionKind.Onchain, status = TransactionStatus.Pending, invoice = "bc1q"),
            ),
        )
        assertFalse(
            isPendingMintQuoteTransaction(
                transaction(kind = TransactionKind.Ecash, status = TransactionStatus.Pending, invoice = "cashu"),
            ),
        )
        assertFalse(
            isPendingMintQuoteTransaction(
                transaction(kind = TransactionKind.Lightning, status = TransactionStatus.Completed, invoice = "lnbc"),
            ),
        )
    }

    @Test
    fun prunesTimestampsForMissingQuoteRows() {
        val kept = transaction(
            id = "kept",
            quoteId = "quote-kept",
            kind = TransactionKind.Lightning,
            status = TransactionStatus.Pending,
            invoice = "lnbc",
        )
        val timestamps = mapOf("quote-kept" to 10L, "old" to 20L)

        assertEquals(mapOf("quote-kept" to 10L), pruneMintQuoteTimestamps(listOf(kept), timestamps))
    }

    @Test
    fun amountlessOnchainDepositAppearsAtZeroConfirmationsAndStaysPendingUntilIssued() {
        val deposit = quote(amount = null, method = PaymentMethodKind.Onchain)
        val observation = OnchainPaymentObservation("txid", 42, false, null)
        fun rows(q: MintQuoteInfo = deposit, observed: Boolean = true, owned: Boolean = false) =
            pendingMintQuoteTransactions(
                quotes = listOf(q), trackedMintUrls = setOf(MintUrl),
                quoteIdsWithTransactions = if (owned) setOf(q.id) else emptySet(),
                timestamps = mutableMapOf(), nowEpochMillis = 1,
                onchainObservations = if (observed) mapOf(q.id to observation) else emptyMap(),
            )

        val unfunded = rows(observed = false).single()
        assertTrue(unfunded.isUnfundedAddress)
        assertEquals("Bitcoin address", TransactionDisplay.title(unfunded))
        assertEquals(0L, unfunded.amount)
        assertEquals(TransactionStatus.Pending, unfunded.status)
        assertEquals("Waiting for deposit", unfunded.statusNote)
        assertTrue(recentPaymentTransactions(listOf(unfunded), 5).isEmpty())
        // A requested amount is not evidence of funding.
        assertEquals(0L, rows(deposit.copy(amount = 100), observed = false).single().amount)
        val pending = rows().single()
        assertFalse(pending.isUnfundedAddress)
        assertEquals("Receiving Bitcoin", TransactionDisplay.title(pending))
        assertEquals("Pending", TransactionDisplay.rowSubtitle(pending, "Now"))
        assertEquals(com.cashu.me.Core.OnchainDepositStatus.InMempool(42), pending.onchainDeposit)
        assertEquals(42L, pending.amount)
        assertEquals(TransactionStatus.Pending, pending.status)
        assertEquals("txid", pending.preimage)
        assertEquals("Pending", pending.statusNote)
        assertEquals(listOf(pending), recentPaymentTransactions(rows(), 5))
        // Offline, the last reload's stage stands.
        fun offline(previous: WalletTransaction) = pendingMintQuoteTransactions(
            quotes = listOf(deposit), trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(), timestamps = mutableMapOf(), nowEpochMillis = 1,
            previousTransactions = listOf(previous),
        ).single()
        val confirming = com.cashu.me.Core.OnchainDepositStatus.Confirming(42, 2)
        assertEquals(confirming, offline(pending.copy(onchainDeposit = confirming)).onchainDeposit)
        assertEquals("Pending", offline(pending.copy(onchainDeposit = confirming)).statusNote)
        assertEquals("Pending", offline(pending.copy(onchainDeposit = null, statusNote = "Payment detected on-chain")).statusNote)
        // A credited deposit whose ecash keeps failing reads Retrying.
        val retrying = pendingMintQuoteTransactions(
            quotes = listOf(deposit.copy(amountPaid = 42)), trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(), timestamps = mutableMapOf(), nowEpochMillis = 1,
            retryStates = mapOf(deposit.id to com.cashu.me.Models.MintQuoteRetryState.RetryScheduled),
        ).single()
        assertEquals("Pending", retrying.statusNote)
        assertEquals(com.cashu.me.Core.OnchainDepositStatus.Retrying(42, needsAttention = false), retrying.onchainDeposit)
        val cached = pendingMintQuoteTransactions(
            quotes = listOf(deposit), trackedMintUrls = setOf(MintUrl),
            quoteIdsWithTransactions = emptySet(), timestamps = mutableMapOf(), nowEpochMillis = 1,
            previousTransactions = listOf(pending),
        ).single()
        assertEquals(42L, cached.amount)
        assertEquals("txid", cached.preimage)
        assertEquals(TransactionStatus.Pending, cached.status)
        assertEquals(42L, rows(deposit.copy(amount = 0)).single().amount)
        assertEquals(TransactionStatus.Completed, rows(deposit.copy(amountPaid = 42, amountIssued = 42)).single().status)
        assertTrue(rows(owned = true).isEmpty())
    }

    private fun quote(
        id: String = "quote",
        amount: Long? = 10,
        method: PaymentMethodKind = PaymentMethodKind.Bolt11,
        state: MintQuoteState = MintQuoteState.Unpaid,
        amountPaid: Long = 0,
        amountIssued: Long = 0,
        unit: String = "sat",
        expiryEpochSeconds: Long? = null,
    ) = MintQuoteInfo(
        id = id,
        request = "lnbc1quote",
        amount = amount,
        paymentMethod = method,
        state = state,
        expiryEpochSeconds = expiryEpochSeconds,
        mintUrl = MintUrl,
        amountPaid = amountPaid,
        amountIssued = amountIssued,
        unit = unit,
    )

    private fun transaction(
        id: String = "tx",
        quoteId: String? = null,
        kind: TransactionKind,
        status: TransactionStatus,
        invoice: String?,
    ) = WalletTransaction(
        id = id,
        amount = 1,
        type = TransactionType.Incoming,
        kind = kind,
        dateEpochMillis = 1,
        status = status,
        invoice = invoice,
        quoteId = quoteId,
    )

    private companion object {
        const val MintUrl = "https://mint.example.com"
    }
}
