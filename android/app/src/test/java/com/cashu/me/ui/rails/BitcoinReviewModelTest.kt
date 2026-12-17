package com.cashu.me.ui.rails

import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.Cashu.CashuQuoteOptions
import com.cashu.me.Core.Rails.Cashu.MintOnchainFeeTiers
import com.cashu.me.Core.Rails.FeeSelection
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.OnchainOutpoint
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
        canPickMint: Boolean = true,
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
        canPickMint = canPickMint,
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
            // With the route row, From names the source: no Mint row.
            assertNull(model.mint)
            assertNull(model.note)
            assertTrue(model.sendEnabled)
            // Arrives says when, in words and aloud.
            assertEquals(FeeTier.Normal, model.speed.selected)
            assertEquals("~1 hr", model.speed.value)
            assertEquals("in about an hour", model.speed.spokenValue)
            assertTrue(model.speed.canChange)
        }
        assertTrue(cashu.networkFee!!.startsWith("Up to "))
        assertFalse(onchain.networkFee!!.startsWith("Up to "))
        // Speed: the mint's offered tiers, the wallet's three, fastest first.
        assertEquals(listOf(FeeTier.Normal, FeeTier.Slow), cashu.speed.options.map { it.tier })
        assertEquals(listOf(FeeTier.Fast, FeeTier.Normal, FeeTier.Slow), onchain.speed.options.map { it.tier })
        assertEquals(listOf("5 sat/vB", "2 sat/vB", "1 sat/vB"), onchain.speed.options.map { it.detail })
        assertEquals("Your mint sets these fees.", cashu.speed.footnote)
        assertEquals("A higher fee confirms sooner.", onchain.speed.footnote)
        // A custom rate and coin control are Savings' own, one tap deeper.
        assertNull(cashu.speed.onCustom)
        assertNull(cashu.speed.coins)
        assertNull(cashu.speed.onCoins)
        assertNotNull(onchain.speed.onCustom)
        assertNull(onchain.speed.customRate)
        assertEquals("Automatic", onchain.speed.coins)
        assertNotNull(onchain.speed.onCoins)
    }

    @Test
    fun `Spending's speeds are the mint's options, fastest first, each with its reserve`() {
        val quote = meltQuote.copy(
            feeReserve = 500,
            estimatedBlocks = 6,
            onchainFeeOptions = listOf(OnchainMeltFeeOption(6, 500), OnchainMeltFeeOption(1, 900)),
        )
        val detail = cashuDetail.copy(meltQuote = quote)
        val quoted = RailQuoteResult.Quoted(
            RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, 10_000, 500, true, 10_500, detail),
        )
        val state = BitcoinReviewState()
        val model = cashuBitcoinReviewModel(quoted, detail, context(routeRow = null), state)
        fun sats(amount: Long) = AmountFormatter().formatWalletSats(amount, false)
        // The mint's options, fastest first; Slow isn't offered, so it isn't listed.
        assertEquals(listOf(FeeTier.Fast, FeeTier.Normal), model.speed.options.map { it.tier })
        assertEquals(listOf("Fee up to ${sats(900)}", "Fee up to ${sats(500)}"), model.speed.options.map { it.detail })
        // The quote's own target, and the Arrives row says when.
        assertEquals(FeeTier.Normal, model.speed.selected)
        assertEquals("~1 hr", model.speed.value)
        // Two options: the row opens the Speed sheet.
        assertTrue(model.speed.canChange)
        assertNull(model.speed.onCustom)
        assertNull(model.speed.coins)
        assertTrue(model.networkFee!!.startsWith("Up to "))
        // Without a route row the first row names the mint, and chooses it.
        assertEquals("Big", model.mint?.name)
        assertNotNull(model.mint?.onClick)
        // With the route row, From names the mint and the source list chooses it.
        assertNull(cashuBitcoinReviewModel(quoted, detail, context(), BitcoinReviewState()).mint)

        // Picking a speed prices that tier at the same mint.
        model.speed.onSelect(FeeTier.Fast)
        assertEquals(CashuQuoteOptions(selectedMintUrl = mint.url, feeTier = FeeTier.Fast), requested.single())
        val picked = cashuBitcoinReviewModel(quoted, detail, context(requoting = true), state)
        assertEquals(FeeTier.Fast, picked.speed.selected)
        assertEquals("~10 min", picked.speed.value)
    }

    @Test
    fun `a tier with several options names the reserve its quote takes`() {
        val offered = listOf(OnchainMeltFeeOption(3, 700), OnchainMeltFeeOption(6, 400), OnchainMeltFeeOption(144, 300))
        val detail = cashuDetail.copy(meltQuote = meltQuote.copy(onchainFeeOptions = offered))
        val model = cashuBitcoinReviewModel(cashuQuoted, detail, context(), BitcoinReviewState())
        fun sats(amount: Long) = AmountFormatter().formatWalletSats(amount, false)
        assertEquals(listOf(FeeTier.Normal, FeeTier.Slow), model.speed.options.map { it.tier })
        // The option a quote for Normal selects, so the sheet and the review agree.
        val quotedIndex = MintOnchainFeeTiers.selectIndex(offered, FeeTier.Normal)!!
        assertEquals("Fee up to ${sats(offered[quotedIndex].feeReserve)}", model.speed.options.first().detail)
    }

    @Test
    fun `one mint option only names its speed, and an unknown one says so`() {
        val single = cashuDetail.copy(meltQuote = meltQuote.copy(onchainFeeOptions = listOf(OnchainMeltFeeOption(6, 900))))
        val model = cashuBitcoinReviewModel(cashuQuoted, single, context(), BitcoinReviewState())
        assertEquals("~1 hr", model.speed.value)
        assertFalse(model.speed.canChange)

        // The mint is being asked: Arrives waits in words, not as a skeleton.
        val asking = cashuBitcoinReviewModel(
            cashuQuoted, cashuDetail.copy(meltQuote = null), context(requoting = true), BitcoinReviewState(),
        )
        assertEquals("Checking…", asking.speed.value)
        assertNull(asking.speed.selected)
        // The mint didn't say how long its option takes.
        val unknown = cashuDetail.copy(meltQuote = meltQuote.copy(estimatedBlocks = null, onchainFeeOptions = emptyList()))
        assertEquals("—", cashuBitcoinReviewModel(cashuQuoted, unknown, context(), BitcoinReviewState()).speed.value)
    }

    @Test
    fun `Savings' Arrives row names a custom rate, and asks for one on standard rates`() {
        val custom = onchainDetail.copy(options = OnchainQuoteOptions(fee = FeeSelection.Custom(5.0)))
        val customModel = onchainBitcoinReviewModel(onchainQuoted, custom, context(), BitcoinReviewState())
        assertNull(customModel.speed.selected)
        assertEquals("Custom · 5 sat/vB", customModel.speed.value)
        assertEquals("custom fee rate, 5 sats per virtual byte", customModel.speed.spokenValue)
        assertEquals("5 sat/vB", customModel.speed.customRate)

        val coins = onchainDetail.copy(
            options = OnchainQuoteOptions(coins = listOf(OnchainOutpoint("a".repeat(64), 0), OnchainOutpoint("b".repeat(64), 1))),
        )
        assertEquals("2 coins", onchainBitcoinReviewModel(onchainQuoted, coins, context(), BitcoinReviewState()).speed.coins)

        // Estimates failed: standard rates price the payment, Arrives promises
        // nothing, and the note line offers to try again.
        val failed = onchainDetail.copy(rates = FeeTierRates.Fallback, ratesFailed = true)
        val failedModel = onchainBitcoinReviewModel(onchainQuoted, failed, context(), BitcoinReviewState())
        assertEquals("Set a fee rate", failedModel.speed.value)
        assertTrue(failedModel.speed.canChange)
        assertTrue(failedModel.speed.options.all { !it.enabled && it.detail == null })
        assertEquals("Couldn't load network fee estimates, so standard rates are shown.", failedModel.note?.text)
        assertEquals("Try again", failedModel.note?.actionLabel)
        failedModel.note?.onAction?.invoke()
        assertEquals(OnchainQuoteOptions(ratesAttempt = 1), requested.single())

        // A server without estimates: the same row, nothing to retry.
        val none = onchainDetail.copy(rates = FeeTierRates.Fallback)
        val noneModel = onchainBitcoinReviewModel(onchainQuoted, none, context(), BitcoinReviewState())
        assertEquals("Set a fee rate", noneModel.speed.value)
        assertTrue(noneModel.speed.options.all { !it.enabled && it.detail == null })
        assertNull(noneModel.note?.actionLabel)
        // A custom rate is the user's own, whatever the estimates did.
        val failedCustom = failed.copy(options = OnchainQuoteOptions(fee = FeeSelection.Custom(3.0)))
        assertEquals("Custom · 3 sat/vB", onchainBitcoinReviewModel(onchainQuoted, failedCustom, context(), BitcoinReviewState()).speed.value)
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
        // Arrives waits in words, with nothing to choose yet.
        assertEquals("Checking…", pending.speed.value)
        assertFalse(pending.speed.canChange)
        assertFalse(pending.sendEnabled)
        // The Mint row stands in for the route row only while there is none.
        assertNull(pending.mint)
        val noSavings = pendingBitcoinReviewModel(context(routeRow = null))
        assertNotNull(noSavings.mint)
        assertNull(noSavings.mint?.name)
    }

    @Test
    fun `the mint is chosen in the source list, or on the Mint row while there is no Savings`() {
        val withRoute = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(), BitcoinReviewState())
        assertNull(withRoute.mint)
        val noSavings = cashuBitcoinReviewModel(cashuQuoted, cashuDetail, context(routeRow = null), BitcoinReviewState())
        assertEquals("Big", noSavings.mint?.name)
        assertNotNull(noSavings.mint?.onClick)
        // One mint: the row names it, with nothing to choose.
        val oneMint = cashuBitcoinReviewModel(
            cashuQuoted, cashuDetail, context(routeRow = null, canPickMint = false), BitcoinReviewState(),
        )
        assertEquals("Big", oneMint.mint?.name)
        assertNull(oneMint.mint?.onClick)
    }
}
