package com.cashu.me.ui.journeys

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.testing.UiTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Home's balance and actions stay pinned while Recent scrolls beneath them.
 * A tap on the header's empty space (the gap between Receive and Send) must
 * not open the row that happens to sit under it.
 */
@RunWith(AndroidJUnit4::class)
class HomePinnedHeaderJourneyTest {
    @get:Rule(order = 0)
    val compose = createEmptyComposeRule()

    @get:Rule(order = 1)
    val failureArtifacts = UiFailureArtifactsRule(compose) { launched?.close() }

    private var launched: LaunchedFixture? = null

    @Test
    fun tapOnThePinnedHeadersEmptySpaceDoesNotOpenARowScrolledBeneathIt() = withLargeTextAndLongRecent {
        // Scroll Recent so rows pass under the pinned header.
        repeat(2) {
            compose.onNodeWithTag(UiTestTags.WalletScreen).performTouchInput {
                // Start on the rows, well above the navigation bar.
                swipeUp(startY = height * 0.75f, endY = height * 0.2f)
            }
        }
        compose.waitForIdle()

        val receive = compose.onNodeWithTag(UiTestTags.WalletReceive, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithTag(UiTestTags.WalletSend, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val screen = compose.onNodeWithTag(UiTestTags.WalletScreen).fetchSemanticsNode().boundsInRoot
        val gap = Offset((receive.right + send.left) / 2f - screen.left, receive.center.y - screen.top)
        compose.onNodeWithTag(UiTestTags.WalletScreen).performTouchInput { click(gap) }
        SystemClock.sleep(800)
        compose.waitForIdle()

        assertTrue(
            "A tap between Receive and Send opened the row scrolled under the header",
            compose.onAllNodes(hasTestTag(UiTestTags.TransactionReceiptSheet), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun aDragThatStartsOnThePinnedHeaderStillScrollsRecent() = withLargeTextAndLongRecent {
        val firstRow = hasText("₿1,004", substring = true)
        val before = compose.onAllNodes(firstRow).fetchSemanticsNodes().first().boundsInRoot.top
        val receive = compose.onNodeWithTag(UiTestTags.WalletReceive, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag(UiTestTags.WalletScreen).performTouchInput {
            // From the balance down the header, upward: the list follows.
            swipeUp(startY = receive.top - 20f, endY = 10f)
        }
        compose.waitForIdle()
        val after = compose.onAllNodes(firstRow).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        assertTrue("A drag on the header no longer scrolls Recent ($before to $after)", after == null || after < before - 50f)
    }

    private fun withLargeTextAndLongRecent(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalScale = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        fun setFontScale(scale: Float) {
            instrumentation.uiAutomation.executeShellCommand("settings put system font_scale $scale").use {
                ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            compose.waitUntil(10_000) { context.resources.configuration.fontScale == scale }
            compose.waitForIdle()
        }
        try {
            // The largest text makes Recent taller than the space under the header.
            setFontScale(2f)
            val fixture = AppTestFixture.launch(FixtureMode.FundedWithHistory).also { launched = it }
            val fake = checkNotNull(fixture.fakeGateway)
            repeat(5) { i ->
                fake.addTransaction(
                    WalletTransaction(
                        id = "pinned-header-$i",
                        amount = 1_000L + i,
                        type = TransactionType.Outgoing,
                        kind = TransactionKind.Ecash,
                        dateEpochMillis = 1_750_000_500_000 + i * 1_000L,
                        memo = "Row $i",
                        status = TransactionStatus.Completed,
                        mintUrl = FakeWalletGateway.TestMintUrl,
                    ),
                )
            }
            runBlocking { fixture.container.walletManager.loadTransactions() }
            WalletJourneyRobot(compose).awaitTag(UiTestTags.WalletScreen)
            block()
        } finally {
            launched?.close()
            launched = null
            setFontScale(originalScale)
        }
    }
}
