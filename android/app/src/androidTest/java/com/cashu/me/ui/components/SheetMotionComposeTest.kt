package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.setCashuContent
import com.cashu.me.ui.shell.WalletFlow
import com.cashu.me.ui.shell.WalletFlowSheetHost
import com.cashu.me.ui.theme.CashuMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class SheetMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor = 1f
    }
    // Exercise real interpolation even when the test device disables animations.
    @get:Rule val compose = createComposeRule(effectContext = durationScale)

    @Test
    fun unitSelectionAppliesOnTheTapAndRepeatedTapsSelectOnlyOnce() {
        val selected = mutableListOf<String>()
        var dismissals = 0
        compose.setCashuContent {
            UnitPickerSheet(
                units = listOf("sat", "usd"),
                selectedUnit = "sat",
                onSelect = { selected += it },
                onDismiss = { dismissals++ },
            )
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("USD").performClick()
        compose.onNodeWithText("SAT").performClick()
        compose.mainClock.advanceTimeBy(32)
        // The choice is in before the sheet has gone; the close waits for it.
        compose.runOnIdle {
            assertEquals(listOf("usd"), selected)
            assertEquals(0, dismissals)
        }

        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertEquals(listOf("usd"), selected)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun anyMintSelectionAlsoAppliesOnTheTap() {
        var selections = 0
        var dismissals = 0
        compose.setCashuContent {
            MintPickerSheet(
                mints = emptyList(),
                activeMintUrl = null,
                allowAnyMint = true,
                onSelect = { assertEquals(null, it); selections++ },
                onDismiss = { dismissals++ },
            )
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("Any mint").performClick()
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle {
            assertEquals(1, selections)
            assertEquals(0, dismissals)
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertEquals(1, selections)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun aChoiceThatActsWaitsForTheSheetToGo() {
        val events = mutableListOf<String>()
        compose.setCashuContent {
            MintPickerSheet(
                mints = emptyList(),
                activeMintUrl = null,
                allowAnyMint = true,
                actsAfterClose = true,
                onSelect = { events += "select" },
                onDismiss = { events += "dismiss" },
            )
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.onNodeWithText("Any mint").performClick()
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle { assertTrue(events.isEmpty()) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { assertEquals(listOf("select", "dismiss"), events) }
    }

    @Test
    fun aButtonArrivingWhereTheUserTappedTakesNoPressUntilTheSwapEnds() {
        val shown = mutableStateOf(false)
        var presses = 0
        compose.setCashuContent {
            if (shown.value) {
                Button(onClick = { presses++ }, modifier = Modifier.settlesBeforePresses()) { Text("Import") }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { shown.value = true }
        compose.mainClock.advanceTimeByFrame()

        // The second tap of a double tap: taken, with the button looking as usual.
        compose.onNodeWithText("Import").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(0, presses) }

        compose.mainClock.advanceTimeBy(CashuMotion.SharedAxisDurationMs.toLong())
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Import").performClick()
        compose.runOnIdle { assertEquals(1, presses) }
    }

    @Test
    fun aButtonRelabelledInPlaceSettlesAgain() {
        val label = mutableStateOf("Review Import")
        var presses = 0
        compose.setCashuContent {
            Button(
                onClick = { presses++ },
                modifier = Modifier.settlesBeforePresses(key = label.value),
            ) { Text(label.value) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Review Import").performClick()
        compose.runOnIdle { assertEquals(1, presses) }

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { label.value = "Import" }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Import").performClick()
        compose.runOnIdle { assertEquals(1, presses) }

        compose.mainClock.advanceTimeBy(CashuMotion.SharedAxisDurationMs.toLong())
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Import").performClick()
        compose.runOnIdle { assertEquals(2, presses) }
    }

    @Test
    fun disabledAnimationsStillDeliverTheSelection() {
        durationScale.scaleFactor = 0f
        val selected = mutableListOf<String>()
        compose.setCashuContent {
            UnitPickerSheet(
                units = listOf("sat", "usd"),
                selectedUnit = "sat",
                onSelect = { selected += it },
                onDismiss = {},
            )
        }
        compose.onNodeWithText("USD").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("usd"), selected) }
    }

    /** What waits for a sheet starts when it has left the screen, not when its spring has settled below. */
    @Test
    fun theActionRunsAsSoonAsTheSheetIsOffTheScreen() {
        lateinit var dismiss: SheetDismissAction
        var acted = false
        compose.setCashuContent {
            val sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
            dismiss = rememberSheetDismissAction(sheetState)
            CashuModalBottomSheet(sheetState = sheetState, onDismissRequest = {}) {
                Box(Modifier.height(400.dp)) { Text("Receive") }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { dismiss { acted = true } }

        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle { assertFalse("Still on its way down", acted) }
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle { assertTrue(acted) }
    }

    @Test
    fun interruptedDismissalRestoresBackdropAndDoesNotDispatchTheAction() {
        lateinit var sheetState: SheetState
        lateinit var scope: CoroutineScope
        lateinit var dismiss: SheetDismissAction
        val events = mutableListOf<String>()
        compose.setCashuContent {
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
            scope = rememberCoroutineScope()
            dismiss = rememberSheetDismissAction(sheetState)
            CashuModalBottomSheet(
                sheetState = sheetState,
                onDismissRequest = {},
                onBackdropVisibilityChanged = { events += "backdrop:$it" },
            ) { Box(Modifier.height(400.dp)) { Text("Receipt") } }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        var startingOffset = 0f
        compose.runOnIdle {
            assertTrue(sheetState.isVisible)
            startingOffset = sheetState.requireOffset()
            events.clear()
            dismiss { events += "action" }
        }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle {
            assertEquals(listOf("backdrop:false"), events)
            assertTrue(sheetState.isVisible)
            assertTrue(sheetState.requireOffset() > startingOffset)
            scope.launch { sheetState.show() }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertTrue(sheetState.isVisible)
            assertEquals(listOf("backdrop:false", "backdrop:true"), events)
            dismiss { events += "action" }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertFalse(sheetState.isVisible)
            assertEquals(listOf("backdrop:false", "backdrop:true", "backdrop:false", "action"), events)
        }
    }

    @Test
    fun lockThatClearsWhileTheSheetTurnsBackUpStillFinishesTheRise() {
        lateinit var sheetState: SheetState
        lateinit var scope: CoroutineScope
        val locked = mutableStateOf(false)
        compose.setCashuContent {
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
            scope = rememberCoroutineScope()
            KeepSheetUpWhileLocked(sheetState, locked.value)
            CashuModalBottomSheet(sheetState = sheetState, onDismissRequest = {}) {
                Box(Modifier.height(400.dp)) { Text("Request") }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        var openOffset = 0f
        compose.runOnIdle {
            openOffset = sheetState.requireOffset()
            scope.launch { sheetState.hide() }
        }
        compose.mainClock.advanceTimeBy(96)
        // Money starts moving mid-close; it turns back up, and the lock then
        // clears a moment into the rise (a payer's phone pulled away).
        compose.runOnIdle { locked.value = true }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { locked.value = false }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertTrue(sheetState.isVisible)
            assertFalse(sheetState.isAnimationRunning)
            assertEquals(openOffset, sheetState.requireOffset(), 1f)
        }
    }

    @Test
    fun lockedPaymentSheetRejectsProgrammaticDismissal() {
        var dismissals = 0
        compose.setCashuContent {
            WalletFlowSheetHost(
                flow = WalletFlow.Send,
                dismissLocked = true,
                onBackdropVisibilityChanged = {},
                onDismissed = { dismissals++ },
                snackbarHostState = remember { SnackbarHostState() },
            ) { _, close ->
                PrimaryButton(text = "Close payment", onClick = close)
            }
        }
        compose.onNodeWithText("Close payment").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, dismissals) }
        compose.onNodeWithText("Close payment").assertExists()
    }
}
