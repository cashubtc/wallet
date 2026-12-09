package com.cashu.me.ui.journeys

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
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
 * A tap on a sheet's drag handle followed by one system Back must never leave
 * the sheet open. These sheets used to keep a half-open stop: the handle tap
 * parked them there and Back then did nothing.
 */
@RunWith(AndroidJUnit4::class)
class SheetDragHandleJourneyTest {
    @get:Rule(order = 0)
    val compose = createEmptyComposeRule()

    @get:Rule(order = 1)
    val failureArtifacts = UiFailureArtifactsRule(compose) { launched?.close() }

    private val robot by lazy { WalletJourneyRobot(compose) }
    private val device by lazy { UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()) }
    private var launched: LaunchedFixture? = null

    @Test
    fun oneBackClosesTheKeyRevealSheetAfterItsDragHandleIsTapped() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
            .tapDescription("Settings")
            .tapText("Locked Ecash")
            .tapText("Reveal key")
            .awaitText("Reveal Private Key")
            .tapDescription("Drag handle")
        SystemClock.sleep(800)
        compose.waitForIdle()

        device.pressBack()
        robot.assertTextDoesNotExist("Reveal Private Key", timeoutMillis = 4_000)
        robot.awaitText("Locked Ecash")
    }

    @Test
    fun oneBackClosesTheLockedEcashExplainerAfterItsDragHandleIsTapped() {
        launched = AppTestFixture.launch(FixtureMode.FundedWithHistory)
        robot.awaitTag(UiTestTags.WalletScreen)
            .tapDescription("Settings")
            .tapText("Locked Ecash")
            .tapDescription("How locking works")
            .awaitText("Got it")
            .tapDescription("Drag handle")
        SystemClock.sleep(800)
        compose.waitForIdle()

        device.pressBack()
        robot.assertTextDoesNotExist("Got it", timeoutMillis = 4_000)
        robot.awaitText("Locked Ecash")
    }
}
