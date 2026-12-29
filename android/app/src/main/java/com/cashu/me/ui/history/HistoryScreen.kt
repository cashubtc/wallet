package com.cashu.me.ui.history

import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.cashu.me.Core.AmountFormatter
import com.cashu.me.Core.DateDisplay
import com.cashu.me.Core.displayMintUnitAmount
import com.cashu.me.Core.CashuRequestStore
import com.cashu.me.Core.HistoryFilter
import com.cashu.me.Core.PriceService
import com.cashu.me.Core.SettingsManager
import com.cashu.me.Core.TransactionDisplay
import com.cashu.me.Core.WalletManager
import com.cashu.me.Models.CashuRequest
import com.cashu.me.Models.MintInfo
import com.cashu.me.Models.TransactionKind
import com.cashu.me.Models.TransactionStatus
import com.cashu.me.Models.WalletTransaction
import com.cashu.me.ui.components.inertWhileLeaving
import com.cashu.me.ui.components.ActionConfirmationSheet
import com.cashu.me.ui.components.CashuRequestRow
import com.cashu.me.ui.components.requestRowDisplay
import com.cashu.me.ui.components.CashuSearchBar
import com.cashu.me.ui.components.EmptyState
import com.cashu.me.ui.components.IconSwap
import com.cashu.me.ui.components.LedgerRowHorizontalPadding
import com.cashu.me.ui.components.SectionHeader
import com.cashu.me.ui.components.TabTopBar
import com.cashu.me.ui.components.ToolbarIcon
import com.cashu.me.ui.components.TransactionRow
import com.cashu.me.ui.bitcoin.LocalPaymentRails
import com.cashu.me.ui.bitcoin.collectUnifiedWalletState
import com.cashu.me.ui.components.TransactionRowModel
import com.cashu.me.ui.components.formatRelativeTimestamp
import com.cashu.me.ui.home.hasLoadedTransactions
import com.cashu.me.ui.theme.CashuTheme
import com.cashu.me.ui.testing.UiTestTags

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HistoryScreen(
    walletManager: WalletManager,
    settingsManager: SettingsManager,
    priceService: PriceService,
    cashuRequestStore: CashuRequestStore,
    onOpenTransaction: (WalletTransaction) -> Unit,
    onOpenCashuRequest: (CashuRequest) -> Unit,
    contentPadding: PaddingValues,
) {
    // One history across rails: on-chain rail rows merge in, newest first.
    val walletState by collectUnifiedWalletState(walletManager)
    val rails = LocalPaymentRails.current
    val settings by settingsManager.state.collectAsState()
    val priceState by priceService.state.collectAsState()
    val requestState by cashuRequestStore.state.collectAsState()
    val formatter = remember { AmountFormatter() }
    val scope = rememberCoroutineScope()

    var filter by remember { mutableStateOf(HistoryFilter.All) }
    var filterMenuOpen by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }
    var requestPendingDelete by remember { mutableStateOf<CashuRequest?>(null) }
    var receiveTokenPendingDelete by remember { mutableStateOf<WalletTransaction?>(null) }
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(walletState.isRuntimeReady) {
        if (!walletState.isRuntimeReady) return@LaunchedEffect
        // Show the current local ledger immediately without waiting on
        // block-explorer or mint HTTP calls, then refresh on-chain
        // observations and pending quotes in the background (iOS parity).
        walletManager.loadTransactions(includeRemoteObservations = false)
        walletManager.refreshOnchainDepositObservations()
        walletManager.syncPendingMintQuotesIfStale()
        walletManager.syncPendingMeltQuotes()
    }

    // Unified, filtered, searched timeline merging transactions + Cashu Requests.
    val items by remember(walletState.transactions, requestState.requests, filter, query, walletState.mints) {
        derivedStateOf {
            unifiedFiltered(
                transactions = walletState.transactions,
                requests = requestState.requests,
                filter = filter,
                query = query,
                mints = walletState.mints,
            )
        }
    }
    val sections by remember(items) {
        derivedStateOf { groupHistoryItems(items, System.currentTimeMillis()) }
    }

    val topBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(state = topBarState)

    Scaffold(
        modifier = Modifier
            .testTag(UiTestTags.HistoryScreen)
            .padding(contentPadding)
            // The shell scaffold's padding already carries the status-bar inset;
            // consume it so the nested TopAppBar doesn't apply it a second time.
            .consumeWindowInsets(contentPadding)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TabTopBar(
                title = "History",
                scrollBehavior = scrollBehavior,
                actions = {
                    // Toggle search — same as iOS History toolbar Search
                    // (press again to hide; clears query on dismiss).
                    IconButton(
                        onClick = {
                            if (searching) {
                                searching = false
                                query = ""
                                keyboardController?.hide()
                            } else {
                                searching = true
                            }
                        },
                    ) {
                        ToolbarIcon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = if (searching) "Hide search" else "Search history",
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { filterMenuOpen = true },
                            modifier = Modifier.semantics {
                                stateDescription = filter.label
                            },
                        ) {
                            // The lines alone, or the lines cut out of a filled circle while a
                            // filter is on (iOS `line.3.horizontal.decrease.circle.fill`); the
                            // swap animates (symbol-replace parity). Material's filled and
                            // outlined FilterList draw the same lines, so they can't show it.
                            IconSwap(
                                icon = if (filter == HistoryFilter.All)
                                    Icons.Outlined.FilterList else FilterListCircleFilled,
                                contentDescription = "Filter transactions",
                                iconSize = CashuTheme.iconSizes.toolbar,
                            )
                        }
                        DropdownMenu(
                            expanded = filterMenuOpen,
                            onDismissRequest = { filterMenuOpen = false },
                            shape = MaterialTheme.shapes.large,
                        ) {
                            HistoryFilter.entries.forEach { entry ->
                                DropdownMenuItem(
                                    text = { Text(entry.label) },
                                    modifier = Modifier.semantics { selected = entry == filter },
                                    onClick = {
                                        filter = entry
                                        filterMenuOpen = false
                                    },
                                    trailingIcon = if (entry == filter) {
                                        { Icon(Icons.Outlined.Check, contentDescription = null) }
                                    } else null,
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    // Manual re-check lives here (iOS parity): syncPendingMintQuotes(force = true)
                    // recovers incomplete sagas, resumes unissued mint quotes, and reloads balance
                    // and transactions; then re-verify pending sent tokens.
                    runCatching {
                        walletManager.syncPendingMintQuotes(force = true)
                        walletManager.checkAllPendingTokens()
                    }
                    runCatching { rails?.onchain?.refresh() }
                    refreshing = false
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // The search field lives outside the list so it survives an
            // empty result set (searching to zero matches must not unmount
            // the field mid-typing) — iOS History search toggle parity.
            Column(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = searching,
                    enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize.VisibilityThreshold)) + fadeIn(),
                    exit = shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize.VisibilityThreshold)) + fadeOut(),
                ) {
                    CashuSearchBar(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = CashuTheme.spacing.comfortable,
                                vertical = CashuTheme.spacing.snug,
                            )
                            .testTag(UiTestTags.HistorySearch)
                            .focusRequester(searchFocusRequester)
                            // A press on the field while it collapses would
                            // focus it again and type into a hidden search.
                            .then(inertWhileLeaving()),
                        placeholder = "Search history",
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { keyboardController?.hide() },
                        ),
                    )
                    // Focus + keyboard once the field is attached after the
                    // enter animation starts (iOS .searchFocused parity).
                    // Keyed on the toggle, not the field: the field stays
                    // composed while it collapses, so search reopened mid-
                    // collapse focuses again, and one closed inside the wait
                    // never raises the keyboard.
                    LaunchedEffect(searching) {
                        if (!searching) return@LaunchedEffect
                        delay(50)
                        searchFocusRequester.requestFocus()
                        keyboardController?.show()
                    }
                }
                if (sections.isEmpty()) {
                    if (shouldShowHistoryEmptyState(
                            hasLoadedTransactions = walletState.hasLoadedTransactions,
                            hasActiveFilter = filter != HistoryFilter.All,
                            hasQuery = query.isNotBlank(),
                        )
                    ) {
                        HistoryEmptyState(
                            filter = filter,
                            hasQuery = query.isNotBlank(),
                            query = query.trim(),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    } else {
                        // Match iOS HistoryView: keep the pre-load slot quiet until the
                        // local transaction read finishes so returning wallets with an
                        // empty cache never flash "No Activity Yet".
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                } else {
                    val listState = rememberLazyListState()
                    // A payment that starts a new section (the day's first)
                    // lands above the old first row, and a lazy list keeps its
                    // first visible row in place, so the arrival would sit out
                    // of view above the top. While the list rests at the top,
                    // keep it there so the arrival pushes in like any other.
                    val firstKey = sections.firstOrNull()?.title
                    val previousFirstKey = remember { FirstKeyHolder(firstKey) }
                    if (firstKey != previousFirstKey.key) {
                        val atTop = Snapshot.withoutReadObservation {
                            listState.firstVisibleItemIndex == 0 &&
                                listState.firstVisibleItemScrollOffset == 0
                        }
                        if (atTop) listState.requestScrollToItem(0)
                        previousFirstKey.key = firstKey
                    }
                    // Filter switches snap the list back to the top with motion
                    // (iOS: withAnimation(.snappy) { proxy.scrollTo(first, .top) }).
                    LaunchedEffect(filter) {
                        if (listState.firstVisibleItemIndex > 0 ||
                            listState.firstVisibleItemScrollOffset > 0
                        ) {
                            listState.animateScrollToItem(0)
                        }
                    }
                    val dates = DateDisplay()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = CashuTheme.spacing.snug,
                            bottom = CashuTheme.spacing.section,
                        ),
                    ) {
                        sections.forEach { section ->
                            item(
                                key = "header-${section.title}",
                                contentType = "section-header",
                            ) {
                                SectionHeader(
                                    section.title.uppercase(),
                                    contentPadding = PaddingValues(
                                        start = LedgerRowHorizontalPadding,
                                        end = LedgerRowHorizontalPadding,
                                        top = CashuTheme.spacing.comfortable,
                                        bottom = CashuTheme.spacing.snug,
                                    ),
                                )
                            }
                            items(
                                items = section.items,
                                key = { it.key },
                                contentType = { item ->
                                    when (item) {
                                        is HistoryItem.Tx -> "transaction"
                                        is HistoryItem.Req -> "cashu-request"
                                    }
                                },
                            ) { item ->
                                // Spring-animated placement on filter/search changes.
                                Column(modifier = Modifier.animateItem()) {
                                when (item) {
                                    is HistoryItem.Tx -> {
                                        val tx = item.transaction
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
                                            onClick = {
                                                keyboardController?.hide()
                                                onOpenTransaction(tx)
                                            },
                                            onLongClick = if (tx.isPendingReceiveToken) {
                                                { receiveTokenPendingDelete = tx }
                                            } else {
                                                null
                                            },
                                            onLongClickLabel = if (tx.isPendingReceiveToken) {
                                                "Remove unclaimed ecash"
                                            } else {
                                                null
                                            },
                                            modifier = Modifier.testTag(
                                                UiTestTags.transactionRow(tx.id),
                                            ),
                                        )
                                    }
                                    is HistoryItem.Req -> {
                                        val amountDisplay = requestRowDisplay(
                                            request = item.request,
                                            formatter = formatter,
                                            preferredPrimary = settings.homeBalancePrimary,
                                            showFiat = settings.showFiatBalance,
                                            btcPrice = priceState.btcPrice,
                                            currencyCode = settings.bitcoinPriceCurrency,
                                            useBitcoinSymbol = settings.useBitcoinSymbol,
                                        )
                                        SwipeToRemoveRow(
                                            onRemove = { requestPendingDelete = item.request },
                                        ) {
                                            CashuRequestRow(
                                                request = item.request,
                                                timestamp = formatRelativeTimestamp(item.date, dates = dates),
                                                primaryAmountText = amountDisplay?.primary,
                                                secondaryAmountText = amountDisplay?.secondary,
                                                onClick = {
                                                    keyboardController?.hide()
                                                    onOpenCashuRequest(item.request)
                                                },
                                                onLongClick = { requestPendingDelete = item.request },
                                                amountHidden = settings.hideBalances,
                                                modifier = Modifier.background(MaterialTheme.colorScheme.background),
                                            )
                                        }
                                    }
                                }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    requestPendingDelete?.let { req ->
        ActionConfirmationSheet(
            title = "Remove from history?",
            message = "Only this request is removed from history. Payments already received stay in your wallet. The QR code and any pending payment routing remain valid, so the request can still receive payments.",
            actionLabel = "Remove",
            destructive = true,
            onConfirm = {
                cashuRequestStore.delete(req.id)
                requestPendingDelete = null
            },
            onDismiss = { requestPendingDelete = null },
        )
    }

    receiveTokenPendingDelete?.let { transaction ->
        ActionConfirmationSheet(
            title = "Remove unclaimed ecash?",
            message = "This ecash has not been claimed. Removing it discards the token. You will need the token again to claim it.",
            actionLabel = "Remove",
            destructive = true,
            onConfirm = {
                walletManager.removePendingReceiveToken(transaction.id)
                receiveTokenPendingDelete = null
                scope.launch { walletManager.loadTransactions(includeRemoteObservations = false) }
            },
            onDismiss = { receiveTokenPendingDelete = null },
        )
    }
}

internal fun shouldShowHistoryEmptyState(
    hasLoadedTransactions: Boolean,
    hasActiveFilter: Boolean,
    hasQuery: Boolean,
): Boolean = hasLoadedTransactions || hasActiveFilter || hasQuery

@Composable
private fun HistoryEmptyState(
    filter: HistoryFilter,
    hasQuery: Boolean,
    query: String,
    modifier: Modifier = Modifier,
) {
    // iOS `HistoryView.emptyStateView` titles and descriptions.
    val (icon, title, supporting) = when {
        hasQuery -> Triple(Icons.Outlined.Search, "No results", "No activity matches \"$query\".")
        filter != HistoryFilter.All -> Triple(
            Icons.Outlined.FilterList,
            "Nothing here",
            "No transactions match this filter.",
        )
        else -> Triple(
            Icons.Outlined.History,
            "No Activity Yet",
            "Your first payment will show up here.",
        )
    }
    LazyColumn(
        modifier = modifier,
    ) {
        item {
            Box(
                modifier = Modifier.fillParentMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                EmptyState(
                    icon = icon,
                    title = title,
                    supporting = supporting,
                )
            }
        }
    }
}

/** The first section seen last composition, without being state. */
private class FirstKeyHolder(var key: String?)

/** Unified History timeline item. Mirrors iOS HistoryItem enum. */
internal sealed interface HistoryItem {
    val date: Long
    val key: String
    data class Tx(val transaction: WalletTransaction) : HistoryItem {
        override val date: Long get() = transaction.dateEpochMillis
        override val key: String get() = "tx:${transaction.id}"
    }
    /**
     * [activityEpochMillis] is the request's latest payment, or its creation
     * while it has none, so a request that just got paid sorts to the top.
     */
    data class Req(val request: CashuRequest, val activityEpochMillis: Long) : HistoryItem {
        override val date: Long get() = activityEpochMillis
        override val key: String get() = "req:${request.id}"
    }
}

internal data class HistorySection2(
    val title: String,
    val items: List<HistoryItem>,
)

internal fun unifiedFiltered(
    transactions: List<WalletTransaction>,
    requests: List<CashuRequest>,
    filter: HistoryFilter,
    query: String,
    // Search matches the title the row shows, which names a transfer's mint.
    mints: List<MintInfo> = emptyList(),
): List<HistoryItem> {
    val claimedTxIds = buildSet {
        requests.forEach { req -> req.receivedPayments.forEach { add(it.transactionId) } }
    }
    val txItems = transactions
        // History rows are keyed by id; a repeated id would crash the list.
        .distinctBy { it.id }
        .filterNot { it.id in claimedTxIds }
        .filter { tx ->
            when (filter) {
                HistoryFilter.All -> true
                HistoryFilter.Pending -> tx.status == TransactionStatus.Pending
                HistoryFilter.Completed -> tx.status == TransactionStatus.Completed
            }
        }
        .map { HistoryItem.Tx(it) as HistoryItem }
    val transactionDates = transactions.associate { it.id to it.dateEpochMillis }
    val reqItems = requests
        .filter { req ->
            when (filter) {
                HistoryFilter.All -> true
                HistoryFilter.Pending -> req.receivedPayments.isEmpty()
                HistoryFilter.Completed -> req.receivedPayments.isNotEmpty()
            }
        }
        .map { HistoryItem.Req(it, it.lastActivityEpochMillis(transactionDates)) as HistoryItem }
    val all = (txItems + reqItems).sortedByDescending { it.date }
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) return all
    return all.filter { item ->
        when (item) {
            is HistoryItem.Tx -> {
                val tx = item.transaction
                TransactionDisplay.title(tx, mints).contains(normalizedQuery, ignoreCase = true) ||
                    // "Payment failed" doesn't name its rail, so the rail still finds it.
                    (tx.status == TransactionStatus.Failed &&
                        failedRailName(tx.kind).contains(normalizedQuery, ignoreCase = true)) ||
                    (!tx.isUnfundedAddress && tx.amount.toString().contains(normalizedQuery)) ||
                    tx.displayDescription?.contains(normalizedQuery, ignoreCase = true) == true
            }
            is HistoryItem.Req -> {
                item.request.displayTitle.contains(normalizedQuery, ignoreCase = true) ||
                    (item.request.amount?.toString()?.contains(normalizedQuery) == true) ||
                    (item.request.totalReceived > 0 &&
                        item.request.totalReceived.toString().contains(normalizedQuery)) ||
                    item.request.displayDescription?.contains(normalizedQuery, ignoreCase = true) == true
            }
        }
    }
}

internal fun groupHistoryItems(
    items: List<HistoryItem>,
    nowEpochMillis: Long,
): List<HistorySection2> {
    if (items.isEmpty()) return emptyList()
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(nowEpochMillis).atZone(zone).toLocalDate()
    val yesterday = today.minusDays(1)
    val weekStart = today.minusDays(today.dayOfWeek.value.toLong() - 1)
    val monthStart = today.withDayOfMonth(1)
    val buckets = linkedMapOf(
        "Today" to mutableListOf<HistoryItem>(),
        "Yesterday" to mutableListOf<HistoryItem>(),
        "This Week" to mutableListOf<HistoryItem>(),
        "This Month" to mutableListOf<HistoryItem>(),
        "Earlier" to mutableListOf<HistoryItem>(),
    )
    items.forEach { item ->
        val d = java.time.Instant.ofEpochMilli(item.date).atZone(zone).toLocalDate()
        val key = when {
            d == today -> "Today"
            d == yesterday -> "Yesterday"
            !d.isBefore(weekStart) -> "This Week"
            !d.isBefore(monthStart) -> "This Month"
            else -> "Earlier"
        }
        buckets.getValue(key).add(item)
    }
    return buckets.mapNotNull { (title, list) ->
        list.takeIf { it.isNotEmpty() }?.let { HistorySection2(title, it) }
    }
}

/**
 * The filter lines cut out of a filled circle: Material has no filled variant
 * that differs from [Icons.Outlined.FilterList], so the active filter draws
 * this one (iOS `line.3.horizontal.decrease.circle.fill`).
 */
private val FilterListCircleFilled: ImageVector by lazy {
    ImageVector.Builder(
        name = "FilterListCircleFilled",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = PathParser().parsePathString(
            "M12,2a10,10 0 1,0 0.001,0z" +
                "M7,8.25h10v1.5h-10z" +
                "M9,11.25h6v1.5h-6z" +
                "M11,14.25h2v1.5h-2z",
        ).toNodes(),
        pathFillType = PathFillType.EvenOdd,
        fill = SolidColor(Color.Black),
    ).build()
}

/** The rail a failed payment went over, for History search. */
private fun failedRailName(kind: TransactionKind): String = when (kind) {
    TransactionKind.Lightning -> "lightning"
    TransactionKind.Onchain -> "bitcoin"
    TransactionKind.Ecash -> "ecash"
}

/**
 * A full swipe toward the start asks to remove the row, as iOS's trailing
 * full-swipe action does; the confirmation that follows is what removes, so
 * the row springs back. The row keeps the page's ground over the red, which
 * only shows while it is dragged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToRemoveRow(
    onRemove: () -> Unit,
    content: @Composable () -> Unit,
) {
    val remove by rememberUpdatedState(onRemove)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) remove()
            false
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            if (dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.error)
                        .padding(horizontal = CashuTheme.spacing.loose),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CashuTheme.spacing.snug),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onError,
                        )
                        Text(
                            text = "Remove",
                            color = MaterialTheme.colorScheme.onError,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
    ) {
        content()
    }
}
