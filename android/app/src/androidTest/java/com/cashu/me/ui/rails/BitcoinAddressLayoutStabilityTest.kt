package com.cashu.me.ui.rails

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.Cashu.CashuPaymentRail
import com.cashu.me.Core.Rails.FeeSelection
import com.cashu.me.Core.Rails.FeeTier
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.BdkOnchainWalletServiceFactory
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteDetail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteOptions
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.PaymentRailRegistry
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteDecision
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Core.Rails.RouteRequest
import com.cashu.me.Core.SettingsState
import com.cashu.me.Core.WalletState
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.OnchainMeltFeeOption
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.bitcoin.BitcoinAddressReceiveFace
import com.cashu.me.ui.bitcoin.BitcoinReceiveTags
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.testing.UiTestTags
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Picking another source for a Bitcoin address must feel like changing one
 * value (docs/product/onchain-wallet.md §8): through the route row's source
 * list, on Send review and on Receive, the screen keeps its height and every
 * row its place (±1 dp); the list itself has the same rows at the same height
 * whichever source is picked, and a source that can't pay is listed, disabled,
 * with its reason. The review is four quiet rows (From, Arrives, Network fee,
 * Total); a speed is picked in the Speed sheet the Arrives row opens, which
 * re-prices the fee in place and leads on to a custom rate and coin control
 * (§9).
 */
@RunWith(AndroidJUnit4::class)
class BitcoinAddressLayoutStabilityTest {
    @get:Rule
    val rule = createComposeRule()

    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val ownAddress = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    private val mint = MintInfo(
        url = "https://mint.example",
        name = "Example Mint",
        balance = 50_000,
    )
    private val formatter = AmountFormatter()
    private fun sats(amount: Long) = formatter.formatWalletSats(amount, false)

    private val cashuOption: RouteOption = run {
        val detail = CashuMeltDetail(
            request = address,
            mint = mint,
            meltQuote = MeltQuoteInfo(
                "q", mint.url, 10_000, 900, PaymentMethodKind.Onchain, MeltQuoteState.Unpaid, null,
                estimatedBlocks = 6,
                onchainFeeOptions = listOf(OnchainMeltFeeOption(6, 900), OnchainMeltFeeOption(144, 300)),
            ),
        )
        RouteOption(
            PaymentRailID.Cashu,
            PaymentPrivacy.Private,
            RailQuoteResult.Quoted(RailQuote(PaymentRailID.Cashu, PaymentPrivacy.Private, 10_000, 900, true, 10_900, detail)),
        )
    }

    private val onchainDetail = OnchainQuoteDetail(
        address = address,
        options = OnchainQuoteOptions(),
        rates = FeeTierRates(1.0, 2.0, 5.0),
        ratesFailed = false,
        sendMax = false,
        spendableSat = 80_000,
    )

    /** The fee Savings' quote names for a fee choice: a 141 vB payment at the tier's rate. */
    private fun onchainFee(options: OnchainQuoteOptions): Long = when (val fee = options.fee) {
        is FeeSelection.Tier -> when (fee.tier) {
            FeeTier.Slow -> 141L
            FeeTier.Normal -> 281L
            FeeTier.Fast -> 705L
        }
        is FeeSelection.Custom -> (141 * fee.satPerVb).toLong()
    }

    /** Savings' quote, priced with [options] as a re-quote would. */
    private fun onchainOption(options: OnchainQuoteOptions = OnchainQuoteOptions()): RouteOption {
        val fee = onchainFee(options)
        return RouteOption(
            PaymentRailID.Onchain,
            PaymentPrivacy.Standard,
            RailQuoteResult.Quoted(
                RailQuote(
                    PaymentRailID.Onchain, PaymentPrivacy.Standard, 10_000, fee, false, 10_000 + fee,
                    onchainDetail.copy(options = options),
                ),
            ),
        )
    }

    // An idle on-chain rail (no wallet is ever opened), so the review can
    // show its coin control sheet.
    private val railScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val walletState = MutableStateFlow(WalletState())
    private val rails = PaymentRailRegistry(
        cashu = CashuPaymentRail(walletState, railScope, refreshAction = {}),
        onchain = OnchainPaymentRail(
            walletState = walletState,
            settings = MutableStateFlow(SettingsState()),
            retainNetwork = {},
            factory = BdkOnchainWalletServiceFactory(),
            databaseFile = { null },
            mnemonic = { null },
            scope = railScope,
            syncEnabled = false,
        ),
        walletState = walletState,
        scope = railScope,
    )
    private var mintPicks = 0

