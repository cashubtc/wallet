import SwiftUI
import Cdk

/// The scroll body and pinned action report in either order. A partial height
/// would give the sheet an intermediate stop on its way to the request.
struct RequestSheetSize {
    var body: CGFloat = 0
    var action: CGFloat = 0

    var height: CGFloat? {
        guard body > 0, action > 0 else { return nil }
        return body + action
    }
}

struct ReceiveLightningView: View {
    private let opensOnRequest: Bool
    /// Pushed from a History or Home row as a page on that tab's stack, rather
    /// than presented as Receive's own sheet: no stack, close button or detent
    /// of its own, and its nested Details push onto the same stack.
    private let isPushedPage: Bool
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Environment(WalletHistory.self) private var walletHistory
    /// The payment rails. Received to Savings, an on-chain receive shows the
    /// wallet's own address instead of the mint's deposit address.
    @EnvironmentObject private var rails: PaymentRailRegistry
    @State private var ownAddress: RailReceiveRequest?
    @State private var ownAddressError: String?
    @State private var ownAddressTask: Task<Void, Never>?
    /// This screen's source (Spending or Savings) once picked in the
    /// "Receive to" list or set by a reopened quote; nil follows the
    /// remembered default.
    @State private var receivePrivacy: PaymentPrivacy?
    /// The user picked a source on this receive: copying, sharing or a
    /// payment arriving saves that choice as the Receive preference.
    @State private var receivePrivacyFlipped = false
    /// The Spending mint picked in the "Receive to" list for this receive.
    @State private var receiveMintURL: String?
    /// The "Receive to" source list is open.
    @State private var showingReceiveSources = false
    /// A pick from the "Receive to" list, applied once the list has gone.
    @State private var pendingReceiveSource: PaymentSourceOption?
    /// A pick from the method picker, applied once the picker has gone.
    @State private var pendingMethodOption: ReceiveMethodOption?
    /// When the address on screen was made: its ⋯ menu says so (§8).
    @State private var quoteCreatedAt: Date?
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @ObservedObject private var npcService = NPCService.shared
    @ObservedObject private var requestStore = CashuRequestStore.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var flow: ReceiveRequestFlow
    @State private var showMethodPicker = false
    @State private var showLightningAddress = false
    @State private var showMintPicker = false
    /// Reusable BOLT12 offer: drives the Amount-row pencil → amount picker sheet.
    @State private var showReusableAmountPicker = false
    /// Reusable BOLT12 offer: drives the Description-row pencil → editor sheet.
    @State private var showReusableDescriptionEditor = false
    /// VoiceOver Share action for the QR cards: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false
    @State private var qrShareText = ""
    /// The person asked for the address's QR back while a deposit is shown.
    @State private var showsDepositQR = false
    @State private var showUnitPicker = false

    init(walletManager: WalletManager, quote: MintQuoteInfo? = nil, pushed: Bool = false) {
        opensOnRequest = quote != nil
        isPushedPage = pushed && quote != nil
        _flow = State(initialValue: ReceiveRequestFlow(wallet: walletManager, quote: quote))
        // A stored mint deposit reopened from History shows that address,
        // whatever the remembered default; the Receive to list can still change it.
        _receivePrivacy = State(initialValue: quote == nil ? nil : .private)
        _quoteCreatedAt = State(initialValue: quote?.createdAt ?? quote?.updatedAt)
    }

    @State private var showTechnicalDetails = false

    private func detailTransaction(for quote: MintQuoteInfo) -> WalletTransaction? {
        walletHistory.transactions.first { $0.quoteId == quote.id || $0.id == quote.id }
    }

    @State private var requestSize = RequestSheetSize()

    // A stored request opens compact. From the keypad or loading face, keep
    // the current detent until we can animate directly to the measured one.
    private var usesRequestDetent: Bool {
        showsCompactRequest && (opensOnRequest || requestSize.height != nil)
    }

    private var showsCompactRequest: Bool {
        if showsOwnAddress { return ownAddress != nil }
        return flow.step == .request
    }

    // MARK: Source (onchain-wallet.md §1)

    /// Mints that hand out on-chain deposit addresses: the Spending sources.
    private var receiveSpendingMints: [MintInfo] {
        let mints = walletMints.all.isEmpty
            ? (walletMints.active.map { [$0] } ?? [])
            : walletMints.all
        return mints.filter { $0.supportedMintMethods.contains(.onchain) }
    }

    /// Savings can take this receive (its own address).
    private var savingsCanReceive: Bool {
        rails.onchain.isAvailable && rails.onchain.canReceive(.onchainAddress)
    }

    /// Which sources an on-chain receive can go to: a mint's deposit address
    /// (Spending), the wallet's own address (Savings), or both.
    private var receivePrivacyChoice: PrivacyChoice {
        var privacies = Set<PaymentPrivacy>()
        if !receiveSpendingMints.isEmpty { privacies.insert(.private) }
        if savingsCanReceive { privacies.insert(.standard) }
        return PaymentRouter.choice(from: privacies)
    }

    /// An on-chain receive would go to the wallet's own address.
    private var receivesToSavings: Bool {
        receivePrivacyChoice.resolved(default: currentReceivePrivacy) == .standard
    }

    /// On-chain receive into the wallet's own address.
    private var showsOwnAddress: Bool {
        flow.method == .onchain && flow.failure == nil && flow.receipt == nil && receivesToSavings
    }

    /// This receive's source: the picked one, else the remembered preference.
    private var currentReceivePrivacy: PaymentPrivacy {
        receivePrivacy ?? settings.receivePrivacyPreference
    }

    /// The mint a Spending deposit address comes from: the picked one, the
    /// shown address's, the receive mint when it takes deposits, else the
    /// first that does.
    private var receiveSpendingMintURL: String? {
        if let receiveMintURL { return receiveMintURL }
        if let quote = flow.quote, quote.paymentMethod == .onchain, let url = quote.mintURL { return url }
        if let mint = flow.mint, mint.supportedMintMethods.contains(.onchain) { return mint.url }
        return receiveSpendingMints.first?.url
    }

    /// Savings exists, so the address names where it goes in a route row.
    private var showsReceiveRouteRow: Bool { rails.isOnchainAvailable }

    /// "Receive to": each mint that takes deposits, then Savings.
    private var receiveSourceOptions: [PaymentSourceOption] {
        PaymentSourceList.receive(
            spendingMints: receiveSpendingMints,
            selectedMintURL: receiveSpendingMintURL,
            savingsAvailable: savingsCanReceive,
            selected: receivePrivacyChoice.resolved(default: currentReceivePrivacy) ?? .private
        )
    }

