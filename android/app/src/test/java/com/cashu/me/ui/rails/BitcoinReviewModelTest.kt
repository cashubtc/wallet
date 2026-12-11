package com.cashu.me.ui.rails

import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.Cashu.CashuQuoteOptions
import com.cashu.me.Core.Rails.FeeSelection
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteDetail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteOptions
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteOptions
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.OnchainMeltFeeOption
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.bitcoin.onchainBitcoinReviewModel
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.NoticeSeverity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both rails fill the one Bitcoin-address review (onchain-wallet.md §8): the
 * same rows, all present, with only their values differing; a choice waits
 * as pending rows, never a different face.
 */
class BitcoinReviewModelTest {
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val mint = MintInfo(url = "https://big.example", name = "Big", balance = 50_000)
    private val requested = mutableListOf<RailQuoteOptions>()

    private fun context(
        requoting: Boolean = false,
        routeNotes: List<DetailNote> = emptyList(),
        confirmError: String? = null,
        payable: Boolean = true,
        // A wallet with Savings: the review has its From route row.
        routeRow: (@androidx.compose.runtime.Composable () -> Unit)? = {},
        planningPrivacy: PaymentPrivacy = PaymentPrivacy.Private,
    ) = RailReviewContext(
        amountSats = 10_000,
        decoded = PaymentRequestDecodeResult.Onchain(address),
        routeRow = routeRow,
        routeNotes = routeNotes,
        payable = payable,
        requoting = requoting,
        confirmError = confirmError,
        formatter = AmountFormatter(),
        useBitcoinSymbol = false,
        preferredPrimary = "sats",
        showFiat = false,
        btcPrice = null,
        currencyCode = "USD",
        onPay = {},
        onOptionsChange = { requested += it },
        onRetry = {},
        onChangeAmount = null,
        onPickMint = {},
        canPickMint = true,
        planningPrivacy = planningPrivacy,
    )

