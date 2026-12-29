import SwiftUI

struct HistoryView: View {
    @EnvironmentObject var walletManager: WalletManager
    /// One history across the ecash and on-chain rails.
    @EnvironmentObject private var rails: PaymentRailRegistry
    @ObservedObject var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @ObservedObject private var requestStore = CashuRequestStore.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    enum FilterMode: String, CaseIterable, Identifiable {
        case all
        case pending
        case completed
        var id: String { rawValue }
        var label: String {
            switch self {
            case .all:       return "All transactions"
            case .pending:   return "Pending only"
            case .completed: return "Completed only"
            }
        }
    }

    @State private var filter: FilterMode = .all
    @State private var searchText: String = ""
    /// System search is mounted only while active so the inactive drawer never
    /// sits under the large title. Mount with `isSearchPresented == true` so
    /// search takes over the top chrome; unmount as soon as it dismisses so
    /// we never flash the idle under-title bar (that flicker).
    @State private var isSearchMounted = false
    @State private var isSearchPresented = false
    @FocusState private var isSearchFocused: Bool
    /// The receipt pushed on this tab's stack from a row.
    @State private var openReceipt: ActivityReceipt?
    /// Counts row taps, so only the latest one pushes its page.
    @State private var openGeneration = 0
    /// False while a pushed page or another tab covers the list.
    @State private var isListOnScreen = false
    @State private var requestPendingDeletion: CashuRequest?
    @State private var receiveTokenPendingDeletion: WalletTransaction?
    @State private var didInitialLoad = false

    // Unified timeline item — Cashu Requests and transactions share a sort key
    // and live in the same date-grouped sections.
    private enum HistoryItem: Identifiable {
        case transaction(WalletTransaction)
        /// `activity` is the request's latest payment, or its creation while
        /// it has none, so a request that just got paid sorts to the top.
        case request(CashuRequest, activity: Date)

        var id: String {
            switch self {
            case .transaction(let t): return "tx-\(t.id)"
            case .request(let r, _):  return "req-\(r.id)"
            }
        }

        var date: Date {
            switch self {
            case .transaction(let t): return t.date
            case .request(_, let activity): return activity
            }
        }
    }

    @State private var visibleCount: Int = 30
    @State private var scrollResetToken: UInt = 0
    private let pageStep: Int = 30
    private let prefetchLead: Int = 5

    private let rowHorizontalPadding: CGFloat = 4
    // Match MainWalletView's recent-list row metrics so spacing reads the
    // same from Home → History (16pt vertical padding, 4pt title/time gap).
    private let rowVerticalPadding: CGFloat = 16

