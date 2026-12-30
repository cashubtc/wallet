package com.cashu.me.ui.bitcoin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import com.cashu.me.rails.onchain.OnchainStopGap
import kotlinx.coroutines.delay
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
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.ui.draw.alpha
import com.cashu.me.model.SavingsMoveDirection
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
import com.cashu.me.format.AmountFormatter
import com.cashu.me.settings.SettingsState
import com.cashu.me.ui.components.WalletHaptic
import com.cashu.me.ui.components.rememberWalletHaptics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cashu.me.rails.onchain.OnchainChainServer
import com.cashu.me.rails.onchain.OnchainNetwork
import com.cashu.me.rails.onchain.OnchainPaymentRail
import com.cashu.me.rails.PaymentPrivacy
import com.cashu.me.rails.onchain.OnchainPublicDescriptors
import com.cashu.me.rails.onchain.OnchainRailState
import com.cashu.me.rails.onchain.OnchainWalletException
import com.cashu.me.rails.onchain.ServerValidation
import com.cashu.me.settings.SettingsManager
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

/** Settings → Payments' row into this screen (§5): a plain row like its neighbours. */
const val SavingsSettingsTitle = "Savings"

/** Short words on the Savings screens, the same as iOS (`BitcoinSettingsCopy`). */
internal object SavingsCopy {
    const val Balance = "Balance"
    const val Incoming = "Incoming"
    const val LastUpdated = "Last updated"
    const val Updating = "Updating…"
    const val CouldNotUpdate = "Couldn't update"
    const val PublicDescriptor = "Public descriptor"
    const val Rescan = "Rescan"
    const val DeepRescan = "Deep rescan"
    const val RescanTitle = "Rescan wallet?"
    const val RescanMessage = "Checks the blockchain again for this wallet's payments."
    const val NoCoins = "No coins yet"
    const val UseDefault = "Use default"

    fun connected(height: Int): String = "Connected · block ${"%,d".format(height)}"
}

/**
 * "Last updated"'s value: "Updating…", "Just now", "2 min ago", "3 hr ago",
 * "2 days ago", or "Not yet" before the first sync. The same words as iOS.
 */
internal fun savingsLastUpdated(updating: Boolean, lastSyncEpochMillis: Long?, nowEpochMillis: Long): String {
    if (updating) return SavingsCopy.Updating
    lastSyncEpochMillis ?: return "Not yet"
    val minutes = ((nowEpochMillis - lastSyncEpochMillis).coerceAtLeast(0) / 60_000).toInt()
    if (minutes < 1) return "Just now"
    if (minutes < 60) return "$minutes min ago"
    val hours = minutes / 60
    if (hours < 24) return "$hours hr ago"
    val days = hours / 24
    return if (days == 1) "1 day ago" else "$days days ago"
}

/** A source as Settings names it: Spending (ecash at your mints) or Savings (your own Bitcoin). */
internal fun sourceName(privacy: PaymentPrivacy): String = when (privacy) {
    PaymentPrivacy.Private -> "Spending"
    PaymentPrivacy.Standard -> "Savings"
}

