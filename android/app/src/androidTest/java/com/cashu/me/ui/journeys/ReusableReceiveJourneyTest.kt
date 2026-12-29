package com.cashu.me.ui.journeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.testing.UiTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReusableReceiveJourneyTest {
    @get:Rule(order = 0) val compose = createEmptyComposeRule()
    @get:Rule(order = 1) val artifacts = UiFailureArtifactsRule(compose) { launched?.close() }
    private var launched: LaunchedFixture? = null
    private val robot by lazy { WalletJourneyRobot(compose) }

    @Test fun cashuRequestReturnsToSameQRAfterEachPayment() = verifySavedRequest(quoteKind = null)

    @Test fun savedBolt12ReturnsToSameQRAfterEachPayment() = verifySavedRequest(quoteKind = "bolt12")

    private fun verifySavedRequest(quoteKind: String?) {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val store = launched!!.container.cashuRequestStore
        robot.awaitTag(UiTestTags.WalletScreen)
        val request = if (quoteKind == null) {
            store.createNew(encoded = "creqAreusable", mints = listOf(FakeWalletGateway.TestMintUrl))
        } else {
            store.upsertQuoteIntent(
                quoteId = "saved-offer", quoteKind = quoteKind, amount = null,
                encoded = "lno1reusable", mints = listOf(FakeWalletGateway.TestMintUrl),
            )
        }
        robot.tapText("History").tapText(request.displayTitle).awaitText("Copy")
        for (index in 1..2) {
            compose.runOnIdle { store.attachPayment(request.id, "payment-$index", 21) }
            robot.awaitText("Payment received").tapText("Done").awaitText("Copy")
            compose.onNodeWithText("Payment received").assertDoesNotExist()
            compose.onNodeWithContentDescription("QR code. Long press for copy and share options.")
                .performScrollTo().assertIsDisplayed()
            assertEquals(request.encoded, store.request(request.id)?.encoded)
            assertEquals(index, store.request(request.id)?.receivedPayments?.size)
        }
    }

    /**
     * Details is a page of its own, so the request under it is built again on
     * the way back: it must come back as it was left.
     */
    @Test fun anAmountSetOnANewInvoiceIsStillThereAfterDetails() = verifyAmountSurvivesDetails(fromHistory = false)

    @Test fun anAmountSetOnASavedInvoiceIsStillThereAfterDetails() = verifyAmountSurvivesDetails(fromHistory = true)

    private fun verifyAmountSurvivesDetails(fromHistory: Boolean) {
        openNewReusableInvoice()
        if (fromHistory) {
            robot.pressSystemBack().awaitTag(UiTestTags.WalletScreen).tapText("History").tapText("Reusable Invoice")
        }
        robot.tapText("Set an amount").tapDescription("2").tapDescription("1").tapText("Done")
            .assertTextDoesNotExist("Set an amount")
            .tapText("Details").awaitTag(UiTestTags.RequestDetailsSheet)
            .pressSystemBack().awaitText("Copy invoice")
            .assertTextDoesNotExist("Set an amount")
    }

    /** A payment that lands while Details is open shows on the way back, and only then. */
    @Test fun aPaymentBehindAnInvoicesDetailsShowsOnce() {
        openNewReusableInvoice()
        val fake = launched!!.fakeGateway!!
        robot.tapText("Details").awaitTag(UiTestTags.RequestDetailsSheet)
        compose.runOnIdle { fake.markMintQuotePaid(checkNotNull(fake.latestMintQuoteId), amountPaid = 21) }
        robot.pressSystemBack().awaitText("Payment received", timeoutMillis = 20_000)
            .awaitDescription("Amount: 21 sats")
            .tapText("Done").awaitText("Ready for another payment")
            .tapTagScrolledTo(UiTestTags.HistoryTransactionDetails).awaitTag(UiTestTags.RequestDetailsSheet)
            .pressSystemBack().awaitText("Ready for another payment")
        compose.onNodeWithText("Payment received").assertDoesNotExist()
        assertEquals(21L, runBlocking { fake.totalBalance(FakeWalletGateway.TestMintUrl) })
    }

    @Test fun aPaymentBehindANewCashuRequestsDetailsShows() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val store = launched!!.container.cashuRequestStore
        robot.awaitTag(UiTestTags.WalletScreen).tapTag(UiTestTags.WalletReceive)
            .tapDescription("Ecash. Create a Cashu request").awaitText("New Request")
            .tapText("Details").awaitTag(UiTestTags.RequestDetailsSheet)
        compose.runOnIdle { store.attachPayment(store.state.value.requests.single().id, "payment-1", 21) }
        robot.pressSystemBack().awaitText("Payment received").tapText("Done").awaitText("New Request")
    }

    private fun openNewReusableInvoice() {
        launched = AppTestFixture.launch(
            FixtureMode.SeededWithMint,
            supportedMintMethods = listOf(PaymentMethodKind.Bolt11, PaymentMethodKind.Bolt12),
        )
        robot.awaitTag(UiTestTags.WalletScreen).tapTag(UiTestTags.WalletReceive)
            .tapDescription("Bitcoin. Receive over Lightning or on-chain")
            .tapDescription("Receive method: Lightning invoice, One-time, instant")
            .tapText("Reusable invoice").awaitText("Copy invoice")
    }

    @Test fun newBolt12ShowsEachPaymentAmountAndKeepsItsOffer() {
        openNewReusableInvoice()
        val fake = launched!!.fakeGateway!!
        val quoteId = checkNotNull(fake.latestMintQuoteId)
        val original = runBlocking { fake.checkMintQuote(quoteId) }.request
        for (total in listOf(21L, 42L)) {
            compose.runOnIdle { fake.markMintQuotePaid(quoteId, amountPaid = total) }
            robot.awaitText("Payment received", timeoutMillis = 20_000)
            robot.awaitDescription("Amount: 21 sats")
            robot.tapText("Done").awaitText("Copy invoice")
            compose.onNodeWithText("Payment received").assertDoesNotExist()
            assertEquals(quoteId, fake.latestMintQuoteId)
            assertEquals(original, runBlocking { fake.checkMintQuote(quoteId) }.request)
            assertEquals(total, runBlocking { fake.totalBalance(FakeWalletGateway.TestMintUrl) })
        }
    }
}
