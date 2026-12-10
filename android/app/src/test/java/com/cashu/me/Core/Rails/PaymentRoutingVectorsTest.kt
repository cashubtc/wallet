package com.cashu.me.Core.Rails

import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared contract vectors (`CI/fixtures/payment-routing-vectors.json`,
 * docs/product/onchain-wallet.md §1 "Network" and §7), loaded from the repo
 * and passed unchanged. iOS runs the same file.
 */
class PaymentRoutingVectorsTest {

    private val fixture: JsonObject by lazy {
        Json.parseToJsonElement(vectorsFile().readText()).jsonObject
    }

    @Test
    fun `the fixture is the version these tests read`() {
        assertEquals(1, fixture.getValue("version").jsonPrimitive.int)
        assertTrue(routingVectors().isNotEmpty())
        assertTrue(networkVectors().isNotEmpty())
    }

    @Test
    fun `every routing vector plans as expected through PaymentRouter`() = runBlocking {
        val destination = PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
        for (vector in routingVectors()) {
            val name = vector.getValue("name").jsonPrimitive.content
            val rails = vector.getValue("rails").jsonArray.map { VectorRail(it.jsonObject) }
            val preference = privacy(vector.getValue("preference").jsonPrimitive.content)
            val plan = PaymentRouter { rails }.plan(destination, amountSat = AmountSat, preference = preference)
            val expected = vector.getValue("expected").jsonObject

            assertEquals(name, expected.getValue("selected").jsonPrimitive.contentOrNull, plan.selected?.railId?.raw)
            assertEquals(name, expected.getValue("payable").jsonPrimitive.boolean, plan.payable)
            assertEquals(name, expected.getValue("switch").jsonPrimitive.content, switchName(plan.privacySwitch))
            assertEquals(name, expected.getValue("note").jsonPrimitive.content, noteName(plan.note))
            // Send pays exactly the selected quote, and only when payable.
            assertEquals(name, plan.payable, plan.selectedQuote != null)
            // §7 step 1: a rail that can't pay, or isn't available, is never quoted.
            rails.filterNot { it.available && it.pays }.forEach { rail ->
                assertEquals("$name: ${rail.id.raw} quoted", 0, rail.quotes)
            }
            rails.filter { it.available && it.pays }.forEach { rail ->
                assertEquals("$name: ${rail.id.raw} quoted once", 1, rail.quotes)
            }
        }
    }

    @Test
    fun `every routing vector decides the same through the pure decision`() {
        for (vector in routingVectors()) {
            val name = vector.getValue("name").jsonPrimitive.content
            val candidates = vector.getValue("rails").jsonArray.map { VectorRail(it.jsonObject) }
                .filter { it.available && it.pays }
                .map { RouteOption(it.id, it.privacy, it.result) }
            val decision = RouteDecision.decide(privacy(vector.getValue("preference").jsonPrimitive.content), candidates)
            val expected = vector.getValue("expected").jsonObject
            assertEquals(name, expected.getValue("selected").jsonPrimitive.contentOrNull, decision.selected?.railId?.raw)
            assertEquals(name, expected.getValue("payable").jsonPrimitive.boolean, decision.payable)
            assertEquals(name, expected.getValue("switch").jsonPrimitive.content, switchName(decision.privacySwitch))
            assertEquals(name, expected.getValue("note").jsonPrimitive.content, noteName(decision.note))
        }
    }

    @Test
    fun `every network vector detects as expected`() {
        for (vector in networkVectors()) {
            val address = vector.getValue("address").jsonPrimitive.content
            val host = vector.getValue("host").jsonPrimitive.content
            val expected = vector.getValue("expected").let { if (it is JsonNull) null else it.jsonPrimitive.content }
            assertEquals("$address @ $host", expected, OnchainNetwork.detect(address, host)?.raw)
        }
    }

