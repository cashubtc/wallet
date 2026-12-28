package com.cashu.me.ui.receive.nfc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.receive.CashuRequestDetailActions
import com.cashu.me.ui.receive.CashuRequestDetailBody
import com.cashu.me.ui.receive.CashuRequestDetailModel
import com.cashu.me.ui.receive.CashuRequestSamples
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What comes next on the Cashu Request page, the amount's button or Tap, driven through the page itself. */
@RunWith(AndroidJUnit4::class)
class TapReceivePillComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private fun setPage(
        model: CashuRequestDetailModel,
        actions: CashuRequestDetailActions = CashuRequestDetailActions(),
        fontScale: Float = 1f,
        width: Int = 360,
    ) {
        compose.setCashuContent(fontScale = fontScale) {
            Box(Modifier.width(width.dp)) {
                CashuRequestDetailBody(model = model, actions = actions, animate = false)
            }
        }
    }

    @Test
    fun missingAmountIsOneButtonThatSetsIt() {
        var edits = 0
        setPage(CashuRequestSamples.AnyAmount, CashuRequestDetailActions(onEditAmount = { edits++ }))

        compose.onNodeWithText("Set an amount").assertIsDisplayed().assertHasClickAction().performClick()
        assertEquals(1, edits)
        // Tap waits for the amount too, and doesn't ask for it a second time.
        compose.onNodeWithTag(TapReceivePillTag).assertDoesNotExist()
        compose.onNodeWithText("Amount").assertDoesNotExist()
    }

    @Test
    fun withoutNfcTheButtonIsTheSame() {
        var edits = 0
        setPage(CashuRequestSamples.NewWithoutNfc, CashuRequestDetailActions(onEditAmount = { edits++ }))

        compose.onNodeWithTag(TapReceivePillTag).assertDoesNotExist()
        compose.onNodeWithText("Set an amount").assertIsDisplayed().assertHasClickAction().performClick()
        assertEquals(1, edits)
        compose.onNodeWithText("Amount").assertDoesNotExist()
    }

    /** Set, the amount takes its row and Tap takes the button's place, which leaves nothing behind. */
    @Test
    fun settingTheAmountTradesTheButtonForTap() {
        var model by mutableStateOf(CashuRequestSamples.AnyAmount)
        compose.setCashuContent {
            Box(Modifier.width(360.dp)) {
                CashuRequestDetailBody(model = model, actions = CashuRequestDetailActions(), animate = true)
            }
        }
        val button = compose.onNodeWithText("Set an amount").fetchSemanticsNode().boundsInRoot

        model = CashuRequestSamples.AmountConnected
        compose.waitForIdle()

        compose.onNodeWithText("Set an amount").assertDoesNotExist()
        val line = compose.onNodeWithTag(TapReceivePillTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(button.center.x, line.center.x, 1f)
        compose.onNodeWithText("₿21", useUnmergedTree = true).assertIsDisplayed()
    }

    /** Tap can't work without an amount, so that comes before switching NFC on. */
    @Test
    fun withNfcOffTheAmountIsAskedForFirst() {
        var edits = 0
        setPage(CashuRequestSamples.NfcOff.copy(amount = null), CashuRequestDetailActions(onEditAmount = { edits++ }))

        compose.onNodeWithText("NFC is off.", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Set an amount").performClick()
        assertEquals(1, edits)
    }

    @Test
    fun aRequestThatCantBeGivenAnAmountSaysSoInItsRow() {
        setPage(CashuRequestSamples.ReusableReceived)

        compose.onNodeWithText("Set an amount").assertDoesNotExist()
        compose.onNodeWithText("Any amount", useUnmergedTree = true).assertExists()
    }

    /** The line says what is off, and all of it is the button that opens the phone's switch. */
    @Test
    fun nfcOffSaysSoAndOpensItsSettings() {
        var opened = 0
        setPage(CashuRequestSamples.NfcOff, CashuRequestDetailActions(onOpenNfcSettings = { opened++ }))

        compose.onNodeWithTag(TapReceivePillTag)
            .assertIsDisplayed()
            .assert(hasText("NFC is off. Open Settings"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsEqualTo(48.dp)
            .performClick()
        assertEquals(1, opened)
    }

    @Test
    fun aWalletWithoutMintsIsToldToAddOne() {
        setPage(CashuRequestSamples.NeedsSetup)

        compose.onNodeWithTag(TapReceivePillTag).assertHasNoClickAction()
        compose.onNodeWithText("Add a mint to receive by NFC", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun readyIsNotAButtonAndSaysWhatToDo() {
        setPage(CashuRequestSamples.AmountConnected)

        compose.onNodeWithTag(TapReceivePillTag).assertHasNoClickAction()
        compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun lineGrowsInsteadOfClippingAtLargeFont() {
        setPage(CashuRequestSamples.AmountConnected, fontScale = 2f, width = 280)

        val pill = compose.onNodeWithTag(TapReceivePillTag).fetchSemanticsNode().boundsInRoot
        val line = compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(line.bottom <= pill.bottom)
        assertTrue(line.right <= pill.right)
    }
}
