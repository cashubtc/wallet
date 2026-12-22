package com.cashu.me.ui.mints

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.MintTransferEntry
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.theme.CashuTheme

// Transfer's amount entry with more typed than the source holds: the note
// "Insufficient balance" takes the conversion line under the amount. A caution,
// so its words are the plain ink in light mode and the system orange in dark,
// never red. iOS shows the same in its debug catalog (`transfer-amount`).

@PreviewTest
@Preview(name = "transfer-entry-over-balance", widthDp = 390, heightDp = 844)
@Composable
fun transferEntryOverBalanceScreenshot() {
    OverBalance(darkTheme = false)
}

@PreviewTest
@Preview(
    name = "transfer-entry-over-balance-dark",
    widthDp = 390,
    heightDp = 843,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun transferEntryOverBalanceDarkScreenshot() {
    OverBalance(darkTheme = true)
}

@Composable
private fun OverBalance(darkTheme: Boolean) {
    val source = MintInfo(url = "https://alpine.example", name = "Alpine Mint", balance = 12_345)
    val destination = MintInfo(url = "https://harbor.example", name = "Harbor Mint", isActive = false, balance = 2_100)
    CashuTheme(darkTheme = darkTheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            EntryFace(
                source = source,
                destination = destination,
                amount = "30000",
                onAmountChange = {},
                amountSats = 30_000,
                entryPrimary = AmountDisplayPrimary.Sats,
                onFlipEntryPrimary = {},
                btcPrice = null,
                fiatCurrencyCode = "USD",
                useBitcoinSymbol = true,
                entryState = MintTransferEntry.OverBalance,
                notice = null,
                isWholeBalance = false,
                sourceBalanceText = "₿12,345",
                destinationBalanceText = "₿2,100",
                sourceProblem = null,
                destinationProblem = null,
                isFindingMax = false,
                isUsingMax = false,
                onUseMax = {},
                onChooseSource = {},
                onChooseDestination = {},
                onSwap = {},
                onContinue = {},
            )
        }
    }
}
