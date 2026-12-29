import SwiftUI

struct TransactionDetailView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject var walletManager: WalletManager
    /// Whether Savings exists: only then does a Bitcoin receipt name its
    /// source (Spending · <mint>); a Cashu-only wallet keeps its rows.
    @EnvironmentObject private var rails: PaymentRailRegistry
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

    /// A page on Home's or History's stack. The rows scroll; the actions stay
    /// pinned under them, so Copy never scrolls away. A live request opens
    /// as `ReceiveLightningView` instead (see `ActivityReceipt`).
    var body: some View {
        ActivityDetailPage(
            title: transaction.displayTitle(mints: walletManager.mints),
            onShare: showsQR ? { showShareSheet = true } : nil
        ) {
            // The QR keeps its full size, even beside a description; the
            // rows scroll instead.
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
        VStack(spacing: 24) {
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
                    // amount, as the Receive sheet does, in place of a Status row.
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

            // Detail rows in their grouped box, led by Status + Date. Type
            // is omitted — the nav title names it.
            let rows = detailRows
            let visibleDescription = transaction.descriptionHash == nil ? transaction.displayDescription : nil
            // The notes stay with the rows they follow, not a block apart.
            VStack(spacing: 0) {
                DetailRowGroup {
                    ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                        if let copyValue = row.copyValue {
                            PaymentMetadataRow(label: row.label, value: row.value,
                                               symbol: "doc.on.doc", hint: "Copies the \(row.label.lowercased()) to clipboard") {
                                Clipboard.copy(copyValue, confirmation: copyConfirmationMessage(for: row.label))
                            }
                        } else {
                            PaymentMetadataRow(label: row.label, value: row.value)
                        }
                        if row.label == "Mint", let description = visibleDescription {
                            DescriptionDetailRow(description: description)
                        }
                    }
                    if !rows.contains(where: { $0.label == "Mint" }),
                       let description = visibleDescription {
                        DescriptionDetailRow(description: description)
                    }
                    if let explorerURL = onchainExplorerURL {
                        PaymentExplorerLink(label: "View in block explorer", url: explorerURL)
                    }
                    // A way into Send's recovery screen, so it reads as a row
                    // that opens a page, beside Details, not as a commit
                    // under the receipt.
                    if offersSendRecovery {
                        PaymentDisclosureRow(label: "Manage pending ecash",
                                             hint: "Opens the pending ecash screen") {
                            HapticFeedback.selection()
                            nestedPage = .recovery
                        }
                        .accessibilityIdentifier("cashu.history.manage-pending-send")
                    }
                    PaymentDetailsButton {
                        HapticFeedback.selection()
                        nestedPage = .details
                    }
                }
                .padding(.top, transaction.isUnfundedAddress && heroSlotIsEmpty ? 16 : 0)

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

    /// The lifecycle word for the Status row. Direction/rail come from the nav
    /// title, so this only names the state: completed → Claimed/Paid/Confirmed.
    private var statusFieldValue: String {
        if transaction.transfer != nil {
            // Says which leg is outstanding while the transfer is in flight.
            return transaction.status == .completed ? "Completed" : transaction.displayStatusText
        }
        switch transaction.status {
        case .completed:
            switch transaction.kind {
            case .ecash:     return "Claimed"
            case .lightning: return "Paid"
            case .onchain:   return "Confirmed"
            }
        case .pending:
            // An incoming deposit names its stage — the same words its History
            // row and the receive sheet use (DESIGN.md → On-chain receive status).
            if transaction.kind == .onchain, transaction.type == .incoming,
               let stage = transaction.statusNote {
                return stage
            }
            return "Pending"
        case .failed:  return transaction.isReclaimedEcash ? "Reclaimed" : "Failed"
        case .expired: return "Expired"
        }
    }

    /// Detail rows as data, led by Status + Date, so the hairline interleaving stays
    /// correct as later rows drop out. Unit is gone (`unitLabel` is always BTC/SAT);
    /// the settled Request string is gone (its live form is the QR/Copy). On-chain
    /// keeps Address / Transaction ID (still actionable).
    private var detailRows: [(label: String, value: String, copyValue: String?)] {
        var rows: [(label: String, value: String, copyValue: String?)] = []
        // A seen deposit's stage sits under its amount instead.
        if pendingDeposit == nil {
            rows.append(("Status", statusFieldValue, nil))
        }
        rows.append(("Date", transaction.date.formatted(date: .abbreviated, time: .shortened), nil))
        if transaction.fee > 0 {
            rows.append(("Fee", formattedNativeFee, nil))
        }
        if let transfer = transaction.transfer {
            // Both ends are the user's own mints; the Lightning payment between
            // them is plumbing, so its proof is not shown.
            rows.append(("From", MintInfo.displayName(for: transfer.sourceMintURL, in: walletManager.mints), nil))
            rows.append(("To", MintInfo.displayName(for: transfer.destinationMintURL, in: walletManager.mints), nil))
            return rows
        }
        if transaction.kind == .onchain, isSatUnit, rails.isOnchainAvailable {
            // The same rows, in the same order, as the wallet's own on-chain
            // receipt (§8); a seen deposit's stage sits under its amount.
            let isOutgoing = transaction.type == .outgoing
            let mintName = transaction.mintUrl.map { MintInfo.displayName(for: $0, in: walletManager.mints) }
            return BitcoinReceiptRows.rows(BitcoinReceiptRows.Facts(
                isOutgoing: isOutgoing,
                amount: transaction.amount,
                fee: isOutgoing ? transaction.fee : nil,
                counterpartyAddress: isOutgoing ? transaction.invoice : nil,
                ownAddress: isOutgoing ? nil : transaction.invoice,
                sourceName: BitcoinReceiptRows.spendingName(mintName),
                status: pendingDeposit == nil ? statusFieldValue : nil,
                date: transaction.date,
                txid: transaction.preimage
            ), useBitcoinSymbol: settings.useBitcoinSymbol).map { ($0.label, $0.value, $0.copyValue) }
        }
        if transaction.kind == .onchain {
            if let mintUrl = transaction.mintUrl {
                rows.append(("Mint", MintInfo.displayName(for: mintUrl, in: walletManager.mints), nil))
            }
            // Address/txid are reference blobs — show the decoder's standard
            // 8…6 short form; tap-to-copy carries the full value.
            if let request = transaction.invoice {
                rows.append(("Address", PaymentRequestDecoder.middleTruncated(request), request))
            }
            if let preimage = transaction.preimage {
                rows.append(("Transaction ID", PaymentRequestDecoder.middleTruncated(preimage), preimage))
            }
        } else {
            if let mintUrl = transaction.mintUrl {
                rows.append(("Mint", MintInfo.displayName(for: mintUrl, in: walletManager.mints), nil))
            }
            if let hash = transaction.descriptionHash {
                rows.append(("Hash", PaymentRequestDecoder.middleTruncated(hash), hash))
            }
            if let preimage = transaction.preimage {
                rows.append(("Payment Proof", PaymentRequestDecoder.middleTruncated(preimage), preimage))
            }
        }
        return rows
    }

    private var isSatUnit: Bool {
        CurrencyRegistry.isSatoshiUnit(transaction.unit)
    }

    private var formattedNativeFee: String {
        if isSatUnit { return AmountFormatter.sats(transaction.fee, useBitcoinSymbol: false) }
        return CurrencyAmount(
            value: transaction.fee,
            currency: CurrencyRegistry.currency(forMintUnit: transaction.unit)
        ).formatted()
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

    private func copyConfirmationMessage(for label: String) -> String {
        switch label {
        case "Address", "To": return "Copied Bitcoin address"
        case "Transaction ID": return "Copied transaction ID"
        case "Payment Proof": return "Copied payment proof"
        default: return "Copied \(label.lowercased())"
        }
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

/// Prose belongs to the inspector, with a native reader for longer descriptions.
/// A short one ("Coffee") sits beside its label like any other row; one that
/// doesn't fit on that line goes under the label, with Read more when cut.
struct DescriptionDetailRow: View {
    let description: String
    @Environment(\.compactPaymentDetails) private var compactPaymentDetails
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var fullHeight: CGFloat = 0
    @State private var previewHeight: CGFloat = 0
    @State private var showFullDescription = false
    @Environment(\.isActivityPage) private var isActivityPage

    private var previewLines: Int {
        compactPaymentDetails || verticalSizeClass == .compact || dynamicTypeSize.isAccessibilitySize ? 1 : 3
    }

    var body: some View {
        content
            .paymentDetailRow()
            .activityNestedSurface(isPresented: $showFullDescription, pushes: isActivityPage) {
                PaymentDescriptionView(description: description)
            }
    }

    /// Beside the label when the whole description fits there on one line,
    /// as `PaymentDetailPair` places other values; stacked at accessibility
    /// sizes and for text that breaks lines of its own.
    @ViewBuilder
    private var content: some View {
        if dynamicTypeSize.isAccessibilitySize || description.contains(where: \.isNewline) {
            stacked
        } else {
            ViewThatFits(in: .horizontal) {
                inline
                stacked
            }
        }
    }

    private var inline: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Description")
                .foregroundStyle(.secondary)
            Spacer(minLength: 16)
            Text(description)
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .textSelection(.enabled)
                .accessibilityIdentifier("payment-description-preview")
        }
    }

    private var stacked: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Description")
                    .foregroundStyle(.secondary)
                Spacer()
                if fullHeight > previewHeight + 1 {
                    Button { showFullDescription = true } label: {
                        Text("Read more")
                            .fontWeight(.medium)
                            .frame(minHeight: 44)
                    }
                    .accessibilityHint("Opens the full description")
                }
            }
            Text(description)
                .lineLimit(previewLines)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
                .textSelection(.enabled)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { previewHeight = $0 }
                .background {
                    Text(description)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                        .hidden()
                        .accessibilityHidden(true)
                }
                .accessibilityIdentifier("payment-description-preview")
        }
    }
}

private struct PaymentDescriptionView: View {
    let description: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.isActivityPage) private var isActivityPage

    var body: some View {
        if isActivityPage {
            // Pushed from a receipt page: Back is the way out.
            reader.activityPageChrome(title: "Description")
        } else {
            NavigationStack {
                reader
                    .navigationTitle("Description")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { dismiss() }
                        }
                    }
            }
        }
    }

    private var reader: some View {
        ScrollView {
            Text(description)
                .frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
                .padding()
        }
        .scrollBounceBehavior(.basedOnSize)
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
        // An on-chain rail row has no mint quote behind it.
        open(quoteID: transaction.onchainRail == nil ? transaction.liveReceiveQuoteID : nil,
             rowID: "tx-\(transaction.id)",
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
            // On-chain rail rows get their own receipt (fee rate,
            // confirmations, Speed Up); ecash rows keep theirs.
            if transaction.onchainRail != nil {
                OnchainTransactionDetailView(transaction: transaction)
            } else {
                TransactionDetailView(transaction: transaction)
            }
        case .request(let request):
            CashuRequestReceiptView(request: request)
        case .liveRequest(_, let quote):
            ReceiveLightningView(quote: quote, pushed: true)
        }
    }
}
