package com.cashu.me.ui.receive

import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.CashuRequestPayment
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.receive.CashuRequestChoice.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the Cashu Request page says about a request: which choices sit on
 * chips, and what is said in lines (iOS `CashuRequestInspectorTests`).
 */
class CashuRequestFactsTest {
    private val testnut = "https://testnut.cashu.space"

    private fun facts(
        request: CashuRequest,
        mints: List<MintInfo> = listOf(MintInfo(url = testnut, name = "Testnut")),
        transferActive: Boolean = false,
    ) = cashuRequestFacts(request, mints, transferActive) { "$it sat" }

    private fun CashuRequestFacts.choice(field: Field) = choices.firstOrNull { it.field == field }

    @Test
    fun anAnyAmountRequestOffersItsAmountThenItsMint() {
        val built = facts(CashuRequest(encoded = "creqA", mints = listOf(testnut)))

        assertEquals(listOf(Field.Amount, Field.Mint), built.choices.map { it.field })
        assertEquals("Set an amount", built.choice(Field.Amount)?.title)
        assertEquals(true, built.choice(Field.Amount)?.isPrompt)
        assertEquals("Testnut", built.choice(Field.Mint)?.title)
        // A chosen mint reads as its name.
        assertEquals(false, built.choice(Field.Mint)?.isPrompt)
        // Sats go without saying.
        assertNull(built.line)
        assertNull(built.description)
        assertNull(built.received)
    }

    @Test
    fun aFixedAmountIsFormatted() {
        val amount = facts(CashuRequest(encoded = "creqA", amount = 21, mints = listOf(testnut))).choice(Field.Amount)

        assertEquals("21 sat", amount?.title)
        assertEquals(false, amount?.isPrompt)
    }

    @Test
    fun aZeroAmountIsNoAmount() {
        val amount = facts(CashuRequest(encoded = "creqA", amount = 0, mints = listOf(testnut))).choice(Field.Amount)

        assertEquals("Set an amount", amount?.title)
        assertEquals(true, amount?.isPrompt)
    }

    @Test
    fun aRequestWithoutAMintAsksForOne() {
        val mint = facts(CashuRequest(encoded = "creqA")).choice(Field.Mint)

        assertEquals("Choose a mint", mint?.title)
        assertEquals(true, mint?.isPrompt)
    }

    @Test
    fun anUnknownMintFallsBackToItsAddress() {
        val built = facts(CashuRequest(encoded = "creqA", mints = listOf("https://mint.example.com/Bitcoin")))

        assertEquals("mint.example.com/Bitcoin", built.choice(Field.Mint)?.title)
    }

    @Test
    fun theUnitIsAChoiceOnlyWhenTheMintHasSeveral() {
        val mints = listOf(
            MintInfo(url = testnut, name = "Testnut", units = listOf("sat", "usd"), mintUnits = listOf("sat", "usd")),
        )
        val built = facts(CashuRequest(encoded = "creqA", mints = listOf(testnut)), mints = mints)

        assertEquals(listOf(Field.Amount, Field.Mint, Field.Unit), built.choices.map { it.field })
        assertEquals("SAT", built.choice(Field.Unit)?.title)
        assertNull(built.line)
    }

    @Test
    fun aUnitThatIsNotSatsIsSaidWhenItCannotBeChanged() {
        val built = facts(CashuRequest(encoded = "creqA", unit = "usd", mints = listOf(testnut)))

        assertEquals(listOf(Field.Amount, Field.Mint), built.choices.map { it.field })
        assertEquals("Paid in USD", built.line)
    }

    @Test
    fun nothingCanBeChangedWhileANearbyPaymentArrives() {
        val request = CashuRequest(encoded = "creqA", mints = listOf(testnut))
        val arriving = facts(request, transferActive = true)

        // The chips stay, so the page holds still.
        assertEquals(listOf(Field.Amount, Field.Mint), arriving.choices.map { it.field })
        assertFalse(arriving.choicesEnabled)
        assertTrue(facts(request).choicesEnabled)
    }

    @Test
    fun otherRailsSayTheSameFactsInALine() {
        val offer = CashuRequest(encoded = "lno1", mints = listOf(testnut), quoteId = "q", quoteKind = "bolt12")

        val open = facts(offer)
        assertEquals(emptyList<CashuRequestChoice>(), open.choices)
        assertEquals("Any amount to Testnut", open.line)
        assertEquals("2100 sat to Testnut", facts(offer.copy(amount = 2_100)).line)
    }

    @Test
    fun theDescriptionAndWhatCameInFollowWhenPresent() {
        val built = facts(
            CashuRequest(
                encoded = "creqA",
                mints = listOf(testnut),
                memo = "Coffee tips",
                receivedPayments = listOf(CashuRequestPayment("a", 1_200, 1), CashuRequestPayment("b", 34, 2)),
            ),
        )

        assertEquals("Coffee tips", built.description)
        assertEquals("1234 sat received", built.received)
    }

    @Test
    fun aBlankMemoAndNothingReceivedSayNothing() {
        val built = facts(CashuRequest(encoded = "creqA", mints = listOf(testnut), memo = "   "))

        assertNull(built.description)
        assertNull(built.received)
    }
}