    @After
    fun closeRails() {
        railScope.cancel()
    }

    private fun plan(preference: PaymentPrivacy, onchain: RouteOption?): RoutePlan {
        val candidates = listOfNotNull(cashuOption, onchain)
        return RoutePlan(
            request = RouteRequest(PaymentDestination.BitcoinAddress(address), 10_000),
            preference = preference,
            candidates = candidates,
            decision = RouteDecision.decide(preference, candidates),
        )
    }

    private val sendTags = listOf(
        BitcoinReviewTags.Root,
        BitcoinReviewTags.Hero,
        BitcoinReviewTags.Route,
        BitcoinReviewTags.Speed,
        BitcoinReviewTags.NetworkFee,
        BitcoinReviewTags.Total,
        BitcoinReviewTags.Note,
        UiTestTags.SendPaymentSubmit,
    )

    /**
     * Send → Review as the Send screen hosts it: the route row, its source
     * list, one review. A fee or coin choice re-prices Savings, as the Send
     * screen's re-quote does. [withSavings] false is a Cashu-only wallet: no
     * route row, and the mint alone can pay.
     */
    private fun setSendReview(
        onchain: (OnchainQuoteOptions) -> RouteOption = ::onchainOption,
        withSavings: Boolean = true,
    ) {
        var preference by mutableStateOf(PaymentPrivacy.Private)
        var listOpen by mutableStateOf(false)
        var onchainOptions by mutableStateOf(OnchainQuoteOptions())
        rule.setCashuContent {
            CompositionLocalProvider(LocalPaymentRails provides rails) {
                val current = plan(preference, onchain(onchainOptions).takeIf { withSavings })
                val sources = sendRouteSources(
                    plan = current,
                    spendingMints = listOf(mint),
                    available = { if (it == PaymentRailID.Onchain) onchainDetail.spendableSat else mint.balance },
                    formatSats = ::sats,
                )
                Box(Modifier.size(width = 411.dp, height = 820.dp)) {
                    RailReview(
                        option = current.selected,
                        context = RailReviewContext(
                            amountSats = 10_000,
                            decoded = PaymentRequestDecodeResult.Onchain(address),
                            routeRow = if (withSavings) {
                                {
                                    RouteRow(
                                        direction = RouteDirection.Send,
                                        value = routeValue(current.selected),
                                        onClick = { listOpen = true }.takeIf { sources.size > 1 },
                                    )
                                }
                            } else {
                                null
                            },
                            routeNotes = emptyList(),
                            payable = current.payable,
                            requoting = false,
                            confirmError = null,
                            formatter = formatter,
                            useBitcoinSymbol = false,
                            preferredPrimary = "sats",
                            showFiat = false,
                            btcPrice = null,
                            currencyCode = "USD",
                            onPay = {},
                            onOptionsChange = { next -> (next as? OnchainQuoteOptions)?.let { onchainOptions = it } },
                            onRetry = {},
                            onChangeAmount = null,
                            onPickMint = { mintPicks += 1 },
                            canPickMint = true,
                        ),
                    )
                }
                if (listOpen) {
                    SourceListSheet(
                        direction = RouteDirection.Send,
                        sources = sources,
                        onSelect = { source ->
                            listOpen = false
                            preference = if (source.key.railId == PaymentRailID.Cashu) PaymentPrivacy.Private else PaymentPrivacy.Standard
                        },
                        onDismiss = { listOpen = false },
                    )
                }
            }
        }
    }

    @Test
    fun pickingAnotherSourceOnSendReviewMovesNothing() {
        setSendReview()
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        // Four rows: From names the mint, so there is no Mint or Coins row.
        arrivesRow("~1 hr").assertIsDisplayed()
        rule.onNodeWithTag(BitcoinReviewTags.Source).assertDoesNotExist()
        rule.onNodeWithText("Coins").assertDoesNotExist()
        val spending = bounds(sendTags)

        val spendingList = openList(RouteDirection.Send)
        pick(RouteSourceKey.Savings)
        rule.onNodeWithText("Savings").assertIsDisplayed()
        arrivesRow("~1 hr").assertIsDisplayed()
        rule.onNodeWithTag(BitcoinReviewTags.Source).assertDoesNotExist()
        rule.onNodeWithText("Coins").assertDoesNotExist()
        rule.onNodeWithText("Automatic").assertDoesNotExist()
        assertSameLayout(spending, bounds(sendTags))

        val savingsList = openList(RouteDirection.Send)
        assertSameList(spendingList, savingsList)
        pick(RouteSourceKey.spending(mint.url))
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        assertSameLayout(spending, bounds(sendTags))
    }

