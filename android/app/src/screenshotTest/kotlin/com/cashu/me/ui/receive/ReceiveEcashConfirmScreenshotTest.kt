package com.cashu.me.ui.receive

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.theme.CashuTheme
import java.util.Locale

// The Receive Ecash confirm page with an ordinary token: demo data beside the
// worst realistic case (a big amount, a long memo, a mint the wallet hasn't
// used, so the New mint notice shows), on a phone, on a 320 dp screen and at the
// largest font. At the small sizes the middle scrolls and Receive stays on
// screen. Distinct viewport sizes keep Layoutlib from reusing a cached layer
// across previews.

private const val KNOWN_MINT = "https://testnut.cashu.space"
private const val UNKNOWN_MINT = "https://mint.northwind-industries-holdings.example.com/Bitcoin"
private const val LONG_MEMO =
    "Thanks for dinner on Saturday, Aleksandra Wiśniewska-Kowalczyk! This covers my half of the " +
        "wine, the taxi home and the birthday present we chipped in for."

@PreviewTest
@Preview(name = "receive-confirm-demo", widthDp = 390, heightDp = 844)
@Composable
fun receiveConfirmDemoScreenshot() {
    Confirm(worst = false)
}

@PreviewTest
@Preview(name = "receive-confirm-worst", widthDp = 390, heightDp = 846)
@Preview(name = "receive-confirm-worst-compact", widthDp = 320, heightDp = 568)
@Preview(name = "receive-confirm-worst-large-text", widthDp = 390, heightDp = 847, fontScale = 2f)
@Composable
fun receiveConfirmWorstScreenshot() {
    Confirm(worst = true)
}

@Composable
private fun Confirm(worst: Boolean) {
    val info = TokenInfo(
        amount = if (worst) 123_456_789L else 2_100L,
        mint = if (worst) UNKNOWN_MINT else KNOWN_MINT,
        unit = "sat",
        memo = if (worst) LONG_MEMO else "Dinner",
        proofCount = 1,
    )
    val parsed = TokenParseOutcome.Ok(token = "cashuAfixture", info = info)
    CashuTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ConfirmContent(
                parsed = parsed,
                review = TokenReview(
                    token = parsed.token,
                    info = info,
                    fee = if (worst) 3L else 0L,
                    p2pkLock = P2PKLockState.Unlocked,
                ),
                isLoadingFee = false,
                formatter = AmountFormatter(Locale.US),
                fiatPrice = 68_859.23,
                currencyCode = "USD",
                useBitcoinSymbol = true,
                amountPrimary = AmountDisplayPrimary.Sats,
                onFlipPrimary = {},
                mintTrust = ReceiveMintTrust(
                    host = if (worst) "mint.northwind-industries-holdings.example.com" else "testnut.cashu.space",
                    mintKnown = !worst,
                ),
                mintName = if (worst) "mint.northwind-industries-holdings.example.com" else "Testnut",
                onClose = {},
                onReceive = {},
                onRetryFee = {},
                secondaryActionText = "Receive later",
                onSecondaryAction = {},
            )
        }
    }
}
