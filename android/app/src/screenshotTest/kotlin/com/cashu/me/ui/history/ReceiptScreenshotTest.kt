package com.cashu.me.ui.history

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.TransactionTechnicalDetails
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.MintTransferLeg
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.components.ActivityDetailPage
import com.cashu.me.ui.components.DetailNote
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.theme.CashuTheme
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

// Receipts in every state, and the Details page behind them, with the data
// iOS's debug catalog uses (`facts-receipt-*`, `facts-details`) and the worst
// realistic case: a long mint name, a nine-digit amount and a long memo.
// Distinct viewport sizes keep Layoutlib from reusing a cached layer.

private const val Demo = "https://demo.example"
private const val Alpine = "https://alpine.example"
private const val Harbor = "https://harbor.example"
private const val Long = "https://mint.northwind-industries-holdings.example.com"
private const val Address = "bc1qxy2kgdygjrsqtzq2n0yrf2493p83kkfjhx0wlh"
private const val Txid = "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b"

private val Mints = listOf(
    MintInfo(url = Demo, name = "Demo mint", onchainMintConfirmations = 3),
    MintInfo(url = Alpine, name = "Alpine Mint"),
    MintInfo(url = Harbor, name = "Harbor Mint"),
    MintInfo(url = Long, name = "Northwind Industries Holdings Mint (EU-West)"),
)

/** This year in the phone's own time zone, so the date reads the same anywhere and carries no year. */
private val Date: Long
    get() = LocalDateTime.now().withMonth(1).withDayOfMonth(1).withHour(18).withMinute(4).withSecond(0).withNano(0)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

private fun payment(
    kind: TransactionKind = TransactionKind.Lightning,
    type: TransactionType = TransactionType.Outgoing,
    status: TransactionStatus = TransactionStatus.Completed,
    amount: Long = 2_100,
) = WalletTransaction(
    id = "c41f8a2e6b7d4e019a5c3f2d1b0e9f8a7c6d5e4f3a2b1c0d9e8f7a6b5c4d3e2f",
    amount = amount, type = type, kind = kind, dateEpochMillis = Date, status = status, mintUrl = Demo,
)

private val Paid = payment().copy(
    memo = "Flat white",
    preimage = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    invoice = "lnbc21u1p5catalogfixtureinvoicek3v8",
    fee = 2,
    sagaId = "6f2d3c4b-1a2b-4c3d-8e9f-0a1b2c3d4e5f",
    quoteId = "9XkQm2v7TfLr4bYc8nWd1sZp6hJe3uGa",
    paymentMethod = PaymentMethodKind.Bolt11,
)

@Composable
private fun Receipt(
    transaction: WalletTransaction,
    darkTheme: Boolean = false,
    button: String? = null,
    note: DetailNote? = null,
) {
    val formatter = AmountFormatter(Locale.US)
    CashuTheme(darkTheme = darkTheme) {
        ActivityDetailPage(
            title = TransactionDisplay.title(transaction, Mints),
            onBack = {},
            onShare = {},
            bottomBar = button?.let { { PrimaryButton(text = it, onClick = {}, colors = neutralActionButtonColors()) } },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable, vertical = CashuTheme.spacing.snug),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.loose),
            ) {
                TransactionReceiptBody(
                    transaction = transaction,
                    mints = Mints,
                    amount = transactionReceiptAmountDisplay(
                        transaction = transaction,
                        formatter = formatter,
                        preferredPrimary = AmountDisplayPrimary.Sats.rawValue,
                        showFiat = true,
                        btcPrice = 68_859.23,
                        currencyCode = "USD",
                        useBitcoinSymbol = true,
                    ),
                    useBitcoinSymbol = true,
                    note = note,
                    onManagePendingEcash = {}.takeIf {
                        transaction.kind == TransactionKind.Ecash && transaction.status == TransactionStatus.Pending
                    },
                    onOpenDetails = {},
                )
            }
        }
    }
}

@PreviewTest
@Preview(name = "receipt-paid", widthDp = 390, heightDp = 640)
@Composable
fun receiptPaidScreenshot() = Receipt(Paid)

