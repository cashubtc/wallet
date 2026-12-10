package com.cashu.me.ui.journeys

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full-screen overlays the shell draws over the tabs (the QR scanner)
 * must own the screen: touches on their empty space and accessibility focus
 * must never reach the wallet underneath.
 */
@RunWith(AndroidJUnit4::class)
class ShellOverlayJourneyTest {
    @get:Rule(order = 0)
    val compose = createEmptyComposeRule()

    @get:Rule(order = 1)
    val failureArtifacts = UiFailureArtifactsRule(compose) { launched?.close() }

    private val robot by lazy { WalletJourneyRobot(compose) }
    private var launched: LaunchedFixture? = null

    @Test
    fun tapOnEmptyScannerSpaceDoesNotReachTheWalletBehindIt() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
        // Where Home's Send button sits, in the scanner's coordinates (both fill the window).
        val send = compose.onNodeWithTag(UiTestTags.WalletSend, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center

        robot.tapTag(UiTestTags.WalletScan)
            .awaitTag(UiTestTags.ScannerRoot)
            .awaitText("Camera Access Needed")

        compose.onNodeWithTag(UiTestTags.ScannerRoot).performTouchInput { click(Offset(send.x, send.y)) }
        SystemClock.sleep(800)
        compose.waitForIdle()

        assertTrue(
            "A tap on the scanner's empty space opened Send behind it",
            compose.onAllNodes(hasTestTag(UiTestTags.SendSheet), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        robot.awaitText("Camera Access Needed")
    }

    @Test
    fun walletBehindTheScannerIsHiddenFromAccessibility() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
            .tapTag(UiTestTags.WalletScan)
            .awaitTag(UiTestTags.ScannerRoot)
            .awaitText("Camera Access Needed")

        // TalkBack reads the merged semantics tree: nothing of Home may remain in it.
        assertTrue(
            "Home's Send button is still reachable by accessibility services behind the scanner",
            compose.onAllNodes(hasTestTag(UiTestTags.WalletSend), useUnmergedTree = false)
                .fetchSemanticsNodes().isEmpty(),
        )

        robot.tapDescription("Close")
            .awaitTag(UiTestTags.WalletSend)
    }
}
