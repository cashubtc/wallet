package com.cashu.me.ui.send

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.CashuPaymentRequestRoute
import com.cashu.me.Core.CashuPaymentRequestSummary
import com.cashu.me.Core.PaymentRequestDecodeResult
import com.cashu.me.Models.MeltQuoteInfo
import com.cashu.me.Models.MeltQuoteState
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.DetailFee
import com.cashu.me.ui.components.PaymentStatusFacts
import com.cashu.me.ui.components.PaymentStatusPhase
import com.cashu.me.ui.components.PaymentStatusScreen
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.theme.CashuTheme
import java.util.Locale

// Send's review and what follows it: a Lightning payment, a Cashu Request the
// mint can pay and one that tops its mint up first, the status screen, and the
// page a sent token is shared from. Demo data beside the worst realistic case.
// Distinct viewport sizes keep Layoutlib from reusing a cached layer.

private val Demo = MintInfo(url = "https://demo.example", name = "Demo mint", balance = 200_000_000)
private val Northwind = MintInfo(
    url = "https://mint.northwind-industries-holdings.example.com",
    name = "Northwind Industries Holdings Mint (EU-West)",
    balance = 200_000_000,
)
private val Invoice = LockedRail.Melt(
    raw = "lnbc21u1p5catalogfixtureinvoicek3v8",
    decoded = PaymentRequestDecodeResult.Bolt11(2_100, null),
    knownAmount = 2_100,
)

private fun request(mint: MintInfo, amount: Long, memo: String?) = LockedRail.Creq(
    raw = "creqAfixturerequest",
    decoded = PaymentRequestDecodeResult.CashuPaymentRequest(
        CashuPaymentRequestSummary(
            encoded = "creqAfixturerequest", amount = amount, unit = "sat", description = memo, mints = listOf(mint.url),
        ),
    ),
    knownAmount = amount,
)

@Composable
private fun Review(
    rail: LockedRail,
    to: String,
    mint: MintInfo = Demo,
    amount: Long = 2_100,
    route: CashuPaymentRequestRoute? = null,
    feeReserve: Long = 2,
    estimate: CashuRequestFeeEstimate = CashuRequestFeeEstimate.Unrequested,
    error: String? = null,
    darkTheme: Boolean = false,
) {
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                SheetHeader(title = "Send", navigationIcon = Icons.AutoMirrored.Outlined.ArrowBack, onNavigationClick = {})
                ToRow(destination = to, modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable))
                ConfirmFace(
                    rail = rail,
                    cashuRoute = route,
                    amountSats = amount,
                    mint = mint,
                    onPickMint = {},
                    canPickMint = true,
                    quote = if (rail is LockedRail.Melt) {
                        MeltQuoteInfo(
                            id = "quote", mintUrl = mint.url, amount = amount, feeReserve = feeReserve,
                            paymentMethod = PaymentMethodKind.Bolt11, state = MeltQuoteState.Unpaid, expiryEpochSeconds = null,
                        )
                    } else {
                        null
                    },
                    cashuRequestFeeEstimate = estimate,
                    quoteError = null,
                    quoteErrorInsufficient = false,
                    onRetryQuote = {},
                    onChangeAmount = {},
                    confirmError = error,
                    mintBalance = mint.balance,
                    formatter = AmountFormatter(Locale.US),
                    useBitcoinSymbol = true,
                    preferredPrimary = AmountDisplayPrimary.Sats.rawValue,
                    showFiat = true,
                    btcPrice = 68_859.23,
                    currencyCode = "USD",
                    onPay = {},
                    heldMints = listOf(Demo, Northwind),
                )
            }
        }
    }
}

private val EstimateKey = CashuRequestFeeEstimateKey("creqAfixturerequest", 2_100, Demo.url)

@PreviewTest
@Preview(name = "send-review-lightning", widthDp = 390, heightDp = 780)
@Composable
fun sendReviewLightningScreenshot() = Review(Invoice, to = "lnbc21u1…ek3v8")

@PreviewTest
@Preview(name = "send-review-request", widthDp = 390, heightDp = 781)
@Composable
fun sendReviewRequestScreenshot() = Review(
    rail = request(Demo, 2_100, "Flat white"),
    to = "creqAfix…equest",
    route = CashuPaymentRequestRoute.PayWithEcash(Demo, 2_100),
    estimate = CashuRequestFeeEstimate.Amount(EstimateKey, 2),
)

