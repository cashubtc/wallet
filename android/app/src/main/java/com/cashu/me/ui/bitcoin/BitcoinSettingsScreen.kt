package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Toll
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.SettingsState
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.rememberWalletHaptics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.Rails.Onchain.OnchainChainServer
import com.cashu.me.Core.Rails.Onchain.OnchainNetwork
import com.cashu.me.Core.Rails.Onchain.OnchainPaymentRail
import com.cashu.me.Core.Rails.PaymentPrivacy
import com.cashu.me.Core.Rails.Onchain.OnchainPublicDescriptors
import com.cashu.me.Core.Rails.Onchain.OnchainRailActivation
import com.cashu.me.Core.Rails.Onchain.OnchainRailState
import com.cashu.me.Core.Rails.Onchain.OnchainWalletException
import com.cashu.me.Core.Rails.Onchain.ServerValidation
import com.cashu.me.Core.SettingsManager
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.CashuModalBottomSheet
import com.cashu.me.ui.components.CashuTextField
import com.cashu.me.ui.components.CompactSheetContent
import com.cashu.me.ui.components.FlowSheetTitle
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.LocalConfirmationToastController
import com.cashu.me.ui.components.NavRow
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SecondaryButton
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.SelectionRow
import com.cashu.me.ui.components.SettingsFooterText
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToggleRow
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.rememberSheetDismissAction
import com.cashu.me.ui.components.shareText
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Footer under Server (§1): what the server sees, in the user's terms. */
const val BitcoinServerPrivacyFooter =
    "Your Bitcoin addresses and balance are visible to this server. Use your own for full privacy."

/** Footer under the descriptor export (§5). */
const val DescriptorExportFooter = "Lets apps watch this wallet. It can't spend."

/** Footer under Backup (export + rescan). */
const val BackupSectionFooter =
    "Export lets apps watch this wallet without spending. Rescan reads the blockchain again if a payment is missing."

/** The Defaults footer (§5): what each source means, and that it is per payment. */
const val SourceDefaultsFooter =
    "Spending pays through your mint. Savings uses your own Bitcoin; its payments are public on the " +
        "Bitcoin network. You can change it on each payment."

/** Settings → Payments' row into this screen (§5). */
const val SavingsSettingsTitle = "Savings"
const val SavingsSettingsSubtitle = "Your own Bitcoin: server, coins, backup"

/** A source as Settings names it: Spending (ecash at your mints) or Savings (your own Bitcoin). */
internal fun sourceName(privacy: PaymentPrivacy): String = when (privacy) {
    PaymentPrivacy.Private -> "Spending"
    PaymentPrivacy.Standard -> "Savings"
}

