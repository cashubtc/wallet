package com.cashu.me.ui.send

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.PaymentStatusFacts
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SendPaymentStatusDetailsComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun paymentFactsStayVisibleAcrossProcessingSuccessAndFailure() {
        var phase by mutableStateOf(PaymentStatusPhase.Processing)

        compose.setCashuContent {
            PaymentStatusScreen(
                phase = phase,
                title = when (phase) {
                    PaymentStatusPhase.Processing -> "Sending payment…"
                    PaymentStatusPhase.Success -> "Payment sent"
                    PaymentStatusPhase.Failure -> "Payment failed"
                },
                facts = PaymentStatusFacts(
                    amount = "21 sat",
                    from = "Demo mint",
                    fee = DetailFee.UpTo("3 sat"),
                ),
            )
        }

        // While it runs and once it has gone, the amount sits under the title
        // and the lines say the rest, so landing moves nothing.
        assertAmountInSlot()
        val whileSending = lineTop()
        compose.runOnIdle { phase = PaymentStatusPhase.Success }
        assertAmountInSlot()
        assertEquals(whileSending, lineTop(), 0.5f)
        // A failure says why under the title, so the amount leads the line,
        // and a payment that didn't happen cost nothing.
        compose.runOnIdle { phase = PaymentStatusPhase.Failure }
        compose.onNodeWithText("21 sat from Demo mint").assertIsDisplayed()
        compose.onNodeWithText("network fee", substring = true).assertDoesNotExist()
    }

    @Test
    fun successAndFailureKeepTheSameGlyphAndTitleAnchors() {
        var phase by mutableStateOf(PaymentStatusPhase.Success)

        compose.setCashuContent {
            PaymentStatusScreen(
                phase = phase,
                facts = PaymentStatusFacts(amount = "21 sat"),
                title = when (phase) {
                    PaymentStatusPhase.Processing -> "Processing"
                    PaymentStatusPhase.Success -> "Payment sent"
                    PaymentStatusPhase.Failure -> "Payment failed"
                },
                detail = if (phase == PaymentStatusPhase.Failure) {
                    "The payment could not be completed."
                } else {
                    null
                },
                onDone = {},
            )
        }

        compose.mainClock.advanceTimeBy(1_000)
        val successGlyphTop = compose.onNodeWithContentDescription("Success")
            .fetchSemanticsNode().boundsInRoot.top
        val successTitleTop = compose.onNodeWithText("Payment sent")
            .fetchSemanticsNode().boundsInRoot.top

        compose.runOnIdle { phase = PaymentStatusPhase.Failure }
        compose.mainClock.advanceTimeBy(1_000)
        val failureGlyphTop = compose.onNodeWithContentDescription("Failed")
            .fetchSemanticsNode().boundsInRoot.top
        val failureTitleTop = compose.onNodeWithText("Payment failed")
            .fetchSemanticsNode().boundsInRoot.top

        assertEquals(successGlyphTop, failureGlyphTop, 0.5f)
        assertEquals(successTitleTop, failureTitleTop, 0.5f)
    }

    private fun assertAmountInSlot() {
        compose.onNodeWithContentDescription("Amount: 21 sat", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(FromLine).assertIsDisplayed()
    }

    private fun lineTop(): Float = compose.onNodeWithText(FromLine).fetchSemanticsNode().boundsInRoot.top

    private companion object {
        const val FromLine = "From Demo mint, up to 3 sat network fee"
    }
}
