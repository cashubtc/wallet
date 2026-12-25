package com.cashu.me.ui.mints

import androidx.compose.foundation.layout.widthIn

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintRemovalConfirmationMessage
import com.cashu.me.Core.shortenMintUrl
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.NutSupport
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.DestructiveTextButton
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.InspectorRow
import com.cashu.me.ui.components.InspectorRowStyle
import com.cashu.me.ui.components.MintAvatar
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.openInBrowser
import com.cashu.me.ui.testing.UiTestTags
import com.cashu.me.ui.theme.CapsuleShape
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.inMono
import com.cashu.me.ui.theme.withSlashedZero
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.cashu.me.ui.components.rememberCopyAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MintDetailScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    mintUrl: String,
    onClose: () -> Unit,
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val scope = rememberCoroutineScope()
    val mint = walletState.mints.firstOrNull { it.url == mintUrl }
    val isActive = walletState.activeMint?.url == mintUrl
    var confirmingRemove by remember { mutableStateOf(false) }
    var settingDefault by remember(mintUrl) { mutableStateOf(false) }
    var setDefaultError by remember(mintUrl) { mutableStateOf<String?>(null) }
    var removingMint by remember(mintUrl) { mutableStateOf(false) }
    var removalError by remember(mintUrl) { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = Modifier.testTag(UiTestTags.MintDetailScreen),
        topBar = {
            TopAppBar(
                title = { Text(mint?.name ?: "Mint", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        ToolbarIcon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        if (mint == null) {
            EmptyMintFallback(padding = padding, onClose = onClose)
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .testTag(UiTestTags.MintDetailContent),
            verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
        ) {
            MintDetailHeader(mint = mint, isActive = isActive)

            // Stats block (unlabeled), matching iOS's identity rows under the
            // header: Balance [+ per-unit balances] then Connection.
            var storedUnits by remember(mint.url) { mutableStateOf(emptyList<String>()) }
            LaunchedEffect(mint.url, walletState.balancesByUnit, mint.units) {
                try { storedUnits = walletManager.storedAccountUnits(mint.url) }
                catch (error: Exception) { if (error is CancellationException) throw error }
            }
            val nonSatUnits = (mint.units + storedUnits).distinct().filter { !it.equals("sat", ignoreCase = true) }.sorted()
            var unitBalances by remember(mint.url) { mutableStateOf<Map<String, Long>>(emptyMap()) }
            LaunchedEffect(mint.url, nonSatUnits) {
                nonSatUnits.forEach { unit ->
                    walletManager.unitBalance(mint.url, unit)?.let { balance ->
                        unitBalances = unitBalances + (unit to balance)
                    }
                }
            }
            // One live fetch drives both Connection (reachability) and the rich
            // metadata (long description, MOTD, capabilities, contact, software),
            // mirroring iOS's `cdkInfo`. Until it lands, every section shows
            // what the wallet saved from the mint's last report, so the page
            // is whole at once and the fetch only refreshes it in place.
            // A failed fetch explains itself below the buttons with Retry,
            // and the rows keep showing the saved record, never a fake success.
            val infoLoader = remember(mint.url) { MintDetailInfoLoader<MintInfo>() }
            val liveInfo = infoLoader.info
            val connection = infoLoader.connection
            val infoError = infoLoader.errorMessage
            var refreshNonce by remember(mint.url) { mutableStateOf(0) }
            LaunchedEffect(mint.url, refreshNonce) {
                infoLoader.load { walletManager.fetchLiveMintInfo(mint.url) }
            }
            val info = liveInfo ?: mint
            // A saved record that never came from a fetch has no capabilities.
            val hasCapabilities = liveInfo != null || mint.nutSupport != NutSupport()
            // With nothing saved, Capabilities keeps its place, unseen, while
            // the first fetch runs, so the sections below don't jump when it
            // lands. A failed fetch gives the room back.
            val holdsCapabilities = !hasCapabilities && infoError == null &&
                connection != MintConnectionState.Offline

            Column(modifier = Modifier.fillMaxWidth()) {
                InspectorRow(
                    style = InspectorRowStyle.Standard,
                    label = "Balance",
                    value = AmountFormatter().formatSats(mint.balance, useBitcoinSymbol = settings.useBitcoinSymbol),
                    // iOS parity: the fiat conversion rides beneath the sat
                    // balance when the user enabled it — sats only, never the
                    // non-sat unit rows below.
                    secondaryValue = mintSatBalanceFiatSecondary(
                        balanceSats = mint.balance,
                        showFiat = settings.showFiatBalance,
                        btcPrice = priceState.btcPrice,
                        currencyCode = settings.bitcoinPriceCurrency,
                    ),
                    leadingIcon = Icons.Outlined.CurrencyBitcoin,
                    valueMonospaced = true,
                    // A balance is never cut short: at large text on a narrow
                    // phone the label moves above the amount instead.
                    canStack = true,
                )
                nonSatUnits.forEach { unit ->
                    InspectorRow(
                        style = InspectorRowStyle.Standard,
                        label = "Balance (${unit.uppercase()})",
                        value = unitBalances[unit]?.let {
                            CurrencyAmount(it, CurrencyRegistry.currencyForMintUnit(unit)).formatted()
                        } ?: "…",
                        leadingIcon = Icons.Outlined.Payments,
                        valueMonospaced = true,
                        canStack = true,
                    )
                }
                MintConnectionStatus(
                    connection = connection,
                    showsRecovery = infoError != null,
                )
            }

            // About: short description reads primary/white; the long description
            // (iOS `descriptionLong`) reads muted and clamps to three lines with a
            // Read-more toggle — matching iOS's two-tier About.
            val shortDesc = info.description
            val longDesc = info.descriptionLong
            if (!shortDesc.isNullOrBlank() || !longDesc.isNullOrBlank()) {
                SectionHeader("About")
                var aboutExpanded by remember(mint.url) { mutableStateOf(false) }
                var aboutOverflows by remember(mint.url) { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                ) {
                    if (!shortDesc.isNullOrBlank()) {
                        Text(
                            text = shortDesc,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                        )
                    }
                    if (!longDesc.isNullOrBlank()) {
                        Text(
                            text = longDesc,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (aboutExpanded) Int.MAX_VALUE else ABOUT_COLLAPSED_LINES,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { aboutOverflows = aboutOverflows || it.hasVisualOverflow },
                            modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                        )
                        if (aboutOverflows) {
                            GhostButton(
                                context = TextButtonContext.Compact,
                                text = if (aboutExpanded) "Show less" else "Read more",
                                onClick = { aboutExpanded = !aboutExpanded },
                                modifier = Modifier.padding(horizontal = CashuTheme.spacing.default),
                            )
                        }
                    }
                }
            }

            val motd = info.motd
            if (!motd.isNullOrBlank()) {
                SectionHeader("Message from the mint")
                Text(
                    text = motd,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
                )
            }

            // Capabilities + Technical details come from the mint's report, the
            // live one or the saved one (iOS gates on `cdkInfo.nuts`).
            if (hasCapabilities || holdsCapabilities) {
                val capabilitiesAlpha by animateFloatAsState(
                    targetValue = if (holdsCapabilities) 0f else 1f,
                    label = "capabilities-arrival",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { alpha = capabilitiesAlpha }
                        .then(if (holdsCapabilities) Modifier.clearAndSetSemantics {} else Modifier),
                    verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                ) {
                    SectionHeader("Capabilities")
                    // While held, the room is a typical mint's: one locks line.
                    val nut = if (holdsCapabilities) NutSupport(p2pk = true) else info.nutSupport
                    val locks = buildList {
                        if (nut.p2pk) add("P2PK")
                        if (nut.htlc) add("HTLC")
                    }
                    if (locks.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = CashuTheme.spacing.comfortable,
                                    vertical = CashuTheme.spacing.default,
                                ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Locked ecash (${locks.joinToString(", ")})",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    TechnicalDetails(nut = nut, enabled = !holdsCapabilities)
                }
            }

            // Live NUT-06 is authoritative for the rails; the persisted report
            // fills in until it lands, and the BOLT11 compatibility default only
            // applies to a mint that was never fetched (tri-state — a direction
            // the live mint reported as absent is hidden, matching iOS).
            val receiveMethods = liveInfo?.supportedMintMethods ?: mint.effectiveMintMethods
            val sendMethods = liveInfo?.supportedMeltMethods ?: mint.effectiveMeltMethods
            if (receiveMethods.isNotEmpty() || sendMethods.isNotEmpty()) {
                SectionHeader("Payment methods")
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (receiveMethods.isNotEmpty()) {
                        InspectorRow(
                            style = InspectorRowStyle.Standard,
                            label = "Receive",
                            value = receiveMethods.joinToString(", ") { it.displayName },
                            leadingIcon = Icons.Outlined.ArrowDownward,
                        )
                    }
                    if (sendMethods.isNotEmpty()) {
                        InspectorRow(
                            style = InspectorRowStyle.Standard,
                            label = "Send",
                            value = sendMethods.joinToString(", ") { it.displayName },
                            leadingIcon = Icons.Outlined.ArrowUpward,
                        )
                    }
                }
            }

            // Contact: every channel the live mint reported (blank values are
            // skipped — no dead rows). A row only becomes tappable when its
            // target parses into the mailto:/http(s) allowlist; anything else
            // stays plain text (iOS `contactSection` + `contactURL`).
            val context = LocalContext.current
            val contactRows = info.contacts
                .filter { it.info.isNotBlank() }
                .map { contact -> contact to mintContactLink(contact.method, contact.info) }
            if (contactRows.isNotEmpty()) {
                SectionHeader("Contact")
                Column(modifier = Modifier.fillMaxWidth()) {
                    contactRows.forEachIndexed { index, (contact, link) ->
                        InspectorRow(
                            style = InspectorRowStyle.Standard,
                            label = contact.method.replaceFirstChar { it.uppercase() },
                            value = contact.info,
                            leadingIcon = mintContactIcon(contact.method),
                            onClick = link?.let { target -> { context.openInBrowser(target) } },
                            valueColor = if (link != null) MaterialTheme.colorScheme.primary else null,
                        )
                    }
                }
            }

            // Details: software and terms come from the mint's NUT-06 report,
            // live or saved; absent or unparseable values render no row rather
            // than a placeholder or a dead link.
            val tosUrl = safeExternalHttpUrl(info.tosUrl)
            val software = info.software
            SectionHeader("Details")
            Column(modifier = Modifier.fillMaxWidth()) {
                if (software != null) {
                    InspectorRow(
                        style = InspectorRowStyle.Standard,
                        label = "Software",
                        value = "${software.name} ${software.version}",
                        leadingIcon = Icons.Outlined.Inventory2,
                    )
                }
                InspectorRow(
                    style = InspectorRowStyle.Standard,
                    // iOS: "Unit" or "Units" by count, the codes in capitals.
                    label = if (mint.units.size > 1) "Units" else "Unit",
                    value = mint.units.joinToString(", ").ifBlank { "sat" }.uppercase(),
                    leadingIcon = Icons.Outlined.Straighten,
                )
                if (tosUrl != null) {
                    InspectorRow(
                        style = InspectorRowStyle.Standard,
                        label = "Terms of Service",
                        value = externalUrlHost(tosUrl) ?: tosUrl,
                        leadingIcon = Icons.Outlined.Description,
                        onClick = { context.openInBrowser(tosUrl) },
                        trailingIcon = Icons.AutoMirrored.Outlined.OpenInNew,
                    )
                }
            }

            // Provenance (iOS `footerNote`): descriptions, contacts, software,
            // and terms above are the mint's own claims, not wallet-verified.
            Text(
                text = "Information reported by the mint.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = CashuTheme.spacing.comfortable),
            )

            Spacer(Modifier.height(CashuTheme.spacing.comfortable))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CashuTheme.spacing.comfortable),
                verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
            ) {
                // When it's the default, the button disappears and the header
                // shows a "Default mint" pill instead (iOS parity).
                if (!isActive) {
                    // iOS parity: progress disables the action while in flight
                    // and a failure renders inline without flipping the
                    // apparent default (the pill/header only follow walletState).
                    PrimaryButton(
                        text = "Set as Default",
                        loading = settingDefault,
                        onClick = {
                            if (settingDefault) return@PrimaryButton
                            settingDefault = true
                            setDefaultError = null
                            scope.launch {
                                runCatching { walletManager.setActiveMint(mint) }
                                    .onFailure { setDefaultError = it.userFacingWalletMessage }
                                settingDefault = false
                            }
                        },
                        colors = neutralActionButtonColors(),
                    )
                }
                DestructiveTextButton(
                    context = TextButtonContext.Screen,
                    text = "Remove mint",
                    onClick = { confirmingRemove = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !removingMint,
                )
                // Errors sit below the buttons, so the button that was just
                // tapped never moves under the finger.
                if (setDefaultError != null) {
                    InlineNotice(text = setDefaultError.orEmpty(), severity = NoticeSeverity.Error)
                }
                if (removalError != null) {
                    InlineNotice(text = removalError.orEmpty(), severity = NoticeSeverity.Error)
                }
                if (infoError != null) {
                    MintRefreshRecovery(
                        checking = connection == MintConnectionState.Checking,
                        onRetry = { refreshNonce += 1 },
                    )
                }
            }
            Spacer(Modifier.height(CashuTheme.spacing.section))
        }
    }

    if (confirmingRemove) {
        ActionConfirmationSheet(
            title = "Remove mint?",
            message = mintRemovalConfirmationMessage(
                mintName = mint?.name ?: "this mint",
                hasUnfinishedTransfer = remember(mint?.url) {
                    mint?.let { walletManager.hasUnfinishedMintTransfer(it.url) } == true
                },
            ),
            actionLabel = "Remove",
            destructive = true,
            onConfirm = {
                confirmingRemove = false
                val target = mint ?: return@ActionConfirmationSheet
                removingMint = true
                removalError = null
                scope.launch {
                    try {
                        walletManager.removeMint(target)
                        onClose()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        removalError = error.userFacingWalletMessage
                    } finally {
                        removingMint = false
                    }
                }
            },
            onDismiss = { confirmingRemove = false },
        )
    }
}

@Composable
internal fun MintDetailHeader(mint: MintInfo, isActive: Boolean) {
    // Centered hero header, matching iOS `MintDetailView.header`: icon → name →
    // tappable URL-copy chip. No method-icon chips, no balance (balance lives in
    // the Wallet section).
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = CashuTheme.spacing.comfortable,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
    ) {
        Box {
            MintAvatar(mint = mint, size = 72.dp, bankGlyphFallback = true)
            if (isActive) {
                // The Mints list's green default dot, at the iOS hero's 18pt with
                // a 3pt ring of the canvas (iOS `MintDetailView.defaultDot`).
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 3.dp, y = 3.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .semantics { contentDescription = "Default mint" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(CashuTheme.colors.received),
                    )
                }
            }
        }
        Text(
            text = mint.name,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        CopyUrlChip(url = mint.url)
        if (isActive) {
            Text(
                text = "Default mint",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .clip(CapsuleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(
                        horizontal = CashuTheme.spacing.default,
                        vertical = CashuTheme.spacing.tight,
                    ),
            )
        }
    }
}

/// Tappable URL chip, matching iOS `copyUrlChip`: the shortened URL keeps a
/// stable Copy glyph while the shared top toast confirms the full URL was copied.
@Composable
private fun CopyUrlChip(url: String) {
    val copyAction = rememberCopyAction()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight),
        modifier = Modifier
            // A full 48dp tap height; the chip's own look stays compact.
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable { copyAction.copy(url, "Copied mint URL", label = "Mint URL") }
            .padding(
                horizontal = CashuTheme.spacing.snug,
                vertical = CashuTheme.spacing.tight,
            ),
    ) {
        Text(
            text = shortenMintUrl(url),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            imageVector = Icons.Outlined.ContentCopy,
            contentDescription = "Copy URL",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(COPY_ROW_ICON_SIZE),
        )
    }
}