    @Test
    fun theSpeedSheetRepricesTheReviewAndLeadsToCoinControl() {
        setSendReview()
        openList(RouteDirection.Send)
        pick(RouteSourceKey.Savings)
        arrivesRow("~1 hr").assertIsDisplayed()
        valueRow(BitcoinReviewTags.NetworkFee, sats(281)).assertIsDisplayed()
        val before = bounds(sendTags)

        // The wallet's three tiers, fastest first, each with its rate.
        openSpeed()
        speedRow(FeeTier.Normal).assertIsSelected()
        val tops = FeeTier.fastestFirst.map { speedRow(it).getUnclippedBoundsInRoot().top.value }
        assertEquals("the speeds aren't fastest first: $tops", tops.sorted(), tops)
        speedRow(FeeTier.Fast, "Arrives in ~10 min").assertIsDisplayed()
        speedRow(FeeTier.Fast, "5 sat/vB").assertIsDisplayed()
        speedRow(FeeTier.Normal, "2 sat/vB").assertIsDisplayed()
        speedRow(FeeTier.Slow, "1 sat/vB").assertIsDisplayed()
        rule.onNodeWithText("A higher fee confirms sooner.").performScrollTo().assertIsDisplayed()

        // Fast closes the sheet and re-prices the review in place.
        speedRow(FeeTier.Fast).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SpeedSheetTags.List).assertDoesNotExist()
        arrivesRow("~10 min").assertIsDisplayed()
        valueRow(BitcoinReviewTags.NetworkFee, sats(705)).assertIsDisplayed()
        valueRow(BitcoinReviewTags.Total, sats(10_705)).assertIsDisplayed()
        assertSameLayout(before, bounds(sendTags))