    private val meltQuote = MeltQuoteInfo(
        "q", mint.url, 10_000, 900, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null,
        estimatedBlocks = 6,
        onchainFeeOptions = listOf(OnchainMeltFeeOption(6, 900), OnchainMeltFeeOption(144, 300)),
    )
    private val cashuDetail = CashuMeltDetail(request = address, mint = mint, meltQuote = meltQuote)
    private val cashuQuoted = RailQuoteResult.Quoted(
        RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, 10_000, 900, true, 10_900, cashuDetail),
    )
    private val onchainDetail = OnchainQuoteDetail(
        address = address,
        options = OnchainQuoteOptions(),
        rates = FeeTierRates(1.0, 2.0, 5.0),
        ratesFailed = false,
        sendMax = false,
        spendableSat = 80_000,
    )
    private val onchainQuoted = RailQuoteResult.Quoted(
        RailQuote(PaymentRailID.Onchain, PaymentPrivacy.Standard, 10_000, 281, false, 10_281, onchainDetail),
    )

    @Test
    fun `both rails fill every row, each in its own words`() {
        val cashu = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(), BitcoinReviewState())
        val onchain = onchainBitcoinReviewModel(onchainQuoted, onchainDetail, context(), BitcoinReviewState())
        listOf(cashu, onchain).forEach { model ->
            assertEquals(10_000L, model.amountSat)
            assertNotNull(model.networkFee)
            assertNotNull(model.total)
            assertNotNull(model.source.value)
            assertNull(model.note)
            assertTrue(model.sendEnabled)
        }
        assertTrue(cashu.networkFee!!.startsWith("Up to "))
        assertFalse(onchain.networkFee!!.startsWith("Up to "))
        // The last row: the mint's name (chosen in the source list, so no
        // chevron while there is a route row), or Savings' coins.
        assertEquals("Mint", cashu.source.label)
        assertEquals("Big", cashu.source.value)
        assertNull(cashu.source.onClick)
        assertEquals("Coins", onchain.source.label)
        assertEquals("Automatic", onchain.source.value)
        assertNotNull(onchain.source.onClick)
        // Speed: the mint's offered tiers, the wallet's three.
        assertEquals(FeeTier.Normal, cashu.speed.selected)
        assertEquals(setOf(FeeTier.Normal, FeeTier.Slow), cashu.speed.enabled)
        assertNull(cashu.speed.onCustom)
        assertEquals(FeeTier.Normal, onchain.speed.selected)
        assertEquals(FeeTier.entries.toSet(), onchain.speed.enabled)
        assertNotNull(onchain.speed.onCustom)
    }

    @Test
    fun `a Speed choice shows at once and prices only that rail, rows pending`() {
        val state = BitcoinReviewState()
        cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(), state).speed.onSelect(FeeTier.Slow)
        assertEquals(CashuQuoteOptions(selectedMintUrl = mint.url, feeTier = FeeTier.Slow), requested.single())
        val waiting = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(requoting = true), state)
        assertEquals(FeeTier.Slow, waiting.speed.selected)
        assertNull(waiting.networkFee)
        assertNull(waiting.total)
        assertFalse(waiting.sendEnabled)
        // The same choice again asks nothing.
        waiting.speed.onSelect(FeeTier.Slow)
        assertEquals(1, requested.size)

        val onchainState = BitcoinReviewState()
        onchainBitcoinReviewModel(onchainQuoted, onchainDetail, context(), onchainState).speed.onSelect(FeeTier.Fast)
        assertEquals(OnchainQuoteOptions(fee = FeeSelection.Tier(FeeTier.Fast)), requested.last())
        val pending = onchainBitcoinReviewModel(onchainQuoted, onchainDetail, context(requoting = true), onchainState)
        assertEquals(FeeTier.Fast, pending.speed.selected)
        assertNull(pending.networkFee)
    }

    @Test
    fun `the note line says the most pressing thing, keeping the rail's action`() {
        val failed = RailQuoteResult.Failed("The mint is offline", cashuDetail.copy(meltQuote = null))
        val own = cashuBitcoinReviewModel(failed, cashuDetail.copy(meltQuote = null), context(payable = false), BitcoinReviewState())
        assertEquals("The mint is offline", own.note?.text)
        assertEquals("Retry", own.note?.actionLabel)
        assertEquals("Unavailable", own.networkFee)
        assertFalse(own.sendEnabled)

        val routed = cashuBitcoinReviewModel(
            failed,
            cashuDetail.copy(meltQuote = null),
            context(routeNotes = listOf(DetailNote("The mint is offline. Pay from Savings instead.", NoticeSeverity.Caution))),
            BitcoinReviewState(),
        )
        assertEquals("The mint is offline. Pay from Savings instead.", routed.note?.text)
        assertEquals("Retry", routed.note?.actionLabel)

        val returned = onchainBitcoinReviewModel(onchainQuoted, onchainDetail, context(confirmError = "Refused"), BitcoinReviewState())
        assertEquals(NoticeSeverity.Error, returned.note?.severity)

        val short = onchainBitcoinReviewModel(
            RailQuoteResult.Unaffordable(4_000, 10_000, onchainDetail),
            onchainDetail,
            context(payable = false),
            BitcoinReviewState(),
        )
        assertEquals(NoticeSeverity.Caution, short.note?.severity)
        assertTrue(short.note!!.text.startsWith("Not enough in Savings. "))
    }

    @Test
    fun `while the plan is priced every value waits in its row`() {
        val pending = pendingBitcoinReviewModel(context())
        assertEquals(10_000L, pending.amountSat)
        assertNull(pending.networkFee)
        assertNull(pending.total)
        assertNull(pending.source.value)
        assertEquals("Mint", pending.source.label)
        assertFalse(pending.sendEnabled)
        assertEquals("Coins", pendingBitcoinReviewModel(context(planningPrivacy = PaymentPrivacy.Standard)).source.label)
    }

    @Test
    fun `the mint is chosen in the source list, or on the Mint row while there is no Savings`() {
        val withRoute = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(), BitcoinReviewState())
        assertNull(withRoute.source.onClick)
        val noSavings = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(routeRow = null), BitcoinReviewState())
        assertNotNull(noSavings.source.onClick)
    }
}
