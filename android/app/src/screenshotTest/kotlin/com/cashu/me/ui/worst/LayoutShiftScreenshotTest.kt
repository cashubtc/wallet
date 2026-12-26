package com.cashu.me.ui.worst

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountDisplayText
import com.cashu.me.Models.PaymentMethodKind
import com.cashu.me.ui.components.BalanceDisplay
import com.cashu.me.ui.components.DetailLine
import com.cashu.me.ui.components.DetailLines
import com.cashu.me.ui.components.DetailWords
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.mints.MintConnectionState
import com.cashu.me.ui.mints.MintRefreshRecovery
import com.cashu.me.ui.theme.CashuTheme

// Each control drawn in both of its states, side by side, with a thin outline
// around each state's box. The two boxes in a pair must match: a control that
// changes size between states moves whatever sits beside it. Drawn at the
// largest text, where the states differ most. Distinct viewport sizes keep
// Layoutlib from reusing a cached layer.

@Composable
private fun Frame(content: @Composable () -> Unit) {
    CashuTheme(darkTheme = false) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { content() }
        }
    }
}

private val Outline = Modifier.border(1.dp, Color(0xFFE53935))

@Composable
private fun Caption(text: String) {
    Text(text = text, style = MaterialTheme.typography.labelSmall)
}

@PreviewTest
@Preview(name = "loading-button-states-large-text", widthDp = 390, heightDp = 900, fontScale = 2f)
@Composable
fun loadingButtonStatesScreenshot() = Frame {
    Caption("Check Status: idle, checking")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).then(Outline)) {
            PrimaryButton(text = "Check Status", onClick = {})
        }
        Column(Modifier.weight(1f).then(Outline)) {
            PrimaryButton(text = "Checking…", onClick = {}, loading = true)
        }
    }
    Caption("Connection Retry: idle, checking, answered")
    ConnectionRetry(MintConnectionState.Offline)
    ConnectionRetry(MintConnectionState.Checking)
    ConnectionRetry(MintConnectionState.Online)
}

/** The mint page's line about the mint, and the Retry under its buttons. */
@Composable
private fun ConnectionRetry(connection: MintConnectionState) {
    Column(Modifier.fillMaxWidth().then(Outline)) {
        DetailLines {
            DetailLine(
                DetailWords.mint(
                    connection.words,
                    receives = listOf(PaymentMethodKind.Bolt11),
                    pays = listOf(PaymentMethodKind.Bolt11),
                ),
                isPending = connection.isPending,
            )
        }
        MintRefreshRecovery(
            checking = connection.isPending,
            onRetry = {},
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@PreviewTest
@Preview(name = "connection-retry-states", widthDp = 390, heightDp = 420)
@Composable
fun connectionRetryStatesScreenshot() = Frame {
    Caption("Connection Retry: idle, checking, answered")
    ConnectionRetry(MintConnectionState.Offline)
    ConnectionRetry(MintConnectionState.Checking)
    ConnectionRetry(MintConnectionState.Online)
}

private val DemoBalance = AmountDisplayText(
    primary = "₿21,000",
    secondary = "$21.84",
    effectivePrimary = AmountDisplayPrimary.Sats,
)

@PreviewTest
@Preview(name = "home-status-line-large-text", widthDp = 320, heightDp = 703, fontScale = 2f)
@Composable
fun homeStatusLineLargeTextScreenshot() = Frame {
    Caption("Fiat, +N, Preparing wallet")
    BalanceDisplay(amount = DemoBalance, modifier = Modifier.fillMaxWidth().then(Outline))
    BalanceDisplay(
        amount = DemoBalance,
        receivedDelta = "+₿2,100,000,000",
        modifier = Modifier.fillMaxWidth().then(Outline),
    )
    BalanceDisplay(
        amount = DemoBalance,
        statusMessage = "Preparing wallet…",
        modifier = Modifier.fillMaxWidth().then(Outline),
    )
}
