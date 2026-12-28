package com.cashu.me.ui.history

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.DateDisplay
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
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.testing.UiTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Verifies on a real device that toggling [DateDisplay.systemUses24HourClock]
 * redraws open [TransactionReceiptPage] and [TransactionTechnicalDetailsPage]
 * timestamps live, as well as History rows using a shared [DateDisplay].
 */
@RunWith(AndroidJUnit4::class)
class ClockFormatLiveUpdateJourneyTest {
    @get:Rule(order = 0) val compose = createEmptyComposeRule()
    @get:Rule(order = 1) val artifacts = UiFailureArtifactsRule(compose) { launched?.close() }
    private var launched: LaunchedFixture? = null
    private val robot by lazy { WalletJourneyRobot(compose) }

    @Test
    fun togglingSystemClockUpdatesOpenReceiptAndTechnicalDetailsSheetsLive() {
        val previousClock = DateDisplay.systemUses24HourClock
        // Pick an afternoon time in the device's local zone so 12h and 24h always differ.
        val zone = ZoneId.systemDefault()
        val afternoonYesterday = ZonedDateTime.of(
            LocalDate.now(zone).minusDays(1),
            LocalTime.of(14, 9, 5),
            zone,
        ).toInstant().toEpochMilli()

        // The receipt says when in a sentence: "Received Dec 25 at 14:09".
        val expected24DateTime =
            DetailWords.date(afternoonYesterday, display = DateDisplay(uses24HourClock = true, zone = zone))
        val expected12DateTime =
            DetailWords.date(afternoonYesterday, display = DateDisplay(uses24HourClock = false, zone = zone))
        val expected24Seconds = DateDisplay(uses24HourClock = true, zone = zone).dateAndTimeWithSeconds(afternoonYesterday)
        val expected12Seconds = DateDisplay(uses24HourClock = false, zone = zone).dateAndTimeWithSeconds(afternoonYesterday)
        assertNotEquals(expected24DateTime, expected12DateTime)
        assertNotEquals(expected24Seconds, expected12Seconds)

        try {
            launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
            val fixture = launched!!
            robot.awaitTag(UiTestTags.WalletScreen)

            compose.runOnIdle { DateDisplay.systemUses24HourClock = true }

            val tx = WalletTransaction(
                id = "clock-toggle-tx",
                amount = 2_100L,
                type = TransactionType.Incoming,
                kind = TransactionKind.Lightning,
                dateEpochMillis = afternoonYesterday,
                status = TransactionStatus.Completed,
                mintUrl = FakeWalletGateway.TestMintUrl,
            )
            fixture.fakeGateway!!.addTransaction(tx)
            runBlocking { fixture.container.walletManager.loadTransactions() }

            // Open History (verifies shared DateDisplay in HistoryScreen) and tap the row.
            robot.tapText("History")
                .awaitTag(UiTestTags.HistoryScreen)
                .tapTag(UiTestTags.transactionRow(tx.id))
                .awaitTag(UiTestTags.TransactionReceiptSheet)

            compose.onNodeWithText(expected24DateTime, substring = true).performScrollTo().assertIsDisplayed()

            // Toggle to 12-hour while the receipt sheet remains open.
            compose.runOnIdle { DateDisplay.systemUses24HourClock = false }
            compose.waitForIdle()
            compose.onNodeWithText(expected12DateTime, substring = true).performScrollTo().assertIsDisplayed()

            // Open Technical Details sheet and verify 12-hour with seconds.
            compose.onNodeWithTag(UiTestTags.HistoryTransactionDetails).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(expected12Seconds).performScrollTo().assertIsDisplayed()

            // Toggle back to 24-hour while Technical Details stays open.
            compose.runOnIdle { DateDisplay.systemUses24HourClock = true }
            compose.waitForIdle()
            compose.onNodeWithText(expected24Seconds).performScrollTo().assertIsDisplayed()
        } finally {
            DateDisplay.systemUses24HourClock = previousClock
        }
    }
}
