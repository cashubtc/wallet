package com.cashu.me.ui.receive.nfc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.receive.CashuRequestChoice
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

/** Receiving by tap, a line on the Cashu Request page, driven through the page itself. */
@RunWith(AndroidJUnit4::class)
class TapReceiveLineComposeTest {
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
    fun missingAmountIsOneButtonThatAddsIt() {
        val edited = mutableListOf<CashuRequestChoice.Field>()
        setPage(CashuRequestSamples.AnyAmount, CashuRequestDetailActions(onEdit = { edited += it }))

        compose.onNodeWithTag(TapReceiveLineTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        assertEquals(listOf(CashuRequestChoice.Field.Amount), edited)
        compose.onNodeWithText("Add an amount to receive by tap", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun nfcOffOpensItsSettings() {
        var opened = 0
        setPage(CashuRequestSamples.NfcOff, CashuRequestDetailActions(onOpenNfcSettings = { opened++ }))

        compose.onNodeWithTag(TapReceiveLineTag).assertHasClickAction().performClick()
        assertEquals(1, opened)
        compose.onNodeWithText("Turn on NFC to receive by tap", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun readyIsNotAButtonAndSaysWhatToDo() {
        setPage(CashuRequestSamples.AmountConnected)

        compose.onNodeWithTag(TapReceiveLineTag).assertHasNoClickAction()
        compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun lineGrowsInsteadOfClippingAtLargeFont() {
        setPage(CashuRequestSamples.AmountConnected, fontScale = 2f, width = 280)

        val line = compose.onNodeWithTag(TapReceiveLineTag).fetchSemanticsNode().boundsInRoot
        val words = compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(words.bottom <= line.bottom)
        assertTrue(words.right <= line.right + 1f)
    }
}
