package com.cashu.me.ui.rails

import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteDetail
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteDecision
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Core.Rails.RouteRequest
import com.cashu.me.Models.MintInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The route row and the source list (docs/product/onchain-wallet.md §1, §7):
 * Spending's mints then Savings, each with what it can spend, a real fee
 * only, the check on the plan's selection, and the reason on a source that
 * can't pay, with the trade-off said once in the footnote; the §7 notes in
 * Spending / Savings words.
 */
class RouteSourcesTest {
    private object OnchainDetail : RailQuoteDetail

    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val testnut = MintInfo(url = "https://testnut.example", name = "Testnut", balance = 849_719)
    private val small = MintInfo(url = "https://small.example", name = "Small", balance = 12_000)
    private val sats: (Long) -> String = { "$it sat" }
    private val savingsBalance = 79_438L

    private fun cashu(result: (CashuMeltDetail) -> RailQuoteResult, mint: MintInfo = testnut, estimated: Boolean = false): RouteOption {
        val detail = CashuMeltDetail(request = address, mint = mint)
        return RouteOption(PaymentRailID.Cashu, PaymentPrivacy.Private, result(detail), estimated = estimated)
    }

    private fun cashuQuoted(fee: Long = 1_022, mint: MintInfo = testnut, estimated: Boolean = false) = cashu(
        { detail -> RailQuoteResult.Quoted(RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, 40_000, fee, true, 40_000 + fee, detail)) },
        mint,
        estimated,
    )

    private fun onchain(result: RailQuoteResult) = RouteOption(PaymentRailID.Onchain, PaymentPrivacy.Standard, result)

    private val onchainQuoted = onchain(
        RailQuoteResult.Quoted(RailQuote(PaymentRailID.Onchain, PaymentPrivacy.Standard, 40_000, 281, false, 40_281, OnchainDetail)),
    )

    private fun plan(preference: PaymentPrivacy, vararg options: RouteOption) = RoutePlan(
        request = RouteRequest(PaymentDestination.BitcoinAddress(address), 40_000),
        preference = preference,
        candidates = options.toList(),
        decision = RouteDecision.decide(preference, options.toList()),
    )

    private fun sources(plan: RoutePlan, mints: List<MintInfo> = listOf(testnut)) =
        sendRouteSources(plan, mints, available = { if (it == PaymentRailID.Onchain) savingsBalance else 0L }, formatSats = sats)

    @Test
    fun `both sources can pay - mints first, then Savings, each with its balance and real fee`() {
        val list = sources(plan(PaymentPrivacy.Private, cashuQuoted(), onchainQuoted))
        assertEquals(listOf("Spending · Testnut", "Savings"), list.map { it.title })
        assertEquals("849719 sat available", list[0].supporting)
        assertEquals("79438 sat available", list[1].supporting)
        assertEquals("Fee up to 1022 sat", list[0].fee)
        assertEquals("Fee 281 sat", list[1].fee)
        assertEquals(
            "849719 sat available · fee up to 1022 sat",
            RouteSourceCopy.supportingLine("849719 sat available", list[0].fee),
        )
        assertEquals("Arrives at your mint", RouteSourceCopy.supportingLine("Arrives at your mint", null))
        assertEquals(listOf(true, false), list.map { it.selected })
        assertTrue(list.all { it.enabled })
        assertEquals(RouteSourceKey.spending(testnut.url), list[0].key)
        assertEquals(RouteSourceKey.Savings, list[1].key)
    }

    @Test
    fun `the same rows in both states, only the check moves`() {
        val spending = sources(plan(PaymentPrivacy.Private, cashuQuoted(), onchainQuoted))
        val savings = sources(plan(PaymentPrivacy.Standard, cashuQuoted(), onchainQuoted))
        assertEquals(spending.map { it.copy(selected = false) }, savings.map { it.copy(selected = false) })
        assertEquals(listOf(false, true), savings.map { it.selected })
    }

    @Test
    fun `a mint not asked yet shows no fee, never an invented one`() {
        val list = sources(plan(PaymentPrivacy.Standard, cashuQuoted(fee = 0, estimated = true), onchainQuoted))
        assertNull(list[0].fee)
        assertTrue(list[0].enabled)
    }

    @Test
    fun `a source that can't pay stays listed, disabled, with its reason`() {
        val short = sources(
            plan(PaymentPrivacy.Private, cashuQuoted(), onchain(RailQuoteResult.Unaffordable(12_000, 40_281, OnchainDetail))),
        )
        assertFalse(short[1].enabled)
        assertEquals("Not enough · 12000 sat available", short[1].supporting)
        assertNull(short[1].fee)

        val failed = sources(
            plan(
                PaymentPrivacy.Private,
                cashuQuoted(),
                onchain(RailQuoteResult.Failed("Couldn't reach the Bitcoin server. Check your connection.")),
            ),
        )
        assertFalse(failed[1].enabled)
        assertEquals("Couldn't reach the Bitcoin server.", failed[1].supporting)

        // Spending kept but short (§7: never switched to Savings automatically).
        val kept = sources(
            plan(
                PaymentPrivacy.Private,
                cashu({ detail -> RailQuoteResult.Unaffordable(12_000, 41_022, detail) }),
                onchainQuoted,
            ),
        )
        assertTrue(kept[0].selected)
        assertFalse(kept[0].enabled)
        assertEquals("Not enough · 12000 sat available", kept[0].supporting)
        assertTrue(kept[1].enabled)
    }

    @Test
    fun `every mint that can pay on-chain is a row, judged by its balance until it is asked`() {
        val list = sources(plan(PaymentPrivacy.Private, cashuQuoted(), onchainQuoted), mints = listOf(testnut, small))
        assertEquals(listOf("Spending · Testnut", "Spending · Small", "Savings"), list.map { it.title })
        assertFalse(list[1].enabled)
        assertEquals("Not enough · 12000 sat available", list[1].supporting)
        assertFalse(list[1].selected)
        val rich = small.copy(balance = 100_000)
        val withRich = sources(plan(PaymentPrivacy.Private, cashuQuoted(), onchainQuoted), mints = listOf(testnut, rich))
        assertTrue(withRich[1].enabled)
        assertEquals("100000 sat available", withRich[1].supporting)
        assertNull(withRich[1].fee)
    }

    @Test
    fun `Receive lists the mints that hand out an address, then Savings`() {
        val list = receiveRouteSources(listOf(testnut), savingsAvailable = true, selected = RouteSourceKey.Savings)
        assertEquals(listOf("Spending · Testnut", "Savings"), list.map { it.title })
        assertEquals(listOf("Arrives at your mint", "Your own address"), list.map { it.supporting })
        assertEquals(listOf(false, true), list.map { it.selected })
        assertTrue(list.all { it.fee == null && it.enabled })
        assertEquals(1, receiveRouteSources(listOf(testnut), savingsAvailable = false, selected = null).size)
    }

    @Test
    fun `the trade-off is said once, under the list`() {
        assertEquals(
            "Spending pays through your mint. Savings pays from your own Bitcoin, and its payments are public on the Bitcoin network.",
            RouteSourceCopy.listFootnote(RouteDirection.Send),
        )
        assertEquals(
            "Spending arrives at your mint. Savings arrives at your own address, which is public on the Bitcoin network.",
            RouteSourceCopy.listFootnote(RouteDirection.Receive),
        )
        // No row repeats it.
        val rows = sources(plan(PaymentPrivacy.Private, cashuQuoted(), onchainQuoted)) +
            receiveRouteSources(listOf(testnut), savingsAvailable = true, selected = null)
        assertTrue(rows.none { "public" in it.supporting.lowercase() || "through" in it.supporting.lowercase() })
    }

    @Test
    fun `the route row names the source and says it plainly to TalkBack`() {
        assertEquals("Spending · Testnut", routeValue(cashuQuoted()))
        assertEquals("Savings", routeValue(onchainQuoted))
        assertNull(routeValue(null))
        assertEquals("Pay from, Spending, Testnut", RouteSourceCopy.spokenRoute(RouteDirection.Send, "Spending · Testnut"))
        assertEquals("Receive to, Savings", RouteSourceCopy.spokenRoute(RouteDirection.Receive, "Savings"))
        assertEquals("From", RouteDirection.Send.rowLabel)
        assertEquals("To", RouteDirection.Receive.rowLabel)
        assertEquals("Pay from", RouteDirection.Send.listTitle)
        assertEquals("Receive to", RouteDirection.Receive.listTitle)
    }

    @Test
    fun `Spending kept without enough says how much Savings has`() {
        val plan = plan(
            PaymentPrivacy.Private,
            cashu({ detail -> RailQuoteResult.Unaffordable(12_000, 41_022, detail) }),
            onchainQuoted,
        )
        assertEquals(
            "Not enough in Spending. Pay from Savings instead (79438 sat available).",
            routeNoteText(plan, savingsBalance, sats),
        )
    }

    @Test
    fun `Spending kept when the mint can't quote gives the mint's first sentence only`() {
        val plan = plan(
            PaymentPrivacy.Private,
            cashu({ detail -> RailQuoteResult.Failed("Couldn't reach the mint. Try again later.", detail) }),
            onchainQuoted,
        )
        assertEquals("Couldn't reach the mint. Pay from Savings instead.", routeNoteText(plan, savingsBalance, sats))
    }

    @Test
    fun `moving to Spending is automatic and said`() {
        val plan = plan(
            PaymentPrivacy.Standard,
            cashuQuoted(),
            onchain(RailQuoteResult.Unaffordable(4_000, 40_281, OnchainDetail)),
        )
        assertEquals("Not enough in Savings, paying from Spending.", routeNoteText(plan, savingsBalance, sats))
    }

    @Test
    fun `the other side can't pay - no note, the list says why`() {
        val plan = plan(
            PaymentPrivacy.Private,
            cashuQuoted(),
            onchain(RailQuoteResult.Failed("Couldn't reach the Bitcoin server.")),
        )
        assertNull(routeNoteText(plan, savingsBalance, sats))
    }

    @Test
    fun `nothing can pay - the selected source's own shortfall`() {
        val neither = plan(
            PaymentPrivacy.Standard,
            cashu({ detail -> RailQuoteResult.Unaffordable(5_000, 41_022, detail) }),
            onchain(RailQuoteResult.Unaffordable(4_000, 40_281, OnchainDetail)),
        )
        assertNull(routeNoteText(neither, savingsBalance, sats))
        assertEquals("Not enough in Spending. 5000 sat available", railShortfallText(PaymentPrivacy.Private, "5000 sat"))
        assertEquals("Not enough in Savings. 4000 sat available", railShortfallText(PaymentPrivacy.Standard, "4000 sat"))
    }

    @Test
    fun `a failure keeps its first sentence only`() {
        assertEquals("Couldn't reach the mint.", firstSentence("Couldn't reach the mint. Try again."))
        assertEquals("The mint is offline.", firstSentence("The mint is offline"))
    }
}
