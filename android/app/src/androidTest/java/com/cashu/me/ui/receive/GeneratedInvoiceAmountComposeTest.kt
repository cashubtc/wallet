package com.cashu.me.ui.receive

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cashu.me.format.AmountDisplayContext
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.model.PaymentMethodKind
import com.cashu.me.ui.setCashuContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeneratedInvoiceAmountComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun bolt11SatsPrimaryLeadsAndExposesFiatAlternativeAccessibly() {
        compose.setCashuContent {
            GeneratedInvoiceAmount(
                amount = 100_000_000,
                amountLabel = "100,000,000 sat",
                unit = "sat",
                paymentMethod = PaymentMethodKind.Bolt11,
                display = AmountDisplayContext(AmountDisplayPrimary.Sats, btcPrice = 20_000.0),
                onFlipPrimary = {},
            )
        }

        compose.onNodeWithContentDescription(
            "Amount: 100,000,000 sat. Tap to make $20,000.00 primary.",
        )
            .assertIsDisplayed()
            .assertHasClickAction()
    }

    @Test
    fun fixedBolt12FiatPrimaryLeadsAndExposesSatsAlternativeAccessibly() {
        compose.setCashuContent {
            GeneratedInvoiceAmount(
                amount = 100_000_000,
                amountLabel = "100,000,000 sat",
                unit = "sat",
                paymentMethod = PaymentMethodKind.Bolt12,
                display = AmountDisplayContext(AmountDisplayPrimary.Fiat, btcPrice = 20_000.0),
                onFlipPrimary = {},
            )
        }

        compose.onNodeWithContentDescription(
            "Amount: $20,000.00. Tap to make 100,000,000 sat primary.",
        )
            .assertIsDisplayed()
            .assertHasClickAction()
    }
}
