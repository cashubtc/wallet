package com.cashu.me.ui.history

import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountFormatter
import com.cashu.me.model.CashuRequest
import com.cashu.me.model.CashuRequestPayment
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.ui.components.requestRowDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcRequestHistoryTest {
    @Test
    fun `nfc settlement appears once and request row shows net received`() {
        val transaction = WalletTransaction(
            id = "cdk-transaction",
            amount = 96,
            type = TransactionType.Incoming,
            kind = TransactionKind.Lightning,
            dateEpochMillis = 2,
            status = TransactionStatus.Completed,
            mintUrl = "https://active.example",
        )
        val request = CashuRequest(
            id = "request",
            encoded = "creqA",
            amount = 100,
            receivedPayments = listOf(
                CashuRequestPayment("cdk-transaction", amount = 96, receivedAtEpochMillis = 2),
            ),
        )

        val items = unifiedFiltered(
            transactions = listOf(transaction),
            requests = listOf(request),
            filter = com.cashu.me.history.HistoryFilter.All,
            query = "",
        )

        assertEquals(1, items.size)
        assertTrue(items.single() is HistoryItem.Req)
        val amount = requestRowDisplay(
            request = request,
            formatter = AmountFormatter(),
            display = AmountDisplayContext(),
        )
        assertEquals("96 sat", amount?.primary)
    }
}
