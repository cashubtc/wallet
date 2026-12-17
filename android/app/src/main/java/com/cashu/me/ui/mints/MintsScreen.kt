package com.cashu.me.ui.mints

import androidx.compose.foundation.layout.RowScope
import com.cashu.me.ui.components.LedgerLargeTextScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints

import androidx.compose.ui.layout.Layout

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.MintDiscoveryManager
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.Wallet.userFacingWalletMessage
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.mintRemovalConfirmationMessage
import com.cashu.me.Core.normalizeUserMintUrl
import com.cashu.me.Core.shortenMintUrl
import com.cashu.me.Models.MintInfo
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.MintAvatar
import com.cashu.me.ui.components.InlineNotice
import com.cashu.me.ui.components.NoticeSeverity
import com.cashu.me.ui.components.TabTopBar
import com.cashu.me.ui.components.groupItemShape
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.theme.withMonoDigits
import com.cashu.me.ui.testing.UiTestTags
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MintsScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    mintDiscoveryManager: MintDiscoveryManager,
    onOpenMint: (MintInfo) -> Unit,
    onTransfer: (fromMintUrl: String?) -> Unit,
    onScan: () -> Unit,
    contentPadding: PaddingValues,
    allowCleartextLocalTestMints: Boolean = false,
    scannedMintUrl: String? = null,
    onScannedMintUrlConsumed: () -> Unit = {},
) {
    val walletState by walletManager.state.collectAsState()
    val settings by settingsManager.state.collectAsState()
    val balanceFormatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()

    var pendingRemoval by remember { mutableStateOf<MintInfo?>(null) }
    var addMintOpen by remember { mutableStateOf(false) }
    var addMintInitialUrl by remember { mutableStateOf("") }
    var discoveryOpen by remember { mutableStateOf(false) }
    var removalError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(scannedMintUrl) {
        val payload = scannedMintUrl?.trim().orEmpty()
        if (payload.isNotEmpty()) {
            addMintInitialUrl = normalizeUserMintUrl(
                payload,
                allowCleartextLocalTestMints = allowCleartextLocalTestMints,
            ) ?: payload
            addMintOpen = true
            onScannedMintUrlConsumed()
        }
    }

    // Non-blocking NUT-06 refresh — same as iOS MintsListView `.task`.
    // Does not flip isLoading, so the list stays interactive.
    LaunchedEffect(Unit) {
        walletManager.refreshMintInfo()
    }

    // A transfer needs two ends.
    val canTransfer = walletState.mints.size >= 2
    val actionCount = if (canTransfer) 3 else 2
    val actionOffset = if (canTransfer) 1 else 0

    val topBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(state = topBarState)

    Scaffold(
        modifier = Modifier
            .testTag(UiTestTags.MintsScreen)
            .padding(contentPadding)
            // The shell scaffold's padding already carries the status-bar inset;
            // consume it so the nested TopAppBar doesn't apply it a second time.
            .consumeWindowInsets(contentPadding)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TabTopBar(title = "Mints", scrollBehavior = scrollBehavior)
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                if (!refreshing) {
                    refreshing = true
                    scope.launch {
                        try {
                            walletManager.refreshMintInfo(force = true)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Throwable) {
                            // Best-effort refresh; per-mint errors are logged by WalletManager.
                        } finally {
                            refreshing = false
                        }
                    }
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = CashuTheme.spacing.comfortable,
                    end = CashuTheme.spacing.comfortable,
                    bottom = CashuTheme.spacing.section,
                ),
            ) {
            if (removalError != null) {
                item(key = "removal-error", contentType = "notice") {
                    InlineNotice(
                        text = removalError.orEmpty(),
                        severity = NoticeSeverity.Error,
                        modifier = Modifier.padding(bottom = CashuTheme.spacing.snug),
                    )
                }
            }
            if (walletState.mints.isNotEmpty()) {
                val mintCount = walletState.mints.size
                itemsIndexed(
                    items = walletState.mints,
                    key = { _, mint -> mint.url },
                    contentType = { _, _ -> "mint" },
                ) { index, mint ->
                    val isActive = walletState.activeMint?.url == mint.url
                    val shape = groupItemShape(index, mintCount, MaterialTheme.shapes.medium)
                    Column(modifier = Modifier.animateItem()) {
                        SwipeableMintRow(
                            mint = mint,
                            balanceLabel = balanceFormatter.formatSats(
                                mint.balance,
                                useBitcoinSymbol = settings.useBitcoinSymbol,
                            ),
                            isActive = isActive,
                            shape = shape,
                            onOpen = { onOpenMint(mint) },
                            onSetActive = {
                                if (!isActive) {
                                    scope.launch { walletManager.setActiveMint(mint) }
                                }
                            },
                            onRequestRemove = { pendingRemoval = mint },
                            onTransfer = { onTransfer(mint.url) }.takeIf { canTransfer },
                        )
                    }
                }

                item(key = "cards-gap", contentType = "spacer") {
                    Spacer(Modifier.height(CashuTheme.spacing.section))
                }
            }

            if (canTransfer) {
                item(key = "transfer-row", contentType = "action-row") {
                    ListEntryRow(
                        shape = groupItemShape(0, actionCount, MaterialTheme.shapes.medium),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.SwapHoriz,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(CashuTheme.spacing.section),
                            )
                        },
                        title = "Transfer",
                        onClick = { onTransfer(null) },
                        modifier = Modifier.testTag(UiTestTags.MintsTransfer),
                    )
                }
            }

            item(key = "add-row", contentType = "action-row") {
                ListEntryRow(
                    shape = groupItemShape(actionOffset, actionCount, MaterialTheme.shapes.medium),
                    leadingIcon = {
                        // iOS `Label`: a body-size glyph in primary ink.
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(CashuTheme.spacing.section),
                        )
                    },
                    title = "Add mint",
                    onClick = {
                        addMintInitialUrl = ""
                        addMintOpen = true
                    },
                    modifier = Modifier.semantics { contentDescription = "Add mint" },
                )
            }

            item(key = "discover-row", contentType = "action-row") {
                // Quiet nav-row weight: plain monochrome glyph, no filled circle.
                ListEntryRow(
                    shape = groupItemShape(actionOffset + 1, actionCount, MaterialTheme.shapes.medium),
                    leadingIcon = {
                        // iOS `Label`: a body-size glyph in primary ink.
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(CashuTheme.spacing.section),
                        )
                    },
                    title = "Discover mints",
                    onClick = { discoveryOpen = true },
                )
            }
            }
        }
    }

    if (addMintOpen) {
        AddMintSheet(
            walletManager = walletManager,
            initialUrl = addMintInitialUrl,
            allowCleartextLocalTestMints = allowCleartextLocalTestMints,
            onDismiss = { addMintOpen = false },
        )
    }

    if (discoveryOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { discoveryOpen = false },
            sheetState = sheetState,
            scrimColor = CashuTheme.colors.sheetScrim,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Discover mints",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(
                        horizontal = CashuTheme.spacing.comfortable,
                        vertical = CashuTheme.spacing.snug,
                    ),
                )
                MintDiscoveryContent(
                    walletManager = walletManager,
                    settingsManager = settingsManager,
                    mintDiscoveryManager = mintDiscoveryManager,
                )
            }
        }
    }

    pendingRemoval?.let { mint ->
        ActionConfirmationSheet(
            title = "Remove mint?",
            message = mintRemovalConfirmationMessage(
                mintName = mint.name,
                hasUnfinishedTransfer = remember(mint.url) { walletManager.hasUnfinishedMintTransfer(mint.url) },
            ),
            actionLabel = "Remove",
            destructive = true,
            onConfirm = {
                val target = mint
                pendingRemoval = null
                removalError = null
                scope.launch {
                    try {
                        walletManager.removeMint(target)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        removalError = error.userFacingWalletMessage
                    }
                }
            },
            onDismiss = { pendingRemoval = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableMintRow(
    mint: MintInfo,
    balanceLabel: String,
    isActive: Boolean,
    shape: Shape,
    onOpen: () -> Unit,
    onSetActive: () -> Unit,
    onRequestRemove: () -> Unit,
    onTransfer: (() -> Unit)? = null,
) {
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    onSetActive()
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onRequestRemove()
                    false
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = !isActive,
        backgroundContent = {
            val dir = dismissState.dismissDirection
            val bg: Color
            val fg: Color
            val icon: androidx.compose.ui.graphics.vector.ImageVector?
            val label: String
            val align: Alignment
            when (dir) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    bg = CashuTheme.colors.received
                    // Black is the accessible on-fill role for the saturated
                    // system green in both schemes; white is only 2.2:1.
                    fg = Color.Black
                    icon = Icons.Outlined.Check
                    label = "Set as Default"
                    align = Alignment.CenterStart
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    bg = MaterialTheme.colorScheme.error
                    fg = MaterialTheme.colorScheme.onError
                    icon = Icons.Outlined.Delete
                    label = "Remove"
                    align = Alignment.CenterEnd
                }
                SwipeToDismissBoxValue.Settled -> {
                    bg = Color.Transparent
                    fg = Color.Transparent
                    icon = null
                    label = ""
                    align = Alignment.Center
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(bg)
                    .padding(horizontal = CashuTheme.spacing.loose),
                contentAlignment = align,
            ) {
                if (icon != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                    ) {
                        Icon(imageVector = icon, contentDescription = label, tint = fg)
                        Text(text = label, color = fg, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
    ) {
        MintRow(
            mint = mint,
            balanceLabel = balanceLabel,
            isActive = isActive,
            shape = shape,
            onClick = onOpen,
            onSetActiveLongPress = onSetActive,
            onRemoveLongPress = onRequestRemove,
            onTransferLongPress = onTransfer,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MintRow(
    mint: MintInfo,
    balanceLabel: String,
    isActive: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onSetActiveLongPress: () -> Unit = {},
    onRemoveLongPress: () -> Unit = {},
    onTransferLongPress: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(UiTestTags.mintRow(mint.url))
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { menuOpen = true },
                onLongClickLabel = "Show mint actions",
            ),
    ) {
        // At large text the avatar sits above the name, so the name, address
        // and balance get the row's whole width, as iOS does at the
        // accessibility sizes; beside it the address was cut to a few letters.
        val largeText = LocalDensity.current.fontScale >= LedgerLargeTextScale
        StackedOrBeside(
            stacked = largeText,
            leading = {
                Box {
                    // iOS list: a 36pt avatar, the bank glyph when the mint has no logo.
                    MintAvatar(mint = mint, size = 36.dp, bankGlyphFallback = true)
                    if (isActive) {
                        // Default-mint dot — state is also surfaced to TalkBack so
                        // it isn't encoded by colour alone.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(CashuTheme.spacing.default)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .semantics { contentDescription = "Default mint" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(CashuTheme.spacing.snug)
                                    .clip(CircleShape)
                                    .background(CashuTheme.colors.received),
                            )
                        }
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = CashuTheme.spacing.comfortable,
                    vertical = CashuTheme.spacing.default,
                ),
        ) {
            MintRowLabels(
                name = {
                    Text(
                        text = mint.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (largeText) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                url = {
                    Text(
                        text = shortenMintUrl(mint.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                },
                // Quiet trailing balance (iOS: "N sat" subheadline secondary).
                // Payment-method chips live in Mint Detail, not on list rows.
                balance = {
                    Text(
                        text = balanceLabel,
                        style = MaterialTheme.typography.bodyMedium.withMonoDigits(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                balanceAlwaysBelow = largeText,
                modifier = Modifier.weight(1f),
            )
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = MaterialTheme.shapes.large,
        ) {
            // Transfer leads, matching the iOS context menu.
            if (onTransferLongPress != null) {
                DropdownMenuItem(
                    text = { Text("Transfer") },
                    onClick = {
                        menuOpen = false
                        onTransferLongPress()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Set as Default") },
                onClick = {
                    menuOpen = false
                    onSetActiveLongPress()
                },
                enabled = !isActive,
            )
            DropdownMenuItem(
                text = {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                },
                onClick = {
                    menuOpen = false
                    onRemoveLongPress()
                },
            )
        }
    }
}

/**
 * A mint row's name over its address, with the balance beside them. The
 * balance is never cut short and the name gives way first, ending in an
 * ellipsis. When the balance would leave the name less room than it takes
 * itself (a large balance on a small phone, or the largest text), the balance
 * moves under the address, at the start, and the name takes the whole width,
 * as History's rows do.
 */
@Composable
private fun MintRowLabels(
    name: @Composable () -> Unit,
    url: @Composable () -> Unit,
    balance: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    balanceAlwaysBelow: Boolean = false,
) {
    val gap = CashuTheme.spacing.default
    val lineGap = CashuTheme.spacing.micro
    Layout(contents = listOf(name, url, balance), modifier = modifier) { slots, constraints ->
        val (nameSlot, urlSlot, balanceSlot) = slots
        val width = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val lineGapPx = lineGap.roundToPx()
        val balanceNeeds = balanceSlot.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
        val besideRoom = width - balanceNeeds - gapPx
        val stacked = balanceAlwaysBelow || besideRoom < balanceNeeds
        val textWidth = if (stacked) width else besideRoom.coerceAtLeast(0)
        val textConstraints = Constraints(maxWidth = textWidth)
        val namePlaceables = nameSlot.map { it.measure(textConstraints) }
        val urlPlaceables = urlSlot.map { it.measure(textConstraints) }
        val balancePlaceables = balanceSlot.map { it.measure(Constraints(maxWidth = width)) }
        val lines = if (stacked) namePlaceables + urlPlaceables + balancePlaceables else namePlaceables + urlPlaceables
        val textHeight = lines.sumOf { it.height } + lineGapPx * (lines.size - 1).coerceAtLeast(0)
        val balanceHeight = if (stacked) 0 else balancePlaceables.sumOf { it.height }
        val height = maxOf(textHeight, balanceHeight)
        layout(width, height) {
            var y = (height - textHeight) / 2
            lines.forEach { line ->
                line.placeRelative(0, y)
                y += line.height + lineGapPx
            }
            if (!stacked) {
                var by = (height - balanceHeight) / 2
                balancePlaceables.forEach { it.placeRelative(width - it.width, by); by += it.height }
            }
        }
    }
}

@Composable
internal fun ListEntryRow(
    shape: Shape,
    leadingIcon: @Composable () -> Unit,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // At large text the icon sits above the title, as on iOS, so the title
    // gets the row's width and wraps between words.
    StackedOrBeside(
        stacked = LocalDensity.current.fontScale >= LedgerLargeTextScale,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(
                horizontal = CashuTheme.spacing.comfortable,
                vertical = CashuTheme.spacing.default,
            ),
        leading = leadingIcon,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A row's [leading] part (an icon or avatar) beside its [content] and a
 * trailing chevron, or on its own line above them at large text. [content]
 * sits in a row either way, so a `weight` on it keeps working.
 */
@Composable
private fun StackedOrBeside(
    stacked: Boolean,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val gap = CashuTheme.spacing.default
    val rest: @Composable RowScope.() -> Unit = {
        content()
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(CashuTheme.spacing.loose),
        )
    }
    if (stacked) {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug)) {
            leading()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
                content = rest,
            )
        }
    } else {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            leading()
            rest()
        }
    }
}
