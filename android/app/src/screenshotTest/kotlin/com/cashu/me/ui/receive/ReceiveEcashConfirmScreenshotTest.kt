package com.cashu.me.ui.receive

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.Wallet.ReceiveFeeFailure
import com.cashu.me.Models.TokenInfo
import com.cashu.me.ui.theme.CashuTheme
import java.net.URI
import java.util.Locale

// The Receive Ecash confirm page with an ordinary token: demo data beside the
// worst realistic case (a big amount, a long memo, a mint the wallet hasn't
// used, so the New mint notice shows), on a phone, on a 320 dp screen and at the
// largest font. At the small sizes the middle scrolls and Receive stays on
// screen. The worst case also on its first frame, while the mint's fee preview
// is on its way, and with the mint unreachable: the New mint notice is there in
// both, so the page holds still when the fee lands or fails. Distinct viewport
// sizes keep Layoutlib from reusing a cached layer across previews.

private const val KNOWN_MINT = "https://testnut.cashu.space"
private const val UNKNOWN_MINT = "https://mint.northwind-industries-holdings.example.com/Bitcoin"
private const val NEW_MINT = "https://mint.coinos.io"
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

@PreviewTest
@Preview(name = "receive-confirm-worst-loading", widthDp = 390, heightDp = 845)
@Composable
fun receiveConfirmWorstLoadingScreenshot() {
    Confirm(worst = true, fee = Fee.Loading)
}

@PreviewTest
@Preview(name = "receive-confirm-worst-fee-failed", widthDp = 390, heightDp = 843)
@Composable
fun receiveConfirmWorstFeeFailedScreenshot() {
    Confirm(worst = true, fee = Fee.Failed)
}

// An ordinary token from a mint the wallet hasn't used, in both themes: the
// New mint note after the lines, the way iOS's debug catalog shows it
// (`receive-ecash`).
@PreviewTest
@Preview(name = "receive-confirm-new-mint", widthDp = 390, heightDp = 842)
@Composable
fun receiveConfirmNewMintScreenshot() {
    Confirm(worst = false, newMint = true)
}

@PreviewTest
@Preview(
    name = "receive-confirm-new-mint-dark",
    widthDp = 390,
    heightDp = 841,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun receiveConfirmNewMintDarkScreenshot() {
    Confirm(worst = false, newMint = true, darkTheme = true)
}

// The same on a phone set to a right-to-left language: the app's text is all in
// English, so it reads left to right, as on iOS.
@PreviewTest
@Preview(name = "receive-confirm-new-mint-rtl", widthDp = 390, heightDp = 840, locale = "ar")
@Composable
fun receiveConfirmNewMintRtlScreenshot() {
    Confirm(worst = false, newMint = true)
}

private enum class Fee { Landed, Loading, Failed }

@Composable
private fun Confirm(
    worst: Boolean,
    fee: Fee = Fee.Landed,
    newMint: Boolean = worst,
    darkTheme: Boolean = false,
) {
    val mint = when {
        worst -> UNKNOWN_MINT
        newMint -> NEW_MINT
        else -> KNOWN_MINT
    }
    val host = URI(mint).host
    val info = TokenInfo(
        amount = if (worst) 123_456_789L else 2_100L,
        mint = mint,
        unit = "sat",
        memo = if (worst) LONG_MEMO else "Dinner",
        proofCount = 1,
    )
    val parsed = TokenParseOutcome.Ok(token = "cashuAfixture", info = info)
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ConfirmContent(
                parsed = parsed,
                review = when (fee) {
                    Fee.Landed -> TokenReview(
                        token = parsed.token,
                        info = info,
                        fee = if (worst) 3L else 0L,
                        p2pkLock = P2PKLockState.Unlocked,
                    )
                    Fee.Loading -> null
                    Fee.Failed -> TokenReview(
                        token = parsed.token,
                        info = info,
                        fee = null,
                        p2pkLock = P2PKLockState.Unlocked,
                        feeFailure = ReceiveFeeFailure.MintUnavailable,
                    )
                },
                isLoadingFee = fee == Fee.Loading,
                formatter = AmountFormatter(Locale.US),
                fiatPrice = 68_859.23,
                currencyCode = "USD",
                useBitcoinSymbol = true,
                amountPrimary = AmountDisplayPrimary.Sats,
                onFlipPrimary = {},
                mintTrust = ReceiveMintTrust(host = host, mintKnown = !newMint),
                mintName = if (newMint) host else "Testnut",
                onClose = {},
                onReceive = {},
                onRetryFee = {},
                secondaryActionText = "Receive later",
                onSecondaryAction = {},
            )
        }
    }
}
