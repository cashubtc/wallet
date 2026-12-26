package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.graphics.writeToTestStorage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentStatusAccessibilityComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun changingStatusTitleIsAPoliteLiveRegion() {
        compose.setCashuContent {
            PaymentStatusScreen(
                phase = PaymentStatusPhase.Success,
                title = "Payment sent",
                onDone = {},
            )
        }

        val semantics = compose.onNodeWithText("Payment sent")
            .fetchSemanticsNode()
            .config

        assertEquals(LiveRegionMode.Polite, semantics[SemanticsProperties.LiveRegion])
    }

    @Test
    fun largeTextShowsEveryFactWhole() {
        val facts = PaymentStatusFacts(
            amount = "21,000,000 sat",
            to = "A receiving mint with a deliberately long descriptive name",
            from = "mint.northwind-industries-holdings.example.com",
            fee = DetailFee.Amount("21,000 sat", isNetwork = true),
        )
        compose.setCashuContent(fontScale = 2f) {
            Surface(Modifier.testTag("accessible-payment-details")) {
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    DetailLines { facts.lines(amountIsShown = false, failed = false).forEach { DetailLine(it) } }
                }
            }
        }
        compose.onNodeWithTag("accessible-payment-details").captureToImage()
            .asAndroidBitmap().writeToTestStorage("payment-details-large-text")
        assertShownWhole("21,000,000 sat to ${facts.to}")
        assertShownWhole("From ${facts.from}, 21,000 sat network fee")
    }

    @Test
    fun longMintNameWrapsAtDefaultTextSize() {
        val mint = "A receiving mint with a deliberately long descriptive name"
        compose.setCashuContent {
            Surface {
                Column(Modifier.width(320.dp)) { DetailLines { DetailLine("From $mint") } }
            }
        }
        assertShownWhole("From $mint")
    }

    private fun assertShownWhole(words: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse("\"$words\" must remain readable", layout.hasVisualOverflow)
        assertFalse(
            "\"$words\" must not end in an ellipsis",
            (0 until layout.lineCount).any { layout.isLineEllipsized(it) },
        )
    }

    @Test
    fun amountStaysSteadyWhenThePaymentLands() {
        val phase = mutableStateOf(PaymentStatusPhase.Processing)
        compose.mainClock.autoAdvance = false
        compose.setCashuContent(darkTheme = true) {
            Surface {
                PaymentStatusScreen(phase = phase.value,
                    title = if (phase.value == PaymentStatusPhase.Processing) "Processing" else "Payment sent",
                    facts = PaymentStatusFacts(amount = "27,237 sat"), onDone = {})
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        fun amountBrightness(): Float {
            val pixels = compose.onNodeWithContentDescription("Amount: 27,237 sat", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            var sum = 0f
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) sum += pixels[x, y].red
            return sum / (pixels.width * pixels.height)
        }
        // The amount is up while the payment runs; landing changes only the
        // icon and the title.
        val processing = amountBrightness()
        assertTrue("Amount must be visible while the payment runs", processing > 0.02f)
        compose.runOnIdle { phase.value = PaymentStatusPhase.Success }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(32)
        assertEquals("Amount must not fade as the payment lands", processing, amountBrightness(), 0.01f)
        compose.mainClock.advanceTimeBy(700)
        assertEquals("Amount must not move once the payment has landed", processing, amountBrightness(), 0.01f)
    }

}
