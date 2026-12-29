package com.cashu.me.ui.home

import androidx.compose.ui.unit.Constraints

import androidx.compose.ui.layout.Layout

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.testTag as semanticsTestTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountDisplayPrimary
import com.cashu.me.Core.AmountDisplayText
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.displayMintUnitAmount
import com.cashu.me.Core.HomeBalance
import com.cashu.me.Core.Rails.PaymentRailID
import com.cashu.me.Core.HomeBalanceCycle
import com.cashu.me.Core.HomeBalanceStep
import com.cashu.me.Core.Protocols.CurrencyAmount
import com.cashu.me.Core.Protocols.CurrencyRegistry
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletHaptic
import com.cashu.me.Core.WalletManager
import com.cashu.me.Core.displayText
import com.cashu.me.Core.rememberWalletHaptics
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.collectUnifiedWalletState
import com.cashu.me.ui.components.BalanceDisplay
import com.cashu.me.ui.components.TextButtonContext
import com.cashu.me.ui.components.balanceHeroHeight
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.GhostButton
import com.cashu.me.ui.components.PrimaryButton
import com.cashu.me.ui.components.LedgerRowHorizontalPadding
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.scrollEdgeFade
import com.cashu.me.ui.components.TransactionRow
import com.cashu.me.ui.components.TransactionRowModel
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.neutralActionButtonColors
import com.cashu.me.ui.components.formatRelativeTimestamp
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal object HomeActionAccessibility {
    const val ReceiveClickLabel =
        "open the unified flow for a pasted ecash token or a new Cashu Request, " +
            "Lightning invoice, BOLT12 offer, or Bitcoin address"
    const val SendClickLabel =
        "open the unified flow for ecash, Lightning addresses, BOLT11 invoices, " +
            "BOLT12 offers, Bitcoin addresses, or Cashu Requests"
}

internal const val PREPARING_WALLET_LABEL = "Preparing wallet…"

internal fun shouldShowHomeNoActivityEmptyState(
    hasMints: Boolean,
    hasLoadedTransactions: Boolean,
): Boolean = hasMints && hasLoadedTransactions

internal data class HomePaymentActionAvailability(
    val isPreparingWallet: Boolean,
    val receiveEnabled: Boolean,
    val sendEnabled: Boolean,
)