    /// The To route row under the QR; without Savings, the mint the address
    /// comes from, as before.
    @ViewBuilder
    private func receiveRouteRow(mintName: String?) -> some View {
        if showsReceiveRouteRow {
            let options = receiveSourceOptions
            let fallback = showsOwnAddress ? PaymentSourceCopy.savings : PaymentSourceCopy.spendingTitle(mintName)
            PaymentRouteRow(
                direction: .receive,
                value: PaymentSourceList.selectedTitle(in: options) ?? fallback,
                onOpen: options.count > 1 ? { showingReceiveSources = true } : nil
            )
        } else {
            PaymentSourceDetailRow(label: "Mint", value: mintName ?? "—", action: nil)
        }
    }

    /// A source was picked under the QR: show its address, making it the
    /// first time it's needed. Only this receive changes; the preference is
    /// saved when the user commits to the shown address.
    private func applyPendingReceiveSource() {
        guard let option = pendingReceiveSource else { return }
        pendingReceiveSource = nil
        pickReceiveSource(option)
    }

    private func applyPendingMethodOption() {
        guard let option = pendingMethodOption else { return }
        pendingMethodOption = nil
        applyMethodOption(option)
    }

    /// On-chain goes to the source this receive resolves to: the wallet's own
    /// address, or a deposit address at the Spending mint picked for it.
    private func applyMethodOption(_ option: ReceiveMethodOption) {
        guard option.method == .onchain else {
            flow.selectMethod(option)
            return
        }
        if receivesToSavings {
            flow.useOwnAddress()
            createOwnAddress()
        } else {
            flow.address(atMint: receiveSpendingMintURL)
        }
    }

    private func pickReceiveSource(_ option: PaymentSourceOption) {
        let privacy = option.privacy
        if privacy != currentReceivePrivacy {
            receivePrivacy = privacy
            receivePrivacyFlipped = true
        }
        if let url = option.mintURL, url != receiveSpendingMintURL || onchainMintQuote == nil {
            receiveMintURL = url
            if let quote = flow.quote, quote.paymentMethod == .onchain, quote.mintURL != url {
                // A payment may already be on its way to the old address: the
                // flow keeps watching it.
                flow.address(atMint: url)
                return
            }
        }
        receivePrivacyChanged()
    }

    /// The shown on-chain request was copied or shared, or a payment to it
    /// arrived: a picked source becomes the remembered Receive preference.
    private func commitReceivePrivacy() {
        guard receivePrivacyFlipped, flow.method == .onchain, receivePrivacyChoice.showsSwitch else { return }
        settings.receivePrivacyPreference = currentReceivePrivacy
    }

    /// The source changed under the QR: swap to the other address, making it
    /// the first time it's needed.
    private func receivePrivacyChanged() {
        guard flow.method == .onchain else { return }
        if showsOwnAddress {
            if ownAddress == nil { createOwnAddress() }
        } else if onchainMintQuote == nil, !flow.isCreating {
            flow.address(atMint: receiveSpendingMintURL)
        }
    }

    private func createOwnAddress() {
        ownAddressTask?.cancel()
        ownAddressError = nil
        ownAddressTask = Task { @MainActor in
            do {
                // An on-chain receive is amountless: the sender decides.
                let request = try await rails.onchain.receiveRequest(amountSat: nil)
                guard !Task.isCancelled else { return }
                withAnimation(CashuMotion.reflow) { ownAddress = request }
            } catch {
                guard !Task.isCancelled else { return }
                ownAddressError = OnchainPaymentRail.message(for: error)
            }
        }
    }

    // MARK: Bitcoin address (onchain-wallet.md §8)

    /// The mint's on-chain deposit address on screen, if that's the mode.
    private var onchainMintQuote: MintQuoteInfo? {
        guard !showsOwnAddress, let quote = flow.quote, quote.paymentMethod == .onchain else { return nil }
        return quote
    }

    /// Every on-chain receive state (the mint's address or the wallet's own,
    /// being made or shown) wears one card, so picking another source changes
    /// values in place and the sheet keeps its height.
    private var showsOnchainCard: Bool {
        guard flow.method == .onchain, flow.failure == nil, flow.receipt == nil else { return false }
        if showsOwnAddress { return ownAddressError == nil }
        return onchainMintQuote != nil || flow.isCreating
    }

    /// The payment seen on the wallet's own address.
    private var ownIncoming: OnchainTransaction? {
        ownAddress.flatMap { rails.onchain.incomingTransaction(to: $0.address) }
    }

    private var ownDeposit: OnchainReceiveCard<EmptyView>.Deposit? {
        guard let incoming = ownIncoming else { return nil }
        let confirmations = incoming.confirmations(tipHeight: rails.onchain.snapshot.tipHeight)
        let status: OnchainDepositStatus
        if confirmations >= OnchainActivityProjection.settledConfirmations {
            status = .received(amount: incoming.amount)
        } else if confirmations == 0 {
            status = .inMempool(amount: incoming.amount)
        } else {
            status = .confirming(amount: incoming.amount, confirmations: confirmations)
        }
        return .init(status: status, requiredConfirmations: OnchainActivityProjection.settledConfirmations)
    }

    /// The wallet's own address in the explorer, like the mint's: the
    /// address until a payment is seen, then its transaction.
    private var ownExplorer: OnchainReceiveCard<EmptyView>.Explorer? {
        guard let network = rails.onchain.network else { return nil }
        if let incoming = ownIncoming, let url = network.explorerTransactionURL(txid: incoming.txid) {
            return .init(label: "View transaction in block explorer", url: url)
        }
        guard let address = ownAddress?.address, let base = network.explorerBaseURL,
              let url = URL(string: "\(base)/address/\(address)") else { return nil }
        return .init(label: "View address in block explorer", url: url)
    }

