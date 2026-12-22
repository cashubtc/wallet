package com.cashu.me.Core

import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Models.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CustomPaymentMethodTest {
    @get:Rule
    val icu = IcuDatePatternsRule()

    private val branch = requireNotNull(PaymentMethodKind.fromRaw("branch"))

    @Test
    fun identitiesRoundTripAsLegacyStringsAndRejectInvalidEndpoints() {
        for (raw in listOf("bolt11", "bolt12", "onchain", "branch", "bank_transfer", "test-v2")) {
            val method = requireNotNull(PaymentMethodKind.fromRaw(raw))
            assertEquals("\"$raw\"", Json.encodeToString(method))
            assertEquals(method, Json.decodeFromString<PaymentMethodKind>("\"$raw\""))
        }
        for (raw in listOf("", "../branch", "branch/path", "branch?unit=sat", "Branch", "branch\n", "a".repeat(33))) {
            assertNull(raw, PaymentMethodKind.fromRaw(raw))
        }
        assertEquals("_", PaymentMethodKind.fromRaw("_")?.displayName)
        assertEquals("Bank Transfer", PaymentMethodKind.fromRaw("bank_transfer")?.displayName)
        assertEquals(PaymentMethodKind.Bolt11, PaymentMethodKind.fromRaw("BOLT11"))
    }

    @Test
    fun customUnitsKeepWholeAmountsWithoutFractions() {
        val bux = CurrencyRegistry.currencyForMintUnit("bux")
        assertEquals(0, bux.decimals)
        assertEquals("100 BUX", CurrencyAmount(100, bux).formatted())
        assertEquals("10", UnitAmountEntry.appendSeparator("10", bux.decimals))
        assertEquals(100L, UnitAmountEntry.baseUnits("100", bux.decimals))
        assertEquals(150L, UnitAmountEntry.baseUnits("1.50", CurrencyRegistry.currencyForMintUnit("usd").decimals))
    }

    @Test
    fun capabilitiesKeepUnitLimitsNamesAndReportedEmptyAcrossPersistence() {
        val settings = AdvertisedPaymentMethod(branch, "bux", "Local cash", 10, 100)
        val mint = MintInfo(url = "https://mint.example", mintMethodSettings = listOf(settings), meltMethodSettings = emptyList())
        val restored = Json.decodeFromString<MintInfo>(Json.encodeToString(mint))
        assertEquals(listOf(branch), restored.mintMethods("bux"))
        assertTrue(restored.mintMethods("sat").isEmpty())
        assertTrue(restored.meltMethodSettings!!.isEmpty())
        assertEquals("Local cash", restored.methodName(branch, "bux"))
        assertEquals("Branch", settings.copy(name = "Bad\u0000name").displayName)
        assertFalse(settings.accepts(0)); assertFalse(settings.accepts(9))
        assertTrue(settings.accepts(10)); assertTrue(settings.accepts(100)); assertFalse(settings.accepts(101))
        assertEquals(listOf(PaymentMethodKind.Bolt11), Json.decodeFromString<MintInfo>("""{"url":"https://legacy.example"}""").mintMethods("sat"))
    }

    @Test
    fun customReceiptDetailsKeepMethodUnitAndProof() {
        val transaction = WalletTransaction("payment", 21, TransactionType.Outgoing, TransactionKind.Custom,
            1_000, status = TransactionStatus.Completed, preimage = "payment-proof", quoteId = "quote",
            paymentMethod = branch, unit = "bux")
        val rows = TransactionTechnicalDetails.sections(transaction).flatMap { it.rows }
        assertEquals("Branch", rows.first { it.label == "Method" }.value)
        assertEquals("21 BUX", rows.first { it.label == "Amount" }.value)
        assertEquals("payment-proof", rows.first { it.label == "Payment Proof" }.fullValue)
    }

    @Test
    fun partialIssuanceStaysPendingAndMonitoringReachesFullAmount() = runBlocking {
        val partial = MintQuoteInfo("quote", "opaque request", 100, paymentMethod = branch, state = MintQuoteState.Issued,
            expiryEpochSeconds = 1, mintUrl = "https://mint.example", amountPaid = 40, amountIssued = 40, unit = "bux")
        assertFalse(partial.hasSettledPayment)
        assertFalse(MintQuoteSchedulePolicy.observed(null, partial, 2_000).isComplete)
        val pending = pendingMintQuoteTransactions(listOf(partial), setOf("https://mint.example"), emptySet(), mutableMapOf(), 2_000).single()
        assertEquals(TransactionStatus.Pending, pending.status)
        assertEquals(60L, pending.amount)
        assertEquals(TransactionKind.Custom, pending.kind)
        assertEquals("bux", pending.unit)
        assertEquals("quote", pending.mintQuoteIdForStatusRefresh)
        assertEquals("quote", TransactionDisplay.liveReceiveQuoteId(pending))
        assertNull(TransactionDisplay.liveReceiveQuoteId(pending.copy(status = TransactionStatus.Completed)))
        assertEquals("quote", TransactionDisplay.qrContent(pending))
        assertEquals("Branch pending", TransactionDisplay.title(pending))
        var checks = 0
        FocusedMintQuoteMonitor().monitor("quote", refresh = {
            checks++
            if (checks == 1) partial else partial.copy(amountPaid = 100, amountIssued = 100)
        }, sleep = {})
        assertEquals(2, checks)
        assertTrue(MintQuoteSchedulePolicy.observed(null, partial.copy(amountPaid = 100, amountIssued = 100), 2_000).isComplete)
    }

    @Test
    fun customRemaindersIncludeUnissuedOverpaymentsAndDisappearWhenSettled() {
        for ((paid, issued, remaining) in listOf(Triple(70L, 70L, 30L), Triple(130L, 120L, 10L), Triple(100L, 100L, 0L))) {
            val quote = MintQuoteInfo("quote", "request", 100, paymentMethod = branch, state = MintQuoteState.Issued,
                expiryEpochSeconds = 1, mintUrl = "https://mint.example", amountPaid = paid, amountIssued = issued)
            val pending = pendingMintQuoteTransactions(listOf(quote), setOf("https://mint.example"), emptySet(), mutableMapOf(), 2_000)
            if (remaining == 0L) assertTrue(pending.isEmpty()) else {
                assertEquals(remaining, pending.single().amount)
                assertEquals(TransactionStatus.Pending, pending.single().status)
            }
        }
    }
}
