import SwiftUI

struct TransactionDetailView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject var walletManager: WalletManager
    /// Snapshot at open; [transaction] prefers the live wallet row so a
    /// successful open-check can flip Pending → Completed without dismissing.
    private let seed: WalletTransaction
    @ObservedObject var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared

    @State private var claimReceiveToken: PendingReceiveToken?
    /// Details or Manage pending ecash, pushed onto this page's stack. One
    /// destination for both: a second `navigationDestination(isPresented:)`
    /// on the same view never pushed.
    @State private var nestedPage: NestedPage?
    @State private var isRecoveringSend = false
    @State private var showShareSheet = false
    @State private var isCheckingClaim = false
    @State private var manualClaimCheckResult: PendingTokenClaimCheckResult?
    @State private var manualClaimCheckTask: Task<Void, Never>?

    init(transaction: WalletTransaction) {
        self.seed = transaction
    }

    /// Live row from the wallet when present; falls back to the open-time seed.
    /// After a mint, CDK replaces the pending quote-id row with a new transaction
    /// id that still carries `quoteId` — follow that so status flips in place.
    private var transaction: WalletTransaction {
        walletManager.transactions.liveDetail(
            openId: seed.id,
            openQuoteId: seed.quoteId ?? seed.id
        ) ?? seed
    }

    /// Returns the content to display as a QR code.
    private var qrContent: String? {
        if let token = transaction.token { return token }
        if let invoice = transaction.invoice { return invoice }
        return nil
    }

    /// Content for the bottom Copy button. Unlike `qrContent`, this also covers a
    /// *settled* ecash token as a copyable receipt — the string is a record of
    /// what was received/sent even though its proofs are spent. QR and Share stay
    /// gated on `showsQR` so the app never re-presents a spent token as a
    /// scannable/shareable payment artifact; only the passive Copy is extended.
    /// See DESIGN.md → the settled-ecash receipt carve-out.
    private var copyableContent: String? {
        if showsQR { return qrContent }
        if transaction.kind == .ecash, let token = transaction.token { return token }
        return nil
    }

    /// A pending (unclaimed) sent token offers a one-off status probe when
    /// automatic checks are disabled. CDK tracks the lifecycle; the app only
    /// triggers `checkSendStatus` for the row's saga.
    private var offersManualClaimCheck: Bool {
        shouldOfferManualClaimCheck(
            automaticChecksEnabled: settings.checkSentTokens,
            transaction: transaction
        )
    }

    private var showsQR: Bool { transaction.hasActionablePaymentCode }

    // Keep the opening identity through settlement so a row update cannot
    // cancel balance/history reconciliation midway through its final tick.
    private var monitoredQuoteID: String? {
        scenePhase == .active && walletManager.isRuntimeReady
            ? seed.mintQuoteIdForStatusRefresh : nil
    }

    private var qrContentTypeLabel: String {
        switch transaction.kind {
        case .ecash:     return "token"
        case .lightning: return "request"
        case .onchain:   return "address"
        }
    }

    private var qrContentAccessibilityLabel: String {
        switch transaction.kind {
        case .ecash:     return "ecash token"
        case .lightning: return "payment request"
        case .onchain:   return "Bitcoin address"
        }
    }

    /// A pending send can still be checked or reclaimed from Send's recovery
    /// screen.
    private var offersSendRecovery: Bool {
        transaction.kind == .ecash && transaction.type == .outgoing && transaction.status == .pending
            && transaction.sagaId != nil && transaction.mintUrl != nil
    }

    /// A page on Home's or History's stack. The facts scroll; the actions stay
    /// pinned under them, so Copy never scrolls away. A live request opens
    /// as `ReceiveLightningView` instead (see `ActivityReceipt`).
    var body: some View {
        ActivityDetailPage(
            title: transaction.displayTitle(mints: walletManager.mints),
            onShare: showsQR ? { showShareSheet = true } : nil
        ) {
            // The QR keeps its full size, even above a description; the
            // page scrolls instead.
            ScrollView {
                VStack(spacing: 16) {
                    heroSlot(qrSize: 280)
                    receiptDetails
                }
                .padding(.horizontal)
                .padding(.bottom, 16)
            }
            .scrollBounceBehavior(.basedOnSize)
            .activityPageFooter(isPresent: hasReceiptActions) {
                receiptActions
                    .padding(.horizontal)
                    .padding(.top, 12)
                    .padding(.bottom, 16)
            }
            .navigationDestination(item: $nestedPage) { page in
                switch page {
                case .details:
                    TransactionTechnicalDetailsView(transaction: transaction)
                        .environment(\.isActivityPage, true)
                case .recovery:
                    // Send's recovery screen. Back returns here, and is
                    // hidden while it works.
                    recoveryPage
                }
            }
            .sheet(isPresented: $showShareSheet) {
                if let token = transaction.token {
                    CashuTokenShareSheet(token: token)
                } else if let invoice = transaction.invoice {
                    ShareSheet(items: [invoice])
                }
            }
            // No cancel on disappear: Details and Pending Ecash push over the
            // receipt, and a status check started here still finishes and
            // shows its answer when the person comes back.
        }
        .task(id: monitoredQuoteID) {
            guard let quoteID = monitoredQuoteID else { return }
            if seed.monitorsMintQuoteWhileOpen {
                await walletManager.monitorDisplayedMintQuote(quoteID: quoteID, homeHaptic: true)
            } else {
                // Expired receipts still get a final late-payment recovery check.
                await walletManager.refreshPendingMintQuote(quoteId: quoteID)
            }
        }
        .fullScreenCover(item: $claimReceiveToken) { pending in
            ReceiveTokenDetailView(
                tokenString: pending.token,
                onComplete: {
                    claimReceiveToken = nil
                    dismiss()
                },
                claim: { try await walletManager.claimPendingReceiveToken(pending) }
            )
            .environmentObject(walletManager)
        }
    }

    private enum NestedPage: Hashable {
        case details, recovery
    }

    @ViewBuilder
    private var recoveryPage: some View {
        if let mintURL = seed.mintUrl, let operationID = seed.sagaId {
            PendingSendRecoveryView(
                recovery: PendingSendRecovery(mintURL: mintURL, unit: seed.unit, operationIDs: [operationID]),
                showsHeading: false,
                onDone: { nestedPage = nil },
                onWorkingChanged: { isRecoveringSend = $0 }
            )
            .navigationBarBackButtonHidden(isRecoveringSend)
            // The same title as Android's page; the screen drops its own
            // heading here so the title isn't said twice.
            .navigationTitle("Pending Ecash")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            // Send's own surface, not the receipt's sheet fills.
            .environment(\.bottomSheetSurfaceStyle, .glass)
        }
    }

    // MARK: - Subviews

    private var receiptDetails: some View {
        VStack(spacing: 16) {
            // Receipt amounts use the same primary/secondary ordering
            // as Home and History. The glyph above carries state colour.
            // An unfunded deposit address has no amount to show yet.
            if !transaction.isUnfundedAddress {
                VStack(spacing: 4) {
                    TransactionReceiptAmountPair(
                        transaction: transaction,
                        role: showsQR ? .amountCompact : .amountConfirm,
                        preferredPrimary: settings.homeBalancePrimary,
                        showFiat: settings.showFiatBalance,
                        btcPrice: priceService.btcPriceUSD,
                        currencyCode: settings.bitcoinPriceCurrency,
                        useBitcoinSymbol: settings.useBitcoinSymbol
                    )
                    // A deposit on its way says what it is waiting on under its
                    // amount, as the Receive sheet does.
                    if let deposit = pendingDeposit {
                        OnchainDepositProgress(
                            status: deposit,
                            requiredConfirmations: requiredConfirmations
                        )
                        .accessibilityIdentifier("cashu.history.onchain-deposit")
                    }
                }
                .task(id: pendingDeposit != nil) {
                    guard pendingDeposit != nil, let mintURL = transaction.mintUrl else { return }
                    await walletManager.refreshOnchainConfirmations(mintURL: mintURL)
                }
                .padding(.top, heroSlotIsEmpty ? 16 : 0)
            }

            VStack(spacing: 0) {
                // What happened and when, which mint holds the money, and what
                // the payment was for. Identifiers and proofs are on Details.
                DetailLines {
                    // An address still on show says which one it is.
                    if showsQR, transaction.kind == .onchain, transaction.type == .incoming,
                       let address = transaction.invoice.map(PaymentRequestDecoder.middleTruncated) {
                        DetailLine(address, spoken: "Address, \(address)")
                    }
                    DetailLine(DetailWords.receipt(transaction, on: DetailWords.date(transaction.date)))
                    ForEach(partyLines, id: \.self) { DetailLine($0) }
                    if transaction.descriptionHash == nil, let description = transaction.displayDescription {
                        DetailQuote(description)
                    }
                }
                .padding(.top, transaction.isUnfundedAddress && heroSlotIsEmpty ? 16 : 0)

                DetailChips {
                    // A way into Send's recovery screen, so it sits with
                    // Details as something that opens, not with the commits
                    // under the receipt.
                    if offersSendRecovery {
                        DetailChip(
                            title: "Manage",
                            symbol: "arrow.uturn.backward",
                            spokenTitle: "Manage pending ecash",
                            hint: "Opens the pending ecash screen"
                        ) {
                            HapticFeedback.selection()
                            nestedPage = .recovery
                        }
                        .accessibilityIdentifier("cashu.history.manage-pending-send")
                    }
                    if let explorerURL = onchainExplorerURL {
                        DetailLinkChip.explorer(explorerURL)
                    }
                    DetailChip.details {
                        HapticFeedback.selection()
                        nestedPage = .details
                    }
                }
                .padding(.top, DetailLineMetrics.chipsGap)

                // The answer to Check Status: last, so nothing above it moves
                // when it arrives.
                DetailNotes {
                    if offersManualClaimCheck {
                        switch manualClaimCheckResult {
                        case .notClaimed:
                            InlineNotice(
                                message: "This token has not been claimed yet.",
                                title: "Status checked",
                                severity: .info
                            )
                        case .failed(let message):
                            InlineNotice(
                                message: message.text,
                                title: "Couldn't check status",
                                severity: message.severity
                            )
                        case .claimed, nil:
                            EmptyView()
                        }
                    }
                }
            }
        }
    }

    /// Which mint the money left or reached, with the fee, and the address an
    /// on-chain payment went to. Both ends of a transfer are the person's own
    /// mints.
    private var partyLines: [String] {
        func name(_ url: String) -> String { MintInfo.displayName(for: url, in: walletManager.mints) }
        let address = transaction.kind == .onchain
            ? transaction.invoice.map(PaymentRequestDecoder.middleTruncated) : nil
        if let transfer = transaction.transfer {
            return DetailWords.parties(
                to: name(transfer.destinationMintURL),
                from: name(transfer.sourceMintURL),
                fee: fee
            )
        }
        let mint = transaction.mintUrl.map(name)
        return transaction.type == .incoming
            ? DetailWords.parties(to: mint, fee: fee)
            : DetailWords.parties(to: address, from: mint, fee: fee)
    }

    private var fee: DetailFee? {
        guard transaction.fee > 0 else { return nil }
        let text = CurrencyRegistry.isSatoshiUnit(transaction.unit)
            ? AmountFormatter.sats(transaction.fee, useBitcoinSymbol: settings.useBitcoinSymbol)
            : CurrencyAmount(
                value: transaction.fee,
                currency: CurrencyRegistry.currency(forMintUnit: transaction.unit)
            ).formatted()
        // Money that left a mint over Lightning or Bitcoin paid the network;
        // anything else is what the mint charged.
        return .amount(text, isNetwork: transaction.kind != .ecash && transaction.type == .outgoing)
    }

    /// The stage of an incoming deposit that has been seen but not added yet.
    private var pendingDeposit: OnchainDepositStatus? {
        guard transaction.isPendingOnchainDeposit,
              let deposit = transaction.onchainDeposit, deposit.isSeen else { return nil }
        return deposit
    }

    private var requiredConfirmations: Int? {
        guard let mintUrl = transaction.mintUrl else { return nil }
        let normalized = MintURLIdentity.normalized(mintUrl)
        return walletManager.mints.first { MintURLIdentity.normalized($0.url) == normalized }?
            .onchainMintConfirmations
    }

    private func retryDeposit() {
        guard let quoteID = transaction.mintQuoteIdForStatusRefresh else { return }
        HapticFeedback.selection()
        Task { await walletManager.refreshPendingMintQuote(quoteId: quoteID, force: true) }
    }

    private var hasReceiptActions: Bool {
        offersManualClaimCheck || copyableContent != nil || pendingReceive != nil
            || pendingDeposit?.needsAttention == true
    }

    @ViewBuilder
    private var receiptActions: some View {
        if hasReceiptActions {
            VStack(spacing: 12) {
                if pendingDeposit?.needsAttention == true {
                    Button("Retry Now", action: retryDeposit)
                        .flatSheetSecondaryButton()
                        .accessibilityHint("Tries to add the payment to your wallet again")
                }
                if let pending = pendingReceive {
                    Button("Receive") { claimReceiveToken = pending }
                        .glassButton()
                }
                if let content = copyableContent {
                    Button(action: { copyContent(content) }) {
                        Text("Copy")
                    }
                    .flatSheetSecondaryButton()
                    .accessibilityLabel("Copy \(qrContentTypeLabel)")
                    .accessibilityHint("Copies the \(qrContentAccessibilityLabel) to clipboard")
                }

                if offersManualClaimCheck {
                    Button(action: { startManualClaimCheck() }) {
                        // Holds the label's size while the spinner stands in,
                        // so the buttons above don't move.
                        LoadingButtonLabel(title: "Check Status", isLoading: isCheckingClaim)
                    }
                    // A helper on a token already sent, quiet as on Send's
                    // own token screen.
                    .flatSheetSecondaryButton()
                    .disabled(isCheckingClaim)
                    .accessibilityIdentifier("cashu.history.check-token-status")
                    .accessibilityLabel(isCheckingClaim ? "Checking claim status" : "Check Status")
                    .accessibilityInputLabels(["Check Status"])
                }
            }
        }
    }


    private var pendingReceive: PendingReceiveToken? {
        guard transaction.isPendingReceiveToken, transaction.status == .pending else { return nil }
        return walletManager.pendingReceiveTokens.first { $0.tokenId == transaction.id }
    }

    /// The hero above the amount. An actionable request shows its QR; otherwise a
    /// state glyph bounces in on open — green check (completed) / red X (failed),
    /// same size as the payment-success screen. A pending, no-QR tx shows nothing.
    @ViewBuilder
    private func heroSlot(qrSize: CGFloat) -> some View {
        if showsQR, let content = qrContent {
            PaymentCodeCard(
                content: content, size: qrSize, staticOnly: transaction.kind != .ecash,
                onCopy: { copyContent(content) },
                onShare: { showShareSheet = true }
            )
            .accessibilityIdentifier("cashu.history.payment-code")
        } else if transaction.status == .completed {
            // Static glyph — no `.symbolEffect(.bounce)`. This is historical review
            // (a detail screen re-opened often), not the live payment-received moment
            // that owns the bounce (DESIGN.md §6). The status already happened.
            // Match the received-amount green on Home and History.
            Image(systemName: "checkmark.circle.fill")
                .font(.statusGlyph)
                .foregroundStyle(.green)
                .padding(.top, 16)
                .accessibilityLabel("Completed")
        } else if transaction.showsFailure {
            Image(systemName: "xmark.circle.fill")
                .font(.statusGlyph)
                .foregroundStyle(ErrorSeverity.error.foreground)
                .padding(.top, 16)
                .accessibilityLabel("Failed")
        }
    }

    /// True when the hero renders nothing (a no-QR transaction still pending, or
    /// an expired invoice — deliberately quiet, no glyph), so the amount gets top
    /// breathing room instead of butting against the nav bar.
    private var heroSlotIsEmpty: Bool {
        // A reclaimed send has no glyph either: it neither failed nor paid.
        !showsQR && (transaction.isUnsettled || transaction.isReclaimedEcash)
    }

    // MARK: - Helpers

    private var onchainExplorerURL: URL? {
        guard transaction.kind == .onchain else { return nil }
        if let txid = transaction.preimage {
            return OnchainExplorer.transactionWebURL(
                for: txid,
                address: transaction.invoice,
                mintURL: transaction.mintUrl
            )
        }
        guard let address = transaction.invoice else { return nil }
        return OnchainExplorer.addressWebURL(for: address, mintURL: transaction.mintUrl)
    }

    // MARK: - Actions

    private func copyContent(_ content: String) {
        Clipboard.copy(content, confirmation: "Copied \(qrContentAccessibilityLabel)")
    }

    private func startManualClaimCheck() {
        manualClaimCheckTask?.cancel()
        manualClaimCheckTask = Task {
            // The last result stays on screen until the new one replaces it,
            // so the line doesn't vanish and come back while the check runs.
            // The answer is announced every time, so VoiceOver hears it even
            // when the text is unchanged.
            isCheckingClaim = true
            defer { isCheckingClaim = false }

            do {
                let outcome = try await runPendingTokenClaimCheck {
                    try await walletManager.checkPendingTokenStatus(transaction: transaction)
                }
                guard !Task.isCancelled else { return }

                manualClaimCheckResult = outcome
                announceClaimCheckResult(outcome)
            } catch is CancellationError {
                return
            } catch {
                return
            }
        }
    }

    private func announceClaimCheckResult(_ outcome: PendingTokenClaimCheckResult) {
        let announcement: String
        switch outcome {
        case .claimed:
            announcement = "Token claimed."
        case .notClaimed:
            announcement = "Status checked. This token has not been claimed yet."
        case .failed(let message):
            announcement = "Couldn't check status. \(message.text)"
        }
        // High priority, so a result the same as the last one is still spoken
        // rather than dropped behind the button's own change of label.
        var spoken = AttributedString(announcement)
        spoken.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(spoken).post()
    }
}