        // Coins, under the speeds, closes the sheet and opens coin control.
        openSpeed()
        speedRow(FeeTier.Fast).assertIsSelected()
        rule.onNode(hasTestTag(SpeedSheetTags.Coins) and hasText("Automatic"))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SpeedSheetTags.List).assertDoesNotExist()
        rule.onNodeWithText("Choose coins").assertIsDisplayed()
        rule.onNodeWithText("Automatic").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Choose coins").assertDoesNotExist()
        arrivesRow("~10 min").assertIsDisplayed()
        assertSameLayout(before, bounds(sendTags))
    }

    @Test
    fun theSpeedSheetsCustomLinkSetsACustomRate() {
        setSendReview()
        openList(RouteDirection.Send)
        pick(RouteSourceKey.Savings)
        val before = bounds(sendTags)

        openSpeed()
        rule.onNodeWithTag(SpeedSheetTags.Custom).performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SpeedSheetTags.List).assertDoesNotExist()
        // The custom fee sheet starts from the Normal rate.
        rule.onNodeWithText("Custom fee").assertIsDisplayed()
        rule.onNodeWithText("Use this fee").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Custom fee").assertDoesNotExist()
        arrivesRow("Custom · 2 sat/vB").assertIsDisplayed()
        valueRow(BitcoinReviewTags.NetworkFee, sats(282)).assertIsDisplayed()
        assertSameLayout(before, bounds(sendTags))

        // No tier is selected now, and the link names the rate.
        openSpeed()
        rule.onNode(hasTestTag(SpeedSheetTags.Custom) and hasText("2 sat/vB")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun spendingsSpeedSheetListsTheMintsOptionsOnly() {
        setSendReview()
        arrivesRow("~1 hr").assertIsDisplayed()
        openSpeed()
        speedRow(FeeTier.Normal).assertIsSelected()
        speedRow(FeeTier.Normal, "Fee up to ${sats(900)}").assertIsDisplayed()
        speedRow(FeeTier.Slow, "Arrives in ~1 day").assertIsDisplayed()
        speedRow(FeeTier.Slow, "Fee up to ${sats(300)}").assertIsDisplayed()
        // The mint doesn't offer Fast, and a custom rate and coins are Savings' own.
        rule.onNodeWithTag(SpeedSheetTags.tier(FeeTier.Fast)).assertDoesNotExist()
        rule.onNodeWithTag(SpeedSheetTags.Custom).assertDoesNotExist()
        rule.onNodeWithTag(SpeedSheetTags.Coins).assertDoesNotExist()
        rule.onNodeWithText("Your mint sets these fees.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun withoutSavingsTheFirstRowNamesTheMintAndChoosesIt() {
        setSendReview(withSavings = false)
        rule.onNodeWithTag(RouteSourceTags.Row).assertDoesNotExist()
        valueRow(BitcoinReviewTags.Source, "Mint").assertIsDisplayed()
        valueRow(BitcoinReviewTags.Source, "Example Mint").assertIsDisplayed()
        val rows = bounds(listOf(BitcoinReviewTags.Source, BitcoinReviewTags.Speed, BitcoinReviewTags.NetworkFee, BitcoinReviewTags.Total))
        val tops = rows.values.map { it.top.value }
        assertEquals("the rows aren't in order: $tops", tops.sorted(), tops)
        rule.onNodeWithTag(BitcoinReviewTags.Source, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(1, mintPicks)
    }

    @Test
    fun theSourceListShowsEachSourceWithItsBalanceAndFee() {
        setSendReview()
        openList(RouteDirection.Send)
        rule.onNodeWithText("Pay from").assertIsDisplayed()
        val spending = RouteSourceTags.source(RouteSourceKey.spending(mint.url))
        val savings = RouteSourceTags.source(RouteSourceKey.Savings)
        sourceRow(RouteSourceKey.spending(mint.url)).assertIsSelected().assertIsEnabled()
        sourceRow(RouteSourceKey.Savings).assertIsEnabled()
        // One supporting line: the balance, then the fee from a real quote.
        rule.onNode(hasTestTag(spending) and hasText("${sats(mint.balance)} available · fee up to ${sats(900)}")).assertIsDisplayed()
        rule.onNode(hasTestTag(savings) and hasText("${sats(onchainDetail.spendableSat)} available · fee ${sats(281)}")).assertIsDisplayed()
        // The trade-off is said once, under the rows.
        rule.onNodeWithText(RouteSourceCopy.listFootnote(RouteDirection.Send)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aSourceThatCantPayIsListedDisabledWithItsReason() {
        setSendReview(
            onchain = {
                RouteOption(
                    PaymentRailID.Onchain,
                    PaymentPrivacy.Standard,
                    RailQuoteResult.Unaffordable(4_000, 10_281, onchainDetail),
                )
            },
        )
        openList(RouteDirection.Send)
        sourceRow(RouteSourceKey.Savings).assertIsNotEnabled()
        rule.onNode(
            hasTestTag(RouteSourceTags.source(RouteSourceKey.Savings)) and hasText("Not enough · ${sats(4_000)} available"),
        ).assertIsDisplayed()
        // The reason replaces what the source could spend.
        rule.onNode(
            hasTestTag(RouteSourceTags.source(RouteSourceKey.Savings)) and hasText("${sats(onchainDetail.spendableSat)} available"),
        ).assertDoesNotExist()
    }

    @Test
    fun aFailedSourceIsListedDisabledWithItsFirstSentence() {
        setSendReview(
            onchain = {
                RouteOption(
                    PaymentRailID.Onchain,
                    PaymentPrivacy.Standard,
                    RailQuoteResult.Failed("Couldn't reach the Bitcoin server. Check your connection.", onchainDetail),
                )
            },
        )
        openList(RouteDirection.Send)
        sourceRow(RouteSourceKey.Savings).assertIsNotEnabled()
        rule.onNode(
            hasTestTag(RouteSourceTags.source(RouteSourceKey.Savings)) and hasText("Couldn't reach the Bitcoin server."),
        ).assertIsDisplayed()
    }

    @Test
    fun pickingAnotherSourceOnReceiveMovesNothing() {
        var selected by mutableStateOf(RouteSourceKey.spending(mint.url))
        var listOpen by mutableStateOf(false)
        rule.setCashuContent {
            val sources = receiveRouteSources(listOf(mint), savingsAvailable = true, selected = selected)
            val spending = selected.mintUrl != null
            Box(Modifier.size(width = 411.dp, height = 820.dp)) {
                BitcoinAddressReceiveFace(
                    qrContent = if (spending) address else "bitcoin:$ownAddress",
                    address = if (spending) address else ownAddress,
                    routeRow = {
                        RouteRow(
                            direction = RouteDirection.Receive,
                            value = sources.first { it.selected }.title,
                            onClick = { listOpen = true },
                        )
                    },
                    amountValue = "Any amount",
                    explorerUrl = "https://mempool.space/address/$address",
                    onOpenExplorer = {},
                    onCopyAddress = {},
                    onCopy = {},
                    onQrUsed = {},
                )
            }
            if (listOpen) {
                SourceListSheet(
                    direction = RouteDirection.Receive,
                    sources = sources,
                    onSelect = { source ->
                        listOpen = false
                        selected = source.key
                    },
                    onDismiss = { listOpen = false },
                )
            }
        }
        val tags = listOf(
            BitcoinReceiveTags.Root,
            BitcoinReceiveTags.Qr,
            BitcoinReceiveTags.Route,
            BitcoinReceiveTags.Address,
            BitcoinReceiveTags.Amount,
            BitcoinReceiveTags.Explorer,
            BitcoinReceiveTags.Copy,
        )
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        val spending = bounds(tags)

        val spendingList = openList(RouteDirection.Receive)
        rule.onNode(
            hasTestTag(RouteSourceTags.source(RouteSourceKey.spending(mint.url))) and hasText("Arrives at your mint"),
        ).assertIsDisplayed()
        rule.onNode(hasTestTag(RouteSourceTags.source(RouteSourceKey.Savings)) and hasText("Your own address")).assertIsDisplayed()
        rule.onNodeWithText(RouteSourceCopy.listFootnote(RouteDirection.Receive)).performScrollTo().assertIsDisplayed()
        pick(RouteSourceKey.Savings)
        rule.onNodeWithText("Savings").assertIsDisplayed()
        assertSameLayout(spending, bounds(tags))

        val savingsList = openList(RouteDirection.Receive)
        assertSameList(spendingList, savingsList)
        pick(RouteSourceKey.spending(mint.url))
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        assertSameLayout(spending, bounds(tags))
    }

    /** What the open list shows: its height, and each row's title and bounds. */
    private data class ListSnapshot(val height: Float, val rows: Map<String, DpRect>)

    private fun openList(direction: RouteDirection): ListSnapshot {
        rule.onNodeWithTag(RouteSourceTags.RowContent, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(direction.listTitle).assertIsDisplayed()
        val list = rule.onNodeWithTag(RouteSourceTags.List).getUnclippedBoundsInRoot()
        val keys = listOf(RouteSourceKey.spending(mint.url), RouteSourceKey.Savings)
        val rows = keys.associate { key ->
            val tag = RouteSourceTags.source(key)
            val title = if (key.mintUrl != null) "Spending · ${mint.name}" else "Savings"
            rule.onNode(hasTestTag(tag) and hasText(title, substring = true), useUnmergedTree = false).assertExists()
            title to rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        }
        return ListSnapshot((list.bottom - list.top).value, rows)
    }

    private fun sourceRow(key: RouteSourceKey) = rule.onNodeWithTag(RouteSourceTags.source(key))

    /** The review's Arrives row, showing [value]. */
    private fun arrivesRow(value: String) = valueRow(BitcoinReviewTags.Speed, value)

    /** One of the review's rows, by its tag, with [text] as its label or value. */
    private fun valueRow(tag: String, text: String) = rule.onNode(hasTestTag(tag) and hasText(text))

    /** Opens the Speed sheet from the Arrives row. */
    private fun openSpeed() {
        rule.onNodeWithTag(BitcoinReviewTags.Speed, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Speed").assertIsDisplayed()
        rule.onNodeWithTag(SpeedSheetTags.List).assertIsDisplayed()
    }

    private fun speedRow(tier: FeeTier) = rule.onNodeWithTag(SpeedSheetTags.tier(tier))

    /** A tier's row in the Speed sheet, with [text] as its title, supporting line or trailing fact. */
    private fun speedRow(tier: FeeTier, text: String) = rule.onNode(hasTestTag(SpeedSheetTags.tier(tier)) and hasText(text))

    private fun pick(key: RouteSourceKey) {
        sourceRow(key).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(RouteSourceTags.List).assertDoesNotExist()
    }

    private fun assertSameList(before: ListSnapshot, after: ListSnapshot) {
        assertEquals("the list's rows changed", before.rows.keys.toList(), after.rows.keys.toList())
        assertTrue("the list's height changed: ${before.height} → ${after.height}", abs(after.height - before.height) <= 1f)
        assertSameLayout(before.rows, after.rows)
    }

    private fun bounds(tags: List<String>): Map<String, DpRect> =
        tags.associateWith { rule.onNodeWithTag(it, useUnmergedTree = true).getUnclippedBoundsInRoot() }

    private fun assertSameLayout(before: Map<String, DpRect>, after: Map<String, DpRect>) {
        before.forEach { (tag, was) ->
            val now = after.getValue(tag)
            assertTrue("$tag top moved: $was → $now", abs((now.top - was.top).value) <= 1f)
            assertTrue("$tag height changed: $was → $now", abs(((now.bottom - now.top) - (was.bottom - was.top)).value) <= 1f)
        }
    }
}