@Composable
private fun EmptyMintFallback(padding: PaddingValues, onClose: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(CashuTheme.spacing.section),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Mint not found",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(CashuTheme.spacing.comfortable))
        GhostButton(context = TextButtonContext.Screen, text = "Back to mints", onClick = onClose)
    }
}

/**
 * Expandable NUT-support list, matching iOS's "Technical details" DisclosureGroup:
 * a clickable header with a rotating chevron that reveals the per-NUT rows.
 */
@Composable
private fun TechnicalDetails(nut: NutSupport, enabled: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "techChevron",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { expanded = !expanded }
                .padding(
                    horizontal = CashuTheme.spacing.comfortable,
                    vertical = CashuTheme.spacing.default,
                ),
        ) {
            Text(
                text = "Technical details",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }
        if (expanded) {
            Column(modifier = Modifier.padding(bottom = CashuTheme.spacing.snug)) {
                NutRow("NUT-04", "Mint", true)
                NutRow("NUT-05", "Melt", true)
                NutRow("NUT-07", "Token state check", nut.tokenStateCheck)
                NutRow("NUT-08", "Lightning fee return", nut.lightningFeeReturn)
                NutRow("NUT-09", "Restore from seed", nut.restoreFromSeed)
                NutRow("NUT-10", "Spending conditions", nut.spendingConditions)
                NutRow("NUT-11", "P2PK locking", nut.p2pk)
                NutRow("NUT-12", "DLEQ proofs", nut.dleq)
                NutRow("NUT-14", "HTLCs", nut.htlc)
                NutRow("NUT-20", "WebSocket updates", nut.webSocket)
            }
        }
    }
}

