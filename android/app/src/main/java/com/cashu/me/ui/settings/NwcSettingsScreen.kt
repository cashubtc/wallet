package com.cashu.me.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.NwcManager
import com.cashu.me.Core.NwcState
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.WalletManager
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.MintPickerSheet
import com.cashu.me.ui.components.NavRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.ToggleRow
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withSlashedZero
import kotlinx.coroutines.launch
import com.cashu.me.ui.components.rememberCopyAction
import com.cashu.me.Core.PaymentRequestDecoder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.ButtonDefaults
import com.cashu.me.ui.components.SheetHeader
import com.cashu.me.ui.components.CompactSheetContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** Settings and pairing surface for CDK's NIP-47 wallet service. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NwcSettingsScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    nwcManager: NwcManager,
    onClose: () -> Unit,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val nwcState by nwcManager.state.collectAsState()
    val copyAction = rememberCopyAction()
    val amountFormatter = remember { AmountFormatter() }

    var mintPickerOpen by remember { mutableStateOf(false) }
    var budgetSheetOpen by remember { mutableStateOf(false) }
    var connectionQrOpen by remember { mutableStateOf(false) }
    var resetConfirmationOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Wallet Connect", style = MaterialTheme.typography.titleMedium) },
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
            Text(
                text = "Connect a Nostr app to this wallet. Paired apps can check your balance, " +
                    "create invoices, and pay Lightning invoices with your ecash.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = CashuTheme.spacing.comfortable,
                    vertical = CashuTheme.spacing.default,
                ),
            )

            ToggleRow(
                title = "Enable Wallet Connect",
                subtitle = nwcStatusText(nwcState),
                checked = nwcState.isEnabled,
                onCheckedChange = { enabled ->
                    walletManager.launch {
                        nwcManager.setEnabled(
                            value = enabled,
                            defaultMintUrl = walletState.activeMint?.url ?: walletState.mints.firstOrNull()?.url,
                        )
                    }
                },
                enabled = !nwcState.isBusy && (walletState.mints.isNotEmpty() || nwcState.isEnabled),
            )

            when {
                walletState.mints.isEmpty() -> SettingsFooterText("Add a mint first to use Wallet Connect.")
                nwcState.errorMessage != null -> InlineNotice(
                    text = nwcState.errorMessage!!,
                    modifier = Modifier.padding(
                        horizontal = CashuTheme.spacing.comfortable,
                        vertical = CashuTheme.spacing.snug,
                    ),
                    severity = NoticeSeverity.Error,
                )
                !nwcState.isEnabled -> SettingsFooterText(
                    "Enabling creates a private connection code you can scan or paste into a Nostr app.",
                )
            }

            val connectionUri = nwcState.connectionUri
            if (nwcState.isEnabled && connectionUri != null) {
                SectionHeader("Connection")
                NwcConnectionRow(
                    uri = connectionUri,
                    isRunning = nwcState.isRunning,
                    onShowQr = { connectionQrOpen = true },
                    onCopy = {
                        copyAction.copy(connectionUri, "Copied connection code", label = "Wallet Connect", sensitive = true)
                    },
                )
                SettingsFooterText(
                    "Scan or paste this code in a Nostr app to pair it. Keep it private — anyone with " +
                        "the code can spend within your payment limit.",
                )

                SectionHeader("Spending")
                val selectedMintName = walletState.mints
                    .firstOrNull { it.url == nwcState.selectedMintUrl }
                    ?.name
                    ?: nwcState.selectedMintUrl
                    ?: "Select a mint"
                NavRow(
                    title = "Mint",
                    subtitle = selectedMintName,
                    enabled = walletState.mints.isNotEmpty(),
                    onClick = { mintPickerOpen = walletState.mints.isNotEmpty() },
                )
                NavRow(
                    title = "Payment limit",
                    subtitle = nwcState.budgetSats?.let {
                        "${amountFormatter.formatWalletSats(it, settings.useBitcoinSymbol)} per payment"
                    } ?: "No limit",
                    onClick = { budgetSheetOpen = true },
                )
                SettingsFooterText("Payments are sent as ecash from this mint over your Nostr relays.")

                Spacer(Modifier.height(CashuTheme.spacing.default))
                NavRow(
                    title = "Reset connection",
                    leadingIcon = Icons.Outlined.RestartAlt,
                    onClick = { resetConfirmationOpen = true },
                    enabled = !nwcState.isBusy,
                    tint = MaterialTheme.colorScheme.error,
                    showChevron = false,
                )
            }

            Spacer(Modifier.height(CashuTheme.spacing.section))
        }
    }

    if (mintPickerOpen) {
        MintPickerSheet(
            mints = walletState.mints,
            activeMintUrl = nwcState.selectedMintUrl,
            // Applied on the tap; the sheet closes itself through onDismiss.
            onSelect = { mint ->
                mint?.let { selected ->
                    walletManager.launch { nwcManager.setSelectedMintUrl(selected.url) }
                }
            },
            onDismiss = { mintPickerOpen = false },
            title = "Mint",
        )
    }

    if (budgetSheetOpen) {
        NwcBudgetSheet(
            currentBudget = nwcState.budgetSats,
            onSave = { budget ->
                budgetSheetOpen = false
                walletManager.launch { nwcManager.setBudgetSats(budget) }
            },
            onDismiss = { budgetSheetOpen = false },
        )
    }

    if (connectionQrOpen) {
        QrDetailSheet(
            title = "Wallet Connect",
            content = nwcState.connectionUri.orEmpty(),
            copiedMessage = "Copied connection code",
            onDismiss = { connectionQrOpen = false },
            // The code carries a key that can spend, so it is copied like one.
            sensitive = true,
        )
    }

    if (resetConfirmationOpen) {
        ActionConfirmationSheet(
            title = "Reset connection?",
            message = "This creates a new connection code. Apps paired with the current code will stop working until you share the new code with them.",
            actionLabel = "Reset",
            destructive = true,
            onConfirm = {
                resetConfirmationOpen = false
                walletManager.launch { nwcManager.regenerateConnection() }
            },
            onDismiss = { resetConfirmationOpen = false },
        )
    }
}

