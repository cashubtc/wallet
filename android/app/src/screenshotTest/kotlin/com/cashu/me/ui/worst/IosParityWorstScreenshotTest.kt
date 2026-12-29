package com.cashu.me.ui.worst

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.format.AmountDisplayPrimary
import com.cashu.me.format.AmountDisplayText
import com.cashu.me.model.MintInfo
import com.cashu.me.ui.components.BalanceDisplay
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.MintPickerMintRow
import com.cashu.me.ui.home.ActionDuet
import com.cashu.me.ui.mints.NutRow
import com.cashu.me.ui.theme.CashuTheme

// Cases first seen on iOS, checked on Android with the same data: Home's
// actions and a won balance's fiat line at the largest text on a small phone,
// a picker balance with the unit word, the NUT list and the mint's payment
// methods at large text, and two mints sharing one host.

@Composable
private fun Frame(content: @Composable () -> Unit) {
    CashuTheme(darkTheme = false) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { content() }
        }
    }
}

@PreviewTest
@Preview(name = "home-actions-compact-large-text", widthDp = 320, heightDp = 300, fontScale = 2f)
@Composable
fun homeActionsLargeTextScreenshot() = Frame {
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        ActionDuet(onReceive = {}, onSend = {}, receiveEnabled = true, sendEnabled = true)
    }
}

@PreviewTest
@Preview(name = "home-balance-won-compact-large-text", widthDp = 320, heightDp = 320, fontScale = 2f)
@Composable
fun homeBalanceWonLargeTextScreenshot() = Frame {
    BalanceDisplay(
        amount = AmountDisplayText(
            primary = "₿123,456,789",
            secondary = "₩180,123,456,789",
            effectivePrimary = AmountDisplayPrimary.Sats,
        ),
        primaryMaxWidth = 256.dp,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The largest balance a wallet can hold, at 2x text on a 320dp phone: it
 * shrinks to fit, symbol and digits together, and is never clipped. */
@PreviewTest
@Preview(name = "home-balance-max-compact-large-text", widthDp = 320, heightDp = 200, fontScale = 2f)
@Composable
fun homeBalanceMaxLargeTextScreenshot() = Frame {
    BalanceDisplay(
        amount = AmountDisplayText(
            primary = "₿2,100,000,000,000,000",
            secondary = "₩2,988,633,480,000,000",
            effectivePrimary = AmountDisplayPrimary.Sats,
        ),
        primaryMaxWidth = 288.dp,
        modifier = Modifier.fillMaxWidth(),
    )
}

@PreviewTest
@Preview(name = "mint-picker-sat-word-compact-large-text", widthDp = 320, heightDp = 420, fontScale = 2f)
@Composable
fun mintPickerSatWordLargeTextScreenshot() = Frame {
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        MintPickerMintRow(
            mint = MintInfo(url = "https://testnut.cashu.space", name = "Testnut"),
            balanceText = "123,456,789 sat",
            selected = true,
            onClick = {},
        )
    }
}

@PreviewTest
@Preview(name = "mint-detail-nuts-methods-large-text", widthDp = 320, heightDp = 900, fontScale = 2f)
@Composable
fun mintDetailNutsLargeTextScreenshot() = Frame {
    InspectorRow(
        style = InspectorRowStyle.Standard,
        label = "Receive",
        value = "Lightning, BOLT12, On-chain",
        leadingIcon = Icons.Outlined.ArrowDownward,
    )
    InspectorRow(
        style = InspectorRowStyle.Standard,
        label = "Telegram",
        value = "@northwind_mint_support",
        leadingIcon = Icons.Outlined.Send,
    )
    NutRow("NUT-04", "Mint", true)
    NutRow("NUT-08", "Lightning fee return", false)
    NutRow("NUT-20", "WebSocket updates", true)
}

@PreviewTest
@Preview(name = "mint-rows-shared-host", widthDp = 320, heightDp = 200)
@Composable
fun mintRowsSharedHostScreenshot() = Frame {
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        listOf("wallet-1a2b3c", "wallet-9f8e7d").forEach { wallet ->
            com.cashu.me.ui.mints.MintRow(
                mint = MintInfo(
                    url = "https://lnbits.northwind-industries.example.com/cashu/api/v1/$wallet",
                    name = "Northwind LNbits",
                    balance = 21_000,
                ),
                balanceLabel = "₿21,000",
                isActive = false,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                onClick = {},
            )
        }
    }
}