    var body: some View {
        let receivedTotals = receivedTotalByRequestID
        let items = filteredItems(receivedTotals: receivedTotals)

        NavigationStack {
            Group {
                if items.isEmpty {
                    // Don't show the empty state until the first load finishes:
                    // rendering it during the (fast, local) initial load made it
                    // swoop in for a beat before a populated list arrived. The
                    // pre-load branch must be a placeholder view, not nothing —
                    // an empty Group detaches every modifier below, including
                    // the .task that performs the initial load, deadlocking a
                    // fresh wallet on a blank screen.
                    if Self.showsEmptyState(
                        didInitialLoad: didInitialLoad,
                        hasLoadedTransactions: walletManager.hasLoadedTransactions
                    ) {
                        ScrollView {
                            emptyStateView
                                .containerRelativeFrame([.horizontal, .vertical])
                        }
                        .scrollIndicators(.hidden)
                        .refreshable {
                            await performRefresh()
                        }
                    } else {
                        Color.clear
                    }
                } else {
                    historyList(items: items, receivedTotals: receivedTotals)
                }
            }
            .navigationTitle("History")
            .onAppear { isListOnScreen = true }
            .onDisappear { isListOnScreen = false }
            .toolbar {
                // Search left of Filter — same trailing action order as Android.
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button {
                        toggleSearch()
                    } label: {
                        Image(systemName: "magnifyingglass")
                            .font(.body.weight(.medium))
                    }
                    .accessibilityLabel(isSearchPresented ? "Hide search" : "Search history")

                    Menu {
                        Picker("Filter", selection: $filter) {
                            ForEach(FilterMode.allCases) { mode in
                                Text(mode.label).tag(mode)
                            }
                        }
                    } label: {
                        Image(systemName: filter == .all
                              ? "line.3.horizontal.decrease"
                              : "line.3.horizontal.decrease.circle.fill")
                            .font(.body.weight(.medium))
                    }
                    .accessibilityLabel("Filter transactions")
                    .accessibilityValue(filter.label)
                }
            }
            // Mount `.searchable` only while searching (see `isSearchMounted`).
            .modifier(HistorySearchMount(
                isMounted: isSearchMounted,
                text: $searchText,
                isPresented: $isSearchPresented,
                isFocused: $isSearchFocused
            ))
            .onChange(of: filter) { _, _ in
                visibleCount = pageStep
                scrollResetToken &+= 1
                HapticFeedback.selection()
            }
            .onChange(of: searchText) { _, _ in
                visibleCount = pageStep
            }
            .onChange(of: isSearchPresented) { _, presented in
                if presented {
                    isSearchFocused = true
                } else {
                    searchText = ""
                    visibleCount = pageStep
                    // Unmount immediately so we never land on the inactive
                    // drawer-under-title state (that flash is what made the
                    // large title flicker on dismiss).
                    isSearchMounted = false
                }
            }
            // Receipts push as pages on this tab's stack, with Back and the
            // edge swipe, as Settings and a mint's page do.
            .navigationDestination(item: $openReceipt) { receipt in
                ActivityReceiptPage(receipt: receipt)
            }
            .backdropSheet(item: $requestPendingDeletion) { request in
                ActionConfirmationSheet(
                    title: "Remove from history?",
                    message: "Only this request is removed from history. Payments already received stay in your wallet. The QR code and any pending payment routing remain valid, so the request can still receive payments.",
                    actionLabel: "Remove",
                    destructive: true
                ) {
                    requestStore.delete(id: request.id)
                }
            }
            .backdropSheet(item: $receiveTokenPendingDeletion) { transaction in
                ActionConfirmationSheet(
                    title: "Remove unclaimed ecash?",
                    message: "This ecash has not been claimed. Removing it discards the token. You will need the token again to claim it.",
                    actionLabel: "Remove",
                    destructive: true
                ) {
                    walletManager.removePendingReceiveToken(tokenId: transaction.id)
                    Task { await walletManager.loadTransactions(includeRemoteObservations: false) }
                }
            }
            .task(id: walletManager.isRuntimeReady) {
                guard walletManager.isRuntimeReady else { return }
                // Show the current local ledger immediately without waiting on
                // block-explorer or mint HTTP calls, then refresh on-chain
                // observations and pending quotes in the background.
                await walletManager.loadTransactions(includeRemoteObservations: false)
                didInitialLoad = true
                await walletManager.refreshOnchainDepositObservations()
                await walletManager.syncPendingMintQuotesIfStale()
                await walletManager.syncPendingMeltQuotes()
            }
            .onReceive(NotificationCenter.default.publisher(for: .cashuTransactionsUpdated)) { _ in
                visibleCount = min(visibleCount, max(pageStep, filteredItems.count))
            }
        }
        // Hosts the Remove confirmations' blur; receipts no longer need one.
        .bottomSheetBackdropHost()
        .accessibilityIdentifier("history-screen")
    }

    // MARK: - History List

    /// Pushes a row's page once its stored quote is read. A read that lands
    /// after a later tap, or after the list has left the screen (another
    /// tab, a page pushed over it), opens nothing.
    private func open(_ resolve: (@escaping (ActivityReceipt) -> Void) -> Void) {
        openGeneration &+= 1
        let generation = openGeneration
        resolve { receipt in
            guard generation == openGeneration, isListOnScreen else { return }
            openReceipt = receipt
        }
    }

    private func toggleSearch() {
        if isSearchPresented || isSearchMounted {
            isSearchFocused = false
            isSearchPresented = false
        } else {
            // Present before mount so searchable appears already active —
            // search takes over the top; no inactive bar under the title.
            isSearchPresented = true
            isSearchMounted = true
        }
    }

    private func historyList(
        items: [HistoryItem],
        receivedTotals: [String: UInt64]
    ) -> some View {
        let visible = Array(items.prefix(visibleCount))
        let sections = sectionsWithOffsets(for: visible)
        return ScrollViewReader { proxy in
            // A `List` (not a hand-built ScrollView) is what `.searchable` and
            // `.refreshable` are designed to coordinate with — it owns the
            // UISearchController/refresh-control plumbing so pull-to-refresh
            // stays stable while search is presented. Section headers stay as
            // plain rows (not `Section` headers) to keep them non-pinned, and
            // native separators are hidden so activity rows flow on the canvas.
            List {
                ForEach(sections, id: \.group.title) { entry in
                    sectionHeader(entry.group.title)
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .listRowSeparator(.hidden)
                        .listRowBackground(Color.clear)

                    ForEach(Array(entry.group.items.enumerated()), id: \.element.id) { index, item in
                        let globalIndex = entry.startIndex + index
                        VStack(spacing: 0) {
                            row(for: item, receivedTotals: receivedTotals)
                        }
                        .id(item.id)
                        .onAppear {
                            if globalIndex >= visibleCount - prefetchLead {
                                extendWindow()
                            }
                        }
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .listRowSeparator(.hidden)
                        .listRowBackground(Color.clear)
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .contentMargins(.bottom, 32, for: .scrollContent)
            // A payment landing while History shows plays the system list
            // insertion: rows below glide down, the new row fades in where it
            // sits. Keyed on the wallet's timeline only, so filter and search
            // changes keep their own behaviour; the first load stays still.
            // Reduce motion: rows change in place, nothing moves.
            .animation(
                didInitialLoad && !reduceMotion ? .smooth(duration: 0.4) : nil,
                value: timelineKey
            )
            .refreshable {
                await performRefresh()
            }
            .onChange(of: scrollResetToken) { _, _ in
                if let firstId = visible.first?.id {
                    if reduceMotion {
                        proxy.scrollTo(firstId, anchor: .top)
                    } else {
                        withAnimation(CashuMotion.flip) {
                            proxy.scrollTo(firstId, anchor: .top)
                        }
                    }
                }
            }
        }
    }

    private func performRefresh() async {
        // Run in an unstructured task so that if syncPendingMintQuotes(force: true)
        // causes the empty-state ScrollView to be replaced by historyList (cancelling
        // its .refreshable), checkAllPendingTokens() still completes. Saga recovery
        // already runs inside syncPendingMintQuotes(force: true).
        let task = Task { @MainActor in
            await walletManager.syncPendingMintQuotes(force: true)
            await walletManager.checkAllPendingTokens()
            await rails.refreshOnchain()
        }
        await task.value
    }

    private func extendWindow() {
        let items = filteredItems
        guard visibleCount < items.count else { return }
        visibleCount = min(visibleCount + pageStep, items.count)
    }

    private func sectionHeader(_ title: String) -> some View {
        Text(title)
            .cashuText(.overline)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 4)
            .padding(.top, 16)
            .padding(.bottom, 8)
    }

    @ViewBuilder
    private func row(
        for item: HistoryItem,
        receivedTotals: [String: UInt64]
    ) -> some View {
        switch item {
        case .transaction(let tx):
            transactionRow(transaction: tx)
        case .request(let req, let activity):
            cashuRequestRow(
                request: req,
                activity: activity,
                receivedAmount: receivedTotals[req.id] ?? 0
            )
        }
    }

    private struct SectionWithOffset {
        let group: HistoryGroup
        let startIndex: Int
    }

    /// groupedSections paired with a running row offset, so each row can be
    /// assigned a continuous "global index" for the entrance stagger.
    private func sectionsWithOffsets(for items: [HistoryItem]) -> [SectionWithOffset] {
        var result: [SectionWithOffset] = []
        var offset = 0
        for g in groupedSections(for: items) {
            result.append(.init(group: g, startIndex: offset))
            offset += g.items.count
        }
        return result
    }

    // MARK: - Grouping

    private struct HistoryGroup {
        let title: String
        let items: [HistoryItem]
    }

    private func groupedSections(for items: [HistoryItem]) -> [HistoryGroup] {
        guard !items.isEmpty else { return [] }

        let calendar = Calendar.current
        let now = Date()
        let startOfToday = calendar.startOfDay(for: now)
        let startOfYesterday = calendar.date(byAdding: .day, value: -1, to: startOfToday) ?? startOfToday
        let startOfThisWeek = calendar.dateInterval(of: .weekOfYear, for: now)?.start ?? startOfYesterday
        let startOfThisMonth = calendar.dateInterval(of: .month, for: now)?.start ?? startOfThisWeek

        var today: [HistoryItem] = []
        var yesterday: [HistoryItem] = []
        var thisWeek: [HistoryItem] = []
        var thisMonth: [HistoryItem] = []
        var earlier: [HistoryItem] = []

        for item in items {
            let d = item.date
            if d >= startOfToday {
                today.append(item)
            } else if d >= startOfYesterday {
                yesterday.append(item)
            } else if d >= startOfThisWeek {
                thisWeek.append(item)
            } else if d >= startOfThisMonth {
                thisMonth.append(item)
            } else {
                earlier.append(item)
            }
        }

        var groups: [HistoryGroup] = []
        if !today.isEmpty     { groups.append(.init(title: "Today",      items: today)) }
        if !yesterday.isEmpty { groups.append(.init(title: "Yesterday",  items: yesterday)) }
        if !thisWeek.isEmpty  { groups.append(.init(title: "This Week",  items: thisWeek)) }
        if !thisMonth.isEmpty { groups.append(.init(title: "This Month", items: thisMonth)) }
        if !earlier.isEmpty   { groups.append(.init(title: "Earlier",    items: earlier)) }
        return groups
    }

    // MARK: - Computed Properties

    /// Identity and order of everything the wallet put on the timeline,
    /// before filter and search.
    private var timelineKey: [String] {
        allTransactions.map(\.id)
            + requestStore.requests.map { "\($0.id)/\($0.receivedPayments.count)" }
    }

    /// Ecash and on-chain rail rows, newest first.
    private var allTransactions: [WalletTransaction] {
        rails.mergedTransactions(walletManager.transactions)
    }

    /// Set of CDK transaction ids that are claimed by some Cashu Request.
    /// These are suppressed from the timeline because the request row
    /// represents the same money event.
    private var requestClaimedTxIds: Set<String> {
        Set(requestStore.requests.flatMap { $0.receivedPayments.map(\.transactionId) })
    }

    /// Precomputed map of each Cashu Request id to the sum of attached
    /// wallet-transaction amounts in a single O(T + R) pass.
    private var receivedTotalByRequestID: [String: UInt64] {
        Self.receivedTotalsByRequestID(
            requests: requestStore.requests,
            transactions: walletManager.transactions
        )
    }

    static func receivedTotalsByRequestID(
        requests: [CashuRequest],
        transactions: [WalletTransaction]
    ) -> [String: UInt64] {
        guard !requests.isEmpty, !transactions.isEmpty else { return [:] }
        var amountByTxID: [String: UInt64] = [:]
        amountByTxID.reserveCapacity(transactions.count)
        for tx in transactions {
            amountByTxID[tx.id, default: 0] += tx.amount
        }

        var totals: [String: UInt64] = [:]
        totals.reserveCapacity(requests.count)
        for request in requests {
            guard !request.receivedPayments.isEmpty else { continue }
            var seenTxIDs = Set<String>()
            var total: UInt64 = 0
            for payment in request.receivedPayments where seenTxIDs.insert(payment.transactionId).inserted {
                total += amountByTxID[payment.transactionId] ?? 0
            }
            totals[request.id] = total
        }
        return totals
    }

    /// Surviving transactions (not claimed by any Cashu Request) merged with
    /// every Cashu Request, then filtered by toolbar mode and search text.
    private var filteredItems: [HistoryItem] {
        filteredItems(receivedTotals: receivedTotalByRequestID)
    }

    private func filteredItems(receivedTotals: [String: UInt64]) -> [HistoryItem] {
        let claimed = requestClaimedTxIds
        let txItems: [HistoryItem] = allTransactions
            .filter { !claimed.contains($0.id) }
            .filter { matchesFilter(transaction: $0) }
            .map(HistoryItem.transaction)

        let transactionDates = Dictionary(
            walletManager.transactions.map { ($0.id, $0.date) },
            uniquingKeysWith: { first, _ in first }
        )
        let reqItems: [HistoryItem] = requestStore.requests
            .filter { matchesFilter(request: $0) }
            .map { .request($0, activity: $0.lastActivityAt(transactionDates: transactionDates)) }

        let combined = (txItems + reqItems).sorted { $0.date > $1.date }
        guard !searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return combined
        }
        return combined.filter { matchesSearch($0, receivedTotals: receivedTotals) }
    }

    private func matchesFilter(transaction: WalletTransaction) -> Bool {
        switch filter {
        case .all:       return true
        case .pending:   return transaction.status == .pending
        case .completed: return transaction.status == .completed
        }
    }

    private func matchesFilter(request: CashuRequest) -> Bool {
        switch filter {
        case .all:       return true
        case .pending:   return request.receivedPayments.isEmpty
        case .completed: return !request.receivedPayments.isEmpty
        }
    }

    private func matchesSearch(_ item: HistoryItem, receivedTotals: [String: UInt64]) -> Bool {
        switch item {
        case .transaction(let tx):
            return HistorySearch.matches(query: searchText, transaction: tx, mints: walletManager.mints)
        case .request(let req, _):
            return HistorySearch.matches(
                query: searchText,
                request: req,
                receivedTotal: receivedTotals[req.id] ?? 0
            )
        }
    }

    // MARK: - Empty State

    nonisolated static func showsEmptyState(
        didInitialLoad: Bool,
        hasLoadedTransactions: Bool
    ) -> Bool {
        didInitialLoad || hasLoadedTransactions
    }

    @ViewBuilder
    private var emptyStateView: some View {
        if !searchText.isEmpty {
            NativeEmptyState(
                title: "No Results",
                systemImage: "magnifyingglass",
                description: "No activity matches \"\(searchText)\"."
            )
        } else if filter != .all {
            NativeEmptyState(
                title: "Nothing Here",
                systemImage: "line.3.horizontal.decrease.circle",
                description: "No transactions match this filter."
            )
        } else {
            // Shares the Wallet empty state's size + centered placement (one
            // component), but keeps its own clock icon and history-specific
            // copy so the two screens read as deliberate siblings, not
            // accidental duplicates.
            NativeEmptyState(
                title: "No Activity Yet",
                systemImage: "clock.arrow.circlepath",
                description: "Your first payment will show up here."
            )
        }
    }

    // MARK: - Cashu Request Row

    private func cashuRequestRow(
        request: CashuRequest,
        activity: Date,
        receivedAmount: UInt64
    ) -> some View {
        let isReceived = !request.receivedPayments.isEmpty
        return Button {
            HapticFeedback.selection()
            isSearchFocused = false
            open { ActivityReceipt.open(request, in: walletManager, then: $0) }
        } label: {
            // The transaction rows' layout (`TransactionRowView`): beside the
            // title the amount and time are never cut short and the title
            // gives way; at the accessibility sizes the amount moves under
            // the time, at the start.
            Group {
                if typeSize.isAccessibilitySize {
                    HStack(alignment: .top, spacing: 14) {
                        TransactionIcon(direction: .incoming)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(request.displayTitle)
                                .font(.body.weight(.medium))
                                .lineLimit(2)
                            Text(TransactionRowView.formatRelativeDate(activity))
                                .cashuText(.metadata)
                                .foregroundStyle(.secondary)
                            CashuRequestAmountColumn(
                                request: request,
                                received: isReceived,
                                receivedAmount: receivedAmount,
                                isStacked: true
                            )
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                    HStack(spacing: 14) {
                        TransactionIcon(direction: .incoming)

                        VStack(alignment: .leading, spacing: 4) {
                            Text(request.displayTitle)
                                .font(.body.weight(.medium))
                                .lineLimit(1)

                            Text(TransactionRowView.formatRelativeDate(activity))
                                .cashuText(.metadata)
                                .foregroundStyle(.secondary)
                        }

                        Spacer(minLength: 8)

                        CashuRequestAmountColumn(
                            request: request,
                            received: isReceived,
                            receivedAmount: receivedAmount
                        )
                        .fixedSize()
                        .layoutPriority(1)
                    }
                }
            }
            .padding(.horizontal, rowHorizontalPadding)
            .padding(.vertical, rowVerticalPadding)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(
            cashuRequestAccessibilityLabel(
                request: request,
                received: isReceived,
                receivedAmount: receivedAmount
            )
        )
        .accessibilityHint("Opens request details")
        // A full swipe asks to remove; the confirmation that follows is
        // what removes.
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button {
                requestPendingDeletion = request
            } label: {
                Label("Remove", systemImage: "trash")
            }
            .tint(.red)
        }
    }

    private func cashuRequestAccessibilityLabel(
        request: CashuRequest,
        received: Bool,
        receivedAmount: UInt64
    ) -> String {
        let amount = received ? receivedAmount : (request.amount ?? 0)
        let amountPart: String
        if amount == 0 {
            amountPart = "any amount"
        } else if settings.hideBalances {
            amountPart = AmountFormatter.hiddenRowAmountAccessibility
        } else {
            let display = AmountFormatter.displayMintUnitAmount(
                amount: amount,
                unit: request.unit,
                preferredPrimary: settings.homeBalancePrimary,
                showFiat: settings.showFiatBalance,
                btcPrice: priceService.btcPriceUSD,
                currencyCode: settings.bitcoinPriceCurrency,
                useBitcoinSymbol: settings.useBitcoinSymbol
            )
            amountPart = [display.primary, display.secondary]
                .compactMap { $0 }
                .joined(separator: ", ")
        }
        return "\(request.displayTitle), \(amountPart), \(received ? "received" : "waiting for payment"), \(TransactionRowView.formatRelativeDate(request.createdAt))"
    }

    // MARK: - Transaction Row

    private func transactionRow(transaction: WalletTransaction) -> some View {
        TransactionRowView(
            transaction: transaction,
            mints: walletManager.mints,
            horizontalPadding: rowHorizontalPadding,
            verticalPadding: rowVerticalPadding,
            accessibilityHint: transaction.isPendingReceiveToken ? "Opens receive review" : "Opens transaction details"
        ) {
            HapticFeedback.selection()
            isSearchFocused = false
            open { ActivityReceipt.open(transaction, in: walletManager, then: $0) }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if transaction.isPendingReceiveToken {
                Button {
                    receiveTokenPendingDeletion = transaction
                } label: {
                    Label("Remove", systemImage: "trash")
                }
                .tint(.red)
            }
        }
    }


}

/// History search matching, extracted from HistoryView so it is unit-testable.
/// Title and memo match case-insensitively; amounts match as substrings of the
/// raw value (Android `unifiedFiltered` parity — memos included for both
/// transactions and Cashu Requests).
enum HistorySearch {
    /// `mints` names a transfer's destination in its title, so a transfer is
    /// found by the mint it went to as well as by "transfer".
    static func matches(query: String, transaction: WalletTransaction, mints: [MintInfo] = []) -> Bool {
        let query = normalized(query)
        guard !query.isEmpty else { return true }
        if transaction.displayTitle(mints: mints).lowercased().contains(query) { return true }
        // "Payment failed" doesn't name its rail, so the rail still finds it.
        if transaction.status == .failed, railName(transaction.kind).contains(query) { return true }
        if !transaction.isUnfundedAddress, "\(transaction.amount)".contains(query) { return true }
        if let memo = transaction.displayDescription, memo.lowercased().contains(query) { return true }
        return false
    }

    static func matches(query: String, request: CashuRequest, receivedTotal: UInt64) -> Bool {
        let query = normalized(query)
        guard !query.isEmpty else { return true }
        if request.displayTitle.lowercased().contains(query) { return true }
        if let amount = request.amount, "\(amount)".contains(query) { return true }
        if receivedTotal > 0, "\(receivedTotal)".contains(query) { return true }
        if let memo = request.displayDescription, memo.lowercased().contains(query) { return true }
        return false
    }

    private static func railName(_ kind: WalletTransaction.TransactionKind) -> String {
        switch kind {
        case .ecash: return "ecash"
        case .lightning: return "lightning"
        case .onchain: return "bitcoin"
        }
    }

    private static func normalized(_ query: String) -> String {
        query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }
}

/// Mounts system `.searchable` only while History search is active. Keeping it
/// permanently attached parks an inactive drawer under the large title; mounting
/// with `isPresented == true` already set lets search take over the top chrome
/// without that idle bar.
private struct HistorySearchMount: ViewModifier {
    let isMounted: Bool
    @Binding var text: String
    @Binding var isPresented: Bool
    var isFocused: FocusState<Bool>.Binding

    @ViewBuilder
    func body(content: Content) -> some View {
        if isMounted {
            content
                .searchable(text: $text, isPresented: $isPresented, prompt: "Search history")
                .searchFocused(isFocused)
        } else {
            content
        }
    }
}

#if DEBUG
#Preview {
    HistoryView()
        .environmentObject(WalletManager())
        .environmentObject(PaymentRailRegistry.preview())
}
#endif
