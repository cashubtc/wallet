package com.cashu.me.ui.send

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountFormatter
import com.cashu.me.rails.PaymentRailID
import com.cashu.me.rails.PendingKind
import com.cashu.me.rails.RailPaymentResult
import com.cashu.me.ui.setCashuContent
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Bitcoin payment whose broadcast had no definite answer (onchain-wallet.md
 * §5): the pending clock titled "Checking Payment" with Check Again and Done,
 * the words iOS and Move use too.
 */
@RunWith(AndroidJUnit4::class)
class OnchainUnconfirmedTerminalComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aPossiblySentPaymentIsCheckingPaymentWithCheckAgain() {
        var checking by mutableStateOf(false)
        var checks = 0
        var closed = 0
        val details = SendPaymentDetails(
            listOf(
                SendPaymentDetailRow(
                    SendPaymentDetailKey.Amount,
                    "Amount",
                    SendPaymentDetailValue.Sats(20_000),
                    valueMonospaced = true,
                ),
            ),
        )
        val pending = RailPaymentResult.Pending(
            railId = PaymentRailID.Onchain,
            kind = PendingKind.PossiblySent,
            amountSat = 20_000,
            feeSat = 846,
            reference = "a".repeat(64),
        )
        compose.setCashuContent {
            UnconfirmedTerminal(
                status = SendFlow.Step.Unconfirmed(details = details, pending = pending, checking = checking),
                formatter = AmountFormatter(Locale.US),
                display = AmountDisplayContext(),
                onOpenExplorer = {},
                onClose = { closed += 1 },
                onCheck = { checks += 1 },
            )
        }

        compose.onNodeWithText("Checking Payment").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsDisplayed()
        compose.onNodeWithText("Check Again").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, checks) }
        assertTextAbsent("Payment may have been sent")
        assertTextAbsent("Try Again")

        // While it asks, the title stays and Check Again steps aside.
        compose.runOnIdle { checking = true }
        compose.onNodeWithText("Checking Payment").assertIsDisplayed()
        compose.waitUntil(5_000) {
            nodesWithText("Check Again") == 0
        }
        compose.onNodeWithText("Done").performClick()
        compose.runOnIdle { assertEquals(1, closed) }
    }

    private fun assertTextAbsent(text: String) {
        assertEquals(0, nodesWithText(text))
    }

    private fun nodesWithText(text: String): Int = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size
}