/**
 * Settings → Savings (§5), always reachable under Settings → Payments: the
 * "Enable savings" toggle (mainnet by default; auto-enables if an on-chain
 * mint is added and stays on while holding Bitcoin), Savings balance, Defaults
 * ("Pay from" and "Receive to"), Server, Coins, and Backup (descriptor export
 * and rescan). Debug builds also show a Developer Network picker for testing
 * on Signet (mutinynet).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitcoinSettingsScreen(
    settingsManager: SettingsManager,
    rail: OnchainPaymentRail,
    isDebugBuild: Boolean,
    onOpenCoins: () -> Unit,
    onClose: () -> Unit,
) {
    val settings by settingsManager.state.collectAsState()
    val state by rail.state.collectAsState()
    val scope = rememberCoroutineScope()
    val toast = LocalConfirmationToastController.current
    var serverOpen by remember { mutableStateOf(false) }
    var descriptorOpen by remember { mutableStateOf(false) }
    var networkOpen by remember { mutableStateOf(false) }
    var confirmRescan by remember { mutableStateOf(false) }
    var defaultSheet by remember { mutableStateOf<RouteDefault?>(null) }
    val savingsBalance by rail.balance.collectAsState()
    val formatter = remember { AmountFormatter() }
    val network = state.network
    val defaultNetwork = remember(isDebugBuild) {
        if (isDebugBuild) {
            OnchainNetwork.fromRaw(com.cashu.me.BuildConfig.ONCHAIN_DEFAULT_NETWORK) ?: OnchainNetwork.Bitcoin
        } else {
            OnchainNetwork.Bitcoin
        }
    }
    val overridden = if (isDebugBuild) OnchainNetwork.fromRaw(settings.onchainNetworkOverride) else null
    val hasFunds = savingsBalance.spendableSat + savingsBalance.pendingIncomingSat > 0 ||
        settings.onchainFundedNetworks.isNotEmpty()
    val otherFundedNetworksNote = remember(network, settings.onchainFundedNetworks, isDebugBuild) {
        if (!isDebugBuild) return@remember null
        val active = network ?: return@remember null
        val others = OnchainNetwork.entries.filter { it != active && it.raw in settings.onchainFundedNetworks }
        if (others.isEmpty()) {
            null
        } else {
            val names = others.joinToString(", ") { it.displayName }
            "You also have Savings funds on $names. Switch Network below to access them."
        }
    }

    Scaffold(
        modifier = Modifier.testTag(UiTestTags.BitcoinSettingsScreen),
        topBar = {
            TopAppBar(
                title = { Text(SavingsSettingsTitle, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = CashuTheme.spacing.section),
        ) {
            item("enable-savings") {
                ToggleRow(
                    title = "Enable savings",
                    subtitle = when {
                        state.isAvailable && hasFunds -> "Savings stays on while it holds Bitcoin."
                        state.isAvailable -> "Your own on-chain Bitcoin wallet, derived from your seed phrase."
                        else -> "Hold and spend your own on-chain Bitcoin alongside your Cashu mints."
                    },
                    leadingIcon = Icons.Outlined.CurrencyBitcoin,
                    checked = state.isAvailable,
                    enabled = !(state.isAvailable && hasFunds),
                    onCheckedChange = { enabled ->
                        if (!enabled && hasFunds) return@ToggleRow
                        settingsManager.setOnchainSavingsEnabled(enabled)
                    },
                    modifier = Modifier.testTag(EnableSavingsRowTag),
                )
            }
            if (state.isAvailable) {
                item("savings-balance") {
                    ListItem(
                        modifier = Modifier.testTag(SavingsBalanceRowTag),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Outlined.CurrencyBitcoin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        headlineContent = { Text("Savings balance") },
                        trailingContent = {
                            Text(
                                text = formatter.formatWalletSats(savingsBalance.spendableSat, settings.useBitcoinSymbol),
                                style = MaterialTheme.typography.bodyLarge.withMonoDigits(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                if (savingsBalance.pendingIncomingSat > 0) {
                    item("savings-incoming") {
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            leadingContent = {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            headlineContent = { Text("Incoming") },
                            trailingContent = {
                                Text(
                                    text = formatter.formatWalletSats(
                                        savingsBalance.pendingIncomingSat,
                                        settings.useBitcoinSymbol,
                                    ),
                                    style = MaterialTheme.typography.bodyLarge.withMonoDigits(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
                item("status") {
                    ListItem(
                        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Outlined.Sync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        headlineContent = { Text("Status") },
                        trailingContent = {
                            Text(
                                text = bitcoinSyncStatus(state, System.currentTimeMillis()),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                // What Send and Receive start with (§1). Each also saves itself
                // when a payment is submitted or a request is used from another
                // source.
                item("defaults-header") { SectionHeader("Defaults") }
                RouteDefault.entries.forEach { default ->
                    item("default-${default.name}") {
                        NavRow(
                            title = default.title,
                            leadingIcon = default.icon,
                            trailingValue = sourceName(default.current(settings)),
                            onClick = { defaultSheet = default },
                            modifier = Modifier.testTag(default.testTag),
                        )
                    }
                }
                item("defaults-footer") { SettingsFooterText(SourceDefaultsFooter) }
                item("wallet-header") { SectionHeader("Wallet") }
                item("server") {
                    NavRow(
                        title = "Server",
                        leadingIcon = Icons.Outlined.Dns,
                        trailingValue = state.server?.takeIf { it.url.isNotBlank() }?.host ?: "None",
                        onClick = { serverOpen = true },
                    )
                }
                item("coins") {
                    NavRow(
                        title = "Coins",
                        leadingIcon = Icons.Outlined.Toll,
                        onClick = onOpenCoins,
                    )
                }
                item("wallet-footer") { SettingsFooterText(BitcoinServerPrivacyFooter) }
                item("backup-header") { SectionHeader("Backup") }
                item("export") {
                    NavRow(
                        title = "Export public descriptor",
                        leadingIcon = Icons.Outlined.Visibility,
                        onClick = { descriptorOpen = true },
                    )
                }
                item("rescan") {
                    NavRow(
                        title = "Rescan wallet",
                        leadingIcon = Icons.Outlined.Refresh,
                        loading = state.phase == OnchainRailState.Phase.Scanning,
                        enabled = !state.isBusy,
                        showChevron = false,
                        onClick = { confirmRescan = true },
                    )
                }
                item("backup-footer") { SettingsFooterText(BackupSectionFooter) }
            }
            if (isDebugBuild) {
                otherFundedNetworksNote?.let { note ->
                    item("other-funded-networks") {
                        InlineNotice(
                            text = note,
                            severity = NoticeSeverity.Caution,
                            modifier = Modifier.padding(
                                horizontal = CashuTheme.spacing.comfortable,
                                vertical = CashuTheme.spacing.snug,
                            ),
                        )
                    }
                }
                item("developer-header") { SectionHeader("Developer") }
                item("network") {
                    NavRow(
                        title = "Network",
                        leadingIcon = Icons.Outlined.AccountTree,
                        trailingValue = when {
                            overridden != null -> overridden.displayName
                            else -> "Automatic (${defaultNetwork.displayName})"
                        },
                        onClick = { networkOpen = true },
                    )
                }
                item("developer-footer") {
                    SettingsFooterText(
                        "Debug builds only. Automatic uses ${defaultNetwork.displayName} (or your on-chain mint's network).",
                    )
                }
            }
        }
    }

    defaultSheet?.let { default ->
        SourceDefaultSheet(
            title = default.title,
            selected = default.current(settings),
            onSelect = { choice ->
                defaultSheet = null
                default.set(settingsManager, choice)
            },
            onDismiss = { defaultSheet = null },
        )
    }

    if (serverOpen && network != null) {
        ServerSheet(
            network = network,
            current = state.server?.takeIf { it.url.isNotBlank() },
            isCustom = settings.onchainServers.containsKey(network.raw),
            allowCleartext = isDebugBuild || network == OnchainNetwork.Regtest,
            rail = rail,
            onSave = { server ->
                serverOpen = false
                settingsManager.setOnchainServer(network.raw, server?.encoded())
            },
            onDismiss = { serverOpen = false },
        )
    }
    if (descriptorOpen) {
        DescriptorSheet(rail = rail, onDismiss = { descriptorOpen = false })
    }
    if (networkOpen && isDebugBuild) {
        NetworkSheet(
            title = "Network",
            footer = "Debug builds only. Automatic uses ${defaultNetwork.displayName} (or your on-chain mint's network). Each network keeps its own wallet.",
            options = listOf<OnchainNetwork?>(null) + OnchainNetwork.entries,
            selected = overridden,
            label = { it?.displayName ?: "Automatic (${defaultNetwork.displayName})" },
            onSelect = { choice ->
                networkOpen = false
                settingsManager.setOnchainNetworkOverride(choice?.raw)
            },
            onDismiss = { networkOpen = false },
        )
    }
    if (confirmRescan) {
        ActionConfirmationSheet(
            title = "Rescan wallet?",
            message = "The wallet forgets what it knows about the chain and scans it again. " +
                "Your Bitcoin stays where it is. This can take a few minutes.",
            actionLabel = "Rescan",
            onConfirm = {
                confirmRescan = false
                scope.launch {
                    val message = try {
                        rail.rescan()
                        "Rescan complete."
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        (error as? OnchainWalletException)?.message ?: "Rescan didn't finish. Try again."
                    }
                    toast?.show(message)
                }
            },
            onDismiss = { confirmRescan = false },
        )
    }
}

/**
 * Settings → Savings' Status row, the same words as iOS: scanning, syncing,
 * the last error, or when it last synced.
 */
