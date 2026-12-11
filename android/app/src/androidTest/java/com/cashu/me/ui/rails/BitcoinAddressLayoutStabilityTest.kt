package com.cashu.me.ui.rails

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Core.Rails.Cashu.CashuMeltDetail
import com.cashu.me.Core.Rails.FeeTierRates
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteDetail
import com.cashu.me.Core.Rails.Onchain.OnchainQuoteOptions
import com.cashu.me.Core.Rails.PaymentDestination
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteDecision
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Core.Rails.RoutePlan
import com.cashu.me.Core.Rails.RouteRequest
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.OnchainMeltFeeOption
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.bitcoin.BitcoinAddressReceiveFace
import com.cashu.me.ui.bitcoin.BitcoinReceiveTags
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.testing.UiTestTags
import kotlin.math.abs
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
 * with its reason.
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

    private val onchainOption = RouteOption(
        PaymentRailID.Onchain,
        PaymentPrivacy.Standard,
        RailQuoteResult.Quoted(RailQuote(PaymentRailID.Onchain, PaymentPrivacy.Standard, 10_000, 281, false, 10_281, onchainDetail)),
    )

    private fun plan(preference: PaymentPrivacy, onchain: RouteOption = onchainOption): RoutePlan {
        val candidates = listOf(cashuOption, onchain)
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
        BitcoinReviewTags.SpeedTiers,
        BitcoinReviewTags.NetworkFee,
        BitcoinReviewTags.Total,
        BitcoinReviewTags.Source,
        BitcoinReviewTags.Note,
        UiTestTags.SendPaymentSubmit,
    )

    /** Send → Review as the Send screen hosts it: the route row, its source list, one review. */
    private fun setSendReview(onchain: RouteOption = onchainOption) {
        var preference by mutableStateOf(PaymentPrivacy.Private)
        var listOpen by mutableStateOf(false)
        rule.setCashuContent {
            val current = plan(preference, onchain)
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
                        routeRow = {
                            RouteRow(
                                direction = RouteDirection.Send,
                                value = routeValue(current.selected),
                                onClick = { listOpen = true }.takeIf { sources.size > 1 },
                            )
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
                        onOptionsChange = {},
                        onRetry = {},
                        onChangeAmount = null,
                        onPickMint = {},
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

    @Test
    fun pickingAnotherSourceOnSendReviewMovesNothing() {
        setSendReview()
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        rule.onNodeWithText("Mint").assertIsDisplayed()
        val spending = bounds(sendTags)

        val spendingList = openList(RouteDirection.Send)
        pick(RouteSourceKey.Savings)
        rule.onNodeWithText("Savings").assertIsDisplayed()
        rule.onNodeWithText("Coins").assertIsDisplayed()
        rule.onNodeWithText("Automatic").assertIsDisplayed()
        assertSameLayout(spending, bounds(sendTags))

        val savingsList = openList(RouteDirection.Send)
        assertSameList(spendingList, savingsList)
        pick(RouteSourceKey.spending(mint.url))
        rule.onNodeWithText("Spending · Example Mint").assertIsDisplayed()
        assertSameLayout(spending, bounds(sendTags))
    }

    @Test
    fun theSourceListShowsEachSourceWithItsTradeoffAndFee() {
        setSendReview()
        openList(RouteDirection.Send)
        rule.onNodeWithText("Pay from").assertIsDisplayed()
        val spending = RouteSourceTags.source(RouteSourceKey.spending(mint.url))
        val savings = RouteSourceTags.source(RouteSourceKey.Savings)
        sourceRow(RouteSourceKey.spending(mint.url)).assertIsSelected().assertIsEnabled()
        sourceRow(RouteSourceKey.Savings).assertIsEnabled()
        rule.onNode(hasTestTag(spending) and hasText("Through your mint · ${sats(mint.balance)} available")).assertIsDisplayed()
        rule.onNode(hasTestTag(spending) and hasText("Up to ${sats(900)}")).assertIsDisplayed()
        rule.onNode(
            hasTestTag(savings) and hasText("Public on the Bitcoin network · ${sats(onchainDetail.spendableSat)} available"),
        ).assertIsDisplayed()
        rule.onNode(hasTestTag(savings) and hasText(sats(281))).assertIsDisplayed()
    }

    @Test
    fun aSourceThatCantPayIsListedDisabledWithItsReason() {
        setSendReview(
            onchain = RouteOption(
                PaymentRailID.Onchain,
                PaymentPrivacy.Standard,
                RailQuoteResult.Unaffordable(4_000, 10_281, onchainDetail),
            ),
        )
        openList(RouteDirection.Send)
        sourceRow(RouteSourceKey.Savings).assertIsNotEnabled()
        rule.onNode(
            hasTestTag(RouteSourceTags.source(RouteSourceKey.Savings)) and hasText("Not enough · ${sats(4_000)} available"),
        ).assertIsDisplayed()
        rule.onNodeWithText("Public on the Bitcoin network", substring = true).assertDoesNotExist()
    }

    @Test
    fun aFailedSourceIsListedDisabledWithItsFirstSentence() {
        setSendReview(
            onchain = RouteOption(
                PaymentRailID.Onchain,
                PaymentPrivacy.Standard,
                RailQuoteResult.Failed("Couldn't reach the Bitcoin server. Check your connection.", onchainDetail),
            ),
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
        rule.onNodeWithText("Arrives at your mint").assertIsDisplayed()
        rule.onNodeWithText("Your own address, public on the Bitcoin network").assertIsDisplayed()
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
