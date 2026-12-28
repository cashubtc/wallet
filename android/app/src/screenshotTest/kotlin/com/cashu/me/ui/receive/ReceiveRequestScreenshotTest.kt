package com.cashu.me.ui.receive

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Models.MintQuoteInfo
import com.cashu.me.Models.MintQuoteState
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.theme.CashuTheme

// What Receive shows beside its codes: an invoice, a reusable offer, a Bitcoin
// address waiting for a deposit and one whose deposit is confirming. The same
// data as iOS's debug catalog (`facts-receive-*`). Distinct viewport sizes
// keep Layoutlib from reusing a cached layer.

private const val Address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"

private fun quote(method: PaymentMethodKind, request: String, amount: Long? = null) = MintQuoteInfo(
    id = "facts-$method", request = request, amount = amount, paymentMethod = method,
    state = MintQuoteState.Unpaid, expiryEpochSeconds = null,
)

@Composable
private fun Request(
    quote: MintQuoteInfo,
    amountLabel: String? = null,
    received: String? = null,
    mintName: String = "Demo mint",
    description: String? = null,
    deposit: OnchainDepositStatus? = null,
    showsPayment: Boolean = false,
    darkTheme: Boolean = false,
) {
    val reusable = quote.paymentMethod == PaymentMethodKind.Bolt12
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                SheetHeader(
                    title = when (quote.paymentMethod) {
                        PaymentMethodKind.Bolt11 -> "Lightning Invoice"
                        PaymentMethodKind.Bolt12 -> "Reusable Invoice"
                        PaymentMethodKind.Onchain -> "Bitcoin Address"
                    },
                )
                DisplayFace(
                    quote = quote,
                    creating = false,
                    amountLabel = amountLabel,
                    receivedAmountLabel = received,
                    settlementState = null,
                    mintName = mintName,
                    descriptionLabel = description,
                    errorText = null,
                    amountPrimary = AmountDisplayPrimary.Sats,
                    onFlipAmountPrimary = {},
                    fiatPrice = 68_859.23,
                    fiatCurrencyCode = "USD",
                    useBitcoinSymbol = true,
                    depositStatus = deposit,
                    requiredConfirmations = 3,
                    showsPayment = showsPayment,
                    onDone = {},
                    explorerLabel = "View address in explorer",
                    onCopy = {},
                    onRetryPendingMint = {},
                    onEditReusableAmount = {}.takeIf { reusable },
                    onEditReusableDescription = {}.takeIf { reusable },
                    explorerUrl = "https://mempool.space/address/$Address".takeIf { deposit != null },
                    onDetails = {},
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "receive-invoice", widthDp = 390, heightDp = 700)
@Composable
fun receiveInvoiceScreenshot() = Request(
    quote(PaymentMethodKind.Bolt11, "lnbc21u1p5catalogfixtureinvoicek3v8", amount = 2_100),
    amountLabel = "₿2,100",
)

@PreviewTest
@Preview(name = "receive-offer-dark", widthDp = 390, heightDp = 760, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun receiveOfferScreenshot() = Request(
    quote(PaymentMethodKind.Bolt12, "lno1pg257enxv4ezqcneype82um50ynhxgrwdajx293pqglnyxw6q0hzngfdusg8umzuxe8kquuz7pjl90ldj8wadwgs0xlmc"),
    description = "Coffee tips",
    received = "₿1,234",
    darkTheme = true,
)

@PreviewTest
@Preview(name = "receive-offer-worst-compact-large-text", widthDp = 320, heightDp = 960, fontScale = 2f)
@Composable
fun receiveOfferWorstScreenshot() = Request(
    quote(PaymentMethodKind.Bolt12, "lno1pg257enxv4ezqcneype82um50ynhxgrwdajx293pqglnyxw6q0hzngfdusg8umzuxe8kquuz7pjl90ldj8wadwgs0xlmc"),
    mintName = "Northwind Industries Holdings Mint (EU-West)",
    description = "Thanks for dinner on Saturday! 🍝🍷 This covers my half of the wine, the taxi home and the birthday present.",
    received = "₿123,456,789",
)

@PreviewTest
@Preview(name = "receive-bitcoin", widthDp = 390, heightDp = 701)
@Composable
fun receiveBitcoinScreenshot() = Request(
    quote(PaymentMethodKind.Onchain, Address),
    deposit = OnchainDepositStatus.Waiting,
)

@PreviewTest
@Preview(name = "receive-bitcoin-confirming", widthDp = 390, heightDp = 761)
@Composable
fun receiveBitcoinConfirmingScreenshot() = Request(
    quote(PaymentMethodKind.Onchain, Address),
    deposit = OnchainDepositStatus.Confirming(21_000, confirmations = 1),
    showsPayment = true,
)
