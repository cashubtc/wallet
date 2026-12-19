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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.components.SegmentedGroup
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TapReceiveSegmentComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun missingAmountIsOneButtonThatAddsIt() {
        var pressed = 0
        compose.setCashuContent {
            Box(Modifier.width(360.dp)) {
                SegmentedGroup {
                    segment(key = "tap") { shape ->
                        TapReceiveSegment(look = TapReceiveLook.NeedsAmount, shape = shape, onClick = { pressed++ })
                    }
                }
            }
        }

        compose.onNodeWithTag(TapReceiveSegmentTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(1, pressed)
        // One stop that reads the title and what to do.
        compose.onNodeWithText("Receive by tap", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Add an amount to turn it on", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun readyIsNotAButtonAndSaysWhatToDo() {
        var look by mutableStateOf(TapReceiveLook.NeedsAmount)
        compose.setCashuContent {
            SegmentedGroup {
                segment(key = "tap") { shape ->
                    TapReceiveSegment(
                        look = look,
                        shape = shape,
                        onClick = { }.takeIf { look == TapReceiveLook.NeedsAmount },
                    )
                }
            }
        }
        look = TapReceiveLook.Ready
        compose.waitForIdle()

        compose.onNodeWithTag(TapReceiveSegmentTag).assertHasNoClickAction()
        compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun segmentGrowsInsteadOfClippingAtLargeFont() {
        compose.setCashuContent(fontScale = 2f) {
            Box(Modifier.width(280.dp)) {
                SegmentedGroup {
                    segment(key = "tap") { shape ->
                        TapReceiveSegment(look = TapReceiveLook.Ready, shape = shape, onClick = null)
                    }
                }
            }
        }

        val segment = compose.onNodeWithTag(TapReceiveSegmentTag).fetchSemanticsNode().boundsInRoot
        val line = compose.onNodeWithText("Ask the sender to hold their phone near yours", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(line.bottom <= segment.bottom)
        assertTrue(line.right <= segment.right)
        assertTrue(segment.height >= with(compose.density) { 48.dp.toPx() })
    }
}
