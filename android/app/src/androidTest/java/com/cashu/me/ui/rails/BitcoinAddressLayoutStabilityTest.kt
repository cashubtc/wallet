package com.cashu.me.ui.rails

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.Rails.RailQuote
import com.cashu.me.Core.Rails.RailQuoteResult
import com.cashu.me.Core.Rails.RouteOption
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.OnchainMeltFeeOption
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.bitcoin.BitcoinAddressReceiveFace
import com.cashu.me.ui.bitcoin.BitcoinReceiveTags
import com.cashu.me.ui.bitcoin.PrivatePaymentContext
import com.cashu.me.ui.bitcoin.PrivatePaymentRow
import com.cashu.me.ui.bitcoin.PrivatePaymentRowTestTag
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.testing.UiTestTags
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Flipping Private on a Bitcoin address must feel like changing one value
 * (docs/product/onchain-wallet.md §8): the Send review and the Receive face
 * keep their height and every row's position (±1 dp) whichever rail is shown.
 */
@RunWith(AndroidJUnit4::class)
class BitcoinAddressLayoutStabilityTest {
    @get:Rule
    val rule = createComposeRule()

    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val mint = MintInfo(url = "https://mint.example", name = "Example Mint", balance = 50_000)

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

    private val onchainOption: RouteOption = run {
        val detail = OnchainQuoteDetail(
            address = address,
            options = OnchainQuoteOptions(),
            rates = FeeTierRates(1.0, 2.0, 5.0),
            ratesFailed = false,
            sendMax = false,
            spendableSat = 80_000,
        )
        RouteOption(
            PaymentRailID.Onchain,
            PaymentPrivacy.Standard,
            RailQuoteResult.Quoted(RailQuote(PaymentRailID.Onchain, PaymentPrivacy.Standard, 10_000, 281, false, 10_281, detail)),
        )
    }

    @Test
    fun flippingPrivateOnSendReviewMovesNothing() {
        var isPrivate by mutableStateOf(true)
        rule.setCashuContent {
            Box(Modifier.size(width = 411.dp, height = 820.dp)) {
                RailReview(
                    option = if (isPrivate) cashuOption else onchainOption,
                    context = RailReviewContext(
                        amountSats = 10_000,
                        decoded = PaymentRequestDecodeResult.Onchain(address),
                        privacyRow = {
                            PrivatePaymentRow(
                                isPrivate = isPrivate,
                                onPrivateChange = { isPrivate = it },
                                context = PrivatePaymentContext.Send,
                            )
                        },
                        routeNotes = emptyList(),
                        payable = true,
                        requoting = false,
                        confirmError = null,
                        formatter = AmountFormatter(),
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
        }
        val tags = listOf(
            BitcoinReviewTags.Root,
            BitcoinReviewTags.Hero,
            BitcoinReviewTags.Private,
            BitcoinReviewTags.Speed,
            BitcoinReviewTags.SpeedTiers,
            BitcoinReviewTags.NetworkFee,
            BitcoinReviewTags.Total,
            BitcoinReviewTags.From,
            BitcoinReviewTags.Note,
            UiTestTags.SendPaymentSubmit,
        )
        rule.onNodeWithText("Ecash · Example Mint").assertExists()
        val private = bounds(tags)

        rule.onNodeWithTag(PrivatePaymentRowTestTag).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Your Bitcoin · Automatic").assertExists()
        assertSameLayout(private, bounds(tags))

        rule.onNodeWithTag(PrivatePaymentRowTestTag).performClick()
        rule.waitForIdle()
        assertSameLayout(private, bounds(tags))
    }

    @Test
    fun flippingPrivateOnReceiveMovesNothing() {
        var isPrivate by mutableStateOf(true)
        rule.setCashuContent {
            Box(Modifier.size(width = 411.dp, height = 820.dp)) {
                BitcoinAddressReceiveFace(
                    qrContent = if (isPrivate) address else "bitcoin:bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
                    address = if (isPrivate) address else "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
                    privacyRow = {
                        PrivatePaymentRow(
                            isPrivate = isPrivate,
                            onPrivateChange = { isPrivate = it },
                            context = PrivatePaymentContext.Receive,
                        )
                    },
                    amountValue = "Any amount",
                    toValue = if (isPrivate) "Ecash · Example Mint" else "Your Bitcoin",
                    explorerUrl = "https://mempool.space/address/$address",
                    onOpenExplorer = {},
                    onCopyAddress = {},
                    onCopy = {},
                    onQrUsed = {},
                )
            }
        }
        val tags = listOf(
            BitcoinReceiveTags.Root,
            BitcoinReceiveTags.Qr,
            BitcoinReceiveTags.Private,
            BitcoinReceiveTags.Address,
            BitcoinReceiveTags.Amount,
            BitcoinReceiveTags.To,
            BitcoinReceiveTags.Explorer,
            BitcoinReceiveTags.Copy,
        )
        val private = bounds(tags)
        rule.onNodeWithTag(PrivatePaymentRowTestTag).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Your Bitcoin").assertExists()
        assertSameLayout(private, bounds(tags))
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