@Composable
internal fun NutRow(code: String, label: String, supported: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = CashuTheme.spacing.tight,
            ),
    ) {
        // The code column is at least 56dp so the labels line up, and grows
        // at large text rather than breaking "NUT-04" across two lines. The
        // label takes what is left, so the tick always keeps its place.
        Text(
            text = code,
            style = MaterialTheme.typography.labelSmall.inMono(CashuTheme.fonts).withSlashedZero(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            softWrap = false,
            modifier = Modifier.widthIn(min = 56.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (supported) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (supported) Icons.Outlined.Check else Icons.Outlined.Remove,
            contentDescription = if (supported) "Supported" else "Not supported",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

/// Per-channel contact glyph (iOS `contactIcon`).
private fun mintContactIcon(method: String): ImageVector = when (method.trim().lowercase()) {
    "email" -> Icons.Outlined.MailOutline
    "twitter", "x" -> Icons.Outlined.AlternateEmail
    "nostr" -> Icons.Outlined.Key
    "website", "url", "web" -> Icons.Outlined.Public
    "telegram" -> Icons.Outlined.Send
    else -> Icons.Outlined.Person
}

/**
 * Fiat caption beneath a sat balance (iOS `showFiat`): only when the user's
 * fiat-balance preference is on and a usable BTC price is loaded. Sub-cent
 * conversions stay hidden (`AmountFormatter.formatFiat` returns null), and
 * non-sat unit balances never reach here — they render native-only.
 */
internal fun mintSatBalanceFiatSecondary(
    balanceSats: Long,
    showFiat: Boolean,
    btcPrice: Double,
    currencyCode: String,
    formatter: AmountFormatter = AmountFormatter(),
): String? {
    if (!showFiat || btcPrice <= 0) return null
    return formatter.formatFiat(balanceSats, btcPrice, currencyCode)
}

// Inline copy-row glyph (smaller than the body 20dp).
private val COPY_ROW_ICON_SIZE = 18.dp

// iOS parity: collapsed "About" clamp.
private const val ABOUT_COLLAPSED_LINES = 3