/**
 * Settings → Savings (§5): a "Savings" switch (on by default; hidden while
 * Savings holds Bitcoin, which keeps it on), Balance, Incoming and Last
 * updated, then Defaults ("Pay from", "Receive to"), Wallet (Server, Coins)
 * and Backup (Public descriptor, Rescan). No footers: every row says what it
 * is. Debug builds add a compact Developer section with a Network picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BitcoinSettingsScreen(
    settingsManager: SettingsManager,
    rail: OnchainPaymentRail,
    isDebugBuild: Boolean,
    onOpenCoins: () -> Unit,
    onClose: () -> Unit,
    /** Opens "Move to Spending" / "Move to Savings" (§10); null hides the Move group. */
    onMove: ((SavingsMoveDirection) -> Unit)? = null,
) {
    val settings by settingsManager.state.collectAsState()
    val state by rail.state.collectAsState()
    val moves = LocalPaymentRails.current?.moves
    // The mints and their balances decide which Move rows show and which can be tapped.
    val walletMints = LocalPaymentRails.current?.unifiedWalletState?.collectAsState()?.value?.mints
    val moveRows = if (moves != null && onMove != null && state.isAvailable) {
        remember(state, walletMints, settings.onchainMintNetworks) {
            moves.offeredDirections().map { it to moves.hasSourceFunds(it) }
        }
    } else {
        emptyList()
    }
    val scope = rememberCoroutineScope()
    val toast = LocalConfirmationToastController.current
    var serverOpen by remember { mutableStateOf(false) }
    var descriptorOpen by remember { mutableStateOf(false) }
    var networkOpen by remember { mutableStateOf(false) }
    var confirmRescan by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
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
    // The switch shows only when it can be changed: Savings holding Bitcoin stays on.
    val showsSwitch = !(state.isAvailable && hasFunds)
    // "Just now" ages into "1 min ago" while the screen is open.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    val retry: () -> Unit = {
        if (!refreshing) {
            refreshing = true
            scope.launch {
                try {
                    rail.refresh()
                } finally {
                    refreshing = false
                    now = System.currentTimeMillis()
                }
            }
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
        // Pull to update Savings now, as on iOS.
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = retry,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = CashuTheme.spacing.section),
            ) {
                // The screen is titled Savings: its first group needs no header.
                if (showsSwitch) {
                    item("enable-savings") {
                        ToggleRow(
                            title = SavingsSettingsTitle,
                            leadingIcon = Icons.Outlined.CurrencyBitcoin,
                            checked = state.isAvailable,
                            onCheckedChange = { enabled ->
                                if (!enabled && hasFunds) return@ToggleRow
                                settingsManager.setOnchainSavingsEnabled(enabled)
                            },
                            modifier = Modifier.testTag(EnableSavingsRowTag),
                        )
                    }
                }
                if (state.isAvailable) {
                    item("savings-balance") {
                        SavingsValueRow(
                            title = SavingsCopy.Balance,
                            icon = Icons.Outlined.AccountBalanceWallet,
                            value = formatter.formatWalletSats(savingsBalance.spendableSat, settings.useBitcoinSymbol),
                            monoDigits = true,
                            modifier = Modifier.testTag(SavingsBalanceRowTag),
                        )
                    }
                    if (savingsBalance.pendingIncomingSat > 0) {
                        item("savings-incoming") {
                            SavingsValueRow(
                                title = SavingsCopy.Incoming,
                                icon = Icons.Outlined.Schedule,
                                value = formatter.formatWalletSats(
                                    savingsBalance.pendingIncomingSat,
                                    settings.useBitcoinSymbol,
                                ),
                                monoDigits = true,
                            )
                        }
                    }
                    item("last-updated") {
                        val failed = state.syncError != null && !state.isBusy && !refreshing
                        SavingsValueRow(
                            title = SavingsCopy.LastUpdated,
                            icon = Icons.Outlined.Sync,
                            value = if (failed) {
                                SavingsCopy.CouldNotUpdate
                            } else {
                                savingsLastUpdated(
                                    updating = state.isBusy || refreshing ||
                                        state.phase == OnchainRailState.Phase.Idle,
                                    lastSyncEpochMillis = state.lastSyncEpochMillis,
                                    nowEpochMillis = now,
                                )
                            },
                            trailingIcon = if (failed) Icons.Outlined.Refresh else null,
                            onClick = if (failed) retry else null,
                            onClickLabel = "Try again",
                            modifier = Modifier
                                .testTag(LastUpdatedRowTag)
                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    savingsMoveItems(moveRows) { direction -> onMove?.invoke(direction) }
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
                    item("wallet-header") { SectionHeader("Wallet") }
                    item("server") {
                        NavRow(
                            title = "Server",
                            leadingIcon = Icons.Outlined.Dns,
                            trailingValue = state.server?.takeIf { it.url.isNotBlank() }?.host ?: "None",
                            onClick = { serverOpen = true },
                            modifier = Modifier.testTag(ServerRowTag),
                        )
                    }
                    item("coins") {
                        NavRow(
                            title = "Coins",
                            leadingIcon = Icons.Outlined.Toll,
                            onClick = onOpenCoins,
                            modifier = Modifier.testTag(CoinsRowTag),
                        )
                    }
                    item("backup-header") { SectionHeader("Backup") }
                    item("export") {
                        NavRow(
                            title = SavingsCopy.PublicDescriptor,
                            leadingIcon = Icons.Outlined.Visibility,
                            onClick = { descriptorOpen = true },
                            modifier = Modifier.testTag(DescriptorRowTag),
                        )
                    }
                    item("rescan") {
                        NavRow(
                            title = SavingsCopy.Rescan,
                            leadingIcon = Icons.Outlined.Refresh,
                            loading = state.phase == OnchainRailState.Phase.Scanning,
                            enabled = !state.isBusy,
                            showChevron = false,
                            onClick = { confirmRescan = true },
                            modifier = Modifier.testTag(RescanRowTag),
                        )
                    }
                }
                if (isDebugBuild) {
                    item("developer-header") { SectionHeader("Developer") }
                    item("network") {
                        NavRow(
                            title = "Network",
                            leadingIcon = Icons.Outlined.AccountTree,
                            trailingValue = overridden?.displayName ?: "Automatic (${defaultNetwork.displayName})",
                            onClick = { networkOpen = true },
                        )
                    }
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
        val startRescan: (Int) -> Unit = { stopGap ->
            confirmRescan = false
            scope.launch {
                val message = try {
                    rail.rescan(stopGap)
                    "Rescan complete"
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    (error as? OnchainWalletException)?.message ?: "Rescan didn't finish. Try again."
                }
                toast?.show(message)
            }
        }
        ActionConfirmationSheet(
            title = SavingsCopy.RescanTitle,
            message = SavingsCopy.RescanMessage,
            actionLabel = SavingsCopy.Rescan,
            onConfirm = { startRescan(OnchainStopGap.Standard) },
            secondaryActionLabel = SavingsCopy.DeepRescan,
            onSecondaryAction = { startRescan(OnchainStopGap.Deep) },
            onDismiss = { confirmRescan = false },
        )
    }
}

/**
 * "Move": money between Savings and Spending (onchain-wallet.md §10), right
 * after the balance. A direction is listed when a mint can take part; a source
 * holding nothing leaves its row disabled. No footer: each row says what it does.
 */
private fun LazyListScope.savingsMoveItems(
    rows: List<Pair<SavingsMoveDirection, Boolean>>,
    onMove: (SavingsMoveDirection) -> Unit,
) {
    if (rows.isEmpty()) return
    item("move-header") { SectionHeader("Move") }
    rows.forEach { (direction, enabled) ->
        item("move-${direction.raw}") {
            NavRow(
                title = direction.actionTitle,
                leadingIcon = when (direction) {
                    SavingsMoveDirection.ToSpending -> Icons.Outlined.VerticalAlignTop
                    SavingsMoveDirection.ToSavings -> Icons.Outlined.VerticalAlignBottom
                },
                enabled = enabled,
                onClick = { onMove(direction) },
                modifier = Modifier
                    .testTag(savingsMoveRowTag(direction))
                    // Material's disabled look: the source holds nothing to move.
                    .alpha(if (enabled) 1f else DisabledRowAlpha),
            )
        }
    }
}

/** The Move rows' test tags, as on iOS. */
internal fun savingsMoveRowTag(direction: SavingsMoveDirection): String = when (direction) {
    SavingsMoveDirection.ToSpending -> "settings-savings-move-to-spending"
    SavingsMoveDirection.ToSavings -> "settings-savings-move-to-savings"
}

private const val DisabledRowAlpha = 0.38f

/** A Savings row with a value on the right; tappable only with [onClick]. */
@Composable
private fun SavingsValueRow(
    title: String,
    icon: ImageVector,
    value: String,
    modifier: Modifier = Modifier,
    monoDigits: Boolean = false,
    trailingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    ListItem(
        modifier = if (onClick != null) {
            Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick).then(modifier)
        } else {
            modifier
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = { Text(title) },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
            ) {
                Text(
                    text = value,
                    style = if (monoDigits) {
                        MaterialTheme.typography.bodyLarge.withMonoDigits()
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                trailingIcon?.let {
                    Icon(
                        imageVector = it,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
    )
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
                FlowSheetTitle(title = "Server")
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
                                true to SavingsCopy.connected(height)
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
                        text = SavingsCopy.UseDefault,
                        onClick = { dismiss { onSave(null) } },
                        context = TextButtonContext.Screen,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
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
                FlowSheetTitle(title = SavingsCopy.PublicDescriptor)
                error?.let { InlineNotice(text = it, severity = NoticeSeverity.Error) }
                descriptors?.let { pair ->
                    val text = exportedDescriptorText(pair)
                    DescriptorBlock(label = "Receive", descriptor = pair.external)
                    DescriptorBlock(label = "Change", descriptor = pair.change)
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
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
}

/** One keychain's descriptor under its label, selectable. */
@Composable
private fun DescriptorBlock(label: String, descriptor: String) {
    Column(verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight)) {
        SectionHeader(label, contentPadding = PaddingValues(0.dp))
        SelectionContainer {
            Text(
                text = descriptor,
                style = CashuTheme.type.monoBody,
                color = MaterialTheme.colorScheme.onSurface,
            )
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
                Spacer(Modifier.height(CashuTheme.spacing.snug))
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
                Spacer(Modifier.height(CashuTheme.spacing.snug))
            }
        }
    }
}

internal const val SavingsBalanceRowTag = "cashu.settings.savings.balance"
internal const val EnableSavingsRowTag = "cashu.settings.savings.enable"
internal const val LastUpdatedRowTag = "cashu.settings.savings.last-updated"
internal const val ServerRowTag = "cashu.settings.savings.server"
internal const val CoinsRowTag = "cashu.settings.savings.coins"
internal const val DescriptorRowTag = "cashu.settings.savings.descriptor"
internal const val RescanRowTag = "cashu.settings.savings.rescan"