    @Test
    fun `flipping the switch re-decides the same quotes for the flipped preference`() = runBlocking {
        val both = routingVectors().first { it.getValue("name").jsonPrimitive.content == "Both can pay, private preferred" }
        val rails = both.getValue("rails").jsonArray.map { VectorRail(it.jsonObject) }
        val router = PaymentRouter { rails }
        val plan = router.plan(PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"), AmountSat, PaymentPrivacy.Private)
        assertTrue(plan.isPrivate)
        val flipped = router.replan(plan, plan.flippedPreference)
        assertEquals(PaymentRailID.Onchain, flipped.selected?.railId)
        assertFalse(flipped.isPrivate)
        assertEquals(PaymentPrivacy.Standard, flipped.preference)
        // No rail was asked again.
        rails.forEach { assertEquals(1, it.quotes) }
    }

    /** A rail as a vector describes it: capability, availability and one canned quote result. */
    private class VectorRail(json: JsonObject) : PaymentRail {
        override val id = PaymentRailID(json.getValue("id").jsonPrimitive.content)
        override val privacy = privacy(json.getValue("privacy").jsonPrimitive.content)
        val available = json.getValue("available").jsonPrimitive.boolean
        val pays = json.getValue("canPay").jsonPrimitive.boolean
        private val quoteJson: JsonElement? = json["quote"]
        var quotes = 0
            private set

        override val isAvailable: StateFlow<Boolean> = MutableStateFlow(available)
        override val balance: StateFlow<RailBalance> = MutableStateFlow(RailBalance.Zero)
        override val activity: StateFlow<List<RailActivity>> = MutableStateFlow(emptyList())
        override val sourceLabel = id.raw
        override fun canPay(destination: PaymentDestination) = pays
        override fun canReceive(kind: ReceiveKind) = false
        override suspend fun refresh() = Unit

        val result: RailQuoteResult
            get() {
                val quote = checkNotNull(quoteJson) { "${id.raw} has no quote in the vector" }.jsonObject
                return when (val kind = quote.getValue("result").jsonPrimitive.content) {
                    "quoted" -> {
                        val fee = quote.getValue("feeSat").jsonPrimitive.long
                        RailQuoteResult.Quoted(
                            RailQuote(id, privacy, AmountSat, fee, feeIsUpperBound = false, totalSat = AmountSat + fee, detail = VectorDetail),
                        )
                    }
                    "unaffordable" -> RailQuoteResult.Unaffordable(
                        availableSat = quote.getValue("availableSat").jsonPrimitive.long,
                        neededSat = AmountSat,
                    )
                    "failed" -> RailQuoteResult.Failed("failed")
                    else -> error("Unknown quote result $kind")
                }
            }

        override suspend fun quote(request: RailQuoteRequest): RailQuoteResult {
            quotes += 1
            return result
        }

        override suspend fun pay(quote: RailQuote): RailPaymentResult = error("Vectors never pay")
    }

    private object VectorDetail : RailQuoteDetail

    private fun routingVectors(): List<JsonObject> =
        fixture.getValue("routing").jsonObject.getValue("vectors").jsonArray.map { it.jsonObject }

    private fun networkVectors(): List<JsonObject> =
        fixture.getValue("network").jsonObject.getValue("vectors").jsonArray.map { it.jsonObject }

    private fun switchName(state: PrivacySwitchState) = when (state) {
        PrivacySwitchState.Hidden -> "hidden"
        PrivacySwitchState.Enabled -> "enabled"
        PrivacySwitchState.Disabled -> "disabled"
    }

    private fun noteName(note: RouteNote) = when (note) {
        RouteNote.None -> "none"
        RouteNote.KeepPrivateCannotPay -> "keepPrivateCannotPay"
        RouteNote.FellBackToPrivate -> "fellBackToPrivate"
        RouteNote.OtherSideCannotPay -> "otherSideCannotPay"
        RouteNote.NothingCanPay -> "nothingCanPay"
    }

    companion object {
        private const val AmountSat = 10_000L
        private const val FixturePath = "CI/fixtures/payment-routing-vectors.json"

        fun privacy(raw: String): PaymentPrivacy = when (raw) {
            "private" -> PaymentPrivacy.Private
            "standard" -> PaymentPrivacy.Standard
            else -> error("Unknown privacy $raw")
        }

        /**
         * The fixture at the repo root. Gradle runs unit tests from the module
         * directory (`android/app`), so it is two levels up; walking up from the
         * working directory also finds it from anywhere else in the checkout.
         */
        fun vectorsFile(): File {
            val start = File(System.getProperty("user.dir")).absoluteFile
            return generateSequence(start) { it.parentFile }
                .map { File(it, FixturePath) }
                .firstOrNull { it.isFile }
                ?: error("Cannot find $FixturePath above $start")
        }
    }
}