@Composable
private fun NwcConnectionRow(
    uri: String,
    isRunning: Boolean,
    onShowQr: () -> Unit,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onShowQr)
            .semantics {
                contentDescription = if (isRunning) {
                    "Wallet Connect code. Connected."
                } else {
                    "Wallet Connect code. Connecting."
                }
            }
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = CashuTheme.spacing.default,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Box(
            modifier = Modifier
                .size(CashuTheme.spacing.snug)
                .clip(CircleShape)
                .background(if (isRunning) CashuTheme.colors.received else CashuTheme.colors.pending),
        )
        // The fixed 8…6 cut every opaque string uses, never as much as fits.
        Text(
            text = PaymentRequestDecoder.middleTruncated(uri),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = CashuTheme.fonts.mono).withSlashedZero(),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
        IconButton(onClick = onCopy) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy connection code")
        }
        Icon(
            imageVector = Icons.Outlined.QrCode2,
            contentDescription = "Show QR code",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(CashuTheme.spacing.loose),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NwcBudgetSheet(
    currentBudget: Long?,
    onSave: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    // Built like the reusable invoice's Description sheet (iOS parity): the
    // compact sheet, the canonical header with Close, and the keyboard up
    // on open, since typing a number is the only thing to do here.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by rememberSaveable(currentBudget) { mutableStateOf(currentBudget?.toString().orEmpty()) }
    val focusRequester = remember { FocusRequester() }
    fun save() = onSave(text.toLongOrNull()?.takeIf { it > 0 })
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // No half-open stop, like the app's other sheets: a drag-handle tap
        // could park the sheet where system Back did nothing.
        sheetState = sheetState,
        scrimColor = CashuTheme.colors.sheetScrim,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.loose)
                    .padding(bottom = CashuTheme.spacing.comfortable),
            ) {
                SheetHeader(
                    title = "Payment limit",
                    navigationIcon = Icons.Outlined.Close,
                    navigationContentDescription = "Close",
                    onNavigationClick = onDismiss,
                )
                Text(
                    text = "Caps how much a single payment can spend.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = CashuTheme.spacing.comfortable),
                )
                CashuTextField(
                    value = text,
                    onValueChange = { value ->
                        text = value.filter(Char::isDigit).take(12)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    label = "Sats per payment",
                    placeholder = "No limit",
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    singleLine = true,
                )
                Text(
                    text = "Leave blank for no limit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.section),
                )
                PrimaryButton(
                    text = "Save",
                    onClick = ::save,
                    colors = ButtonDefaults.buttonColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
    }
}

private fun nwcStatusText(state: NwcState): String = when {
    state.isBusy -> "Working…"
    state.isRunning -> "Connected"
    state.isEnabled -> "Starting…"
    else -> "Off"
}
