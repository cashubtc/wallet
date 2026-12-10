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
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.DateDisplay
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Footer under Server (§1): what the server sees, in the user's terms. */
const val BitcoinServerPrivacyFooter =
    "Your Bitcoin addresses and balance are visible to this server. Use your own for full privacy."

/** Footer under the descriptor export (§5). */
const val DescriptorExportFooter = "Lets apps watch this wallet. It can't spend."

/**
 * Settings → Bitcoin (§5), shown while the on-chain rail is available (and in
 * debug builds, so the rail can be forced on for testing): Private by
 * default, Server, Coins, the watch-only export and Advanced.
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
    val snackbar = remember { SnackbarHostState() }
    var serverOpen by remember { mutableStateOf(false) }
    var descriptorOpen by remember { mutableStateOf(false) }
    var networkOpen by remember { mutableStateOf(false) }
    var debugNetworkOpen by remember { mutableStateOf(false) }
    var confirmRescan by remember { mutableStateOf(false) }
    val network = state.network
    val overridden = OnchainNetwork.fromRaw(settings.onchainNetworkOverride)
    val debugForced = OnchainNetwork.fromRaw(settings.onchainDebugForcedNetwork).takeIf { isDebugBuild }

    Scaffold(
        modifier = Modifier.testTag(UiTestTags.BitcoinSettingsScreen),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Bitcoin", style = MaterialTheme.typography.titleMedium) },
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
            item("status") {
                SettingsFooterText(
                    text = bitcoinStatusLine(state),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // What Send and Receive start with (§1). Each also saves itself
            // when a payment is submitted or a request is used with the
            // switch flipped.
            item("private-default-header") { SectionHeader("Private by default") }
            item("private-default-send") {
                ToggleRow(
                    title = "Sending",
                    subtitle = "Pay through your mint as ecash. Off, payments to Bitcoin addresses " +
                        "start on-chain from this wallet.",
                    leadingIcon = Icons.Outlined.Shield,
                    checked = settings.sendPrivacyPreference.isPrivate,
                    onCheckedChange = { settingsManager.setSendPrivacyPreference(PaymentPrivacy.of(it)) },
                )
            }
            item("private-default-receive") {
                ToggleRow(
                    title = "Receiving",
                    subtitle = "Show your mint's Bitcoin address. Off, show this wallet's own address.",
                    leadingIcon = Icons.Outlined.Shield,
                    checked = settings.receivePrivacyPreference.isPrivate,
                    onCheckedChange = { settingsManager.setReceivePrivacyPreference(PaymentPrivacy.of(it)) },
                )
            }
            if (state.isAvailable) {
                item("server-header") { SectionHeader("Server") }
                item("server") {
                    NavRow(
                        title = "Server",
                        leadingIcon = Icons.Outlined.Dns,
                        subtitle = state.server?.takeIf { it.url.isNotBlank() }?.let { "${it.kind.title} · ${it.host}" }
                            ?: "None set",
                        onClick = { serverOpen = true },
                    )
                }
                item("server-footer") { SettingsFooterText(BitcoinServerPrivacyFooter) }
                item("coins-header") { SectionHeader("Coins") }
                item("coins") {
                    NavRow(
                        title = "Coins",
                        leadingIcon = Icons.Outlined.Savings,
                        subtitle = "Freeze coins so payments never spend them",
                        onClick = onOpenCoins,
                    )
                }
                item("export") {
                    NavRow(
                        title = "Export public descriptor",
                        leadingIcon = Icons.Outlined.Visibility,
                        onClick = { descriptorOpen = true },
                    )
                }
                item("export-footer") { SettingsFooterText(DescriptorExportFooter) }
            }
            item("advanced-header") { SectionHeader("Advanced") }
            item("network") {
                NavRow(
                    title = "Network",
                    leadingIcon = Icons.Outlined.AccountTree,
                    trailingValue = when {
                        debugForced != null -> debugForced.displayName
                        overridden != null -> overridden.displayName
                        network != null -> "${network.displayName} (from your mint)"
                        else -> "From your mint"
                    },
                    onClick = { networkOpen = true },
                )
            }
            if (state.isAvailable) {
                item("rescan") {
                    NavRow(
                        title = "Rescan wallet",
                        leadingIcon = Icons.Outlined.Refresh,
                        subtitle = "Reads this wallet's history from the chain again",
                        loading = state.phase == OnchainRailState.Phase.Scanning,
                        enabled = !state.isBusy,
                        showChevron = false,
                        onClick = { confirmRescan = true },
                    )
                }
            }
            if (isDebugBuild) {
                item("debug-header") { SectionHeader("Debug") }
                item("debug-force") {
                    ToggleRow(
                        title = "Use on-chain without an on-chain mint",
                        subtitle = "Debug builds only. For testing on a test network.",
                        leadingIcon = Icons.Outlined.BugReport,
                        checked = debugForced != null,
                        onCheckedChange = { on ->
                            settingsManager.setOnchainDebugForcedNetwork(
                                if (on) OnchainNetwork.Signet.raw else null,
                            )
                        },
                    )
                }
                if (debugForced != null) {
                    item("debug-network") {
                        NavRow(
                            title = "Debug network",
                            trailingValue = debugForced.displayName,
                            onClick = { debugNetworkOpen = true },
                        )
                    }
                }
            }
        }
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
    if (networkOpen) {
        NetworkSheet(
            title = "Network",
            footer = "Automatic follows your on-chain mint. Each network keeps its own wallet.",
            options = listOf<OnchainNetwork?>(null) + OnchainNetwork.entries,
            selected = overridden,
            label = { it?.displayName ?: "Automatic (from your mint)" },
            onSelect = { choice ->
                networkOpen = false
                settingsManager.setOnchainNetworkOverride(choice?.raw)
            },
            onDismiss = { networkOpen = false },
        )
    }
    if (debugNetworkOpen) {
        NetworkSheet(
            title = "Debug network",
            footer = "Signet is Mutinynet, served by mutinynet.com.",
            options = OnchainNetwork.entries,
            selected = debugForced,
            label = { it?.displayName.orEmpty() },
            onSelect = { choice ->
                debugNetworkOpen = false
                settingsManager.setOnchainDebugForcedNetwork(choice?.raw)
            },
            onDismiss = { debugNetworkOpen = false },
        )
    }
    if (confirmRescan) {
        ActionConfirmationSheet(
            title = "Rescan wallet?",
            message = "This reads the wallet's history from the chain again. Your coins are safe; " +
                "it can take a minute.",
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
                    snackbar.showSnackbar(message)
                }
            },
            onDismiss = { confirmRescan = false },
        )
    }
}

/** One line on the rail's state for the top of Settings → Bitcoin. */
internal fun bitcoinStatusLine(state: OnchainRailState): String {
    val network = state.network ?: return when (state.decision.reason) {
        OnchainRailActivation.Reason.WalletNotReady -> "Preparing the wallet…"
        OnchainRailActivation.Reason.DetectingNetwork -> "Asking your mint which Bitcoin network it uses…"
        else -> "On-chain payments turn on when you add a mint that supports them."
    }
    return when {
        state.phase == OnchainRailState.Phase.Opening -> "Opening the ${network.displayName} wallet…"
        state.phase == OnchainRailState.Phase.Scanning -> "Scanning ${network.displayName} for this wallet's history…"
        state.phase == OnchainRailState.Phase.Syncing -> "Updating from ${state.server?.host ?: "the server"}…"
        state.syncError != null -> state.syncError
        state.lastSyncEpochMillis != null ->
            "${network.displayName}. Updated ${DateDisplay().dateAndTime(state.lastSyncEpochMillis)}."
        else -> "${network.displayName}."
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
                        text = "Use default server",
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