    @ViewBuilder
    private var onchainCard: some View {
        let own = showsOwnAddress
        let quote = onchainMintQuote
        let useSymbol = settings.useBitcoinSymbol
        let status = quote == nil ? nil : flow.depositStatus
        let mintDeposit: OnchainReceiveCard<EmptyView>.Deposit? = quote.flatMap { quote in
            guard showsDepositFace, let status else { return nil }
            return .init(status: status, requiredConfirmations: requiredConfirmations(for: quote.mintURL))
        }
        let deposit = own ? (showsDepositQR ? nil : ownDeposit) : mintDeposit
        let explorer: OnchainReceiveCard<EmptyView>.Explorer? = own
            ? ownExplorer
            : quote.flatMap { quote in
                blockExplorerURL(for: quote).map { .init(label: blockExplorerLabel(for: quote), url: $0) }
            }
        let mintName = quote.flatMap { flow.mintName(of: $0) } ?? flow.mint?.name
        let needsAttention = status?.needsAttention ?? false
        OnchainReceiveCard(
            paymentURI: own ? ownAddress?.paymentURI : quote?.request,
            address: own ? ownAddress?.address : quote?.request,
            amountText: (own ? ownAddress?.amountSat : nil)
                .map { AmountFormatter.sats($0, useBitcoinSymbol: useSymbol) } ?? "Any amount",
            deposit: deposit.map { .init(status: $0.status, requiredConfirmations: $0.requiredConfirmations) },
            explorer: explorer.map { .init(label: $0.label, url: $0.url) },
            addressStatus: status == .expired ? .expired : nil,
            primaryTitle: deposit == nil
                ? (shownOnchainURIIsRequest ? "Copy Request" : "Copy Address")
                : (needsAttention ? "Retry Now" : "Done"),
            primaryHint: deposit == nil
                ? (shownOnchainURIIsRequest ? "Copies the payment request with its amount" : "Copies the Bitcoin address")
                : "Closes this screen",
            isBusy: flow.isCreating && !own,
            routeRow: { receiveRouteRow(mintName: mintName) },
            onCopy: copyShownOnchainAddress,
            onCopyAddress: copyBareOnchainAddress,
            onShare: shareShownOnchainAddress,
            onPrimary: {
                if deposit == nil {
                    copyShownOnchainAddress()
                } else if quote != nil, needsAttention {
                    flow.retryIssuing()
                } else {
                    HapticFeedback.selection()
                    dismiss()
                }
            },
            onContentHeight: { requestSize.body = $0 },
            onActionHeight: { requestSize.action = $0 }
        )
        .sheet(isPresented: $showShareSheet) {
            ShareSheet(items: [qrShareText])
        }
        // Applied on dismiss, not on pick: a new address landing while the
        // list is still sliding away changes this sheet's detent mid-dismissal,
        // and UIKit drops that change, leaving the card stuck full height.
        .sheet(isPresented: $showingReceiveSources, onDismiss: applyPendingReceiveSource) {
            PaymentSourceSheet(direction: .receive, options: receiveSourceOptions) { pendingReceiveSource = $0 }
        }
        .activityNestedSurface(isPresented: $showTechnicalDetails, pushes: isPushedPage) {
            if let quote {
                if let request = requestStore.intent(forQuoteId: quote.id) {
                    RequestTechnicalDetailsView(request: request)
                } else if let transaction = detailTransaction(for: quote) {
                    TransactionTechnicalDetailsView(transaction: transaction)
                }
            }
        }
        // The mint's address: the flow watches it while it's the one on screen.
        .task(id: quote?.id) {
            guard quote != nil else { return }
            flow.present()
            await flow.loadHistory()
        }
        // Ask the mint what it waits for once there is a deposit to measure.
        .task(id: status?.isSeen == true) {
            if status?.isSeen == true { await flow.depositSeen() }
        }
        // The wallet's own address: look for the payment more often than the
        // rail's background schedule while it waits.
        .task(id: own ? ownAddress?.address : nil) {
            guard own, ownAddress != nil else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(30))
                guard !Task.isCancelled else { return }
                await rails.onchain.syncNow()
            }
        }
        .onChange(of: ownIncoming != nil) { _, seen in
            guard seen, showsOwnAddress else { return }
            commitReceivePrivacy()
            AccessibilityNotification.Announcement("Payment seen. Waiting for confirmations.").post()
        }
    }

    private var shownOnchainURI: String? {
        showsOwnAddress ? ownAddress?.paymentURI : onchainMintQuote?.request
    }

    /// A BIP21 URI with an amount rather than a bare address.
    private var shownOnchainURIIsRequest: Bool {
        guard let uri = shownOnchainURI else { return false }
        return OnchainReceiveCopy.isPaymentRequest(uri)
    }

    /// The primary button and the QR: what the QR carries.
    private func copyShownOnchainAddress() {
        guard let uri = shownOnchainURI else { return }
        if showsOwnAddress {
            commitReceivePrivacy()
            Clipboard.copy(uri, confirmation: OnchainReceiveCopy.toast(for: uri))
        } else {
            copyRequest(uri)
        }
    }

    /// The Address row: the bare address, whatever the QR carries.
    private func copyBareOnchainAddress() {
        guard let address = showsOwnAddress ? ownAddress?.address : onchainMintQuote?.request else { return }
        commitReceivePrivacy()
        Clipboard.copy(address, confirmation: "Copied Bitcoin address")
    }

    private func shareShownOnchainAddress() {
        guard let uri = shownOnchainURI else { return }
        shareQuoteRequest(uri)
    }

    /// The wallet's own address couldn't be made.
    @ViewBuilder
    private var ownAddressFailure: some View {
        if let ownAddressError {
            PaymentStatusView(
                details: [],
                phase: .failure(message: ownAddressError),
                failureTitle: "Couldn't Create Address",
                onDone: { dismiss() },
                onRetry: { createOwnAddress() }
            )
        }
    }

    var body: some View {
        if isPushedPage {
            screen
                .accessibilityIdentifier("receive-lightning-screen")
                .activityPageChrome(title: screenTitle)
        } else {
            NavigationStack { screen }
                .accessibilityIdentifier("receive-lightning-screen")
                .walletSheetSurface(fillsScreen: !showsCompactRequest)
                .contentFitDetent(
                    requestSize.height ?? 0,
                    enabled: usesRequestDetent,
                    estimate: 580,
                    navigationBar: true,
                    stabilizeOpening: opensOnRequest,
                    // Keypad to request is a step change, as in Send: the sheet moves
                    // from full height to the request's height with the face swap.
                    // Flipping `enabled` alone asks UIKit to snap off `.large`, which
                    // it ignores, leaving the request on a full-height sheet.
                    step: usesRequestDetent,
                    stepResize: SharedAxis.duration
                )
                .presentationDragIndicator(showsCompactRequest ? .visible : .automatic)
                .accessibilityAction(.escape) { dismiss() }
        }
    }

    /// The faces and their toolbar, shared by the sheet and the pushed page.
    private var screen: some View {
            Group {
                // Every face stops taking touches as it leaves: Copy and Share
                // on the request sit where Done lands when the payment arrives.
                if let failure = flow.failure {
                    requestFailureView(failure)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if showsOnchainCard {
                    // One card for both sources: a pick changes values only.
                    onchainCard
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if showsOwnAddress {
                    ownAddressFailure
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let receipt = flow.receipt {
                    // Payment received → the same full-screen success the pay/send
                    // flows use, replacing the (now-useless) QR entirely.
                    receiveSuccessView(receipt)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let quote = flow.quote {
                    requestDisplayView(quote: quote)
                        .transition(reduceMotion ? AnyTransition.opacity.combined(with: .leavesInert) : .asymmetric(
                            insertion: .move(edge: .trailing).combined(with: .opacity),
                            // Fast exit: when the payment lands, the QR clears
                            // quickly so the success terminal's staged check
                            // owns the moment.
                            removal: AnyTransition.opacity.animation(CashuMotion.crossFade)
                                .combined(with: .leavesInert)
                        ))
                } else if flow.isCreating && (flow.isAmountlessOffer || flow.method == .onchain) {
                    // Auto-creating requests (amountless BOLT12 or onchain) have no
                    // keypad to host the spinner — show a dedicated overlay.
                    creatingOverlay
                        .transition(.opacity)
                } else {
                    // The keypad stops taking touches as it slides away, so a
                    // late digit cannot land on an amount already requested.
                    amountInputView
                        .transition(reduceMotion ? AnyTransition.opacity.combined(with: .leavesInert) : .asymmetric(
                            insertion: .move(edge: .leading).combined(with: .opacity),
                            removal: .move(edge: .leading).combined(with: .opacity).combined(with: .leavesInert)
                        ))
                }
            }
            .animation(CashuMotion.reflow, value: flow.quote != nil)
            .animation(CashuMotion.reflow, value: flow.receipt != nil)
            .animation(CashuMotion.reflow, value: flow.failure != nil)
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(screenTitle)
            // No nav bar chrome — the title floats over the black canvas. This
            // kills the secondary gray bar. Content has enough top padding to
            // clear the safe-area inset so nothing overlaps.
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                // A pushed page leaves by Back, even once its payment lands.
                if !showsCompactRequest && !isPushedPage {
                    ToolbarItem(placement: .cancellationAction) {
                        SheetCloseButton()
                    }
                }

                if showsOwnAddress, let ownAddress {
                    // The same ⋯ menu as the mint's address, so a flip moves
                    // nothing in the bar either.
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            ShareLink(item: ownAddress.paymentURI) {
                                Label("Share", systemImage: "square.and.arrow.up")
                            }
                            .simultaneousGesture(TapGesture().onEnded { commitReceivePrivacy() })
                            if ownIncoming != nil {
                                Button {
                                    showsDepositQR.toggle()
                                } label: {
                                    Label(
                                        showsDepositQR ? "Show Payment" : "Show QR Code",
                                        systemImage: showsDepositQR ? "bitcoinsign.circle" : "qrcode"
                                    )
                                }
                            }
                        } label: {
                            Image(systemName: "ellipsis")
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel("More options")
                    }
                } else if flow.step == .request, let quote = flow.quote {
                    ToolbarItem(placement: .topBarTrailing) {
                        if quote.paymentMethod == .bolt12 || quote.paymentMethod == .onchain {
                            // Overflow menu keeps Share + New quieter than a
                            // dedicated share glyph + second bottom CTA
                            // (Android ⋮ parity). On-chain mirrors BOLT12's
                            // "new artifact" item with a fresh address.
                            Menu {
                                ShareLink(item: quote.request) {
                                    Label("Share", systemImage: "square.and.arrow.up")
                                }
                                .simultaneousGesture(TapGesture().onEnded { commitReceivePrivacy() })
                                .disabled(flow.isCreating)
                                if quote.paymentMethod == .bolt12 {
                                    Button {
                                        flow.newReusableOffer()
                                    } label: {
                                        Label(
                                            flow.isCreating ? "Creating…" : "New reusable invoice",
                                            systemImage: "arrow.2.squarepath"
                                        )
                                    }
                                    .disabled(flow.isCreating)
                                } else {
                                    if flow.depositStatus?.isSeen == true {
                                        Button {
                                            showsDepositQR.toggle()
                                        } label: {
                                            Label(
                                                showsDepositQR ? "Show Payment" : "Show QR Code",
                                                systemImage: showsDepositQR ? "bitcoinsign.circle" : "qrcode"
                                            )
                                        }
                                    }
                                    Button {
                                        flow.newAddress()
                                    } label: {
                                        Label(
                                            flow.isCreating ? "Creating…" : "New address",
                                            systemImage: "arrow.clockwise"
                                        )
                                    }
                                    .disabled(flow.isCreating)
                                    // The mint-only facts live here, so the
                                    // card reads the same for both rails (§8).
                                    if let created = quote.createdAt ?? quoteCreatedAt {
                                        Section("Created \(created.formatted(date: .abbreviated, time: .shortened))") {}
                                    }
                                    if requestStore.intent(forQuoteId: quote.id) != nil
                                        || detailTransaction(for: quote) != nil {
                                        Button {
                                            showTechnicalDetails = true
                                        } label: {
                                            Label("Details", systemImage: "info.circle")
                                        }
                                    }
                                }
                            } label: {
                                Image(systemName: "ellipsis")
                                    .toolbarIconTapTarget()
                            }
                            .accessibilityLabel("More options")
                        } else {
                            ShareLink(item: quote.request) {
                                Image(systemName: "square.and.arrow.up")
                                    .toolbarIconTapTarget()
                            }
                            .disabled(flow.isCreating)
                            .accessibilityLabel("Share request")
                        }
                    }
                } else if flow.step == .input && availableMethodOptions.count > 1 {
                    // Liquid Glass method switcher. On iOS 26 the toolbar renders
                    // bar buttons as glass, so this reads as a sibling of the
                    // close button by construction. Replaces the old inline
                    // `methodChip` text affordance. Stays mounted while the
                    // request is being created (disabled, not removed): dropping
                    // toolbar items mid-tap re-laid out the bar in one frame.
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showMethodPicker = true
                        } label: {
                            Image(systemName: selectedOption.navSymbol)
                                .contentTransition(.symbolEffect(.replace))
                                .toolbarIconTapTarget()
                        }
                        .disabled(flow.isCreating)
                        // Both reusable options share title + glyph, so the
                        // descriptor is what tells "fixed" from "any amount".
                        .accessibilityLabel("Receive method: \(selectedOption.friendlyTitle), \(selectedOption.friendlyDescriptor)")
                        .accessibilityHint("Opens the receive method picker")
                    }
                }

                // Unit selector — only in the amount-entry state, for a mint that
                // can mint more than one unit (on-chain is amountless, no unit).
                // Declared after the method button so it sits to its right.
                if flow.step == .input, flow.method != .onchain,
                   let mint = flow.mint, mint.supportsMultipleMintUnits {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showUnitPicker = true
                        } label: {
                            Text(flow.unit.uppercased())
                                .font(.subheadline.weight(.semibold))
                        }
                        .disabled(flow.isCreating)
                        .accessibilityLabel("Unit: \(flow.unit.uppercased())")
                        .accessibilityHint("Choose the unit to mint")
                    }
                }
            }
            .sheet(isPresented: $showMintPicker) {
                // onSelect keeps the pick on this screen. Without it the shared
                // picker also saves the tapped mint as the wallet's default.
                MintSelectorSheet(selectedMint: .constant(flow.mint), onSelect: { flow.selectMint($0) })
                    .wallet(walletManager)
            }
            .fullScreenCover(isPresented: $showLightningAddress) {
                LightningAddressReceiveView(address: npcService.lightningAddress)
                    .canvasSheetBackground()
            }
            // Applied on dismiss for the same reason as the "Receive to" list.
            .sheet(isPresented: $showMethodPicker, onDismiss: applyPendingMethodOption) {
                MethodPickerSheet(
                    selectedOption: selectedOption,
                    options: availableMethodOptions,
                    onSelect: { pendingMethodOption = $0 }
                )
            }
            .sheet(isPresented: $showUnitPicker) {
                UnitSelectorSheet(
                    units: flow.mint?.mintUnits ?? ["sat"],
                    selectedUnit: flow.unit,
                    onSelect: { flow.selectUnit($0) }
                )
            }
            .onAppear { flow.start() }
            .onChange(of: flow.mint?.id) { flow.mintChanged() }
            .onChange(of: flow.supportsOfferDescription) { flow.offerContextChanged() }
            .onChange(of: flow.unit) { flow.offerContextChanged() }
            .onChange(of: flow.quote?.id) {
                showsDepositQR = false
                guard let quote = flow.quote else { return }
                // A reused address keeps the date it was made, the same date
                // its History row shows.
                quoteCreatedAt = quote.createdAt ?? quote.updatedAt ?? Date()
                // An address first made to read the mint's network is the
                // user's request now: it lists in History like any other.
                if quote.paymentMethod == .onchain, rails.markOnchainQuoteShown(quote.id) {
                    Task { await flow.loadHistory() }
                }
            }
            // A payment arriving commits a picked source, like a copy.
            .onChange(of: flow.receipt != nil) { _, received in
                if received { commitReceivePrivacy() }
            }
            .onChange(of: flow.retryStatus.state) { oldState, newState in
                // On-chain announces through its Status row; the attention
                // notice announces itself.
                guard oldState != newState, flow.quote?.paymentMethod != .onchain,
                      newState == .retryScheduled else { return }
                AccessibilityNotification.Announcement("Payment received. Retrying automatically.").post()
            }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount)
            .onDisappear {
                flow.close()
                ownAddressTask?.cancel()
                ownAddressTask = nil
            }
    }

    // MARK: - Computed Properties

    /// Picker rows are derived from the mint's supported payment methods.
    private var availableMethodOptions: [ReceiveMethodOption] {
        var methods = flow.methods
        // The on-chain rail can always give an address of its own.
        if rails.onchain.isAvailable, !methods.contains(.onchain) {
            methods = PaymentMethodKind.allCases.filter { methods.contains($0) || $0 == .onchain }
        }
        return ReceiveMethodOption.options(for: methods)
    }

    /// The option mirroring the flow's (method, isAmountless) state —
    /// drives the picker highlight and the nav-bar switcher.
    private var selectedOption: ReceiveMethodOption {
        ReceiveMethodOption.current(method: flow.method, isAmountless: flow.isAmountless)
    }

    private var screenTitle: String {
        if showsOwnAddress {
            return ownIncoming != nil ? "Receiving Bitcoin" : "Bitcoin Address"
        }
        let method = flow.failure?.retry.method ?? flow.quote?.paymentMethod
        guard let method else { return "Receive" }

        switch method {
        case .bolt11:
            return "Lightning Invoice"
        case .bolt12:
            return "Reusable Invoice"
        case .onchain:
            // Seen is not received: the title waits for the ecash.
            if flow.failure == nil, flow.depositStatus?.isSeen == true {
                return "Receiving Bitcoin"
            }
            return "Bitcoin Address"
        }
    }

    private func requestFailureView(_ failure: ReceiveRequestFailure) -> some View {
        PaymentStatusView(
            details: [],
            phase: .failure(message: failure.message),
            failureTitle: failure.title,
            onDone: { flow.dismissFailure() },
            onRetry: { flow.tryAgain() }
        )
    }

    /// Format a mint-quote amount in its own unit: sats keep the existing style,
    /// other units render via their `Currency` (e.g. "€5.00").
    private func formatQuoteAmount(_ amount: UInt64, unit: String) -> String {
        AmountFormatter.mintUnitText(amount, unit: unit, useBitcoinSymbol: settings.useBitcoinSymbol)
    }

    // MARK: - Amount Input View

    private var amountInputView: some View {
        AmountEntryColumn {
            if npcService.isEnabled && npcService.isInitialized && !npcService.lightningAddress.isEmpty {
                Button {
                    HapticFeedback.selection()
                    showLightningAddress = true
                } label: {
                    Label("Lightning Address", systemImage: "qrcode")
                        .frame(minHeight: 44)
                }
                // The standard grey text link (The Text-Link Rule).
                .textLinkButton()
                .padding(.top, 8)
                .accessibilityHint("Show your address to receive any amount")
                .accessibilityIdentifier("receive-lightning-address")
            }
            Spacer()

            amountHero

            Spacer()

            // Under the amount, over the keypad — the same slot the send flows use.
            // Stays mounted while the request is being created: removing it
            // re-centred the hero amount 28pt lower in a single frame. Disabled
            // rather than stripped of its chevron, which would re-centre the
            // mint's name.
            if let mint = flow.mint {
                mintSelector(mint: mint)
                    .disabled(flow.isCreating)
                    // Aligned to the number pad below, not the CTA.
                    .padding(.horizontal, NumberPadMetrics.gutter)
                    .padding(.bottom, 8)
            }

            NumberPadAmountInput(entry: Binding(get: { flow.amount }, set: { flow.type($0) }))
                .padding(.horizontal, NumberPadMetrics.gutter)

            Button(action: { flow.createRequest() }) {
                LoadingButtonLabel(
                    title: flow.method.createActionTitle,
                    isLoading: flow.isCreating
                )
            }
            // Quiet tonal fill, matching Android's gray keypad CTA — the white
            // ink stays reserved for the pay-confirm commit.
            .flatSheetSecondaryButton()
            .accessibilityIdentifier("receive-lightning-create-request")
            .accessibilityLabel(flow.method.createActionTitle)
            .accessibilityValue(flow.isCreating ? "In progress" : "")
            .disabled(!flow.canCreate)
            .padding(.horizontal)
            .padding(.top, 16)
            .padding(.bottom, 16)
        }
    }

    private var amountHero: some View {
        VStack(spacing: 12) {
            if flow.method == .onchain {
                methodBadge
                    .transition(.opacity)
            }

            CurrencyAmountDisplay(
                entry: flow.amount,
                primary: $settings.amountDisplayPrimary,
                accessibilityPrefix: "Request amount"
            )
        }
        .animation(CashuMotion.settle, value: flow.method)
    }

    /// All-caps "ON-CHAIN" label sitting above the amount. On-chain receive is
    /// unusual enough to warrant the callout; Lightning and reusable invoices
    /// rely on the nav-bar glyph alone, so this only renders for on-chain.
    private var methodBadge: some View {
        Text(flow.method.displayName.uppercased())
            .font(.caption.weight(.medium))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(.quaternary, in: Capsule())
            .accessibilityLabel("Method: \(flow.method.friendlyTitle)")
    }

    /// Shown while auto-creating a request (amountless BOLT12 or onchain address),
    /// between the picker dismissing and the QR sliding in.
    private var creatingOverlay: some View {
        let label = flow.method == .onchain ? "Generating address" : "Creating reusable invoice"
        return VStack(spacing: 16) {
            ProgressView()
                .controlSize(.large)
            Text(label)
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(label)
    }

    // MARK: - Mint Selector

    private func mintSelector(mint: MintInfo) -> some View {
        AmountEntryMintSelector(
            direction: .destination,
            mint: mint,
            // One mint means nothing to choose between, so the row drops its
            // chevron and stops opening a picker that would list a single row.
            onChooseMint: walletMints.all.count > 1 ? { showMintPicker = true } : nil
        )
    }

    // MARK: - Request Display View

    /// Receive and History share the QR, amount, status, details, and actions.
    @ViewBuilder
    private func requestDisplayView(quote: MintQuoteInfo) -> some View {
        // Read here and not in the closures below, which run on while this face
        // leaves: it goes out as it was, not with what its successor shows.
        let isCreating = flow.isCreating
        let deposit = flow.depositStatus
        let showsDeposit = showsDepositFace
        let badge = statusBadge
        let countdown = flow.isExpired ? 0 : flow.expiryTimeRemaining
        let explorerURL = blockExplorerURL(for: quote)
        let explorerLabel = blockExplorerLabel(for: quote)
        VStack(spacing: 0) {
            PaymentDetailContent(fitsContent: true) { qrSize in
                // Once a deposit is seen its amount takes the QR's place, in
                // the same square, so the sheet keeps its height.
                ZStack {
                    PaymentCodeCard(
                        content: quote.request, size: qrSize,
                        isLoading: isCreating,
                        onCopy: { copyRequest(quote.request) },
                        onShare: { shareQuoteRequest(quote.request) }
                    )
                    .opacity(showsDeposit ? 0 : 1)
                    .allowsHitTesting(!showsDeposit)
                    .accessibilityHidden(showsDeposit)
                    if let deposit {
                        depositFace(deposit, for: quote)
                            .frame(width: qrSize + 32, height: qrSize + 32)
                            .opacity(showsDeposit ? 1 : 0)
                            .accessibilityHidden(!showsDeposit)
                    }
                }
                .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: showsDeposit)
                .sheet(isPresented: $showShareSheet) {
                    ShareSheet(items: [qrShareText])
                }
            } details: {
                VStack(spacing: 16) {
                    // On-chain keeps nothing above its rows: a deposit shows in
                    // the QR's square, so no line appears or disappears here.
                    if quote.paymentMethod != .onchain, !quote.isAmountless { amountSummary(for: quote) }
                    if quote.paymentMethod != .onchain { badge }

                    if quote.paymentMethod == .bolt11, quote.amountPaid == 0, countdown > 0 {
                        HStack(spacing: 5) {
                            Image(systemName: "timer").font(.caption2)
                            // Ticks every second on a centred line: tabular
                            // digits keep the line from shuffling sideways.
                            Text("Expires in \(formatTimeRemaining(countdown))")
                                .font(.footnote)
                                .monospacedDigit()
                        }
                        .foregroundStyle(countdown < 60
                            ? ErrorSeverity.error.foreground : Color.primary.opacity(0.5))
                    }

                    DetailRowGroup {
                        if quote.paymentMethod == .onchain, showsReceiveRouteRow {
                            receiveRouteRow(mintName: flow.mintName(of: quote))
                        }
                        if quote.paymentMethod == .onchain {
                            // An address that expired with nothing paid has no
                            // amount to show, so it says so in a Status row.
                            if deposit == .expired {
                                OnchainDepositStatusRow(
                                    status: .expired,
                                    useBitcoinSymbol: settings.useBitcoinSymbol
                                )
                            }
                            PaymentMetadataRow(label: "Address", value: PaymentRequestDecoder.middleTruncated(quote.request),
                                               symbol: "doc.on.doc", hint: "Copies the Bitcoin address") {
                                copyRequest(quote.request)
                            }
                            .disabled(isCreating)
                            .opacity(isCreating ? 0.5 : 1)
                        }
                        PaymentMetadataRow(label: "Mint", value: flow.mintName(of: quote) ?? "Unknown mint")
                        if quote.paymentMethod == .bolt12 && flow.supportsOfferDescription {
                            // With nothing written yet the row is the action itself.
                            let written = requestStore.intent(forQuoteId: quote.id)?.memo ?? quote.description
                            let description = written?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                                ? written : nil
                            PaymentMetadataRow(
                                label: "Description",
                                value: description ?? "",
                                actionLabel: description == nil ? "Add a description" : nil,
                                action: { showReusableDescriptionEditor = true }
                            )
                            .disabled(isCreating)
                            .opacity(isCreating ? 0.5 : 1)
                        } else if let description = requestStore.intent(forQuoteId: quote.id)?.displayDescription
                            ?? MintQuoteDomain.normalizedOfferDescription(quote.description) {
                            DescriptionDetailRow(description: description)
                        }
                        if quote.paymentMethod == .bolt12 {
                            // An offer for any amount: the row is the action itself.
                            let fixedAmount = quote.isAmountless ? nil : quote.amount
                            PaymentMetadataRow(
                                label: "Amount",
                                value: fixedAmount.map { formatQuoteAmount($0, unit: quote.unit) } ?? "",
                                actionLabel: fixedAmount == nil ? "Set an amount" : nil,
                                action: { showReusableAmountPicker = true }
                            )
                            .disabled(isCreating)
                            .opacity(isCreating ? 0.5 : 1)
                            if quote.amountIssued > 0 {
                                PaymentMetadataRow(label: "Total received",
                                          value: formatQuoteAmount(quote.amountIssued, unit: quote.unit))
                            }
                        }
                        if let explorerURL {
                            PaymentExplorerLink(label: explorerLabel, url: explorerURL)
                        }
                        if requestStore.intent(forQuoteId: quote.id) != nil || detailTransaction(for: quote) != nil {
                            PaymentDetailsButton { showTechnicalDetails = true }
                        }
                    }
                }
            }
            .contentFitMeasured { requestSize.body = $0 }

            Button(action: { primaryAction(for: quote) }) {
                Text(primaryActionTitle(for: quote))
            }
            .flatSheetSecondaryButton()
            .disabled(isCreating)
            // Arrives where the amount's Create button was, so it waits out
            // the swap before taking a tap.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { requestSize.action = $0 }
        }
        .activityNestedSurface(isPresented: $showTechnicalDetails, pushes: isPushedPage) {
            if let request = requestStore.intent(forQuoteId: quote.id) {
                RequestTechnicalDetailsView(request: request)
            } else if let transaction = detailTransaction(for: quote) {
                TransactionTechnicalDetailsView(transaction: transaction)
            }
        }
        .task(id: quote.id) {
            await flow.loadHistory()
        }
        .onAppear { flow.present() }
        .onChange(of: flow.quote?.id) { flow.present() }
        .sheet(isPresented: $showReusableAmountPicker) {
            CashuRequestAmountPickerSheet(
                currentAmount: quote.isAmountless ? nil : quote.amount,
                unit: quote.unit,
                onSelect: { flow.setOfferAmount($0) }
            )
        }
        .sheet(isPresented: $showReusableDescriptionEditor) {
            if flow.supportsOfferDescription {
                ReusableOfferDescriptionSheet(
                    currentDescription: requestStore.intent(forQuoteId: quote.id)?.memo
                        ?? quote.description,
                    onDone: { flow.setOfferDescription($0) }
                )
            }
        }
    }

    private var showsDepositFace: Bool {
        !showsDepositQR && flow.depositStatus?.isSeen == true
    }

    /// The deposit's amount, with what is happening and how far along it is.
    private func depositFace(_ status: OnchainDepositStatus, for quote: MintQuoteInfo) -> some View {
        let amount = status.depositAmount ?? 0
        return VStack(spacing: 4) {
            AmountLockup(
                parts: AmountFormatter.satsParts(amount, useBitcoinSymbol: settings.useBitcoinSymbol),
                role: .amountConfirm,
                value: Double(amount)
            )
            OnchainDepositProgress(
                status: status,
                requiredConfirmations: requiredConfirmations(for: quote.mintURL)
            )
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("cashu.receive.onchain-deposit")
        // Ask the mint what it waits for once there is a deposit to measure.
        .task(id: status.isSeen) {
            if status.isSeen { await flow.depositSeen() }
        }
    }

    private func requiredConfirmations(for mintURL: String?) -> Int? {
        guard let mintURL else { return nil }
        let normalized = MintURLIdentity.normalized(mintURL)
        return walletMints.all.first { MintURLIdentity.normalized($0.url) == normalized }?
            .onchainMintConfirmations
    }

    /// Copy while the QR is up. Once a deposit shows, Done, or Retry Now when
    /// adding it has failed repeatedly.
    private func primaryActionTitle(for quote: MintQuoteInfo) -> String {
        guard showsDepositFace else { return copyButtonTitle(for: quote) }
        return flow.depositStatus?.needsAttention == true ? "Retry Now" : "Done"
    }

    private func primaryAction(for quote: MintQuoteInfo) {
        guard showsDepositFace else { return copyRequest(quote.request) }
        if flow.depositStatus?.needsAttention == true {
            flow.retryIssuing()
        } else {
            dismiss()
        }
    }

    /// Full-screen success shown once ecash is issued — the exact same
    /// `PaymentStatusView` the pay/send flows use, so a received payment reads
    /// identically to a sent one (checkmark → title → detail block → Done).
    /// Stays until the user taps Done. This view is reached only after the
    /// reconciliation path has verified that ecash was issued.
    private func receiveSuccessView(_ receipt: ReceiveReceipt) -> some View {
        PaymentStatusView(
            details: receiveSuccessRows(receipt),
            phase: .success,
            successTitle: "Payment Received",
            onDone: {
                if receipt.method == .bolt12 {
                    flow.returnToRequest()
                } else {
                    dismiss()
                }
            },
            onRetry: {}
        )
    }

    private func receiveSuccessRows(_ receipt: ReceiveReceipt) -> [PaymentStatusView.DetailRow] {
        var rows: [PaymentStatusView.DetailRow] = [.init(
            label: "Amount",
            isAmount: true,
            value: formatQuoteAmount(receipt.amount, unit: receipt.unit)
        )]
        if receipt.method != .bolt11, let mint = receipt.mintName {
            rows.append(.init(
                label: "Mint",
                value: mint
            ))
        }
        return rows
    }

    private func amountSummary(for quote: MintQuoteInfo) -> some View {
        VStack(spacing: 6) {
            if let amount = quote.amount {
                // Smaller than the QR — the QR is the focal element on this
                // screen; the amount confirms it.
                CurrencyAmountDisplay(
                    amount: amount,
                    unit: quote.unit,
                    primary: $settings.amountDisplayPrimary,
                    role: .amountCompact,
                    accessibilityPrefix: "Request amount"
                )
            }
        }
    }

    // MARK: - Status Badge

    @ViewBuilder
    private var statusBadge: some View {
        Group {
            // Lightning settles in seconds: nothing while waiting, and status
            // only once money has actually arrived (DESIGN.md §6.7).
            if flow.isIssuing {
                HStack(spacing: 6) {
                    ProgressView()
                        .tint(.accentColor)
                        .scaleEffect(0.8)
                    Text("Adding to wallet…")
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .transition(.opacity)
            } else if flow.isExpired, (flow.quote?.mintableAmount ?? 0) == 0 {
                HStack(spacing: 6) {
                    Image(systemName: "xmark.circle.fill")
                        .accessibilityHidden(true)
                    Text("Expired")
                }
                .font(.subheadline.weight(.medium))
                // Same severity token as the countdown above it, which already
                // moved off Color.red — the two states of one clock.
                .foregroundStyle(ErrorSeverity.error.foreground)
                .transition(.opacity)
            } else if (flow.quote?.mintableAmount ?? 0) > 0,
                      flow.retryStatus.state == .needsAttention {
                // Repeated failures: the status line itself retries, with the
                // same trailing glyph the on-chain Status row uses.
                Button(action: { flow.retryIssuing() }) {
                    // The glyph is inline so a wrapped line still ends with it.
                    (Text("Payment received, not added yet ")
                        + Text(Image(systemName: "arrow.clockwise")).font(.footnote).foregroundStyle(.tertiary))
                    .multilineTextAlignment(.center)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    // A full touch target without moving the rows below.
                    .padding(.vertical, 12)
                    .contentShape(Rectangle())
                    .padding(.vertical, -12)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Payment received, not added to your wallet yet. It's safe and we'll keep trying.")
                .accessibilityHint("Tries to add the payment to your wallet again")
                .transition(AnyTransition.opacity.combined(with: .leavesInert))
            } else if (flow.quote?.mintableAmount ?? 0) > 0,
                      flow.retryStatus.state == .retryScheduled {
                Text("Payment received, retrying")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .transition(.opacity)
            } else if (flow.quote?.mintableAmount ?? 0) > 0 {
                Text("Adding to wallet…")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .transition(.opacity)
            } else if let quote = flow.quote,
                      quote.paymentMethod == .bolt12,
                      quote.amountIssued > 0,
                      quote.mintableAmount == 0 {
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.seal.fill")
                        .symbolEffect(.bounce, value: reduceMotion ? nil : quote.amountIssued)
                        .accessibilityHidden(true)
                    Text("Ready for another payment")
                }
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.secondary)
                // The one line here that celebrates: a reusable offer has been
                // paid and is ready again, so it scales in and its seal bounces.
                .transition(reduceMotion ? .opacity : .asymmetric(insertion: .scale(scale: 0.9).combined(with: .opacity), removal: .opacity))
            } else if flow.quote?.state == .paid || flow.quote?.state == .issued {
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.seal.fill")
                        .accessibilityHidden(true)
                    Text("Payment detected")
                }
                // Quiet intermediate — payment seen but not yet minted into the
                // balance, so it fades in plainly: no scale, no bounce.
                // Monochrome (not green): green is reserved for the final
                // "Payment Received" celebration below (DESIGN.md — retired the
                // small worded green success badge).
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.secondary)
                .transition(.opacity)
            }
        }
        .animation(CashuMotion.crossFade, value: flow.receipt != nil)
        .animation(CashuMotion.crossFade, value: flow.isIssuing)
        .animation(CashuMotion.crossFade, value: flow.isExpired)
        .animation(CashuMotion.crossFade, value: flow.retryStatus.state)
    }

    // MARK: - Helpers

    private func formatTimeRemaining(_ seconds: TimeInterval) -> String {
        guard seconds > 0 else { return "Expired" }
        let total = Int(seconds)
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60

        // The smaller unit always takes two digits ("12m 09s"), so the line
        // keeps its length as the count passes 10 and doesn't shift sideways.
        if hours >= 1 {
            // 23h 59m — under-an-hour precision isn't useful at this scale
            return minutes > 0 ? "\(hours)h \(twoDigits(minutes))m" : "\(hours)h"
        }
        if minutes >= 1 {
            // 12m 30s — seconds matter once we're under the hour
            return "\(minutes)m \(twoDigits(secs))s"
        }
        // Sub-minute, urgency: just seconds
        return "\(secs)s"
    }

    private func twoDigits(_ value: Int) -> String {
        value < 10 ? "0\(value)" : "\(value)"
    }

    private func copyButtonTitle(for quote: MintQuoteInfo) -> String {
        "Copy \(quote.paymentMethod.requestDisplayName)"
    }

    private func blockExplorerURL(for quote: MintQuoteInfo) -> URL? {
        guard quote.paymentMethod == .onchain else { return nil }

        if let txid = flow.deposit?.txid {
            return OnchainExplorer.transactionWebURL(
                for: txid,
                address: quote.request,
                mintURL: quote.mintURL
            )
        }

        return OnchainExplorer.addressWebURL(for: quote.request, mintURL: quote.mintURL)
    }

    private func blockExplorerLabel(for quote: MintQuoteInfo) -> String {
        guard quote.paymentMethod == .onchain else {
            return "View in block explorer"
        }

        return flow.deposit == nil
            ? "View address in block explorer"
            : "View transaction in block explorer"
    }

    /// Defensive cap for the payer-facing BOLT12 offer description.
    static let maxOfferDescriptionLength = 640

    private func shareQuoteRequest(_ request: String) {
        qrShareText = request
        showShareSheet = true
        commitReceivePrivacy()
    }

    private func copyRequest(_ request: String) {
        commitReceivePrivacy()
        let copiedItem = flow.quote?.paymentMethod == .onchain
            ? "Bitcoin address"
            : "payment request"
        Clipboard.copy(request, confirmation: "Copied \(copiedItem)")
    }
}

#if DEBUG
#Preview {
    let walletManager = WalletManager()
    ReceiveLightningView(walletManager: walletManager)
        .wallet(walletManager)
        .environmentObject(PaymentRailRegistry.preview())
}
#endif
