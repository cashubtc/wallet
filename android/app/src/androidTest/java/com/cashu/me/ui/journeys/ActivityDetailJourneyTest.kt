package com.cashu.me.ui.journeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.graphics.writeToTestStorage
import com.cashu.me.model.MintQuoteState
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.model.TransactionKind
import com.cashu.me.model.TransactionStatus
import com.cashu.me.model.TransactionType
import com.cashu.me.model.WalletTransaction
import com.cashu.me.test.UiFailureArtifactsRule
import com.cashu.me.test.WalletJourneyRobot
import com.cashu.me.test.fixtures.AppTestFixture
import com.cashu.me.test.fixtures.FakeWalletGateway
import com.cashu.me.test.fixtures.FixtureMode
import com.cashu.me.test.fixtures.LaunchedFixture
import com.cashu.me.ui.testing.UiTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActivityDetailJourneyTest {
    @get:Rule(order = 0) val compose = createEmptyComposeRule()
    @get:Rule(order = 1) val artifacts = UiFailureArtifactsRule(compose) { launched?.close() }
    private var launched: LaunchedFixture? = null
    private val robot by lazy { WalletJourneyRobot(compose) }

    @Test fun receiptShowsCodeImmediatelyAndRetiresItWhenPaymentSettles() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val tx = WalletTransaction(id = "activity-invoice", amount = 2100,
            type = TransactionType.Incoming, kind = TransactionKind.Lightning,
            dateEpochMillis = System.currentTimeMillis(), status = TransactionStatus.Pending,
            invoice = "lnbc1fixture", mintUrl = FakeWalletGateway.TestMintUrl, isUnpaidInvoice = true)
        fixture.fakeGateway!!.addTransaction(tx)
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Lightning invoice").awaitTag(UiTestTags.TransactionReceiptSheet)
        compose.onNodeWithText("Status").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Date").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share").assertIsDisplayed()
        screenshot("activity-pending")
        compose.onNodeWithContentDescription("QR code. Long press for copy and share options.")
            .performScrollTo().assertIsDisplayed()
        fixture.fakeGateway!!.addTransaction(tx.copy(status = TransactionStatus.Completed, isUnpaidInvoice = false))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.awaitText("Paid")
        compose.onNodeWithContentDescription("Completed").assertIsDisplayed()
        compose.onNodeWithContentDescription("Share").assertDoesNotExist()
        compose.onNodeWithText("Show QR code").assertDoesNotExist()
        compose.onNodeWithText("Hide QR code").assertDoesNotExist()
        compose.onNodeWithContentDescription("QR code. Long press for copy and share options.").assertDoesNotExist()
        robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
    }

    @Test fun reusableInvoiceUsesSameSheetAndKeepsCodeAfterPayment() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        fixture.container.cashuRequestStore.upsertQuoteIntent(
            quoteId = "activity-offer", quoteKind = "bolt12", amount = null,
            mints = listOf(FakeWalletGateway.TestMintUrl), memo = "Coffee tips", encoded = "lno1fixture")
        fixture.fakeGateway!!.addTransaction(WalletTransaction(id = "activity-payment", amount = 2100,
            type = TransactionType.Incoming, kind = TransactionKind.Lightning,
            dateEpochMillis = System.currentTimeMillis(), status = TransactionStatus.Completed,
            mintUrl = FakeWalletGateway.TestMintUrl, quoteId = "activity-offer"))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Reusable Invoice").awaitText("Total received")
        compose.onNodeWithText("₿2,100").assertIsDisplayed()
        compose.onNodeWithText("1 payment received").assertDoesNotExist()
        // The request's rows say what it asks for; when it was made is in Request details.
        compose.onNodeWithText("Created").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share").assertIsDisplayed()
        compose.onNodeWithText("New Request").assertDoesNotExist()
        compose.onNodeWithText("Total received").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        screenshot("activity-reusable")
        compose.onNodeWithContentDescription("QR code. Long press for copy and share options.")
            .performScrollTo().assertIsDisplayed()
        robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
    }

    @Test fun cashuRequestKeepsInlineEditingAndNewRequest() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val original = fixture.container.cashuRequestStore.createNew(
            id = "activity-request", mints = listOf(FakeWalletGateway.TestMintUrl),
            memo = "Coffee tips", encoded = "creqAfixture")
        robot.tapText("History").tapText("Cashu Request").awaitText("New Request")
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share").assertIsDisplayed()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        val copyBounds = compose.onNodeWithText("Copy").getUnclippedBoundsInRoot()
        val newBounds = compose.onNodeWithText("New Request").getUnclippedBoundsInRoot()
        val fontScale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
        if (fontScale > 1.3f) {
            assertTrue("Large text actions must stack", newBounds.top >= copyBounds.bottom)
        } else {
            assertEquals(copyBounds.top.value, newBounds.top.value, 1f)
            assertEquals((copyBounds.bottom - copyBounds.top).value, (newBounds.bottom - newBounds.top).value, 1f)
            assertEquals((copyBounds.right - copyBounds.left).value, (newBounds.right - newBounds.left).value, 1f)
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("New Request", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
        val labelLayout = layouts.single()
        assertTrue(!labelLayout.isLineEllipsized(0))
        assertEquals("New Request".length, labelLayout.getLineEnd(0))
        // Text layout rounds its measured size to pixels; allow that rounding,
        // while still detecting a truncated label or a clipped line box.
        val lineWidth = labelLayout.getLineRight(0) - labelLayout.getLineLeft(0)
        assertTrue("Label width $lineWidth exceeds ${labelLayout.size.width}",
            lineWidth <= labelLayout.size.width + 1f)
        assertTrue("Label height ${labelLayout.getLineBottom(0)} exceeds ${labelLayout.size.height}",
            labelLayout.getLineBottom(0) <= labelLayout.size.height + 1f)
        screenshot("activity-cashu")
        compose.onNodeWithText("New Request").assertIsDisplayed().performClick()
        // The new request has the same terms; the old one stays in History untouched.
        val store = fixture.container.cashuRequestStore
        compose.waitUntil(5_000) { store.state.value.requests.size == 2 }
        val fresh = store.state.value.requests.single { it.id != original.id }
        assertTrue(fresh.encoded.startsWith("creqA"))
        assertEquals(original.memo, fresh.memo)
        assertEquals(original.mints, fresh.mints)
        assertEquals(original.encoded, store.request(original.id)?.encoded)
        assertEquals(fresh.id, store.state.value.currentRequestId)
        // The fixture takes any amount, so a badge offers to set one.
        compose.onNodeWithText("Set an amount").performScrollTo().performClick()
        robot.awaitText("Done").pressSystemBack().awaitText("New Request")
        robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
    }

    @Test fun tappingTheTabAPageCameFromReturnsToItsMainScreen() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val tx = WalletTransaction(id = "activity-tab-retap", amount = 2100,
            type = TransactionType.Incoming, kind = TransactionKind.Lightning,
            dateEpochMillis = System.currentTimeMillis(), status = TransactionStatus.Completed,
            mintUrl = FakeWalletGateway.TestMintUrl)
        fixture.fakeGateway!!.addTransaction(tx)
        runBlocking { fixture.container.walletManager.loadTransactions() }
        // As on iOS: the bar stays on the receipt, and its tab goes back to the list.
        robot.tapText("History").tapTag(UiTestTags.transactionRow(tx.id))
            .awaitTag(UiTestTags.TransactionReceiptSheet)
        tapTab("History")
        robot.awaitTag(UiTestTags.HistoryScreen).assertTagDoesNotExist(UiTestTags.TransactionReceiptSheet)
        // A page opened from the wallet goes back to the wallet the same way.
        tapTab("Wallet")
        robot.awaitTag(UiTestTags.WalletScreen).tapDescription("Settings").awaitTag(UiTestTags.SettingsScreen)
        tapTab("Wallet")
        robot.awaitTag(UiTestTags.WalletScreen).assertTagDoesNotExist(UiTestTags.SettingsScreen)
    }

    private fun tapTab(label: String) {
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag(UiTestTags.TabBar)), useUnmergedTree = true)
            .performClick()
    }

    @Test fun pendingEcashRowPushesPendingEcashPage() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val tx = WalletTransaction(id = "activity-pending-ecash", amount = 2100,
            type = TransactionType.Outgoing, kind = TransactionKind.Ecash,
            dateEpochMillis = System.currentTimeMillis(), status = TransactionStatus.Pending,
            mintUrl = FakeWalletGateway.TestMintUrl, token = "cashuBfixture", sagaId = "activity-saga")
        fixture.fakeGateway!!.addTransaction(tx)
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapTag(UiTestTags.transactionRow(tx.id)).awaitTag(UiTestTags.TransactionReceiptSheet)
        // Copy is the one pinned button; Manage pending ecash is a row above Details.
        compose.onNodeWithText("Copy").assertIsDisplayed()
        robot.tapTagScrolledTo(UiTestTags.HistoryManagePendingSend).awaitTag(UiTestTags.PendingEcashPage)
            .awaitTextWithinTag(UiTestTags.PendingEcashPage, "Pending Ecash")
        // The arrival check holds Back until it has an answer.
        robot.awaitText("Check Again").pressSystemBack().awaitTag(UiTestTags.TransactionReceiptSheet)
        robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
    }

    @Test fun liveInvoiceFromHistoryShowsItsPaymentArriving() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        val gateway = fixture.fakeGateway!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val quote = runBlocking {
            gateway.createMintQuote(2100, PaymentMethodKind.Bolt11, FakeWalletGateway.TestMintUrl, "sat", null)
        }
        runBlocking { fixture.container.walletManager.loadTransactions(includeRemoteObservations = false) }
        robot.tapText("History").tapTag(UiTestTags.transactionRow(quote.id))
            .awaitTag(UiTestTags.ReceiveLightningScreen).awaitText("Copy invoice")
        // The page stays the request once its row settles, so the payment
        // arrives on it rather than the page cutting to a receipt.
        gateway.markMintQuotePaid(quote.id, amountPaid = 2100)
        robot.awaitText("Payment received", timeoutMillis = 30_000)
        compose.onNodeWithTag(UiTestTags.TransactionReceiptSheet).assertDoesNotExist()
    }

    @Test fun cashuRequestReadMorePushesDescriptionPage() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val memo = "Coffee tips for the whole team this week, " + "with thanks for every early morning shift. ".repeat(4)
        fixture.container.cashuRequestStore.createNew(id = "activity-long-memo", mints = listOf(FakeWalletGateway.TestMintUrl),
            memo = memo, encoded = "creqAfixture")
        robot.tapText("History").tapText("Cashu Request").awaitText("New Request")
        compose.onNodeWithText("Read more").performScrollTo().performClick()
        robot.awaitTag(UiTestTags.DescriptionPage).pressSystemBack().awaitText("New Request")
    }

    @Test fun failedPaymentKeepsRedFailureGlyph() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        fixture.fakeGateway!!.addTransaction(WalletTransaction(
            id = "activity-failed", amount = 2100, type = TransactionType.Outgoing,
            kind = TransactionKind.Lightning, dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Failed, mintUrl = FakeWalletGateway.TestMintUrl))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Payment failed").awaitTag(UiTestTags.TransactionReceiptSheet)
        compose.onNodeWithContentDescription("Failed").assertIsDisplayed()
        // History also displays Failed behind the sheet; assert the receipt's status.
        compose.onNode(hasText("Failed") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionReceiptSheet)))
            .assertIsDisplayed()
    }

    @Test fun receiptDetailsRowOpensTechnicalDetails() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        fixture.fakeGateway!!.addTransaction(WalletTransaction(
            id = "c".repeat(64), amount = 2100, type = TransactionType.Outgoing,
            kind = TransactionKind.Lightning, dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Completed, mintUrl = FakeWalletGateway.TestMintUrl,
            preimage = "d".repeat(64), invoice = "lnbc21u1pjourneyfixtureinvoice", fee = 2,
            quoteId = "melt-quote-journey-fixture"))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Lightning paid").awaitTag(UiTestTags.TransactionReceiptSheet)
        compose.onNodeWithTag(UiTestTags.HistoryTransactionDetails).performScrollTo().performClick()
        robot.awaitTag(UiTestTags.TransactionDetailsSheet)
        for (label in listOf("Method", "Type", "Quote ID", "Request")) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText("Lightning (BOLT11)").performScrollTo().assertIsDisplayed()
        // Pinned under the page's content, so never scrolled to.
        compose.onNodeWithTag(UiTestTags.HistoryTransactionDetailsCopyAll).assertIsDisplayed()
        robot.pressSystemBack().awaitTag(UiTestTags.TransactionReceiptSheet)
    }

    @Test fun requestTotalsAndEditableAmountRespectTheirCurrency() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        val store = fixture.container.cashuRequestStore
        robot.awaitTag(UiTestTags.WalletScreen).tapText("History").awaitTag(UiTestTags.HistoryScreen)
        for (unit in listOf("sat", "usd")) {
            val request = store.createNew(id = "parity-$unit", unit = unit,
                mints = listOf("https://mint.example"), memo = "Coffee tips", encoded = "creqAfixture")
            store.attachPayment(request.id, "payment-$unit-1", 1200)
            store.attachPayment(request.id, "payment-$unit-2", 34)
            robot.tapText("Cashu Request").awaitText("New Request")
            compose.onNodeWithText("2 payments received").assertDoesNotExist()
            compose.onNodeWithText("Total received").performScrollTo().assertIsDisplayed()
            // The page may still be sliding in, its trailing values past the edge.
            robot.awaitText(if (unit == "sat") "₿1,234" else "$12.34").awaitText("mint.example")
            screenshot("activity-cashu-$unit-received")
            robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
            compose.runOnIdle { store.delete(request.id) }
        }
        store.createNew(id = "parity-fixed", amount = 2100,
            mints = listOf(FakeWalletGateway.TestMintUrl), encoded = "creqAfixture")
        robot.tapText("Cashu Request").awaitText("New Request")
        compose.onNode(hasText("Amount").and(hasText("₿2,100"))).assertExists()
        compose.runOnIdle { fixture.container.settingsManager.update { copy(useBitcoinSymbol = false) } }
        compose.onNode(hasText("Amount").and(hasText("2,100 sat"))).assertExists()
        compose.onNodeWithText("Total received").assertDoesNotExist()
    }

    @Test fun changingMintCurrencyShowsNewRequestAndPreservesOldTotal() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        val store = fixture.container.cashuRequestStore
        robot.awaitTag(UiTestTags.WalletScreen)
        val original = store.createNew(id = "usd-request", amount = 500, unit = "usd",
            mints = listOf("https://usd.example"), memo = "Coffee", encoded = "creqAoriginal")
        store.attachPayment(original.id, "first", 1200)
        store.attachPayment(original.id, "second", 34)
        robot.tapText("History").tapText("Cashu Request").awaitText("New Request").awaitText("USD")
        compose.onNodeWithText("Mint").performScrollTo().performClick()
        robot.tapText("Nutshell UI Test Mint")
        // The new request is in sat from a mint with nothing else, so no row says a unit.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("USD").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("SAT").assertDoesNotExist()
        compose.onNodeWithText("Nutshell UI Test Mint").assertIsDisplayed()
        compose.onNodeWithText("Waiting for payment…").assertDoesNotExist()
        compose.onNodeWithText("Total received").assertDoesNotExist()
        // No amount set on a request that can take one: a badge, and no row.
        compose.onNodeWithText("Set an amount").assertIsDisplayed()
        compose.onNodeWithText("Any amount").assertDoesNotExist()
        val next = checkNotNull(store.state.value.currentRequest)
        assertTrue(next.id != original.id)
        assertEquals("sat", next.unit)
        assertEquals(0L, next.totalReceived)
        assertEquals("usd", store.request(original.id)?.unit)
        assertEquals(1234L, store.request(original.id)?.totalReceived)
        screenshot("request-after-currency-change")
        // A payment to the previous code must not trigger success on this sheet.
        compose.runOnIdle { store.attachPayment(original.id, "late", 10) }
        compose.onNodeWithText("Payment received").assertDoesNotExist()
        compose.onNodeWithText("Waiting for payment…").assertDoesNotExist()
        compose.runOnIdle { store.attachPayment(next.id, "new", 21) }
        robot.awaitText("Payment received")
    }

    @Test fun pasteRemainsAvailableWithEmptyClipboard() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        robot.awaitTag(UiTestTags.WalletScreen)
        compose.runOnIdle {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            context.getSystemService(android.content.ClipboardManager::class.java).clearPrimaryClip()
        }
        robot.tapTag(UiTestTags.WalletReceive).awaitTag(UiTestTags.ReceiveSheet)
        compose.onNodeWithText("Paste").assertIsDisplayed().performClick()
        compose.onNodeWithText("Paste").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear").assertDoesNotExist()
        screenshot("receive-empty-clipboard")
    }

    @Test fun captureMainScreensAndReceiptStates() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        screenshot("wallet")
        robot.tapTag(UiTestTags.WalletSend).awaitTag(UiTestTags.SendSheet)
        screenshot("send-options")
        robot.pressSystemBack().tapTag(UiTestTags.WalletReceive).awaitTag(UiTestTags.ReceiveSheet)
        screenshot("receive-options")
        robot.pressSystemBack().tapDescription("Settings").awaitTag(UiTestTags.SettingsScreen)
        screenshot("settings")
        robot.pressSystemBack().tapText("Mints").awaitTag(UiTestTags.MintsScreen)
        screenshot("mints")
        robot.tapText("History").awaitTag(UiTestTags.HistoryScreen)
        screenshot("history-empty")
        for ((id, kind, type) in listOf(
            Triple("paid-lightning", TransactionKind.Lightning, TransactionType.Incoming),
            Triple("sent-lightning", TransactionKind.Lightning, TransactionType.Outgoing),
            Triple("received-ecash", TransactionKind.Ecash, TransactionType.Incoming),
            Triple("received-bitcoin", TransactionKind.Onchain, TransactionType.Incoming),
        )) {
            val tx = WalletTransaction(id = id, amount = 2100, kind = kind, type = type,
                dateEpochMillis = 1_788_768_000_000, status = TransactionStatus.Completed,
                mintUrl = "https://mint.example",
                memo = if (id == "paid-lightning") "Coffee payment" else null,
                invoice = when (id) {
                    "paid-lightning" -> "lnbc1test"
                    "received-bitcoin" -> "bc1qfixture"
                    else -> null
                },
                preimage = if (id == "sent-lightning" || id == "received-bitcoin")
                    "0123456789abcdef0123456789abcdef" else null,
                token = if (id == "received-ecash") "cashu-token" else null,
                fee = if (id == "sent-lightning") 2L else 0L,
            )
            fixture.fakeGateway!!.addTransaction(tx)
            runBlocking { fixture.container.walletManager.loadTransactions() }
            val title = when (id) {
                "paid-lightning" -> "Lightning received"
                "sent-lightning" -> "Lightning paid"
                "received-ecash" -> "Ecash received"
                else -> "Bitcoin received"
            }
            robot.tapText(title).awaitTag(UiTestTags.TransactionReceiptSheet)
            screenshot(id)
            robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
        }
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        checkNotNull(instrumentation.uiAutomation.takeScreenshot()).writeToTestStorage(name)
    }
    @Test fun detailsRefreshWhenSamePaymentCompletes() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val tx = WalletTransaction(id = "updating-payment", amount = 21, type = TransactionType.Outgoing,
            kind = TransactionKind.Lightning, dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Pending, mintUrl = FakeWalletGateway.TestMintUrl)
        fixture.fakeGateway!!.addTransaction(tx)
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Lightning payment")
        compose.onNodeWithTag(UiTestTags.HistoryTransactionDetails).performScrollTo().performClick()
        robot.awaitTag(UiTestTags.TransactionDetailsSheet)
        compose.onNode(hasText("Pending") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet))).assertIsDisplayed()
        fixture.fakeGateway!!.addTransaction(tx.copy(status = TransactionStatus.Completed, fee = 2, preimage = "b".repeat(64)))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        val completed = hasText("Completed") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet))
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(completed).fetchSemanticsNodes().size == 1 }
        compose.onNode(completed).assertIsDisplayed()
        // The sheet follows the ₿ setting, on by default.
        compose.onNode(hasText("₿2") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet)))
            .performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Payment Proof") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet)))
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun reusableInvoiceDetailsExposeQuoteAndLinkedPayment() {
        launched = AppTestFixture.launch(FixtureMode.SeededWithMint)
        val fixture = launched!!
        robot.awaitTag(UiTestTags.WalletScreen)
        val gateway = fixture.fakeGateway!!
        val quote = runBlocking { gateway.createMintQuote(null, PaymentMethodKind.Bolt12, FakeWalletGateway.TestMintUrl, "sat", null) }
        gateway.addStoredMintQuote(quote.copy(state = MintQuoteState.Issued, amountPaid = 2100, amountIssued = 2100))
        fixture.container.cashuRequestStore.upsertQuoteIntent(quoteId = quote.id, quoteKind = "bolt12", amount = null,
            mints = listOf(FakeWalletGateway.TestMintUrl), encoded = quote.request)
        gateway.addTransaction(WalletTransaction(id = "offer-payment", amount = 2100, type = TransactionType.Incoming,
            kind = TransactionKind.Lightning, dateEpochMillis = System.currentTimeMillis(),
            status = TransactionStatus.Completed, mintUrl = FakeWalletGateway.TestMintUrl,
            invoice = quote.request, paymentMethod = PaymentMethodKind.Bolt12, quoteId = quote.id))
        runBlocking { fixture.container.walletManager.loadTransactions() }
        robot.tapText("History").tapText("Reusable Invoice").awaitText("Total received")
        compose.onNodeWithTag(UiTestTags.HistoryTransactionDetails).performScrollTo().performClick()
        robot.awaitTag(UiTestTags.RequestDetailsSheet)
        compose.onNodeWithText("Amount paid").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Amount issued").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cashu.history.details.payment.offer-payment").performScrollTo().performClick()
        robot.awaitTag(UiTestTags.TransactionDetailsSheet)
        compose.onNode(hasText("Lightning (BOLT12)") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet)))
            .performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("offer-payment") and hasAnyAncestor(hasTestTag(UiTestTags.TransactionDetailsSheet)))
            .performScrollTo().assertIsDisplayed()
        robot.pressSystemBack()
        compose.onNodeWithTag("cashu.history.details.payment.offer-payment").performScrollTo().assertIsDisplayed()
        robot.pressSystemBack().awaitText("Total received")
        robot.pressSystemBack().awaitTag(UiTestTags.HistoryScreen)
        // Attached transaction remains represented by the offer's history row.
        compose.onNodeWithText("Lightning received").assertDoesNotExist()
    }

}