/// A receipt follows the same amount hierarchy selected from the Home balance.
/// It remains a static display rather than an independent entry-mode control.
struct TransactionReceiptAmountPair: View {
    let transaction: WalletTransaction
    let role: CashuTextRole
    let preferredPrimary: AmountDisplayPrimary
    let showFiat: Bool
    let btcPrice: Double?
    let currencyCode: String
    let useBitcoinSymbol: Bool

    static func display(
        transaction: WalletTransaction,
        preferredPrimary: AmountDisplayPrimary,
        showFiat: Bool,
        btcPrice: Double?,
        currencyCode: String,
        useBitcoinSymbol: Bool
    ) -> AmountDisplayText {
        AmountFormatter.displayMintUnitAmount(
            amount: transaction.amount,
            unit: transaction.unit,
            preferredPrimary: preferredPrimary,
            showFiat: showFiat,
            btcPrice: btcPrice,
            currencyCode: currencyCode,
            useBitcoinSymbol: useBitcoinSymbol
        )
    }

    private var amountDisplay: AmountDisplayText {
        Self.display(
            transaction: transaction,
            preferredPrimary: preferredPrimary,
            showFiat: showFiat,
            btcPrice: btcPrice,
            currencyCode: currencyCode,
            useBitcoinSymbol: useBitcoinSymbol
        )
    }

