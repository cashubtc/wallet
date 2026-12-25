package com.cashu.me.ui.receive

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountFormatter
import com.cashu.me.model.TokenInfo
import com.cashu.me.ui.setCashuContent
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReceiveActualFeeComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun receiptDisplaysSettledFeeInsteadOfPreview() {
        val review = TokenReview(
            token = "cashu-token",
            info = TokenInfo(
                amount = 100,
                mint = "https://mint.example.com",
                unit = "sat",
                memo = null,
                proofCount = 1,
            ),
            fee = 3,
            p2pkLock = P2PKLockState.Unlocked,
        )
        val claimed = settledTokenClaim(review, creditedAmount = 93)

        compose.setCashuContent {
            TokenClaimTerminal(
                status = claimed,
                formatter = AmountFormatter(Locale.US),
                display = AmountDisplayContext(),
                onDone = {},
                onRetry = {},
            )
        }

        compose.onNodeWithContentDescription("Amount: 93 sat", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Fee").assertIsDisplayed()
        compose.onNodeWithText("7 sat").assertIsDisplayed()
        compose.onNodeWithText("3 sat").assertDoesNotExist()
    }
}