internal fun bitcoinSyncStatus(state: OnchainRailState, nowEpochMillis: Long): String {
    state.network ?: return when (state.decision.reason) {
        OnchainRailActivation.Reason.WalletNotReady -> "Opening…"
        else -> "Not synced yet"
    }
    return when {
        state.phase == OnchainRailState.Phase.Scanning -> "Scanning the chain…"
        state.phase == OnchainRailState.Phase.Syncing -> "Syncing…"
        state.syncError != null -> state.syncError
        state.lastSyncEpochMillis != null ->
            "Synced " + android.text.format.DateUtils.getRelativeTimeSpanString(
                state.lastSyncEpochMillis,
                nowEpochMillis,
                android.text.format.DateUtils.MINUTE_IN_MILLIS,
            ).toString().replaceFirstChar { it.lowercase() }
        state.phase == OnchainRailState.Phase.Opening -> "Opening…"
        else -> "Not synced yet"
    }
}

/** Server: Esplora or Electrum URL, Test connection, and back to the default. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerSheet(
    network: OnchainNetwork,
    current: OnchainChainServer?,
    isCustom: Boolean,
    allowCleartext: Boolean,
    rail: OnchainPaymentRail,
    onSave: (OnchainChainServer?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(current?.kind ?: OnchainChainServer.Kind.Esplora) }
    var url by remember { mutableStateOf(current?.url.orEmpty()) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val validation = OnchainChainServer.validate(kind, url, allowCleartext)
    val valid = (validation as? ServerValidation.Valid)?.server
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                FlowSheetTitle(title = "${network.displayName} server")
                val kinds = OnchainChainServer.Kind.entries
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    kinds.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = kind == option,
                            onClick = {
                                kind = option
                                testResult = null
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = kinds.size),
                            label = { Text(option.title) },
                        )
                    }
                }
                CashuTextField(
                    value = url,
                    onValueChange = {
                        url = it.trim()
                        testResult = null
                    },
                    label = "Address",
                    placeholder = when (kind) {
                        OnchainChainServer.Kind.Esplora -> "https://example.com/api"
                        OnchainChainServer.Kind.Electrum -> "ssl://example.com:50002"
                    },
                    singleLine = true,
                    isError = url.isNotBlank() && validation is ServerValidation.Invalid,
                    supportingText = (validation as? ServerValidation.Invalid)?.message?.takeIf { url.isNotBlank() },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                testResult?.let { (ok, message) ->
                    InlineNotice(
                        text = message,
                        severity = if (ok) NoticeSeverity.Info else NoticeSeverity.Error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                SecondaryButton(
                    text = if (testing) "Testing…" else "Test connection",
                    enabled = valid != null && !testing,
                    onClick = {
                        val server = valid ?: return@SecondaryButton
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = try {
                                val height = rail.testConnection(server)
                                true to "Connected. The chain is at block $height."
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (error: Throwable) {
                                false to ((error as? OnchainWalletException)?.message ?: "Couldn't connect to this server.")
                            } finally {
                                testing = false
                            }
                        }
                    },
                )
                PrimaryButton(
                    text = "Save",
                    enabled = valid != null && !testing,
                    onClick = { valid?.let { server -> dismiss { onSave(server) } } },
                )
                if (isCustom && network.defaultServer != null) {
                    GhostButton(
                        text = "Use the default server",
                        onClick = { dismiss { onSave(null) } },
                        context = TextButtonContext.Screen,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SettingsFooterText(BitcoinServerPrivacyFooter, contentPadding = PaddingValues(0.dp))
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
}

/** The watch-only descriptors, to copy or share. No private key material. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DescriptorSheet(rail: OnchainPaymentRail, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast = com.cashu.me.ui.components.LocalConfirmationToastController.current
    var descriptors by remember { mutableStateOf<OnchainPublicDescriptors?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        try {
            descriptors = rail.publicDescriptors()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            error = (failure as? OnchainWalletException)?.message ?: "Couldn't read the descriptor."
        }
    }
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = CashuTheme.spacing.comfortable)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
            ) {
                FlowSheetTitle(title = "Public descriptor")
                error?.let { InlineNotice(text = it, severity = NoticeSeverity.Error) }
                descriptors?.let { pair ->
                    val text = exportedDescriptorText(pair)
                    Text(
                        text = text,
                        style = CashuTheme.type.monoBody,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    PrimaryButton(
                        text = "Copy",
                        onClick = {
                            clipboard.setText(AnnotatedString(text))
                            toast?.show("Copied descriptor")
                        },
                    )
                    SecondaryButton(
                        text = "Share",
                        onClick = { context.shareText(text, subject = "Watch-only descriptor") },
                    )
                }
                SettingsFooterText(DescriptorExportFooter, contentPadding = PaddingValues(0.dp))
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
}

/** Receive and change descriptors, one per line, as watch-only wallets import them. */
internal fun exportedDescriptorText(descriptors: OnchainPublicDescriptors): String =
    "${descriptors.external}\n${descriptors.change}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetworkSheet(
    title: String,
    footer: String,
    options: List<OnchainNetwork?>,
    selected: OnchainNetwork?,
    label: (OnchainNetwork?) -> String,
    onSelect: (OnchainNetwork?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                FlowSheetTitle(title = title)
                Column(modifier = Modifier.selectableGroup()) {
                    options.forEach { option ->
                        SelectionRow(
                            title = label(option),
                            selected = option == selected,
                            onClick = { dismiss { onSelect(option) } },
                        )
                    }
                }
                SettingsFooterText(footer)
            }
        }
    }
}

