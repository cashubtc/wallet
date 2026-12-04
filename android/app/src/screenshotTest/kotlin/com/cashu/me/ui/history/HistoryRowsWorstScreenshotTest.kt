package com.cashu.me.ui.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Models.MintTransferLeg
import com.cashu.me.Core.OnchainDepositStatus
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.components.TransactionRow
import com.cashu.me.ui.components.TransactionRowModel
import com.cashu.me.ui.theme.CashuTheme

// History rows with demo data beside the worst realistic case, on a phone, on a
// 320 dp screen and at the largest font. The worst case: a transfer titled with
// a mint that has no name (its host), a nine-digit amount with its fiat line, a
// time on a 12-hour clock after "Yesterday", a deposit still in the mempool,
// and a one-sat payment. Neither the amount nor the date is ever cut short;
// the title yields first. Distinct viewport sizes keep Layoutlib from reusing a
// cached layer across previews.

private data class RowFixture(
    val title: String,
    val amount: Long,
    val type: TransactionType,
    val kind: TransactionKind,
    val primary: String,
    val secondary: String?,
    val timestamp: String,
    val status: TransactionStatus = TransactionStatus.Completed,
    val transfer: Boolean = false,
    val deposit: OnchainDepositStatus? = null,
)

private val DEMO = listOf(
    RowFixture("Lightning received", 2_500, TransactionType.Incoming, TransactionKind.Lightning, "₿2,500", "$1.72", "2:09 PM"),
    RowFixture("Ecash sent", 800, TransactionType.Outgoing, TransactionKind.Ecash, "₿800", "$0.55", "Yesterday 10:15 PM"),
    RowFixture("Lightning sent", 21_000, TransactionType.Outgoing, TransactionKind.Lightning, "₿21,000", "$14.46", "Oct 21"),
)

private val WORST = listOf(
    RowFixture(
        "Transfer to mint.northwind-industries-holdings.example.com", 123_456_789,
        TransactionType.Outgoing, TransactionKind.Lightning, "₿123,456,789", "$85,011.39",
        "Yesterday 10:15 PM", transfer = true,
    ),
    RowFixture(
        "Lightning received", 123_456_789, TransactionType.Incoming, TransactionKind.Lightning,
        "₿123,456,789", "$85,011.39", "Dec 30, 2025",
    ),
    RowFixture(
        "Bitcoin received", 2_317, TransactionType.Incoming, TransactionKind.Onchain,
        "₿2,317", "$1.60", "Now", status = TransactionStatus.Pending,
        deposit = OnchainDepositStatus.InMempool(amount = 2_317),
    ),
    RowFixture("Ecash sent", 1, TransactionType.Outgoing, TransactionKind.Ecash, "₿1", "$0.00", "1 min ago"),
)

@PreviewTest
@Preview(name = "history-rows-demo", widthDp = 390, heightDp = 300)
@Composable
fun historyRowsDemoScreenshot() {
    Rows(DEMO)
}

@PreviewTest
@Preview(name = "history-rows-worst", widthDp = 390, heightDp = 420)
@Preview(name = "history-rows-worst-compact", widthDp = 320, heightDp = 460)
@Preview(name = "history-rows-worst-large-text", widthDp = 390, heightDp = 900, fontScale = 2f)
@Preview(name = "history-rows-worst-compact-large-text", widthDp = 320, heightDp = 1000, fontScale = 2f)
@Composable
fun historyRowsWorstScreenshot() {
    Rows(WORST)
}

@Composable
private fun Rows(rows: List<RowFixture>) {
    CashuTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                rows.forEachIndexed { index, row ->
                    TransactionRow(
                        model = TransactionRowModel(
                            transaction = WalletTransaction(
                                id = "row-$index",
                                amount = row.amount,
                                type = row.type,
                                kind = row.kind,
                                dateEpochMillis = 0L,
                                status = row.status,
                                statusNote = row.deposit?.historyText,
                                mintUrl = "https://testnut.cashu.space",
                                transfer = if (row.transfer) {
                                    MintTransferLeg(
                                        recordId = "transfer",
                                        sourceMintUrl = "https://testnut.cashu.space",
                                        destinationMintUrl = "https://mint.northwind-industries-holdings.example.com",
                                        destinationQuoteId = "transfer-quote",
                                    )
                                } else {
                                    null
                                },
                                onchainDeposit = row.deposit,
                            ),
                            title = row.title,
                            timestamp = row.timestamp,
                            primaryAmount = row.primary,
                            secondaryAmount = row.secondary,
                        ),
                        onClick = {},
                    )
                }
            }
        }
    }
}