@PreviewTest
@Preview(name = "receipt-paid-dark", widthDp = 390, heightDp = 641, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun receiptPaidDarkScreenshot() = Receipt(Paid, darkTheme = true)

@PreviewTest
@Preview(name = "receipt-paid-worst", widthDp = 390, heightDp = 760)
@Preview(name = "receipt-paid-worst-compact-large-text", widthDp = 320, heightDp = 1100, fontScale = 2f)
@Composable
fun receiptPaidWorstScreenshot() = Receipt(
    Paid.copy(
        amount = 123_456_789,
        mintUrl = Long,
        fee = 12_345,
        memo = "Thanks for dinner on Saturday! 🍝🍷 This covers my half of the wine, the taxi home and " +
            "the birthday present we all chipped in for last month. See you at the climbing gym on Tuesday.",
    ),
)

@PreviewTest
@Preview(name = "receipt-failed", widthDp = 390, heightDp = 642)
@Composable
fun receiptFailedScreenshot() = Receipt(payment(status = TransactionStatus.Failed))

@PreviewTest
@Preview(name = "receipt-pending-payment", widthDp = 390, heightDp = 643)
@Composable
fun receiptPendingPaymentScreenshot() = Receipt(payment(status = TransactionStatus.Pending))

@PreviewTest
@Preview(name = "receipt-pending-ecash", widthDp = 390, heightDp = 844)
@Composable
fun receiptPendingEcashScreenshot() = Receipt(
    payment(kind = TransactionKind.Ecash, status = TransactionStatus.Pending).copy(token = "cashu-token", sagaId = "saga"),
    button = "Copy token",
)

@PreviewTest
@Preview(name = "receipt-bitcoin-sent-dark", widthDp = 390, heightDp = 644, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun receiptBitcoinSentScreenshot() = Receipt(
    payment(kind = TransactionKind.Onchain, amount = 21_000).copy(invoice = Address, preimage = Txid, fee = 141),
    darkTheme = true,
)

@PreviewTest
@Preview(name = "receipt-deposit", widthDp = 390, heightDp = 645)
@Composable
fun receiptDepositScreenshot() = Receipt(
    payment(TransactionKind.Onchain, TransactionType.Incoming, TransactionStatus.Pending, amount = 21_000).copy(
        invoice = Address, preimage = Txid, quoteId = "deposit",
        statusNote = "Pending", onchainDeposit = OnchainDepositStatus.Confirming(21_000, confirmations = 1),
    ),
)

@PreviewTest
@Preview(name = "receipt-transfer", widthDp = 390, heightDp = 646)
@Composable
fun receiptTransferScreenshot() = Receipt(
    payment().copy(mintUrl = Alpine, fee = 2, transfer = MintTransferLeg("transfer", Alpine, Harbor, "quote")),
)

// Details --------------------------------------------------------------------

/** Details always writes the year, so its date is a fixed one. */
private val DetailsDate: Long =
    LocalDateTime.of(2026, 12, 25, 18, 4).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

@Composable
private fun Details(transaction: WalletTransaction, darkTheme: Boolean = false) {
    CashuTheme(darkTheme = darkTheme) {
        TechnicalDetailsPage(
            sections = TransactionTechnicalDetails.sections(
                transaction.copy(dateEpochMillis = DetailsDate),
                useBitcoinSymbol = true,
            ),
            explorerUrl = transaction.explorerUrl(),
            onBack = {},
        )
    }
}

@PreviewTest
@Preview(name = "details-paid", widthDp = 390, heightDp = 1000)
@Preview(name = "details-paid-large-text", widthDp = 390, heightDp = 1900, fontScale = 2f)
@Composable
fun detailsPaidScreenshot() = Details(Paid)

@PreviewTest
@Preview(name = "details-bitcoin-dark", widthDp = 390, heightDp = 860, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun detailsBitcoinDarkScreenshot() = Details(
    payment(kind = TransactionKind.Onchain, amount = 21_000).copy(invoice = Address, preimage = Txid, fee = 141),
    darkTheme = true,
)