internal fun homePaymentActionAvailability(
    isRuntimeReady: Boolean,
): HomePaymentActionAvailability {
    return HomePaymentActionAvailability(
        isPreparingWallet = !isRuntimeReady,
        // Unified Receive always has mint-independent ecash paths.
        receiveEnabled = isRuntimeReady,
        // iOS parity: Send is tappable without a mint too — the sheet answers with
        // the connect-a-mint surface, which is more use than a dead button.
        sendEnabled = isRuntimeReady,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    onAddMint: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenTransaction: (WalletTransaction) -> Unit,
    onReceive: () -> Unit,
    onSend: () -> Unit,
    onOpenSettings: () -> Unit,
    onScan: () -> Unit,
    contentPadding: PaddingValues,
    arrival: HomeArrivalCoordinator,
) {
    // One balance and one history across rails (docs/product/onchain-wallet.md §2).
    val walletState by collectUnifiedWalletState(walletManager)
    val rails = LocalPaymentRails.current
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val haptics = rememberWalletHaptics()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val paymentActions = homePaymentActionAvailability(
        isRuntimeReady = walletState.isRuntimeReady,
    )

    // Balances and rows as home shows them: held while something covers home,
    // then moved in one beat by the shell's HomeArrivalCoordinator.
    val shown = arrival.shown
    val shownBalancesByUnit = shown?.balancesByUnit ?: walletState.balancesByUnit
    val shownSatBalance = shown?.satBalance ?: walletState.balance
    val balanceDisplay = remember(shownSatBalance, settings, priceState) {
        formatter.displayText(
            amountSats = shownSatBalance,
            preferredPrimary = settings.homeBalancePrimary,
            showFiat = settings.showFiatBalance && priceState.btcPrice > 0,
            btcPrice = priceState.btcPrice,
            currencyCode = settings.bitcoinPriceCurrency,
            useBitcoinSymbol = settings.useBitcoinSymbol,
        )
    }
    // Once Savings exists, the balance's spoken value adds the split
    // between the two sources (onchain-wallet.md §2); nothing visible changes.
    val railStatuses = rails?.statuses?.collectAsState()?.value
    val savingsStatus = railStatuses?.get(PaymentRailID.Onchain)?.takeIf { it.isAvailable }
    val sourceSplit = savingsStatus?.let { savings ->
        HomeBalance.sourceSplitSpoken(
            spendingSat = railStatuses[PaymentRailID.Cashu]?.spendableSat ?: 0L,
            savingsSat = savings.spendableSat,
            formatter = formatter,
        )
    }
    // Every step of the tap cycle (bitcoin → fiat → private) gets the same
    // selection tick, fired here rather than from a state change so a price
    // that drops out never buzzes.
    val onBalanceCycle: (HomeBalanceStep) -> Unit = { next ->
        haptics.perform(WalletHaptic.Selection)
        settingsManager.applyHomeBalanceStep(next)
    }

    // The held rows, each rendered from the wallet's current copy of it; a
    // row the wallet no longer lists renders from the coordinator's cache
    // until the beat that removes it.
    val recentTransactions = remember(shown, walletState.transactions) {
        if (shown == null) {
            walletState.liveRecentRows()
        } else {
            val live = walletState.transactions.associateBy { it.id }
            shown.rows.mapNotNull { live[it.id] ?: arrival.cachedRow(it.id) }
        }
    }

    // iOS parity: MainWalletView measures the pinned header (GeometryReader +
    // PreferenceKey) and derives the scroll inset + fade mask from the measured
    // height. SubcomposeLayout measures the pinned header *before* the list is
    // composed, so the very first frame lays out with the correct inset — this
    // replaces the old onSizeChanged + hide-first-frame alpha hack.
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            if (!refreshing) {
                refreshing = true
                scope.launch {
                    try {
                        // Match iOS MainWalletView: pulling the wallet timeline
                        // re-checks pending receives and sent ecash, which also
                        // reloads the transactions shown in Recent.
                        walletManager.syncPendingMintQuotes(force = true)
                        walletManager.checkAllPendingTokens()
                        rails?.onchain?.refresh()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        // WalletManager already publishes the operation error.
                    } finally {
                        refreshing = false
                    }
                }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .testTag(UiTestTags.WalletScreen)
            .padding(contentPadding)
            // The scaffold's contentPadding already carries the status-bar inset;
            // consume it so PinnedTop's statusBarsPadding() can't double-apply.
            .consumeWindowInsets(contentPadding),
    ) {
        // Shared by the list and the pinned header: the header claims every
        // touch (so a tap on its empty space never opens a row scrolled
        // beneath it) and passes drags on to the list, so scrolling and
        // pull-to-refresh still work from anywhere on the screen.
        val recentListState = rememberLazyListState()
        SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
        // Pinned top section (balance + actions), measured first.
        val pinned = subcompose(HomeSlot.Pinned) {
            PinnedTop(
                balance = {
                    HomeBalanceHero(
                        showsPager = HomeBalance.showsUnitPager(
                            balancesByUnit = shownBalancesByUnit,
                        ),
                        balancesByUnit = shownBalancesByUnit,
                        satAmount = balanceDisplay,
                        hidden = settings.hideBalances,
                        persistedUnit = settings.homeBalanceUnit,
                        onUnitSelected = settingsManager::setHomeBalanceUnit,
                        onCycle = onBalanceCycle,
                        receivedDeltas = arrival.receivedDeltas,
                        formatter = formatter,
                        useBitcoinSymbol = settings.useBitcoinSymbol,
                        statusMessage = PREPARING_WALLET_LABEL.takeIf {
                            paymentActions.isPreparingWallet
                        },
                        satAccessibilityDetail = sourceSplit,
                    )
                },
                triptych = {
                    ActionDuet(
                        // Receive opens the unified surface directly — no chooser.
                        onReceive = onReceive,
                        // Send opens the unified surface directly — no chooser.
                        onSend = onSend,
                        // The unified Receive sheet always has mint-independent
                        // ecash paths (paste/scan and an any-mint NUT-18 request).
                        receiveEnabled = paymentActions.receiveEnabled,
                        // iOS parity: Send is tappable at zero balance; the sheet shows
                        // a dim zero with a Receive button instead of disabling here.
                        sendEnabled = paymentActions.sendEnabled,
                    )
                },
                onOpenSettings = onOpenSettings,
                onScan = onScan,
                modifier = Modifier.scrollable(
                    state = recentListState,
                    orientation = Orientation.Vertical,
                    // Same sense as the LazyColumn's own drag: finger up scrolls forward.
                    reverseDirection = true,
                ),
            )
        }.first().measure(constraints.copy(minHeight = 0))

        val pinnedTopPx = pinned.height
        val pinnedTopDp = pinnedTopPx.toDp()
        val viewportHeight = constraints.maxHeight.toDp()

        // Scrolling body sits behind the pinned top with a soft fade-mask at the
        // top edge so rows dissolve into the pinned region as they scroll up,
        // matching the iOS LinearGradient scroll mask.
        val body = subcompose(HomeSlot.Body) {
            val dates = DateDisplay()
            LazyColumn(
                state = recentListState,
                modifier = Modifier
                    .fillMaxSize()
                    .scrollEdgeFade(top = pinnedTopDp),
                contentPadding = PaddingValues(
                    top = pinnedTopDp + CashuTheme.spacing.snug,
                    bottom = CashuTheme.spacing.section,
                ),
            ) {
                item(key = "section-header", contentType = "section-header") {
                    // Fades in with a wallet's first row instead of popping.
                    AnimatedVisibility(
                        visible = recentTransactions.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        // iOS: 14pt under the Home header, 20pt in from the edge like the rows.
                        SectionHeader(
                            text = "Recent",
                            contentPadding = PaddingValues(
                                start = LedgerRowHorizontalPadding,
                                end = LedgerRowHorizontalPadding,
                                top = CashuTheme.spacing.comfortable,
                                bottom = 14.dp,
                            ),
                        )
                    }
                }
                if (recentTransactions.isEmpty()) {
                    item(key = "empty", contentType = "empty") {
                        val hasMints = walletState.mints.isNotEmpty()
                        // iOS: a single quiet tray empty state, centered in the region
                        // below the pinned header (containerRelativeFrame parity) —
                        // sized from the measured header, not a hardcoded height.
                        val emptyHeight = (viewportHeight - pinnedTopDp - CashuTheme.spacing.section)
                            .coerceAtLeast(EMPTY_STATE_MIN_HEIGHT)
                        if (!hasMints || shouldShowHomeNoActivityEmptyState(
                                hasMints = hasMints,
                                hasLoadedTransactions = walletState.hasLoadedTransactions,
                            )
                        ) {
                            EmptyState(
                                icon = if (hasMints) Icons.Outlined.Inbox else Icons.Outlined.AccountBalance,
                                title = if (hasMints) "No Activity Yet" else "Add a mint to get started",
                                supporting = if (hasMints) "Your recent payments will show up here."
                                else "Mints custody your ecash. Add one to begin.",
                                actionLabel = if (!hasMints) "Add mint" else null,
                                onAction = if (!hasMints) onAddMint else null,
                                // Fades out as a wallet's first row fades in. iOS insets
                                // Home's empty state 16pt more than History's.
                                modifier = Modifier
                                    .animateItem()
                                    .height(emptyHeight)
                                    .padding(horizontal = CashuTheme.spacing.comfortable),
                            )
                        } else {
                            // Match iOS MainWalletView: keep the pre-load slot quiet until
                            // the local transaction read finishes so returning wallets with
                            // an empty cache never flash "No Activity Yet".
                            Spacer(modifier = Modifier.height(emptyHeight))
                        }
                    }
                } else {
                    items(
                        items = recentTransactions,
                        key = { it.id },
                        contentType = { "transaction" },
                    ) { tx ->
                        // The system list insertion when a payment lands: rows
                        // below glide down on a spring and the new row fades in
                        // where it sits. The shell's HomeArrivalCoordinator
                        // times it so it starts with the balance roll.
                        Column(modifier = Modifier.animateItem()) {
                            val amountDisplay = formatter.displayMintUnitAmount(
                                amount = tx.amount,
                                unit = tx.unit,
                                preferredPrimary = settings.homeBalancePrimary,
                                showFiat = settings.showFiatBalance,
                                btcPrice = priceState.btcPrice,
                                currencyCode = settings.bitcoinPriceCurrency,
                                useBitcoinSymbol = settings.useBitcoinSymbol,
                            )
                            TransactionRow(
                                model = TransactionRowModel(
                                    transaction = tx,
                                    title = TransactionDisplay.title(tx, walletState.mints),
                                    timestamp = formatRelativeTimestamp(tx.dateEpochMillis, dates = dates),
                                    primaryAmount = amountDisplay.primary,
                                    secondaryAmount = amountDisplay.secondary,
                                    amountHidden = settings.hideBalances,
                                ),
                                onClick = { onOpenTransaction(tx) },
                            )
                        }
                    }
                    item(key = "view-all", contentType = "view-all") {
                        Row(
                            modifier = Modifier
                                // Glides down with the rows a new payment pushes
                                // instead of snapping ahead of them.
                                .animateItem()
                                .fillMaxWidth()
                                .padding(top = CashuTheme.spacing.snug),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            // Chevron lives inside the button so the whole affordance
                            // is one touch target (iOS: text + chevron in one Button).
                            GhostButton(
                                context = TextButtonContext.Screen,
                                text = "View all activity",
                                onClick = onOpenHistory,
                                trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }.first().measure(constraints)

            layout(constraints.maxWidth, constraints.maxHeight) {
                body.place(0, 0)
                pinned.place(0, 0)
            }
        }
    }
}

// Floor for the empty-state slot when the pinned header dominates the viewport
// (large font scales); keeps the tray glyph + copy visible and scrollable.
private val EMPTY_STATE_MIN_HEIGHT = 240.dp

/** SubcomposeLayout slots for the Home screen. */
private enum class HomeSlot { Pinned, Body }

@Composable
private fun PinnedTop(
    balance: @Composable () -> Unit,
    triptych: @Composable () -> Unit,
    onOpenSettings: () -> Unit,
    onScan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            // Solid background; the fade effect lives on the LazyColumn mask below
            // (rows fade as they scroll up past the pinned region).
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = CashuTheme.spacing.comfortable)
            .padding(top = CashuTheme.spacing.snug, bottom = CashuTheme.spacing.comfortable),
        verticalArrangement = Arrangement.spacedBy(CashuTheme.spacing.default),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Wallet-level navigation affordances: settings on the leading edge,
        // scanner on the trailing edge. IconButton preserves a 48dp touch target.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onOpenSettings) {
                ToolbarIcon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onScan,
                modifier = Modifier.testTag(UiTestTags.WalletScan),
            ) {
                ToolbarIcon(
                    imageVector = Icons.Outlined.QrCodeScanner,
                    contentDescription = "Scan QR",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Balance + Receive/Send — tighter vertical rhythm than the older ~28dp
        // gaps so the hero block reads as one unit under the nav row.
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            balance()
            triptych()
        }
    }
}

/**
 * Home balance hero with a fixed footprint: balance column + page-dot slot are
 * always the same height whether the mint is single-unit or multi-unit, so
 * switching mints never shoves Receive/Send / Recent up or down.
 *
 * Multi-unit (iOS MainWalletView.unitBalanceHero): swipeable pager, sat first
 * then held non-sat units. Sat keeps the ₿/fiat toggle + secondary/delta line;
 * non-sat pages show their own currency with no fiat conversion.
 *
 * Every page is tappable and advances [HomeBalanceCycle]: bitcoin → fiat →
 * private on the sat page, unit → private elsewhere. Private mode is one switch
 * for every page, so swiping while hidden stays hidden.
 */
@Composable
private fun HomeBalanceHero(
    showsPager: Boolean,
    balancesByUnit: Map<String, Long>,
    satAmount: AmountDisplayText,
    hidden: Boolean,
    persistedUnit: String,
    onUnitSelected: (String) -> Unit,
    onCycle: (HomeBalanceStep) -> Unit,
    receivedDeltas: Map<String, Long>,
    formatter: AmountFormatter,
    statusMessage: String?,
    useBitcoinSymbol: Boolean = false,
    /** Spoken after the sat balance: the Spending / Savings split, once Savings exists. */
    satAccessibilityDetail: String? = null,
) {
    val units = HomeBalance.homeBalanceUnits(balancesByUnit)
    val resolvedUnit = HomeBalance.resolvedUnit(persistedUnit, units)
    val pagerState = rememberPagerState(
        initialPage = units.indexOf(resolvedUnit).coerceAtLeast(0),
        pageCount = { units.size.coerceAtLeast(1) },
    )
    LaunchedEffect(pagerState.currentPage, units, showsPager) {
        if (!showsPager) return@LaunchedEffect
        units.getOrNull(pagerState.currentPage)?.let { current ->
            if (current != persistedUnit) onUnitSelected(current)
        }
    }
    // Keep the pager on the resolved unit when the held-unit list changes.
    LaunchedEffect(resolvedUnit, units, showsPager) {
        if (!showsPager) return@LaunchedEffect
        val target = units.indexOf(resolvedUnit).coerceAtLeast(0)
        if (pagerState.currentPage != target) {
            pagerState.scrollToPage(target)
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(balanceHeroHeight()),
            contentAlignment = Alignment.Center,
        ) {
            if (showsPager) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxWidth(),
                    beyondViewportPageCount = (units.size - 1).coerceAtLeast(0),
                    key = { units.getOrElse(it) { "sat" } },
                ) { page ->
                    val unit = units.getOrElse(page) { "sat" }
                    val isSat = unit.equals("sat", ignoreCase = true)
                    UnitBalancePage(
                        unit = unit,
                        amount = if (isSat) {
                            satAmount
                        } else {
                            AmountDisplayText(
                                primary = CurrencyAmount(
                                    balancesByUnit[unit] ?: 0L,
                                    CurrencyRegistry.currencyForMintUnit(unit),
                                ).formatted(),
                                secondary = null,
                                effectivePrimary = AmountDisplayPrimary.Sats,
                            )
                        },
                        hidden = hidden,
                        receivedDelta = receivedDeltas[unit.lowercase()],
                        formatter = formatter,
                        useBitcoinSymbol = useBitcoinSymbol,
                        statusMessage = statusMessage,
                        onCycle = onCycle,
                        accessibilityDetail = satAccessibilityDetail.takeIf { isSat },
                    )
                }
            } else {
                UnitBalancePage(
                    unit = "sat",
                    amount = satAmount,
                    hidden = hidden,
                    receivedDelta = receivedDeltas["sat"],
                    formatter = formatter,
                    useBitcoinSymbol = useBitcoinSymbol,
                    statusMessage = statusMessage,
                    onCycle = onCycle,
                    accessibilityDetail = satAccessibilityDetail,
                )
            }
        }
        // Dot slot is always reserved (gap + dot height) so appearing/disappearing
        // indicators never reflow the actions below.
        Spacer(Modifier.height(CashuTheme.spacing.snug))
        Box(
            modifier = Modifier.height(PAGE_DOT_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            if (showsPager) {
                Row(horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.tight)) {
                    units.forEachIndexed { index, _ ->
                        val selected = index == pagerState.currentPage
                        val dotWidth by animateDpAsState(
                            targetValue = if (selected) PAGE_DOT_SIZE * 2.5f else PAGE_DOT_SIZE,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "dot-width",
                        )
                        val dotColor by animateColorAsState(
                            targetValue = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            label = "dot-color",
                        )
                        Box(
                            modifier = Modifier
                                .height(PAGE_DOT_SIZE)
                                .width(dotWidth)
                                .background(color = dotColor, shape = CircleShape),
                        )
                    }
                }
            }
        }
    }
}

/**
 * One unit's hero: masked in private mode, and always tappable, with the click
 * label naming where the next tap goes.
 */
@Composable
private fun UnitBalancePage(
    unit: String,
    amount: AmountDisplayText,
    hidden: Boolean,
    receivedDelta: Long?,
    formatter: AmountFormatter,
    statusMessage: String?,
    onCycle: (HomeBalanceStep) -> Unit,
    useBitcoinSymbol: Boolean = false,
    accessibilityDetail: String? = null,
) {
    val isSat = unit.equals("sat", ignoreCase = true)
    val current = HomeBalanceCycle.current(
        isHidden = hidden,
        effectivePrimary = amount.effectivePrimary,
        isSatPage = isSat,
    )
    val next = HomeBalanceCycle.next(
        after = current,
        hasFiat = isSat && HomeBalanceCycle.hasFiat(amount),
        isSatPage = isSat,
    )
    val phrase = HomeBalanceCycle.actionPhrase(
        next = next,
        fiatText = amount.secondary,
        unitName = HomeBalanceCycle.unitName(unit),
    )
    BalanceDisplay(
        amount = if (hidden) AmountFormatter.HiddenBalance else amount,
        receivedDelta = receivedDelta?.let { receivedDeltaText(it, unit, formatter, hidden, useBitcoinSymbol) },
        statusMessage = statusMessage,
        onPrimaryClick = { onCycle(next) },
        primaryClickLabel = phrase.replaceFirstChar { it.uppercase() },
        hidden = hidden,
        primaryMaxWidth = homeBalanceMaxWidth(),
        accessibilityDetail = accessibilityDetail,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Home's balance runs at most this share of the window's width. A short
 * balance stays at full size well inside it; a long one shrinks to fit it
 * instead of reaching the screen's edges (iOS `HomeBalanceColumn`, the same 80%).
 */
private const val HomeBalanceWidthFraction = 0.8f

@Composable
private fun homeBalanceMaxWidth(): Dp {
    val windowWidth = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { windowWidth.toDp() } * HomeBalanceWidthFraction
}

private fun receivedDeltaText(
    amount: Long,
    unit: String,
    formatter: AmountFormatter,
    hidden: Boolean,
    useBitcoinSymbol: Boolean,
): String =
    if (hidden) {
        AmountFormatter.HiddenDelta
    } else if (unit.equals("sat", ignoreCase = true)) {
        // iOS `formatAmountShort`: the ₿ prefix when the symbol is on, no word.
        "+" + formatter.formatSats(amount, includeUnit = false, useBitcoinSymbol = useBitcoinSymbol)
    } else {
        "+" + CurrencyAmount(
            amount,
            CurrencyRegistry.currencyForMintUnit(unit),
        ).formatted()
    }

private val PAGE_DOT_SIZE = 6.dp

@Composable
internal fun ActionDuet(
    onReceive: () -> Unit,
    onSend: () -> Unit,
    receiveEnabled: Boolean,
    sendEnabled: Boolean,
) {
    // Twin CTAs (iOS parity): Receive and Send carry equal weight on the home
    // canvas — no filled/tonal hierarchy between them. Styled as neutral
    // tonal pills (same fill/content colors as the history row's arrow
    // chips) rather than the inverted-ink PrimaryButton default, which reads
    // as too strong for a pair of equally-weighted actions.
    val actionColors = neutralActionButtonColors()
    // Side by side while both words fit whole in half the width; stacked,
    // each full width, once they don't (a small phone at the largest text),
    // so a label never breaks mid-word.
    val gap = CashuTheme.spacing.default
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
        PrimaryButton(
            text = "Receive",
            onClick = onReceive,
            modifier = Modifier
                .homeActionSemantics(
                    label = "Receive",
                    onClickLabel = HomeActionAccessibility.ReceiveClickLabel,
                    testTag = UiTestTags.WalletReceive,
                    enabled = receiveEnabled,
                    onClick = onReceive,
                ),
            enabled = receiveEnabled,
            colors = actionColors,
        )
        PrimaryButton(
            text = "Send",
            onClick = onSend,
            modifier = Modifier
                .homeActionSemantics(
                    label = "Send",
                    onClickLabel = HomeActionAccessibility.SendClickLabel,
                    testTag = UiTestTags.WalletSend,
                    enabled = sendEnabled,
                    onClick = onSend,
                ),
            enabled = sendEnabled,
            colors = actionColors,
        )
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val half = ((width - gapPx) / 2).coerceAtLeast(0)
        val sideBySide = measurables.all { it.maxIntrinsicWidth(constraints.maxHeight) <= half }
        val itemWidth = if (sideBySide) half else width
        val placeables = measurables.map { it.measure(Constraints.fixedWidth(itemWidth)) }
        val height = if (sideBySide) {
            placeables.maxOf { it.height }
        } else {
            placeables.sumOf { it.height } + gapPx * (placeables.size - 1)
        }
        layout(width, height) {
            var x = 0
            var y = 0
            placeables.forEach { placeable ->
                if (sideBySide) {
                    placeable.placeRelative(x, (height - placeable.height) / 2)
                    x += placeable.width + gapPx
                } else {
                    placeable.placeRelative(0, y)
                    y += placeable.height + gapPx
                }
            }
        }
    }
}

/**
 * Replaces the Button's descendant semantics with one TalkBack node: the
 * visible label is spoken once, while the click action describes the unified
 * destination and accepted inputs.
 */
private fun Modifier.homeActionSemantics(
    label: String,
    onClickLabel: String,
    testTag: String,
    enabled: Boolean,
    onClick: () -> Unit,
): Modifier = clearAndSetSemantics {
    contentDescription = label
    semanticsTestTag = testTag
    role = Role.Button
    if (enabled) {
        onClick(label = onClickLabel) {
            onClick()
            true
        }
    } else {
        disabled()
    }
}
