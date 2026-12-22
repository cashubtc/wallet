package com.cashu.me.ui.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.TransactionType
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.components.TransactionRow
import com.cashu.me.ui.components.TransactionRowModel
import com.cashu.me.ui.components.formatRelativeTimestamp
import com.cashu.me.ui.theme.CashuTheme
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

// History rows as a German phone set to a 12-hour clock writes them: today,
// yesterday, earlier this year and last year. English words in the order a
// German phone writes dates, as iOS does, and times on the phone's clock. The
// patterns are ICU's, as on a phone.

private val NOW = Instant.parse("2026-12-04T15:30:00Z").toEpochMilli()

private data class Row(
    val title: String,
    val amount: Long,
    val type: TransactionType,
    val kind: TransactionKind,
    val amountLabel: String,
    val at: String,
)

private val ROWS = listOf(
    Row("Lightning received", 2_500, TransactionType.Incoming, TransactionKind.Lightning, "2,500 sat", "2026-12-04T14:09:00Z"),
    Row("Ecash sent", 800, TransactionType.Outgoing, TransactionKind.Ecash, "800 sat", "2026-12-03T22:15:00Z"),
    Row("Lightning sent", 21_000, TransactionType.Outgoing, TransactionKind.Lightning, "21,000 sat", "2026-10-21T09:05:00Z"),
    Row("Ecash received", 5_000, TransactionType.Incoming, TransactionKind.Ecash, "5,000 sat", "2025-12-30T18:40:00Z"),
)

@PreviewTest
@Preview(name = "history-dates-german-12-hour", widthDp = 390, heightDp = 320)
@Composable
fun historyDatesGerman12HourScreenshot() {
    val germanPhone = DateDisplay(
        locale = DateDisplay.dateLocale(Locale.GERMANY),
        uses24HourClock = false,
        zone = ZoneOffset.UTC,
    )
    CashuTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                ROWS.forEachIndexed { index, row ->
                    val at = Instant.parse(row.at).toEpochMilli()
                    TransactionRow(
                        model = TransactionRowModel(
                            transaction = WalletTransaction(
                                id = "row-$index",
                                amount = row.amount,
                                type = row.type,
                                kind = row.kind,
                                dateEpochMillis = at,
                                status = TransactionStatus.Completed,
                                mintUrl = "https://testnut.cashu.space",
                            ),
                            title = row.title,
                            timestamp = formatRelativeTimestamp(at, NOW, germanPhone),
                            primaryAmount = row.amountLabel,
                            secondaryAmount = null,
                        ),
                        onClick = {},
                    )
                }
            }
        }
    }
}
