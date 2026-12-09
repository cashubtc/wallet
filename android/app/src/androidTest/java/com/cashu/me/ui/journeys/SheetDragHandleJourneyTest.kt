package com.cashu.me.ui.journeys

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.testing.UiTestTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A tap on a sheet's drag handle must never park the sheet half open. These
 * sheets used to keep a half-open stop: the handle tap parked them there and
 * system Back then did nothing. With no half-open stop, Material's handle tap
 * closes the sheet, and the page that opened it stays.
 */
@RunWith(AndroidJUnit4::class)
class SheetDragHandleJourneyTest {
    @get:Rule(order = 0)
    val compose = createEmptyComposeRule()

    @get:Rule(order = 1)
    val failureArtifacts = UiFailureArtifactsRule(compose) { launched?.close() }

    private val robot by lazy { WalletJourneyRobot(compose) }
    private var launched: LaunchedFixture? = null

    @Test
    fun dragHandleTapClosesTheKeyRevealSheet() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
            .tapDescription("Settings")
            .tapText("Locked Ecash")
            .tapText("Reveal key")
            .awaitText("Reveal Private Key")
            .tapDescription("Drag handle")
        SystemClock.sleep(800)
        compose.waitForIdle()

        robot.assertTextDoesNotExist("Reveal Private Key", timeoutMillis = 4_000)
        // Still on Locked Ecash: Settings has a Locked Ecash row too, so check
        // for the page's own button.
        robot.awaitText("Reveal key")
    }

    @Test
    fun dragHandleTapClosesTheLockedEcashExplainer() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
            .tapDescription("Settings")
            .tapText("Locked Ecash")
            .tapDescription("How locking works")
            .awaitText("Got it")
            .tapDescription("Drag handle")
        SystemClock.sleep(800)
        compose.waitForIdle()

        robot.assertTextDoesNotExist("Got it", timeoutMillis = 4_000)
        robot.awaitText("Reveal key")
    }
}