/** The two remembered sources (§1), each a row under Defaults. */
internal enum class RouteDefault(val title: String, val icon: ImageVector, val testTag: String) {
    PayFrom("Pay from", Icons.AutoMirrored.Outlined.CallMade, "cashu.settings.savings.pay-from"),
    ReceiveTo("Receive to", Icons.AutoMirrored.Outlined.CallReceived, "cashu.settings.savings.receive-to");

    fun current(settings: SettingsState): PaymentPrivacy = when (this) {
        PayFrom -> settings.sendPrivacyPreference
        ReceiveTo -> settings.receivePrivacyPreference
    }

    fun set(settingsManager: SettingsManager, privacy: PaymentPrivacy) = when (this) {
        PayFrom -> settingsManager.setSendPrivacyPreference(privacy)
        ReceiveTo -> settingsManager.setReceivePrivacyPreference(privacy)
    }
}

/**
 * Material bottom sheet for picking the default source (Spending or Savings).
 * Matches [NetworkSheet] and the app's other single-choice settings pickers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceDefaultSheet(
    title: String,
    selected: PaymentPrivacy,
    onSelect: (PaymentPrivacy) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dismiss = rememberSheetDismissAction(sheetState)
    val haptics = rememberWalletHaptics()
    CashuModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetGesturesEnabled = !dismiss.isDismissing,
        containerColor = CashuTheme.colors.compactSheetContainer,
    ) {
        CompactSheetContent {
            Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                FlowSheetTitle(title = title)
                Column(modifier = Modifier.selectableGroup()) {
                    listOf(PaymentPrivacy.Private, PaymentPrivacy.Standard).forEach { option ->
                        SelectionRow(
                            title = sourceName(option),
                            selected = option == selected,
                            onClick = {
                                haptics.perform(WalletHaptic.Selection)
                                dismiss { onSelect(option) }
                            },
                        )
                    }
                }
                SettingsFooterText(SourceDefaultsFooter)
            }
        }
    }
}

internal const val SavingsBalanceRowTag = "cashu.settings.savings.balance"
internal const val EnableSavingsRowTag = "cashu.settings.savings.enable"
