package com.cashu.me.ui.bitcoin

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What Review says for each routing note and a disabled Private switch (§7). */
class RouteCopyTest {
    private object Detail : RailQuoteDetail

    private fun quoted(id: PaymentRailID, privacy: PaymentPrivacy) =
        RouteOption(id, privacy, RailQuoteResult.Quoted(RailQuote(id, privacy, 10_000, 100, false, 10_100, Detail)))

    private fun plan(preference: PaymentPrivacy, vararg options: RouteOption) = RoutePlan(
        request = RouteRequest(PaymentDestination.BitcoinAddress("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"), 10_000),
        preference = preference,
        candidates = options.toList(),
        decision = RouteDecision.decide(preference, options.toList()),
    )

    private val sats: (Long) -> String = { "$it sat" }

    @Test
    fun `private kept without enough ecash says how much there is and how to pay on-chain`() {
        val plan = plan(
            PaymentPrivacy.Private,
            RouteOption(PaymentRailID.Cashu, PaymentPrivacy.Private, RailQuoteResult.Unaffordable(12_000, 20_000)),
            quoted(PaymentRailID.Onchain, PaymentPrivacy.Standard),
        )
        assertEquals("Not enough ecash. Turn off Private to pay on-chain (12000 sat available)", routeNoteText(plan, sats))
        assertNull(privacySwitchReason(plan, sats))
    }

    @Test
    fun `private kept when the mint can't quote gives the mint's words first`() {
        val plan = plan(
            PaymentPrivacy.Private,
            RouteOption(PaymentRailID.Cashu, PaymentPrivacy.Private, RailQuoteResult.Failed("The mint is offline")),
            quoted(PaymentRailID.Onchain, PaymentPrivacy.Standard),
        )
        assertEquals("The mint is offline. Turn off Private to pay on-chain.", routeNoteText(plan, sats))
    }

    @Test
    fun `falling back to the mint says so, and the disabled switch says why`() {
        val plan = plan(
            PaymentPrivacy.Standard,
            quoted(PaymentRailID.Cashu, PaymentPrivacy.Private),
            RouteOption(PaymentRailID.Onchain, PaymentPrivacy.Standard, RailQuoteResult.Unaffordable(4_000, 10_000)),
        )
        assertEquals("Not enough on-chain balance, paying through your mint", routeNoteText(plan, sats))
        assertEquals("Not enough on-chain balance. 4000 sat available", privacySwitchReason(plan, sats))
    }

    @Test
    fun `the other side's failure is the disabled switch's line, with no note of its own`() {
        val plan = plan(
            PaymentPrivacy.Private,
            quoted(PaymentRailID.Cashu, PaymentPrivacy.Private),
            RouteOption(PaymentRailID.Onchain, PaymentPrivacy.Standard, RailQuoteResult.Failed("Couldn't reach the Bitcoin server.")),
        )
        assertNull(routeNoteText(plan, sats))
        assertEquals("Couldn't reach the Bitcoin server.", privacySwitchReason(plan, sats))
    }

    @Test
    fun `nothing to add when every side can pay or none can`() {
        val both = plan(PaymentPrivacy.Private, quoted(PaymentRailID.Cashu, PaymentPrivacy.Private), quoted(PaymentRailID.Onchain, PaymentPrivacy.Standard))
        assertNull(routeNoteText(both, sats))
        assertNull(privacySwitchReason(both, sats))
        val neither = plan(
            PaymentPrivacy.Standard,
            RouteOption(PaymentRailID.Cashu, PaymentPrivacy.Private, RailQuoteResult.Unaffordable(5_000, 10_000)),
            RouteOption(PaymentRailID.Onchain, PaymentPrivacy.Standard, RailQuoteResult.Unaffordable(4_000, 10_000)),
        )
        // The selected rail's own review says its shortfall.
        assertNull(routeNoteText(neither, sats))
        assertEquals("Not enough ecash. 5000 sat available", railShortfallText(PaymentPrivacy.Private, "5000 sat"))
    }
}
