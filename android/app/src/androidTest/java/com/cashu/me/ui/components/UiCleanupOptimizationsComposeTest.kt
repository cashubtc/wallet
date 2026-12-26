package com.cashu.me.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Wallet.ReceiveFeeFailure
import com.cashu.me.Models.TokenInfo
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.receive.ConfirmContent
import com.cashu.me.ui.receive.P2PKLockState
import com.cashu.me.ui.receive.ReceiveMintTrust
import com.cashu.me.ui.receive.TokenParseOutcome
import com.cashu.me.ui.receive.TokenReview
import com.cashu.me.ui.setCashuContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * On-device Compose verification for the UI cleanup optimizations:
 * - [DetailNotes] non-state exit cache and conditional host-break semantics
 * - [TransactionRow] direct [LedgerRowLayout] modifier, click, hidden semantics, and stacking
 * - [DetailLine] and [DetailFactRow] host breaks with plain-text semantics
 * - [ConfirmContent] initial cut (no size-transform clip) and retry fade
 */
@RunWith(AndroidJUnit4::class)
class UiCleanupOptimizationsComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun detailNotesUpdatesAndClearsWithoutExtraRecompositionAndKeepsPlainSemantics() {
        val hostMessage = "You haven't used mint.northwind-industries.example.com before."
        val plainMessage = "This token has not been claimed yet."
        var notes by mutableStateOf<List<DetailNote>>(emptyList())
        var hostCompositions = 0

        compose.setCashuContent {
            hostCompositions += 1
            DetailNotes(notes = notes)
        }
        compose.waitForIdle()
        val initialCompositions = hostCompositions

        compose.runOnIdle {
            notes = listOf(DetailNote(title = "New mint", text = hostMessage, severity = NoticeSeverity.Caution))
        }
        compose.waitForIdle()
        compose.onNodeWithText("New mint").assertIsDisplayed()
        compose.onNodeWithText(hostMessage).assertIsDisplayed()
        assertEquals(initialCompositions + 1, hostCompositions)

        compose.runOnIdle {
            notes = listOf(DetailNote(title = "Status checked", text = plainMessage, severity = NoticeSeverity.Info))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Status checked").assertIsDisplayed()
        compose.onNodeWithText(plainMessage).assertIsDisplayed()
        assertEquals(initialCompositions + 2, hostCompositions)

        compose.runOnIdle { notes = emptyList() }
        compose.waitForIdle()
        compose.onNodeWithText(plainMessage).assertDoesNotExist()
    }

