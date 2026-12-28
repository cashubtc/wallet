package com.cashu.me.ui.receive

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.ui.components.DetailNotes
import com.cashu.me.ui.setCashuContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnknownMintTrustComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun warningShowsNormalizedHostAndExplainsMintAddition() {
        val trust = ReceiveMintTrust(
            host = "mint.example.com",
            mintKnown = false,
        )

        compose.setCashuContent {
            DetailNotes(listOfNotNull(trust.newMintNote()))
        }

        compose.onNodeWithText("New mint").assertIsDisplayed()
        compose.onNodeWithText(
            "You haven't used mint.example.com before. Receiving adds it to your wallet, so only continue if you trust it.",
        ).assertIsDisplayed()
    }
}