    var body: some View {
        let display = amountDisplay
        VStack(spacing: AmountPairMetrics.spacing) {
            AmountLockup(
                parts: display.primaryParts,
                role: role,
                value: Double(transaction.amount),
                accessibilityPrefix: "Amount"
            )

            if let secondary = display.secondary {
                Text(secondary)
                    .cashuText(.bodyEmphasis)
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .accessibilityLabel("Alternate amount: \(secondary)")
            }
        }
    }
}

/// History keeps the original request controls on the shared activity page.
struct CashuRequestReceiptView: View {
    let request: CashuRequest
    @ObservedObject private var store = CashuRequestStore.shared
    @State private var showShareSheet = false

    private var current: CashuRequest { store.request(withId: request.id) ?? request }

    var body: some View {
        ActivityDetailPage(title: current.displayTitle, onShare: { showShareSheet = true }) {
            CashuRequestDetailView(request: current, showsNavigationHeader: false)
        }
        .sheet(isPresented: $showShareSheet) {
            ShareSheet(items: [current.encoded])
        }
    }
}

/// What a History or Home row opens. A request that can still be paid opens
/// as its live receive screen, anything else as its receipt. The stored quote
/// is looked up before the push, so the page arrives with its content and no
/// loading frame slides in.
enum ActivityReceipt: Hashable {
    case transaction(WalletTransaction)
    case request(CashuRequest)
    /// `rowID` is the row's own id, so the page keeps one identity.
    case liveRequest(rowID: String, quote: MintQuoteInfo)