@PreviewTest
@Preview(name = "send-review-request-top-up-dark", widthDp = 390, heightDp = 782, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun sendReviewRequestTopUpScreenshot() = Review(
    rail = request(Demo, 2_100, "Flat white"),
    to = "creqAfix…equest",
    route = CashuPaymentRequestRoute.AcquireThenPay(
        mintUrls = listOf(Demo.url), targetMintUrl = Demo.url, amountSats = 2_100, addsNewMint = false,
    ),
    darkTheme = true,
)

@PreviewTest
@Preview(name = "send-review-worst", widthDp = 390, heightDp = 783)
@Preview(name = "send-review-worst-compact-large-text", widthDp = 320, heightDp = 640, fontScale = 2f)
@Composable
fun sendReviewWorstScreenshot() = Review(
    rail = request(
        Northwind, 123_456_789,
        "Thanks for dinner on Saturday! 🍝🍷 This covers my half of the wine, the taxi home and the birthday present.",
    ),
    to = "creqAfix…equest",
    mint = Northwind,
    amount = 123_456_789,
    route = CashuPaymentRequestRoute.PayWithEcash(Northwind, 123_456_789),
    estimate = CashuRequestFeeEstimate.Amount(EstimateKey, 12_345),
    error = "Couldn't reach the mint. Check your connection and try again.",
)

// The status screen ------------------------------------------------------------

@Composable
private fun Status(facts: PaymentStatusFacts, darkTheme: Boolean = false, failure: String? = null) {
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                SheetHeader(title = "Send")
                PaymentStatusScreen(
                    phase = if (failure == null) PaymentStatusPhase.Success else PaymentStatusPhase.Failure,
                    title = if (failure == null) "Payment sent" else "Payment failed",
                    facts = facts,
                    detail = failure,
                    doneLabel = if (failure == null) "Done" else "Try Again",
                    onDone = {},
                )
            }
        }
    }
}

private val Sent = PaymentStatusFacts(
    amount = "₿2,100", to = "alice@example.com", from = "Demo mint", fee = DetailFee.Amount("₿2", isNetwork = true),
)

@PreviewTest
@Preview(name = "send-status-sent", widthDp = 390, heightDp = 784)
@Composable
fun sendStatusSentScreenshot() = Status(Sent)

@PreviewTest
@Preview(name = "send-status-failed-dark", widthDp = 390, heightDp = 785, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun sendStatusFailedScreenshot() = Status(
    Sent,
    darkTheme = true,
    failure = "The mint couldn't pay this invoice. Your ₿2,100 is back in your wallet.",
)

@PreviewTest
@Preview(name = "send-status-worst-compact-large-text", widthDp = 320, heightDp = 641, fontScale = 2f)
@Composable
fun sendStatusWorstScreenshot() = Status(
    PaymentStatusFacts(
        amount = "₿123,456,789", to = "aleksandra.wisniewska@northwind-industries.example.com",
        from = Northwind.name, fee = DetailFee.Amount("₿12,345", isNetwork = true),
    ),
)

// The sent token's page --------------------------------------------------------

@Composable
private fun SentToken(checking: Boolean) {
    CashuTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                SheetHeader(title = "Pending Ecash", navigationIcon = Icons.Outlined.Close, onNavigationClick = {})
                SentTokenBody(
                    token = "cashuBo2FteCJodHRwczovL2RlbW8uZXhhbXBsZWF1Y3NhdGF0",
                    amount = paymentConfirmationAmountPresentation(
                        amount = 2_100, unit = "sat", preferredPrimary = AmountDisplayPrimary.Sats.rawValue,
                        showFiat = true, btcPrice = 68_859.23, currencyCode = "USD", useBitcoinSymbol = true,
                        formatter = AmountFormatter(Locale.US),
                    ),
                    facts = PaymentStatusFacts(
                        amount = "₿2,100", from = "Demo mint", fee = DetailFee.Amount("₿1", isNetwork = false),
                    ),
                    checking = checking,
                    note = null,
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "sent-token", widthDp = 390, heightDp = 660)
@Composable
fun sentTokenScreenshot() = SentToken(checking = false)

@PreviewTest
@Preview(name = "sent-token-checking", widthDp = 390, heightDp = 661)
@Composable
fun sentTokenCheckingScreenshot() = SentToken(checking = true)
