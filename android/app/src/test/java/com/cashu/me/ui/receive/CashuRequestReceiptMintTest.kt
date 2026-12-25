package com.cashu.me.ui.receive

import com.cashu.me.model.CashuRequest
import com.cashu.me.model.CashuRequestPayment
import com.cashu.me.model.MintInfo
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.requests.CashuRequestPersistence
import com.cashu.me.requests.CashuRequestStore
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CashuRequestReceiptMintTest {
    private val mints = listOf(
        MintInfo(url = "https://first.example", name = "First Mint"),
        MintInfo(url = "https://second.example", name = "Second Mint"),
    )

    @Test
    fun `nostr payment recorded under its event id names the mint it carries`() {
        val name = receiptMintName(
            payment = payment("nostr-event-id", mintUrl = "https://second.example/"),
            transactions = listOf(transaction("cdk-transaction-id", "https://second.example")),
            nfcSettlementMint = null,
            requestMints = emptyList(),
            mints = mints,
        )
        assertEquals("Second Mint", name)
    }

    @Test
    fun `payment mint wins over transaction, nfc and request mints`() {
        val name = receiptMintName(
            payment = payment("paid", mintUrl = "https://second.example"),
            transactions = listOf(transaction("paid", "https://first.example")),
            nfcSettlementMint = "https://first.example",
            requestMints = listOf("https://first.example"),
            mints = mints,
        )
        assertEquals("Second Mint", name)
    }

    @Test
    fun `falls back to the transaction, then nfc settlement, then the only request mint`() {
        assertEquals("Second Mint", receiptMintName(
            payment("paid"), listOf(transaction("paid", "https://second.example")),
            null, listOf("https://first.example", "https://second.example"), mints,
        ))
        assertEquals("Second Mint", receiptMintName(
            payment("paid"), emptyList(), "https://second.example", emptyList(), mints,
        ))
        assertEquals("First Mint", receiptMintName(
            payment("paid"), emptyList(), null, listOf("https://first.example"), mints,
        ))
    }

    @Test
    fun `unknown mint shows its host, like iOS`() {
        assertEquals("unknown.example", receiptMintName(
            payment("paid", mintUrl = "https://unknown.example/"), emptyList(), null, emptyList(), mints,
        ))
    }

    @Test
    fun `blank mint urls count as unknown and hide the row`() {
        assertEquals("First Mint", receiptMintName(
            payment("paid", mintUrl = "  "), listOf(transaction("paid", "")),
            " ", listOf("https://first.example"), mints,
        ))
        assertNull(receiptMintName(
            payment("paid", mintUrl = ""), listOf(transaction("paid", "\n")), "", listOf(" "), mints,
        ))
    }

    @Test
    fun `row is left out when no source names the mint`() {
        assertNull(receiptMintName(payment("paid"), emptyList(), null, emptyList(), mints))
        assertNull(receiptMintName(
            payment("paid"), listOf(transaction("other", "https://first.example")),
            null, listOf("https://first.example", "https://second.example"), mints,
        ))
    }

    @Test
    fun `payments stored without a mint still decode`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString(
            CashuRequestPayment.serializer(),
            """{"transactionId":"old","amount":21,"receivedAtEpochMillis":1}""",
        )
        assertEquals("old", legacy.transactionId)
        assertNull(legacy.mintUrl)
        val recorded = payment("new", mintUrl = "https://second.example")
        assertEquals(
            recorded,
            json.decodeFromString(CashuRequestPayment.serializer(), json.encodeToString(CashuRequestPayment.serializer(), recorded)),
        )
    }

    @Test
    fun `store records the mint on attach and from quote transactions`() {
        val persistence = object : CashuRequestPersistence {
            var requests: List<CashuRequest> = emptyList()
            override var currentCashuRequestId: String? = null
            override fun loadCashuRequests() = requests
            override fun saveCashuRequests(requests: List<CashuRequest>) { this.requests = requests }
        }
        val store = CashuRequestStore(persistence)
        val request = store.createNew(encoded = "creqAmint")
        store.attachPayment(request.id, "nostr-event-id", 21, mintUrl = "https://second.example")
        store.upsertQuoteIntent(
            id = "offer", quoteId = "quote", quoteKind = "bolt12", amount = null, unit = "sat",
            mints = listOf("https://first.example"), memo = null, encoded = "lno1offer",
        )
        store.reconcileIncomingQuotePayments(
            listOf(transaction("quote-payment", "https://first.example").copy(quoteId = "quote")),
        )
        val reloaded = CashuRequestStore(persistence)
        assertEquals("https://second.example", reloaded.request(request.id)?.receivedPayments?.single()?.mintUrl)
        assertEquals("https://first.example", reloaded.request("offer")?.receivedPayments?.single()?.mintUrl)
    }

    private fun payment(id: String, mintUrl: String? = null) = CashuRequestPayment(
        transactionId = id,
        amount = 21,
        receivedAtEpochMillis = 1,
        mintUrl = mintUrl,
    )

    private fun transaction(id: String, mintUrl: String?) = WalletTransaction(
        id = id,
        amount = 21,
        type = TransactionType.Incoming,
        kind = TransactionKind.Ecash,
        dateEpochMillis = 1,
        status = TransactionStatus.Completed,
        mintUrl = mintUrl,
    )
}