    @Test
    fun transactionRowDirectLayoutPreservesClickHiddenSemanticsAndStacking() {
        var clicks = 0
        val tx = WalletTransaction(
            id = "opt-row",
            amount = 123_456_789L,
            type = TransactionType.Incoming,
            kind = TransactionKind.Lightning,
            dateEpochMillis = 0L,
            status = TransactionStatus.Completed,
        )
        var hidden by mutableStateOf(false)

        compose.setCashuContent {
            Column {
                TransactionRow(
                    model = TransactionRowModel(
                        transaction = tx,
                        title = "Lightning received",
                        timestamp = "Yesterday 10:15 PM",
                        primaryAmount = "₿123,456,789",
                        secondaryAmount = "$85,011.39",
                        amountHidden = hidden,
                    ),
                    onClick = { clicks += 1 },
                )
                // Narrow container forces LedgerRowLayout to stack amount beneath subtitle.
                Box(Modifier.width(220.dp)) {
                    TransactionRow(
                        model = TransactionRowModel(
                            transaction = tx.copy(id = "opt-row-stacked"),
                            title = "Transfer to mint.northwind-industries.example.com",
                            timestamp = "Yesterday 10:15 PM",
                            primaryAmount = "₿123,456,789",
                            secondaryAmount = "$85,011.39",
                            amountHidden = false,
                        ),
                        onClick = {},
                    )
                }
            }
        }

        val normalRow = compose.onNodeWithContentDescription(
            "Lightning received, Incoming, Completed, +₿123,456,789, \$85,011.39, Yesterday 10:15 PM",
        )
        normalRow.assertIsDisplayed().performClick()
        assertEquals(1, clicks)

        // Stacked row keeps subtitle above amount (amount top >= subtitle bottom).
        val stackedRow = compose.onNodeWithContentDescription(
            "Transfer to mint.northwind-industries.example.com, Incoming, Completed, +₿123,456,789, \$85,011.39, Yesterday 10:15 PM",
        )
        stackedRow.assertIsDisplayed()
        assertTrue(stackedRow.fetchSemanticsNode().boundsInRoot.height > normalRow.fetchSemanticsNode().boundsInRoot.height)

        compose.runOnIdle { hidden = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(
            "Lightning received, Incoming, Completed, Amount hidden, Yesterday 10:15 PM",
        ).assertIsDisplayed()
        compose.onNodeWithText(AmountFormatter.HiddenDigits, useUnmergedTree = true).assertExists()
    }

    @Test
    fun wrappedHostsKeepTheirPlainTextInSemantics() {
        val host = "mint.northwind-industries-holdings.example.com"

        compose.setCashuContent {
            Column(Modifier.width(220.dp)) {
                DetailLines { DetailLine("From $host") }
                DetailRowGroup { DetailFactRow(label = "Mint", value = host) }
            }
        }

        // Drawn with break points at its dots and hyphens; found without them.
        compose.onNodeWithText("From $host").assertIsDisplayed()
        compose.onNodeWithText(host).assertIsDisplayed()
    }

    @Test
    fun receiveConfirmTransitionsCleanlyFromInitialFailureThroughRetryToSuccess() {
        val info = TokenInfo(
            amount = 2_100L,
            mint = "https://mint.coinos.io",
            unit = "sat",
            memo = "Dinner",
            proofCount = 1,
        )
        val parsed = TokenParseOutcome.Ok(token = "cashuAfixture", info = info)
        var review by mutableStateOf<TokenReview?>(null)
        var isLoadingFee by mutableStateOf(true)
        var fadesFeeOutcome by mutableStateOf(false)
        var retryClicks = 0

        compose.setCashuContent {
            ConfirmContent(
                parsed = parsed,
                review = review,
                isLoadingFee = isLoadingFee,
                formatter = AmountFormatter(Locale.US),
                fiatPrice = 68_859.23,
                currencyCode = "USD",
                useBitcoinSymbol = true,
                amountPrimary = AmountDisplayPrimary.Sats,
                onFlipPrimary = {},
                mintTrust = ReceiveMintTrust(host = "mint.coinos.io", mintKnown = false),
                mintName = "mint.coinos.io",
                onClose = {},
                onReceive = {},
                onRetryFee = {
                    retryClicks += 1
                    isLoadingFee = true
                    fadesFeeOutcome = true
                },
                secondaryActionText = "Receive later",
                onSecondaryAction = {},
                fadesFeeOutcome = fadesFeeOutcome,
            )
        }

        // An unknown fee is said, so it never reads as no fee.
        compose.waitForIdle()
        compose.onNodeWithText("Checking the fee…").assertIsDisplayed()
        compose.onNodeWithText("To mint.coinos.io").assertIsDisplayed()

        // First load fails (fadesFeeOutcome == false -> instant cut with .using(null)).
        compose.runOnIdle {
            review = TokenReview(
                token = parsed.token,
                info = info,
                fee = null,
                p2pkLock = P2PKLockState.Unlocked,
                feeFailure = ReceiveFeeFailure.MintUnavailable,
            )
            isLoadingFee = false
        }
        compose.waitForIdle()
        compose.onNodeWithText("Mint unreachable").assertIsDisplayed()
        // The warning stands where the amount was, so the amount leads the line.
        compose.onNodeWithText("₿2,100 to mint.coinos.io").assertIsDisplayed()
        compose.onNodeWithText("Checking the fee…").assertDoesNotExist()
        compose.onNodeWithText("Retry").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, retryClicks)

        // Holding state during retry: warning stays, button reads "Retrying…".
        compose.waitForIdle()
        compose.onNodeWithText("Mint unreachable").assertIsDisplayed()
        compose.onNodeWithText("Retrying…").assertIsDisplayed().assertIsNotEnabled()

        // Retry lands with fadeThrough: the amount is back in its place and,
        // with no fee to say, nothing is said about one; Receive is enabled.
        compose.runOnIdle {
            review = TokenReview(
                token = parsed.token,
                info = info,
                fee = 0L,
                p2pkLock = P2PKLockState.Unlocked,
            )
            isLoadingFee = false
        }
        compose.waitForIdle()
        compose.onNodeWithText("₿2,100 to mint.coinos.io").assertDoesNotExist()
        compose.onNodeWithText("To mint.coinos.io").assertIsDisplayed()
        compose.onAllNodesWithText("fee", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onNodeWithText("Receive").assertIsDisplayed().assertIsEnabled()
    }
}
