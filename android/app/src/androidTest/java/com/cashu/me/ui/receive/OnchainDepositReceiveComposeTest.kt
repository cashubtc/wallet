package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.onchainDepositSpoken
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Bitcoin address once a deposit has been seen: the amount and how far it is
 * stand in the code's square, which never moves, and the button retries only
 * once the wallet needs a hand.
 */
@RunWith(AndroidJUnit4::class)
class OnchainDepositReceiveComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theDepositKeepsItsPlaceAndOnlyRetriesOnceAttentionIsNeeded() {
        var status by mutableStateOf<OnchainDepositStatus>(OnchainDepositStatus.InMempool(2_317))
        var retries = 0
        compose.setCashuContent {
            Column {
                DisplayFace(
                    quote = MintQuoteInfo(
                        id = "deposit", request = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh", amount = null,
                        paymentMethod = PaymentMethodKind.Onchain, state = MintQuoteState.Unpaid,
                        expiryEpochSeconds = null,
                    ),
                    creating = false,
                    amountLabel = null,
                    receivedAmountLabel = null,
                    settlementState = null,
                    mintName = "Demo mint",
                    descriptionLabel = null,
                    errorText = null,
                    amountPrimary = AmountDisplayPrimary.Sats,
                    onFlipAmountPrimary = {},
                    fiatPrice = null,
                    fiatCurrencyCode = "USD",
                    useBitcoinSymbol = true,
                    depositStatus = status,
                    requiredConfirmations = 3,
                    showsPayment = true,
                    onDone = {},
                    explorerLabel = "View address in explorer",
                    onCopy = {},
                    onRetryPendingMint = { retries++ },
                    onEditReusableAmount = null,
                    onEditReusableDescription = null,
                    explorerUrl = null,
                    onDetails = {},
                )
            }
        }

        val deposit = compose.onNodeWithTag(UiTestTags.ReceiveOnchainStatus)
        val place = deposit.fetchSemanticsNode().boundsInRoot
        for (next in listOf(
            OnchainDepositStatus.InMempool(2_317),
            OnchainDepositStatus.Confirming(300_000, confirmations = 2),
            OnchainDepositStatus.Adding(300_000),
            OnchainDepositStatus.Retrying(300_000, needsAttention = false),
            OnchainDepositStatus.Retrying(300_000, needsAttention = true),
        )) {
            compose.runOnIdle { status = next }
            compose.waitForIdle()
            val node = deposit.fetchSemanticsNode()
            assertEquals("The deposit must hold still at $next", place, node.boundsInRoot)
            assertEquals(
                listOf(onchainDepositSpoken(next, requiredConfirmations = 3, useBitcoinSymbol = true)),
                node.config.getOrNull(SemanticsProperties.ContentDescription),
            )
            if (next.needsAttention) {
                compose.onNodeWithText("Retry Now").assertIsDisplayed().performClick()
                compose.runOnIdle { assertEquals(1, retries) }
            } else {
                compose.onNodeWithText("Done").assertIsDisplayed()
                compose.onAllNodesWithText("Retry Now").assertCountEquals(0)
            }
        }
        // Where the money goes is still said beside it.
        compose.onNodeWithText("To Demo mint").assertIsDisplayed()
    }
}
