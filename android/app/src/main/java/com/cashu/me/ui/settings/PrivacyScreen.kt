package com.cashu.me.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cashu.me.settings.SettingsManager
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.ToggleRow
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme

/** iOS PrivacySettingsSection — same toggles, order, copy, and footer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyScreen(
    settingsManager: SettingsManager,
    onClose: () -> Unit,
) {
    val settings by settingsManager.state.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Privacy", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            ToggleRow(
                title = "Check incoming invoices",
                subtitle = "Checks for incoming payments while the app is open, contacting the mint each time. " +
                    "Off, the wallet doesn't check on its own.",
                checked = settings.checkIncomingInvoices,
                onCheckedChange = { value -> settingsManager.update { copy(checkIncomingInvoices = value) } },
            )
            ToggleRow(
                title = "Repeat checks on a timer",
                subtitle = "Every couple of minutes while the app is open, each check contacting the mint. " +
                    "Off, the wallet checks only once when it opens.",
                checked = settings.periodicallyCheckIncomingInvoices,
                onCheckedChange = { value -> settingsManager.update { copy(periodicallyCheckIncomingInvoices = value) } },
                enabled = settings.checkIncomingInvoices,
            )
            ToggleRow(
                title = "Check sent ecash",
                subtitle = "Asks the mint whether sent ecash was claimed, while the app is open. " +
                    "Off, the wallet stays quiet and you check manually instead.",
                checked = settings.checkSentTokens,
                onCheckedChange = { value -> settingsManager.update { copy(checkSentTokens = value) } },
            )
            ToggleRow(
                title = "Use WebSockets",
                subtitle = "Required for Nostr discovery and live invoice updates.",
                checked = settings.useWebsockets,
                onCheckedChange = { value -> settingsManager.update { copy(useWebsockets = value) } },
            )
            ToggleRow(
                title = "Listen for payment requests",
                subtitle = "Receives ecash sent to your Nostr key while the app is open.",
                checked = settings.enablePaymentRequests,
                onCheckedChange = { value -> settingsManager.update { copy(enablePaymentRequests = value) } },
            )
            ToggleRow(
                title = "Receive payments automatically",
                subtitle = "Payments from mints you already trust are claimed without asking. " +
                    "Off, you confirm each payment before it's received.",
                checked = settings.receivePaymentRequestsAutomatically,
                onCheckedChange = settingsManager::setReceivePaymentRequestsAutomatically,
                enabled = settings.enablePaymentRequests,
            )
            ToggleRow(
                title = "Send crash reports",
                subtitle = "Opt-in. Screenshots and view hierarchy are not attached. " +
                    "Reports can include technical error details and recent wallet actions.",
                checked = settings.sentryEnabled,
                onCheckedChange = settingsManager::setSentryEnabled,
            )
            SettingsFooterText(
                text = "Checks contact the mint over the network — more checks mean faster updates, " +
                    "fewer give the mint less to see.",
            )
        }
    }
}
