package com.cashu.me.ui.mints

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Models.MeltProofSelection
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferPlan
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.theme.CashuTheme
import java.util.Locale

// Transfer's review: the two mints with the arrow between them, the amount,
// and what it costs right above the button. The same data as iOS's debug
// catalog (`facts-transfer`), beside two long mint names and a nine-digit
// amount, and with the fee updated under the user's finger.

private val Alpine = MintInfo(url = "https://alpine.example", name = "Alpine Mint")
private val Harbor = MintInfo(url = "https://harbor.example", name = "Harbor Mint")
private val Northwind =
    MintInfo(url = "https://mint.northwind-industries-holdings.example.com", name = "Northwind Industries Holdings Mint (EU-West)")
private val LNbits =
    MintInfo(url = "https://lnbits.northwind-industries.example.com/cashu/api/v1/wallet-1a2b3c", name = "Northwind LNbits")

@Composable
private fun Review(worst: Boolean = false, darkTheme: Boolean = false, requoted: Boolean = false, pending: Boolean = false) {
    val source = if (worst) Northwind else Alpine
    val destination = if (worst) LNbits else Harbor
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                SheetHeader(title = "Transfer", navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack, onNavigationClick = {})
                ReviewFace(
                    content = ReviewContent(
                        plan = MintTransferPlan(
                            id = "plan",
                            mode = MintTransferPlan.Mode.Exact,
                            sourceMintUrl = source.url,
                            destinationMintUrl = destination.url,
                            mintQuoteId = "mint",
                            meltQuoteId = "melt",
                            amount = if (worst) 123_456_789 else 2_100,
                            feeReserve = if (worst) 1_234_567 else 2,
                            inputFee = 0,
                            selection = MeltProofSelection.Automatic,
                            expiresAtEpochSeconds = null,
                        ),
                        pending = pending,
                        failure = null,
                        requoted = requoted,
                    ),
                    mintFor = { url -> listOf(source, destination).first { it.url == url } },
                    formatter = AmountFormatter(Locale.US),
                    useBitcoinSymbol = true,
                    preferredPrimary = AmountDisplayPrimary.Sats.rawValue,
                    showFiat = true,
                    btcPrice = 68_859.23,
                    currencyCode = "USD",
                    onChangeAmount = {},
                    onRetryQuote = {},
                    onTransfer = {},
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "transfer-review", widthDp = 390, heightDp = 780)
@Composable
fun transferReviewScreenshot() = Review()

@PreviewTest
@Preview(name = "transfer-review-dark", widthDp = 390, heightDp = 781, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun transferReviewDarkScreenshot() = Review(darkTheme = true)

@PreviewTest
@Preview(name = "transfer-review-worst", widthDp = 390, heightDp = 782)
@Preview(name = "transfer-review-worst-compact-large-text", widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
fun transferReviewWorstScreenshot() = Review(worst = true)

@PreviewTest
@Preview(name = "transfer-review-fee-updated", widthDp = 390, heightDp = 783)
@Composable
fun transferReviewFeeUpdatedScreenshot() = Review(requoted = true)

@PreviewTest
@Preview(name = "transfer-review-fee-checking", widthDp = 390, heightDp = 784)
@Composable
fun transferReviewFeeCheckingScreenshot() = Review(pending = true)