    private var id: String {
        switch self {
        case .transaction(let transaction): return "tx-\(transaction.id)"
        case .request(let request): return "req-\(request.id)"
        case .liveRequest(let rowID, _): return rowID
        }
    }

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    /// Hands back the row's page: at once when the row has no stored quote
    /// to look up, after the local lookup otherwise.
    @MainActor
    static func open(_ transaction: WalletTransaction, in walletManager: WalletManager,
                     then push: @escaping (ActivityReceipt) -> Void) {
        open(quoteID: transaction.liveReceiveQuoteID, rowID: "tx-\(transaction.id)",
             receipt: .transaction(transaction), in: walletManager, then: push)
    }

    @MainActor
    static func open(_ request: CashuRequest, in walletManager: WalletManager,
                     then push: @escaping (ActivityReceipt) -> Void) {
        open(quoteID: request.rail == .bolt12 ? request.quoteId : nil, rowID: "req-\(request.id)",
             receipt: .request(request), in: walletManager, then: push)
    }

    @MainActor
    private static func open(quoteID: String?, rowID: String, receipt: ActivityReceipt,
                             in walletManager: WalletManager, then push: @escaping (ActivityReceipt) -> Void) {
        guard let quoteID else { return push(receipt) }
        Task {
            // Settled or missing quotes keep their receipt.
            if let quote = await walletManager.storedReceiveQuote(quoteID: quoteID) {
                push(.liveRequest(rowID: rowID, quote: quote))
            } else {
                push(receipt)
            }
        }
    }
}

/// The page for a row, pushed on Home's or History's stack.
struct ActivityReceiptPage: View {
    let receipt: ActivityReceipt

    var body: some View {
        switch receipt {
        case .transaction(let transaction):
            TransactionDetailView(transaction: transaction)
        case .request(let request):
            CashuRequestReceiptView(request: request)
        case .liveRequest(_, let quote):
            ReceiveLightningView(quote: quote, pushed: true)
        }
    }
}
