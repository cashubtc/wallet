import SwiftUI
import Cdk

private struct ReceiveRequestFailure {
    enum Retry {
        case setReusableAmount(amount: UInt64, mintURL: String?, unit: String)
        case amountlessOffer(forceNew: Bool, mintURL: String?, unit: String)
        case create(method: PaymentMethodKind, amountless: Bool, forceNew: Bool)

        var method: PaymentMethodKind {
            switch self {
            case .setReusableAmount, .amountlessOffer:
                return .bolt12
            case .create(let method, _, _):
                return method
            }
        }
    }

    let title: String
    let message: String
    let retry: Retry
}

/// The mint a Receive Bitcoin request uses. Picking a mint on that screen
/// applies to this receive only, so the pick lives on the screen and the
/// wallet's default mint is never changed by it. With no pick, or once the
/// picked mint has been removed, the receive falls back to the default mint,
/// and then to the first mint.
enum ReceiveMintSelection {
    static func mint(in mints: [MintInfo], pickedURL: String?, defaultMint: MintInfo?) -> MintInfo? {
        if let pickedURL, let picked = mints.first(where: { $0.url == pickedURL }) {
            return picked
        }
        return defaultMint ?? mints.first
    }
}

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
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @ObservedObject private var npcService = NPCService.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var amountString = ""
    @State private var selectedMethod: PaymentMethodKind = .bolt11
    /// BOLT12 only: when true the offer is amountless (sender chooses).
    @State private var isAmountless = false
    @State private var showMethodPicker = false
    /// A pick from the method picker, applied once the picker has gone.
    @State private var pendingMethodOption: ReceiveMethodOption?
    @State private var showLightningAddress = false
    @State private var mintQuote: MintQuoteInfo?
    @State private var isCreatingRequest = false
    @State private var isMinting = false
    @State private var isCheckingPayment = false
    @State private var mintRetryStatus = MintQuoteRetryStatus()
    @State private var isPaid = false
    @State private var receivedAmount: UInt64?
    @State private var reusablePaymentObservation = ReusableMintPaymentObservation()
    @State private var requestFailure: ReceiveRequestFailure?
    @State private var showMintPicker = false
    /// The mint picked on this screen, for this receive only. Nil until the
    /// person picks one, so the screen opens on the default mint.
    @State private var pickedMintURL: String?
    /// Reusable BOLT12 offer: drives the Amount-row pencil → amount picker sheet.
    @State private var showReusableAmountPicker = false
    /// Reusable BOLT12 offer: drives the Description-row pencil → editor sheet.
    @State private var showReusableDescriptionEditor = false
    /// Description the next reusable BOLT12 offer is minted with. Initialized
    /// once from the last presented amountless offer for this mint and unit, so
    /// reopening reloads the described offer instead of minting a duplicate (CDK
    /// never returns offer descriptions — the local memo is the only record).
    @State private var offerDescription: String?
    @State private var offerDescriptionLoaded = false
    /// VoiceOver Share action for the QR cards: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false
    @State private var qrShareText = ""
    @State private var quoteStatusTask: Task<Void, Never>?
    @State private var requestCreationTask: Task<Void, Never>?
    @State private var expiryTimeRemaining: TimeInterval = 0
    @State private var expiryTimer: Timer?
    @State private var isExpired = false
    @State private var onchainObservation: OnchainPaymentObservation?
    /// The person asked for the address's QR back while a deposit is shown.
    @State private var showsDepositQR = false
    /// Block-explorer watch for the address on screen. The mint says nothing
    /// until it credits a deposit, so this is the only source of "in mempool"
    /// and confirmations (DESIGN.md → On-chain receive status).
    @State private var onchainObservationTask: Task<Void, Never>?
    /// When the address on screen was made: its ⋯ menu says so (§8).
    @State private var quoteCreatedAt: Date?
    @State private var monitoredQuoteId: String?
    /// On-chain quotes abandoned via "Use new address" — a payment may already
    /// be racing toward the old address, so keep checking them for the life of
    /// the sheet (Android parity). Mint-status checks only; no explorer polling.
    @State private var abandonedOnchainQuoteIds: [String] = []
    @State private var abandonedQuoteTask: Task<Void, Never>?

    // Multi-unit mint: the user's explicit unit pick for this receive (nil = the
    // mint's default mintable unit), plus the picker flag.
    @State private var selectedReceiveUnit: String?
    @State private var showUnitPicker = false

    init(quote: MintQuoteInfo? = nil, pushed: Bool = false) {
        opensOnRequest = quote != nil
        isPushedPage = pushed && quote != nil
        _mintQuote = State(initialValue: quote)
        // A stored mint deposit reopened from History shows that address,
        // whatever the remembered default; the switch can still change it.
        _receivePrivacy = State(initialValue: quote == nil ? nil : .private)
        _selectedMethod = State(initialValue: quote?.paymentMethod ?? .bolt11)
        _isAmountless = State(initialValue: quote?.isAmountless ?? false)
        _quoteCreatedAt = State(initialValue: quote?.createdAt ?? quote?.updatedAt)
        _offerDescription = State(initialValue: quote.flatMap {
            CashuRequestStore.shared.intent(forQuoteId: $0.id)?.memo ?? $0.description
        })
        _offerDescriptionLoaded = State(initialValue: quote != nil)
    }

    @State private var showTechnicalDetails = false

    private func detailTransaction(for quote: MintQuoteInfo) -> WalletTransaction? {
        walletManager.transactions.first { $0.quoteId == quote.id || $0.id == quote.id }
    }

    @State private var requestSize = RequestSheetSize()

    // A stored request opens compact. From the keypad or loading face, keep
    // the current detent until we can animate directly to the measured one.
    private var usesRequestDetent: Bool {
        showsCompactRequest && (opensOnRequest || requestSize.height != nil)
    }

    private var showsCompactRequest: Bool {
        if showsOwnAddress { return ownAddress != nil }
        return mintQuote != nil && !isPaid && requestFailure == nil
    }

    // MARK: Source (onchain-wallet.md §1)

    /// Mints that hand out on-chain deposit addresses: the Spending sources.
    private var receiveSpendingMints: [MintInfo] {
        let mints = walletManager.mints.isEmpty
            ? (walletManager.activeMint.map { [$0] } ?? [])
            : walletManager.mints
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

    /// On-chain receive into the wallet's own address.
    private var showsOwnAddress: Bool {
        selectedMethod == .onchain && requestFailure == nil && !isPaid
            && receivePrivacyChoice.resolved(default: currentReceivePrivacy) == .standard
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
        if let mintQuote, mintQuote.paymentMethod == .onchain, let url = mintQuote.mintURL { return url }
        if let mint = receiveMint, mint.supportedMintMethods.contains(.onchain) { return mint.url }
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

    private func pickReceiveSource(_ option: PaymentSourceOption) {
        let privacy = option.privacy
        if privacy != currentReceivePrivacy {
            receivePrivacy = privacy
            receivePrivacyFlipped = true
        }
        if let url = option.mintURL, url != receiveSpendingMintURL || onchainMintQuote == nil {
            receiveMintURL = url
            if mintQuote?.paymentMethod == .onchain, mintQuote?.mintURL != url {
                // A payment may already be on its way to the old address.
                trackAbandonedOnchainQuote()
                createRequest(method: .onchain, amountless: false, mintURL: url)
                return
            }
        }
        receivePrivacyChanged()
    }

    /// The shown on-chain request was copied or shared, or a payment to it
    /// arrived: a picked source becomes the remembered Receive preference.
    private func commitReceivePrivacy() {
        guard receivePrivacyFlipped, selectedMethod == .onchain, receivePrivacyChoice.showsSwitch else { return }
        settings.receivePrivacyPreference = currentReceivePrivacy
    }

    /// The source changed under the QR: swap to the other address, making it
    /// the first time it's needed.
    private func receivePrivacyChanged() {
        guard selectedMethod == .onchain else { return }
        if showsOwnAddress {
            if ownAddress == nil { createOwnAddress() }
        } else if onchainMintQuote == nil, !isCreatingRequest {
            createRequest(method: .onchain, amountless: false, mintURL: receiveSpendingMintURL)
        }
    }

    private func createOwnAddress() {
        ownAddressTask?.cancel()
        ownAddressError = nil
        let amount = amountSats > 0 ? amountSats : nil
        ownAddressTask = Task { @MainActor in
            do {
                let request = try await rails.onchain.receiveRequest(amountSat: amount)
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
        guard !showsOwnAddress, let mintQuote, mintQuote.paymentMethod == .onchain else { return nil }
        return mintQuote
    }

    /// Every on-chain receive state (the mint's address or the wallet's own,
    /// being made or shown) wears one card, so picking another source changes
    /// values in place and the sheet keeps its height.
    private var showsOnchainCard: Bool {
        guard selectedMethod == .onchain, requestFailure == nil, !isPaid else { return false }
        if showsOwnAddress { return ownAddressError == nil }
        return onchainMintQuote != nil || isCreatingRequest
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
        let mintDeposit: OnchainReceiveCard<EmptyView>.Deposit? = quote.flatMap { quote in
            showsDepositFace(for: quote)
                ? .init(status: depositStatus(for: quote), requiredConfirmations: requiredConfirmations(for: quote.mintURL))
                : nil
        }
        let deposit = own ? (showsDepositQR ? nil : ownDeposit) : mintDeposit
        let explorer: OnchainReceiveCard<EmptyView>.Explorer? = own
            ? ownExplorer
            : quote.flatMap { quote in
                blockExplorerURL(for: quote).map { .init(label: blockExplorerLabel(for: quote), url: $0) }
            }
        let mintName = quote.flatMap(mintDisplayValue(for:)) ?? receiveMint?.name
        let needsAttention = quote.map { depositStatus(for: $0).needsAttention } ?? false
        OnchainReceiveCard(
            paymentURI: own ? ownAddress?.paymentURI : quote?.request,
            address: own ? ownAddress?.address : quote?.request,
            amountText: (own ? ownAddress?.amountSat : nil)
                .map { AmountFormatter.sats($0, useBitcoinSymbol: useSymbol) } ?? "Any amount",
            deposit: deposit.map { .init(status: $0.status, requiredConfirmations: $0.requiredConfirmations) },
            explorer: explorer.map { .init(label: $0.label, url: $0.url) },
            addressStatus: quote.flatMap { quote in
                if case .expired = depositStatus(for: quote) { return .expired }
                return nil
            },
            primaryTitle: deposit == nil
                ? (shownOnchainURIIsRequest ? "Copy Request" : "Copy Address")
                : (needsAttention ? "Retry Now" : "Done"),
            primaryHint: deposit == nil
                ? (shownOnchainURIIsRequest ? "Copies the payment request with its amount" : "Copies the Bitcoin address")
                : "Closes this screen",
            isBusy: isCreatingRequest && !own,
            routeRow: { receiveRouteRow(mintName: mintName) },
            onCopy: copyShownOnchainAddress,
            onCopyAddress: copyBareOnchainAddress,
            onShare: shareShownOnchainAddress,
            onPrimary: {
                if deposit == nil {
                    copyShownOnchainAddress()
                } else if quote != nil, needsAttention {
                    retryPendingMintQuote()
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
        .sheet(isPresented: $showTechnicalDetails) {
            if let quote {
                if let request = CashuRequestStore.shared.intent(forQuoteId: quote.id) {
                    RequestTechnicalDetailsView(request: request)
                } else if let transaction = detailTransaction(for: quote) {
                    TransactionTechnicalDetailsView(transaction: transaction)
                }
            }
        }
        // The mint's address: monitor it while it's the one on screen.
        .task(id: quote?.id) {
            guard let quote else { return }
            startDisplayingQuote(quote)
            await walletManager.loadTransactions(includeRemoteObservations: false)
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
            UIPasteboard.general.string = uri
            HapticFeedback.notification(.success)
            ConfirmationToast.show(OnchainReceiveCopy.toast(for: uri))
        } else {
            copyRequest(uri)
        }
    }

    /// The Address row: the bare address, whatever the QR carries.
    private func copyBareOnchainAddress() {
        guard let address = showsOwnAddress ? ownAddress?.address : onchainMintQuote?.request else { return }
        commitReceivePrivacy()
        UIPasteboard.general.string = address
        HapticFeedback.notification(.success)
        ConfirmationToast.show("Copied Bitcoin address")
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
                if let failure = requestFailure {
                    requestFailureView(failure)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if showsOnchainCard {
                    // One card for both sources: a pick changes values only.
                    onchainCard
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if showsOwnAddress {
                    ownAddressFailure
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if isPaid, let quote = mintQuote {
                    // Payment received → the same full-screen success the pay/send
                    // flows use, replacing the (now-useless) QR entirely.
                    receiveSuccessView(quote: quote)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let quote = mintQuote {
                    requestDisplayView(quote: quote)
                        .transition(reduceMotion ? AnyTransition.opacity.combined(with: .leavesInert) : .asymmetric(
                            insertion: .move(edge: .trailing).combined(with: .opacity),
                            // Fast exit: when the payment lands, the QR clears
                            // quickly so the success terminal's staged check
                            // owns the moment.
                            removal: AnyTransition.opacity.animation(CashuMotion.crossFade)
                                .combined(with: .leavesInert)
                        ))
                } else if isCreatingRequest && (isAmountlessOffer || selectedMethod == .onchain) {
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
            .animation(CashuMotion.reflow, value: mintQuote != nil)
            .animation(CashuMotion.reflow, value: isPaid)
            .animation(CashuMotion.reflow, value: requestFailure != nil)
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
                } else if requestFailure == nil, let quote = mintQuote, !isPaid {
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
                                .disabled(isCreatingRequest)
                                if quote.paymentMethod == .bolt12 {
                                    Button {
                                        createNewAmountlessOffer(for: quote)
                                    } label: {
                                        Label(
                                            isCreatingRequest ? "Creating…" : "New reusable invoice",
                                            systemImage: "arrow.2.squarepath"
                                        )
                                    }
                                    .disabled(isCreatingRequest)
                                } else {
                                    if depositStatus(for: quote).isSeen {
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
                                        trackAbandonedOnchainQuote()
                                        createRequest(method: .onchain, amountless: false, forceNew: true)
                                    } label: {
                                        Label(
                                            isCreatingRequest ? "Creating…" : "New address",
                                            systemImage: "arrow.clockwise"
                                        )
                                    }
                                    .disabled(isCreatingRequest)
                                    // The mint-only facts live here, so the
                                    // card reads the same for both rails (§8).
                                    if let created = quote.createdAt ?? quoteCreatedAt {
                                        Section("Created \(created.formatted(date: .abbreviated, time: .shortened))") {}
                                    }
                                    if CashuRequestStore.shared.intent(forQuoteId: quote.id) != nil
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
                            .disabled(isCreatingRequest)
                            .accessibilityLabel("Share request")
                        }
                    }
                } else if requestFailure == nil && shouldShowMethodPicker && !isPaid {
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
                        .disabled(isCreatingRequest)
                        // Both reusable options share title + glyph, so the
                        // descriptor is what tells "fixed" from "any amount".
                        .accessibilityLabel("Receive method: \(selectedOption.friendlyTitle), \(selectedOption.friendlyDescriptor)")
                        .accessibilityHint("Opens the receive method picker")
                    }
                }

                // Unit selector — only in the amount-entry state, for a mint that
                // can mint more than one unit (on-chain is amountless, no unit).
                // Declared after the method button so it sits to its right.
                if requestFailure == nil, mintQuote == nil, selectedMethod != .onchain,
                   let mint = receiveMint, mint.supportsMultipleMintUnits {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showUnitPicker = true
                        } label: {
                            Text(effectiveUnit.uppercased())
                                .font(.subheadline.weight(.semibold))
                        }
                        .disabled(isCreatingRequest)
                        .accessibilityLabel("Unit: \(effectiveUnit.uppercased())")
                        .accessibilityHint("Choose the unit to mint")
                    }
                }
            }
            .sheet(isPresented: $showMintPicker) {
                // onSelect keeps the pick on this screen. Without it the shared
                // picker also saves the tapped mint as the wallet's default.
                MintSelectorSheet(
                    selectedMint: Binding(
                        get: { receiveMint },
                        set: { pickedMintURL = $0?.url }
                    ),
                    onSelect: { pickedMintURL = $0.url }
                )
                    .environmentObject(walletManager)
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
                    units: receiveMint?.mintUnits ?? ["sat"],
                    selectedUnit: effectiveUnit,
                    onSelect: selectReceiveUnit
                )
            }
            .onAppear {
                syncSelectedMethodWithActiveMint()
                loadStoredOfferDescriptionIfNeeded()
            }
            .onChange(of: receiveMint?.id) {
                syncSelectedMethodWithActiveMint()
                // Drop the previous mint's description and re-restore.
                offerDescription = nil
                offerDescriptionLoaded = false
                loadStoredOfferDescriptionIfNeeded()
            }
            .onChange(of: mintSupportsBolt12Description) {
                offerDescription = nil
                offerDescriptionLoaded = false
                loadStoredOfferDescriptionIfNeeded()
            }
            .onChange(of: effectiveUnit) {
                offerDescriptionLoaded = false
                loadStoredOfferDescriptionIfNeeded()
            }
            .onChange(of: selectedMethod) {
                requestFailure = nil
                onchainObservation = nil
                // `isAmountless` is owned by the picked `ReceiveMethodOption` now
                // (set in `applyMethodOption`); don't recompute it from the empty
                // field here — that would fight the user's explicit picker choice.
            }
            .onChange(of: mintQuote?.id) { _, quoteID in
                mintRetryStatus = quoteID.map(walletManager.mintQuoteRetryStatus)
                    ?? MintQuoteRetryStatus()
                showsDepositQR = false
            }
            .onChange(of: mintRetryStatus.state) { oldState, newState in
                // On-chain announces through its Status row; the attention
                // notice announces itself.
                guard oldState != newState, mintQuote?.paymentMethod != .onchain,
                      newState == .retryScheduled else { return }
                AccessibilityNotification.Announcement("Payment received. Retrying automatically.").post()
            }
            .onChange(of: entryUnit) { oldUnit, newUnit in
                // Only the sats↔fiat display flip re-expresses the typed string.
                // A non-sat mint unit is entered directly and must not be
                // reinterpreted through the sat price.
                guard isSatReceive else { return }
                // Flip (or a price load that changes the effective unit): carry
                // the typed amount across, converted, so it stays equivalent.
                amountString = AmountFormatter.entryConverted(raw: amountString, from: oldUnit, to: newUnit)
            }
            .onDisappear {
                requestCreationTask?.cancel()
                requestCreationTask = nil
                isCreatingRequest = false
                quoteStatusTask?.cancel()
                expiryTimer?.invalidate()
                quoteStatusTask = nil
                expiryTimer = nil
                monitoredQuoteId = nil
                abandonedQuoteTask?.cancel()
                abandonedQuoteTask = nil
                onchainObservationTask?.cancel()
                onchainObservationTask = nil
                ownAddressTask?.cancel()
                ownAddressTask = nil
            }
    }

    // MARK: - Computed Properties

    /// The mint this receive uses: the screen's own pick, else the default
    /// mint. A request on screen always speaks for its own quote's mint.
    private var receiveMint: MintInfo? {
        ReceiveMintSelection.mint(
            in: walletManager.mints,
            pickedURL: pickedMintURL,
            defaultMint: walletManager.activeMint
        )
    }

    private var availableMintMethods: [PaymentMethodKind] {
        var methods = receiveMint?.supportedMintMethods ?? [.bolt11]
        // The on-chain rail can always give an address of its own.
        if rails.onchain.isAvailable, !methods.contains(.onchain) {
            methods.append(.onchain)
        }
        let orderedMethods = PaymentMethodKind.allCases.filter { methods.contains($0) }
        return orderedMethods.isEmpty ? [.bolt11] : orderedMethods
    }

    /// Fail closed: only mints that advertised NUT-04 bolt12 description=true
    /// get a Description row / description minting.
    private var mintSupportsBolt12Description: Bool {
        if let mintQuote {
            return walletManager.mints.first { $0.url == mintQuote.mintURL }?.supportsBolt12MintDescription == true
        }
        return receiveMint?.supportsBolt12MintDescription == true
    }

    /// Description threaded into mintQuote only when the mint advertises it.
    private var advertisedOfferDescription: String? {
        mintSupportsBolt12Description ? offerDescription : nil
    }

    /// Picker rows are derived from the mint's supported payment methods.
    private var availableMethodOptions: [ReceiveMethodOption] {
        ReceiveMethodOption.options(for: availableMintMethods)
    }

    /// The option mirroring the current (selectedMethod, isAmountless) state —
    /// drives the picker highlight and the nav-bar switcher.
    private var selectedOption: ReceiveMethodOption {
        ReceiveMethodOption.current(method: selectedMethod, isAmountless: isAmountless)
    }

    private var shouldShowMethodPicker: Bool {
        // Count user-facing options rather than raw mint capabilities.
        availableMethodOptions.count > 1
    }

    private var screenTitle: String {
        if showsOwnAddress {
            if let ownAddress, rails.onchain.incomingTransaction(to: ownAddress.address) != nil {
                return "Receiving Bitcoin"
            }
            return "Bitcoin Address"
        }
        let method = requestFailure?.retry.method ?? mintQuote?.paymentMethod
        guard let method else { return "Receive" }

        switch method {
        case .bolt11:
            return "Lightning Invoice"
        case .bolt12:
            return "Reusable Invoice"
        case .onchain:
            // Seen is not received: the title waits for the ecash.
            if requestFailure == nil, let mintQuote, depositStatus(for: mintQuote).isSeen {
                return "Receiving Bitcoin"
            }
            return "Bitcoin Address"
        }
    }

    private func requestFailureTitle(for method: PaymentMethodKind) -> String {
        method == .onchain ? "Couldn't Create Address" : "Couldn't Create Invoice"
    }

    private func requestFailureView(_ failure: ReceiveRequestFailure) -> some View {
        PaymentStatusView(
            details: [],
            phase: .failure(message: failure.message),
            failureTitle: failure.title,
            onDone: { requestFailure = nil },
            onRetry: { retryRequest(failure.retry) }
        )
    }

    private func retryRequest(_ retry: ReceiveRequestFailure.Retry) {
        requestFailure = nil
        switch retry {
        case .setReusableAmount(let amount, let mintURL, let unit):
            setReusableOfferAmount(amount, mintURL: mintURL, unit: unit)
        case .amountlessOffer(let forceNew, let mintURL, let unit):
            loadOrCreateAmountlessOffer(forceNew: forceNew, mintURL: mintURL, unit: unit)
        case .create(let method, let amountless, let forceNew):
            createRequest(method: method, amountless: amountless, forceNew: forceNew)
        }
    }

    /// The unit the keypad is entering in: fiat only when fiat is primary AND a
    /// price is loaded, else sats (mirrors `CurrencyAmountDisplay.effectivePrimary`).
    private var entryUnit: AmountDisplayPrimary {
        priceService.entryUnit(preferred: settings.amountDisplayPrimary)
    }

    /// Satoshis represented by the typed amount, interpreted per `entryUnit`.
    /// Zero outside sat mode (a non-sat amount has no sat value).
    private var amountSats: UInt64 {
        guard isSatReceive else { return 0 }
        return AmountFormatter.entrySats(raw: amountString, unit: entryUnit)
    }

    // MARK: - Active mint unit

    /// The unit this receive will mint into — the user's pick when the mint can
    /// mint it, otherwise the mint's default mintable unit. Auto-resets when the
    /// active mint changes to one that can't mint the selection.
    private var effectiveUnit: String {
        mintQuote?.unit ?? receiveMint?.resolvedMintUnit(selectedReceiveUnit) ?? "sat"
    }

    private var isSatReceive: Bool { effectiveUnit.lowercased() == "sat" }
    private var receiveUnitCurrency: any Currency { CurrencyRegistry.currency(forMintUnit: effectiveUnit) }
    private var receiveUnitDecimals: Int { receiveUnitCurrency.decimals }

    /// The amount actually minted, in the active unit's base units (sats for
    /// sat; cents for eur/usd; integer for a custom unit).
    private var amountBaseUnits: UInt64 {
        isSatReceive ? amountSats : AmountFormatter.entryBaseUnits(raw: amountString, decimals: receiveUnitDecimals)
    }

    /// Big-number display for a non-sat entry, formatted in the active unit.
    private var receiveUnitEntryDisplay: String {
        CurrencyAmount(value: amountBaseUnits, currency: receiveUnitCurrency).formatted()
    }

    private func selectReceiveUnit(_ unit: String) {
        selectedReceiveUnit = unit
        // The typed amount's meaning changes with the unit — clear it.
        amountString = ""
        requestFailure = nil
        HapticFeedback.selection()
    }

    /// Format a mint-quote amount in its own unit: sats keep the existing style,
    /// other units render via their `Currency` (e.g. "€5.00").
    private func formatQuoteAmount(_ amount: UInt64, unit: String) -> String {
        unit.lowercased() == "sat"
            ? AmountFormatter.sats(amount, useBitcoinSymbol: settings.useBitcoinSymbol)
            : CurrencyAmount(value: amount, currency: CurrencyRegistry.currency(forMintUnit: unit)).formatted()
    }

    /// The one path that submits no amount: a BOLT12 offer with "Any amount" lit.
    /// Everything else (BOLT11, on-chain, a BOLT12 offer with a typed amount)
    /// requires a positive value.
    private var isAmountlessOffer: Bool {
        selectedMethod == .bolt12 && isAmountless
    }

    private var canCreateRequest: Bool {
        guard !isCreatingRequest else { return false }
        if isAmountlessOffer { return true }
        return amountBaseUnits > 0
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
            if let mint = receiveMint {
                mintSelector(mint: mint)
                    .disabled(isCreatingRequest)
                    // Aligned to the number pad below, not the CTA.
                    .padding(.horizontal, NumberPadMetrics.gutter)
                    .padding(.bottom, 8)
            }

            Group {
                if isSatReceive {
                    NumberPadAmountInput(amountString: $amountString, unit: entryUnit)
                } else {
                    NumberPadAmountInput(amountString: $amountString, decimals: receiveUnitDecimals)
                }
            }
            .padding(.horizontal, NumberPadMetrics.gutter)
            .onChange(of: amountString) { _, newValue in
                // Typing a digit takes over from the amountless offer.
                if isAmountless && !newValue.isEmpty { isAmountless = false }
            }

            Button(action: createRequest) {
                LoadingButtonLabel(
                    title: selectedMethod.createActionTitle,
                    isLoading: isCreatingRequest
                )
            }
            // Quiet tonal fill, matching Android's gray keypad CTA — the white
            // ink stays reserved for the pay-confirm commit.
            .flatSheetSecondaryButton()
            .accessibilityIdentifier("receive-lightning-create-request")
            .accessibilityLabel(selectedMethod.createActionTitle)
            .accessibilityValue(isCreatingRequest ? "In progress" : "")
            .disabled(!canCreateRequest)
            .padding(.horizontal)
            .padding(.top, 16)
            .padding(.bottom, 16)
        }
    }

    private var amountHero: some View {
        VStack(spacing: 12) {
            if selectedMethod == .onchain {
                methodBadge
                    .transition(.opacity)
            }

            if isSatReceive {
                CurrencyAmountDisplay(
                    sats: amountSats,
                    primary: $settings.amountDisplayPrimary,
                    entryRaw: amountString
                )
                .accessibilityElement(children: .combine)
                .accessibilityLabel("Request amount: \(amountString.isEmpty ? "0" : amountString) sats")
            } else {
                // Non-sat mint unit: show it directly, no BTC-price flip.
                AmountLockup(
                    parts: AmountParts.parse(receiveUnitEntryDisplay),
                    role: .amountHero,
                    value: Double(amountBaseUnits),
                    accessibilityPrefix: "Request amount"
                )
            }
        }
        .animation(CashuMotion.settle, value: selectedMethod)
    }

    /// All-caps "ON-CHAIN" label sitting above the amount. On-chain receive is
    /// unusual enough to warrant the callout; Lightning and reusable invoices
    /// rely on the nav-bar glyph alone, so this only renders for on-chain.
    private var methodBadge: some View {
        Text(selectedMethod.displayName.uppercased())
            .font(.caption.weight(.medium))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(.quaternary, in: Capsule())
            .accessibilityLabel("Method: \(selectedMethod.friendlyTitle)")
    }

    /// Shown while auto-creating a request (amountless BOLT12 or onchain address),
    /// between the picker dismissing and the QR sliding in.
    private var creatingOverlay: some View {
        let label = selectedMethod == .onchain ? "Generating address" : "Creating reusable invoice"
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
            onChooseMint: walletManager.mints.count > 1 ? { showMintPicker = true } : nil
        )
    }

    // MARK: - Request Display View

    /// Receive and History share the QR, amount, status, details, and actions.
    @ViewBuilder
    private func requestDisplayView(quote: MintQuoteInfo) -> some View {
        VStack(spacing: 0) {
            PaymentDetailContent(fitsContent: true) { qrSize in
                // Once a deposit is seen its amount takes the QR's place, in
                // the same square, so the sheet keeps its height.
                let showsDeposit = showsDepositFace(for: quote)
                ZStack {
                    PaymentCodeCard(
                        content: quote.request, size: qrSize,
                        isLoading: isCreatingRequest,
                        onCopy: { copyRequest(quote.request) },
                        onShare: { shareQuoteRequest(quote.request) }
                    )
                    .opacity(showsDeposit ? 0 : 1)
                    .allowsHitTesting(!showsDeposit)
                    .accessibilityHidden(showsDeposit)
                    if quote.paymentMethod == .onchain {
                        depositFace(for: quote)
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
                    if quote.paymentMethod != .onchain { statusBadge }

                    if quote.paymentMethod == .bolt11, quote.amountPaid == 0,
                       !isPaid && !isExpired && expiryTimeRemaining > 0 {
                        HStack(spacing: 5) {
                            Image(systemName: "timer").font(.caption2)
                            // Ticks every second on a centred line: tabular
                            // digits keep the line from shuffling sideways.
                            Text("Expires in \(formatTimeRemaining(expiryTimeRemaining))")
                                .font(.footnote)
                                .monospacedDigit()
                        }
                        .foregroundStyle(expiryTimeRemaining < 60
                            ? ErrorSeverity.error.foreground : Color.primary.opacity(0.5))
                    }

                    DetailRowGroup {
                        if quote.paymentMethod == .onchain, showsReceiveRouteRow {
                            receiveRouteRow(mintName: mintDisplayValue(for: quote))
                        }
                        if quote.paymentMethod == .onchain {
                            // An address that expired with nothing paid has no
                            // amount to show, so it says so in a Status row.
                            if case .expired = depositStatus(for: quote) {
                                OnchainDepositStatusRow(
                                    status: .expired,
                                    useBitcoinSymbol: settings.useBitcoinSymbol
                                )
                            }
                            PaymentMetadataRow(label: "Address", value: PaymentRequestDecoder.middleTruncated(quote.request),
                                               symbol: "doc.on.doc", hint: "Copies the Bitcoin address") {
                                copyRequest(quote.request)
                            }
                            .disabled(isCreatingRequest)
                            .opacity(isCreatingRequest ? 0.5 : 1)
                        }
                        PaymentMetadataRow(label: "Mint", value: mintDisplayValue(for: quote) ?? "Unknown mint")
                        if quote.paymentMethod == .bolt12 && mintSupportsBolt12Description {
                            // With nothing written yet the row is the action itself.
                            let written = CashuRequestStore.shared.intent(forQuoteId: quote.id)?.memo ?? quote.description
                            let description = written?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                                ? written : nil
                            PaymentMetadataRow(
                                label: "Description",
                                value: description ?? "",
                                actionLabel: description == nil ? "Add a description" : nil,
                                action: { showReusableDescriptionEditor = true }
                            )
                            .disabled(isCreatingRequest)
                            .opacity(isCreatingRequest ? 0.5 : 1)
                        } else if let description = CashuRequestStore.shared.intent(forQuoteId: quote.id)?.displayDescription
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
                            .disabled(isCreatingRequest)
                            .opacity(isCreatingRequest ? 0.5 : 1)
                            if quote.amountIssued > 0 {
                                PaymentMetadataRow(label: "Total received",
                                          value: formatQuoteAmount(quote.amountIssued, unit: quote.unit))
                            }
                        }
                        if let explorerURL = blockExplorerURL(for: quote) {
                            PaymentExplorerLink(label: blockExplorerLabel(for: quote), url: explorerURL)
                        }
                        if CashuRequestStore.shared.intent(forQuoteId: quote.id) != nil || detailTransaction(for: quote) != nil {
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
            .disabled(isCreatingRequest)
            // Arrives where the amount's Create button was, so it waits out
            // the swap before taking a tap.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { requestSize.action = $0 }
        }
        .activityNestedSurface(isPresented: $showTechnicalDetails, pushes: isPushedPage) {
            if let request = CashuRequestStore.shared.intent(forQuoteId: quote.id) {
                RequestTechnicalDetailsView(request: request)
            } else if let transaction = detailTransaction(for: quote) {
                TransactionTechnicalDetailsView(transaction: transaction)
            }
        }
        .task(id: quote.id) {
            await walletManager.loadTransactions(includeRemoteObservations: false)
        }
        .onAppear { startDisplayingQuote(quote) }
        .onChange(of: mintQuote?.id) {
            if let quote = mintQuote { startDisplayingQuote(quote) }
        }
        .sheet(isPresented: $showReusableAmountPicker) {
            CashuRequestAmountPickerSheet(
                currentAmount: quote.isAmountless ? nil : quote.amount,
                unit: quote.unit,
                onSelect: { setReusableOfferAmount($0, mintURL: quote.mintURL, unit: quote.unit) }
            )
        }
        .sheet(isPresented: $showReusableDescriptionEditor) {
            if mintSupportsBolt12Description {
                ReusableOfferDescriptionSheet(
                    currentDescription: CashuRequestStore.shared.intent(forQuoteId: quote.id)?.memo
                        ?? quote.description,
                    onDone: { setReusableOfferDescription($0) }
                )
            }
        }
    }

    private func startDisplayingQuote(_ quote: MintQuoteInfo) {
        reusablePaymentObservation.startObserving(quoteID: quote.id, amountIssued: quote.amountIssued)
        if quote.paymentMethod == .bolt12 { persistReceiveIntent(for: quote) }
        mintRetryStatus = walletManager.mintQuoteRetryStatus(quoteID: quote.id)
        startQuoteMonitoring(for: quote)
        if quote.paymentMethod == .onchain { startOnchainObservation(for: quote) }
        if quote.paymentMethod != .bolt12 { startExpiryCountdown(quote: quote) }
    }

    private func showsDepositFace(for quote: MintQuoteInfo) -> Bool {
        quote.paymentMethod == .onchain && !showsDepositQR && depositStatus(for: quote).isSeen
    }

    /// The deposit's amount, with what is happening and how far along it is.
    private func depositFace(for quote: MintQuoteInfo) -> some View {
        let status = depositStatus(for: quote)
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
            guard status.isSeen, let mintURL = quote.mintURL else { return }
            await walletManager.refreshOnchainConfirmations(mintURL: mintURL)
        }
    }

    private func requiredConfirmations(for mintURL: String?) -> Int? {
        guard let mintURL else { return nil }
        let normalized = MintURLIdentity.normalized(mintURL)
        return walletManager.mints.first { MintURLIdentity.normalized($0.url) == normalized }?
            .onchainMintConfirmations
    }

    /// Copy while the QR is up. Once a deposit shows, Done, or Retry Now when
    /// adding it has failed repeatedly.
    private func primaryActionTitle(for quote: MintQuoteInfo) -> String {
        guard showsDepositFace(for: quote) else { return copyButtonTitle(for: quote) }
        return depositStatus(for: quote).needsAttention ? "Retry Now" : "Done"
    }

    private func primaryAction(for quote: MintQuoteInfo) {
        guard showsDepositFace(for: quote) else { return copyRequest(quote.request) }
        if depositStatus(for: quote).needsAttention {
            retryPendingMintQuote()
        } else {
            dismiss()
        }
    }

    /// Where the deposit stands. The mint's counters outrank a sighting,
    /// and a sighting outranks the quote's expiry.
    private func depositStatus(for quote: MintQuoteInfo) -> OnchainDepositStatus {
        OnchainDepositStatus.resolve(
            amountPaid: quote.amountPaid,
            amountIssued: quote.amountIssued,
            observation: onchainObservation,
            retryState: isMinting ? .none : mintRetryStatus.state,
            isPastExpiry: isExpired
        )
    }

    /// Looks for the deposit every 30 s until the mint credits it, starting
    /// from the last stored sighting so a reopened sheet is current at once.
    /// A new sighting (or confirmation) asks the mint straight away, since the
    /// mint credits on its own confirmation threshold.
    private func startOnchainObservation(for quote: MintQuoteInfo) {
        onchainObservationTask?.cancel()
        onchainObservation = walletManager.storedOnchainObservation(quoteId: quote.id)
        onchainObservationTask = Task { @MainActor in
            while !Task.isCancelled, !isPaid, mintQuote?.id == quote.id,
                  (mintQuote?.amountPaid ?? 0) == 0 {
                if let observation = await walletManager.observeOnchainDeposit(quote: quote),
                   !Task.isCancelled, mintQuote?.id == quote.id, observation != onchainObservation {
                    onchainObservation = observation
                    await refreshMintQuoteStatus()
                }
                try? await Task.sleep(nanoseconds: 30_000_000_000)
            }
        }
    }

    /// Friendly name of the quote's issuing mint. A quote remains bound to this
    /// mint even if the user changes the wallet's active mint later.
    private func mintDisplayValue(for quote: MintQuoteInfo) -> String? {
        guard let mintURL = quote.mintURL else { return nil }
        guard let mint = walletManager.mints.first(where: { $0.url == mintURL }) else {
            return extractMintHost(mintURL)
        }
        return mint.name.isEmpty ? extractMintHost(mintURL) : mint.name
    }

    /// Full-screen success shown once ecash is issued — the exact same
    /// `PaymentStatusView` the pay/send flows use, so a received payment reads
    /// identically to a sent one (checkmark → title → detail block → Done).
    /// Stays until the user taps Done. This view is reached only after the
    /// reconciliation path has verified that ecash was issued.
    private func receiveSuccessView(quote: MintQuoteInfo) -> some View {
        PaymentStatusView(
            details: receiveSuccessRows(quote: quote),
            phase: .success,
            successTitle: "Payment Received",
            onDone: {
                if quote.paymentMethod == .bolt12 {
                    isPaid = false
                } else {
                    dismiss()
                }
            },
            onRetry: {}
        )
    }

    private func receiveSuccessRows(quote: MintQuoteInfo) -> [PaymentStatusView.DetailRow] {
        var rows: [PaymentStatusView.DetailRow] = []
        if let amount = receivedAmount ?? quote.amount {
            rows.append(.init(
                label: "Amount",
                isAmount: true,
                value: formatQuoteAmount(amount, unit: quote.unit)
            ))
        }
        if quote.paymentMethod != .bolt11, let mint = mintDisplayValue(for: quote) {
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
                if quote.unit.lowercased() == "sat" {
                    // Smaller than the QR — the QR is the focal element on this
                    // screen; the amount confirms it.
                    CurrencyAmountDisplay(
                        sats: amount,
                        primary: $settings.amountDisplayPrimary,
                        role: .amountCompact
                    )
                    .accessibilityLabel("Request amount: \(amount) sats")
                } else {
                    // Non-sat mint unit: show it directly, no BTC-price flip.
                    AmountLockup(
                        parts: AmountParts.parse(formatQuoteAmount(amount, unit: quote.unit)),
                        role: .amountCompact,
                        value: Double(amount),
                        accessibilityPrefix: "Request amount"
                    )
                }
            }
        }
    }

    // MARK: - Status Badge

    @ViewBuilder
    private var statusBadge: some View {
        Group {
            // Lightning settles in seconds: nothing while waiting, and status
            // only once money has actually arrived (DESIGN.md §6.7).
            if isMinting {
                HStack(spacing: 6) {
                    ProgressView()
                        .tint(.accentColor)
                        .scaleEffect(0.8)
                    Text("Adding to wallet…")
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .transition(.opacity)
            } else if isExpired, (mintQuote?.mintableAmount ?? 0) == 0 {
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
            } else if (mintQuote?.mintableAmount ?? 0) > 0,
                      mintRetryStatus.state == .needsAttention {
                // Repeated failures: the status line itself retries, with the
                // same trailing glyph the on-chain Status row uses.
                Button(action: retryPendingMintQuote) {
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
            } else if (mintQuote?.mintableAmount ?? 0) > 0,
                      mintRetryStatus.state == .retryScheduled {
                Text("Payment received, retrying")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .transition(.opacity)
            } else if (mintQuote?.mintableAmount ?? 0) > 0 {
                Text("Adding to wallet…")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .transition(.opacity)
            } else if let quote = mintQuote,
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
            } else if mintQuote?.state == .paid || mintQuote?.state == .issued {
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
        .animation(CashuMotion.crossFade, value: isPaid)
        .animation(CashuMotion.crossFade, value: isMinting)
        .animation(CashuMotion.crossFade, value: isExpired)
        .animation(CashuMotion.crossFade, value: mintRetryStatus.state)
    }

    // MARK: - Helpers

    private func extractMintHost(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }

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

        if let txid = onchainObservation?.txid {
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

        return onchainObservation == nil
            ? "View address in block explorer"
            : "View transaction in block explorer"
    }

    private func syncSelectedMethodWithActiveMint() {
        guard mintQuote == nil else { return }
        let previousUnit = effectiveUnit
        // A different mint may not mint the previously-picked unit — clear the
        // explicit choice so `effectiveUnit` falls back to the new mint's default.
        selectedReceiveUnit = nil
        if effectiveUnit != previousUnit {
            amountString = ""
        }
        guard availableMintMethods.contains(selectedMethod) else {
            let fallback = availableMintMethods.first ?? .bolt11
            selectedMethod = fallback
            // BOLT12 is now exclusively amountless (the fixed-amount row was
            // retired), so a fallback onto bolt12 — e.g. a mint that supports
            // only bolt12 — must land on the amountless path, not a keypad.
            // Every other rail enters its amount on the keypad.
            isAmountless = (fallback == .bolt12)
            return
        }
    }

    // MARK: - Actions

    /// Translate a picked `ReceiveMethodOption` into state + side effects. The
    /// single place that owns the (method, isAmountless) transition, so there's
    /// no split between a sheet binding-write and an `onChange` reaction.
    private func applyMethodOption(_ option: ReceiveMethodOption) {
        if option.method == .onchain {
            // Onchain: no amount needed — generate an address immediately.
            selectedMethod = .onchain
            isAmountless = false
            amountString = ""
            if showsOwnAddress {
                createOwnAddress()
            } else {
                createRequest(method: .onchain, amountless: false)
            }
        } else if option.autoCreates {
            // Any-amount reusable offer: skip the keypad and create now. Set
            // state so the overlay/title/switcher reflect the reusable method,
            // then create with EXPLICIT params (don't rely on the @State writes
            // above having propagated by the time `createRequest` reads them).
            selectedMethod = option.method   // .bolt12
            isAmountless = true
            amountString = ""
            loadOrCreateAmountlessOffer()
        } else {
            // Amount-requiring rails: land on the amount screen.
            selectedMethod = option.method
            isAmountless = false
        }
    }

    private func createRequest() {
        createRequest(method: selectedMethod, amountless: isAmountlessOffer)
    }

    /// Persist a receive-intent for the quote so it appears in History as a
    /// first-class, re-openable row — exactly like a Cashu Request. Reusable
    /// BOLT12 offers aggregate their payments and keep collecting; the one-shot
    /// BOLT11 / on-chain rails are wired in a later step. Deduped by `quoteId`,
    /// so re-opening the single reusable offer never spawns a second row.
    private func persistReceiveIntent(for quote: MintQuoteInfo) {
        let rail: CashuRequest.Rail
        let reusable: Bool
        switch quote.paymentMethod {
        case .bolt12:
            rail = .bolt12
            reusable = true
        case .bolt11, .onchain:
            return
        }

        let expiry = quote.expiry.flatMap { $0 > 0 ? Date(timeIntervalSince1970: Double($0)) : nil }
        let mintURLs = quote.mintURL.map { [$0] } ?? []
        CashuRequestStore.shared.upsertQuoteIntent(
            rail: rail,
            quoteId: quote.id,
            encoded: quote.request,
            // A paid amountless offer reports a cumulative amount, but its QR
            // is still amountless. Preserve the original offer shape.
            amount: quote.isAmountless ? nil : quote.amount,
            unit: quote.unit,
            mints: mintURLs,
            memo: quote.description,
            reusable: reusable,
            expiry: expiry
        )
        CashuRequestStore.shared.markQuotePresented(quote.id)
    }

    /// Re-mints the reusable BOLT12 offer at a new amount, driven by the Amount-row
    /// pencil. nil / 0 → amountless (reuses the existing offer); a positive value →
    /// a fresh fixed-amount offer. Setting an amount is how the user turns an "Any"
    /// reusable invoice into a fixed-amount one. The old QR stays on screen until
    /// the new offer is ready, so the keypad never flashes back in.
    private func setReusableOfferAmount(
        _ amount: UInt64?,
        mintURL: String? = nil,
        unit: String? = nil
    ) {
        let requestedMintURL = mintURL ?? mintQuote?.mintURL ?? receiveMint?.url
        let requestedUnit = unit ?? mintQuote?.unit ?? effectiveUnit
        let target: UInt64? = (amount ?? 0) > 0 ? amount : nil
        isAmountless = (target == nil)

        guard let target else {
            loadOrCreateAmountlessOffer(mintURL: requestedMintURL, unit: requestedUnit)
            return
        }

        requestCreationTask?.cancel()
        isCreatingRequest = true
        requestFailure = nil
        isPaid = false
        isExpired = false
        onchainObservation = nil
        monitoredQuoteId = nil
        quoteStatusTask?.cancel()

        requestCreationTask = Task { @MainActor in
            defer { if !Task.isCancelled { isCreatingRequest = false } }
            do {
                guard let requestedMintURL else { throw WalletError.notInitialized }
                let quote = try await walletManager.createMintQuote(
                    amount: target,
                    method: .bolt12,
                    targetMintURL: requestedMintURL,
                    unit: requestedUnit,
                    description: advertisedOfferDescription
                )
                guard !Task.isCancelled else { return }
                // `createMintQuote` reloads History (published, unanimated)
                // right before it returns; landing in that run-loop pass folds
                // this animated write into the unanimated update and the swap
                // renders as a cut. Give the landing a pass of its own.
                try? await Task.sleep(for: .milliseconds(1))
                guard !Task.isCancelled else { return }
                // The face swap carries `.transition(.opacity)`; it only plays
                // when every body-read change of the landing is inside one
                // animation, including the flag the Task's `defer` would
                // otherwise clear outside it a moment later.
                withAnimation(CashuMotion.reflow) {
                    // A reused address keeps the date it was made, the same
                    // date its History row shows.
                    quoteCreatedAt = quote.updatedAt ?? Date()
                    mintQuote = quote
                    isCreatingRequest = false
                }
            } catch {
                guard !Task.isCancelled else { return }
                requestFailure = ReceiveRequestFailure(
                    title: requestFailureTitle(for: .bolt12),
                    message: error.userFacingWalletMessage,
                    retry: .setReusableAmount(
                        amount: target,
                        mintURL: requestedMintURL,
                        unit: requestedUnit
                    )
                )
            }
        }
    }

    /// Re-mints the reusable BOLT12 offer with a new payer-facing description
    /// (Android `setReusableOfferDescription` parity). Blank → nil (plain
    /// offer, reuse allowed); non-blank → a fresh offer, since offers are
    /// immutable. The current fixed amount, if any, is preserved.
    private func setReusableOfferDescription(_ next: String?) {
        offerDescription = MintQuoteDomain.normalizedOfferDescription(next)
        offerDescriptionLoaded = true
        // Use the amountless flag, not `quote.amount`: CDK may fill amount
        // after a payment on an amountless offer, and reminting that as a
        // fixed offer would drop reuse (Android `!quote.isAmountless` parity).
        if let quote = mintQuote, quote.paymentMethod == .bolt12,
           !quote.isAmountless, let amount = quote.amount, amount > 0 {
            setReusableOfferAmount(amount)
        } else {
            amountString = ""
            loadOrCreateAmountlessOffer(mintURL: mintQuote?.mintURL, unit: mintQuote?.unit)
        }
    }

    /// One-time restore of the mint's last-used offer description, so a
    /// re-open reloads the described offer (memo match) instead of silently
    /// reverting to the plain one.
    private func loadStoredOfferDescriptionIfNeeded() {
        guard !offerDescriptionLoaded else { return }
        guard let mintUrl = mintQuote?.mintURL ?? receiveMint?.url else { return }
        guard mintSupportsBolt12Description else {
            offerDescription = nil
            offerDescriptionLoaded = true
            return
        }
        if let mintQuote {
            offerDescription = CashuRequestStore.shared.intent(forQuoteId: mintQuote.id)?.memo ?? mintQuote.description
        } else {
            offerDescription = CashuRequestStore.shared.lastPresentedAmountlessOffer(mintURL: mintUrl, unit: effectiveUnit)?.memo
        }
        offerDescriptionLoaded = true
    }

    /// Defensive cap for the payer-facing BOLT12 offer description.
    static let maxOfferDescriptionLength = 640

    /// Reopen the mint's existing amountless offer by default. The explicit new
    /// action deliberately bypasses that lookup and leaves the prior offer valid.
    private func loadOrCreateAmountlessOffer(
        forceNew: Bool = false,
        mintURL: String? = nil,
        unit: String? = nil
    ) {
        let requestedMintURL = mintURL ?? mintQuote?.mintURL ?? receiveMint?.url
        let requestedUnit = unit ?? effectiveUnit
        requestCreationTask?.cancel()
        isCreatingRequest = true
        requestFailure = nil
        isAmountless = true
        isPaid = false
        isExpired = false
        onchainObservation = nil
        quoteCreatedAt = nil
        monitoredQuoteId = nil
        expiryTimeRemaining = 0
        quoteStatusTask?.cancel()
        expiryTimer?.invalidate()

        requestCreationTask = Task { @MainActor in
            defer { if !Task.isCancelled { isCreatingRequest = false } }
            do {
                let quote: MintQuoteInfo
                guard let requestedMintURL else { throw WalletError.notInitialized }
                if !forceNew,
                   let existing = try await walletManager.existingAmountlessOffer(
                       mintURL: requestedMintURL,
                       unit: requestedUnit,
                       description: advertisedOfferDescription
                   ) {
                    quote = existing
                } else {
                    quote = try await walletManager.createMintQuote(
                        amount: nil,
                        method: .bolt12,
                        targetMintURL: requestedMintURL,
                        unit: requestedUnit,
                        description: advertisedOfferDescription
                    )
                }
                guard !Task.isCancelled else { return }
                // Own run-loop pass for the landing; see the BOLT11 path above.
                try? await Task.sleep(for: .milliseconds(1))
                guard !Task.isCancelled else { return }
                withAnimation(CashuMotion.reflow) {
                    // A reused address keeps the date it was made, the same
                    // date its History row shows.
                    quoteCreatedAt = quote.updatedAt ?? Date()
                    mintQuote = quote
                    isCreatingRequest = false
                }
            } catch {
                guard !Task.isCancelled else { return }
                requestFailure = ReceiveRequestFailure(
                    title: requestFailureTitle(for: .bolt12),
                    message: error.userFacingWalletMessage,
                    retry: .amountlessOffer(
                        forceNew: forceNew,
                        mintURL: requestedMintURL,
                        unit: requestedUnit
                    )
                )
            }
        }
    }

    private func createNewAmountlessOffer(for quote: MintQuoteInfo) {
        amountString = ""
        loadOrCreateAmountlessOffer(
            forceNew: true,
            mintURL: quote.mintURL,
            unit: quote.unit
        )
    }

    private func createRequest(
        method requestMethod: PaymentMethodKind,
        amountless: Bool,
        forceNew: Bool = false,
        mintURL: String? = nil
    ) {
        let requestedUnit = effectiveUnit
        // An on-chain address comes from the Spending source picked for it.
        let requestedMintURL = mintURL
            ?? (requestMethod == .onchain ? receiveSpendingMintURL : nil)
            ?? mintQuote?.mintURL
            ?? receiveMint?.url
        // Onchain is always amountless (sender decides). Lightning/BOLT12 require a value.
        // Amount is in the active unit's base units (sats, or eur/usd cents, …).
        let requestAmount: UInt64? = (amountless || requestMethod == .onchain) ? nil : (amountBaseUnits > 0 ? amountBaseUnits : nil)

        if !amountless, requestMethod != .onchain, (requestAmount ?? 0) == 0 {
            return
        }

        requestCreationTask?.cancel()
        isCreatingRequest = true
        requestFailure = nil
        isPaid = false
        isExpired = false
        onchainObservation = nil
        quoteCreatedAt = nil
        monitoredQuoteId = nil
        expiryTimeRemaining = 0
        quoteStatusTask?.cancel()
        onchainObservationTask?.cancel()
        expiryTimer?.invalidate()

        requestCreationTask = Task { @MainActor in
            defer { if !Task.isCancelled { isCreatingRequest = false } }
            do {
                let quote: MintQuoteInfo
                var uiTestDeposit: MintQuoteInfo?
                #if DEBUG
                if requestMethod == .onchain, let address = IntegrationTestConfig.fakeMintDepositAddress {
                    uiTestDeposit = MintQuoteInfo(
                        id: "uitest-deposit", request: address, amount: nil, isAmountless: true,
                        paymentMethod: .onchain, state: .pending, expiry: nil, createdAt: nil,
                        mintURL: requestedMintURL
                    )
                }
                #endif
                if let uiTestDeposit {
                    quote = uiTestDeposit
                } else if !forceNew,
                   requestMethod == .onchain,
                   let existing = try await walletManager.existingOnchainMintQuote(mintURL: requestedMintURL) {
                    quote = existing
                } else {
                    quote = try await walletManager.createMintQuote(
                        amount: requestAmount,
                        method: requestMethod,
                        targetMintURL: requestedMintURL,
                        unit: requestedUnit,
                        description: requestMethod == .bolt12 ? advertisedOfferDescription : nil
                    )
                }
                guard !Task.isCancelled else { return }
                // Own run-loop pass for the landing; see the BOLT11 path above.
                try? await Task.sleep(for: .milliseconds(1))
                guard !Task.isCancelled else { return }
                withAnimation(CashuMotion.reflow) {
                    // A reused address keeps the date it was made, the same
                    // date its History row shows.
                    quoteCreatedAt = quote.updatedAt ?? Date()
                    mintQuote = quote
                    isCreatingRequest = false
                }
                // An address first made to read the mint's network is the
                // user's request now: it lists in History like any other.
                if rails.markOnchainQuoteShown(quote.id) {
                    await walletManager.loadTransactions(includeRemoteObservations: false)
                }
            } catch {
                guard !Task.isCancelled else { return }
                requestFailure = ReceiveRequestFailure(
                    title: requestFailureTitle(for: requestMethod),
                    message: error.userFacingWalletMessage,
                    retry: .create(
                        method: requestMethod,
                        amountless: amountless,
                        forceNew: forceNew
                    )
                )
            }
        }
    }

    private func shareQuoteRequest(_ request: String) {
        qrShareText = request
        showShareSheet = true
        commitReceivePrivacy()
    }

    private func copyRequest(_ request: String) {
        commitReceivePrivacy()
        let copiedItem = mintQuote?.paymentMethod == .onchain
            ? "Bitcoin address"
            : "payment request"
        Clipboard.copy(request, confirmation: "Copied \(copiedItem)")
    }

    private func startExpiryCountdown(quote: MintQuoteInfo) {
        expiryTimer?.invalidate()
        expiryTimer = nil

        guard let expiry = quote.expiry, expiry > 0 else {
            expiryTimeRemaining = 0
            isExpired = false
            return
        }

        let expiryDate = Date(timeIntervalSince1970: Double(expiry))
        expiryTimeRemaining = expiryDate.timeIntervalSince(Date())

        if expiryTimeRemaining <= 0 {
            isExpired = true
            return
        }

        expiryTimer?.invalidate()
        expiryTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
            expiryTimeRemaining -= 1
            if expiryTimeRemaining <= 0 {
                isExpired = true
                expiryTimer?.invalidate()
                if quote.paymentMethod != .onchain, (mintQuote?.mintableAmount ?? 0) == 0 {
                    quoteStatusTask?.cancel()
                }
            }
        }
    }

    /// "Use new address" re-keys every monitor to the replacement quote
    /// (`createRequest` resets `monitoredQuoteId` and cancels
    /// `quoteStatusTask`); this keeps the outgoing address on a 30s
    /// mint-status check so a payment already in flight still lands with the
    /// full success screen. Multiple presses accrue; ids are deduped.
    private func trackAbandonedOnchainQuote() {
        guard let quote = mintQuote,
              quote.paymentMethod == .onchain,
              quote.state != .issued,
              !abandonedOnchainQuoteIds.contains(quote.id) else { return }
        abandonedOnchainQuoteIds.append(quote.id)
        startAbandonedQuoteWatcher()
    }

    private func startAbandonedQuoteWatcher() {
        guard abandonedQuoteTask == nil else { return }
        abandonedQuoteTask = Task { @MainActor in
            while !Task.isCancelled && !isPaid && !abandonedOnchainQuoteIds.isEmpty {
                await checkAbandonedOnchainQuotes()
                try? await Task.sleep(nanoseconds: 30_000_000_000)
            }
            abandonedQuoteTask = nil
        }
    }

    @MainActor
    private func checkAbandonedOnchainQuotes() async {
        for quoteId in abandonedOnchainQuoteIds {
            guard !isPaid, !Task.isCancelled else { return }
            guard let result = await walletManager.refreshPendingMintQuote(quoteId: quoteId),
                  result.hasSettledPayment else { continue }
            abandonedOnchainQuoteIds.removeAll { $0 == quoteId }
            quoteStatusTask?.cancel()
            monitoredQuoteId = nil
            expiryTimer?.invalidate()
            // The refreshed quote lands in the same update as `isPaid`; set
            // outside the animation it would turn the QR face's exit into a cut.
            try? await Task.sleep(for: .milliseconds(1))
            withAnimation(CashuMotion.reflow) { mintQuote = result.quote }
            await completeReceivedQuote(receivedAmount: result.quote.amountIssued)
            return
        }
    }

    private func startQuoteMonitoring(for quote: MintQuoteInfo) {
        guard monitoredQuoteId != quote.id else { return }

        monitoredQuoteId = quote.id
        quoteStatusTask?.cancel()
        quoteStatusTask = Task { @MainActor in
            switch quote.paymentMethod {
            case .bolt11:
                if quote.state != .pending || quote.mintableAmount > 0 {
                    await refreshMintQuoteStatus()
                }
                guard !Task.isCancelled, !isPaid else { return }
                await monitorBolt11Quote(quoteId: quote.id)
            case .bolt12:
                // A reusable offer must keep making progress even when a
                // websocket stays connected but stops delivering updates.
                // Polling also reconciles every paid/issued counter delta, so
                // no individual payment can leave the quote stranded.
                await pollMintQuote(quoteId: quote.id, initialInterval: 5, maxInterval: 15)
            case .onchain:
                await refreshMintQuoteStatus()
                await monitorMintQuoteViaSubscription(quoteId: quote.id, paymentMethod: .onchain)
            }
        }
    }

    /// The websocket is an accelerator, not the only path to "paid": a socket
    /// can stay connected while a proxy, NAT or mobile network silently stops
    /// delivering its frames. A slow poll beside it keeps the sheet making
    /// progress in that case (Android `ReceiveLightningScreen` parity, which
    /// always polls next to the subscription). Whichever loop finishes first
    /// (paid, expired, quote replaced) cancels the other.
    @MainActor
    private func monitorBolt11Quote(quoteId: String) async {
        // Without websockets the subscription path already polls, backing off from 5 s to 15 s.
        guard SettingsManager.shared.useWebsockets else {
            await monitorMintQuoteViaSubscription(quoteId: quoteId, paymentMethod: .bolt11)
            return
        }
        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in
                await monitorMintQuoteViaSubscription(quoteId: quoteId, paymentMethod: .bolt11)
            }
            group.addTask { @MainActor in
                await pollMintQuote(quoteId: quoteId, initialInterval: 15, maxInterval: 15)
            }
            await group.next()
            group.cancelAll()
        }
    }

    @MainActor
    private func monitorMintQuoteViaSubscription(
        quoteId: String,
        paymentMethod: PaymentMethodKind
    ) async {
        do {
            if SettingsManager.shared.useWebsockets,
               let subscription = try await walletManager.subscribeToMintQuote(
                quoteId: quoteId,
                paymentMethod: paymentMethod
            ) {
                while !Task.isCancelled && !isPaid && mintQuote?.id == quoteId
                    && (!isExpired || paymentMethod == .onchain || (mintQuote?.mintableAmount ?? 0) > 0) {
                    let notification = try await subscription.recv()
                    guard !Task.isCancelled else { break }

                    switch notification {
                    case .mintQuoteUpdate(let quoteUpdate):
                        guard quoteUpdate.quote == quoteId else { continue }
                        await refreshMintQuoteStatus()
                    case .mintQuoteOnchainUpdate(let quoteUpdate):
                        guard quoteUpdate.quote == quoteId else { continue }
                        await refreshMintQuoteStatus()
                    case .proofState, .meltQuoteUpdate, .meltQuoteOnchainUpdate:
                        continue
                    }
                }
                return
            }
        } catch {
            // Fall back to polling when subscriptions are unavailable or fail.
        }

        guard !Task.isCancelled, !isPaid else { return }
        let initialInterval: UInt64 = paymentMethod == .onchain ? 30 : 5
        let maxInterval: UInt64 = paymentMethod == .onchain ? 30 : 15
        await pollMintQuote(quoteId: quoteId, initialInterval: initialInterval, maxInterval: maxInterval)
    }

    @MainActor
    private func pollMintQuote(
        quoteId: String,
        initialInterval: UInt64,
        maxInterval: UInt64
    ) async {
        var interval = initialInterval

        while !Task.isCancelled && !isPaid && mintQuote?.id == quoteId {
            try? await Task.sleep(nanoseconds: interval * 1_000_000_000)

            guard !Task.isCancelled, !isPaid, mintQuote?.id == quoteId,
                  !isExpired || mintQuote?.paymentMethod == .onchain ||
                    (mintQuote?.mintableAmount ?? 0) > 0 else { break }
            await refreshMintQuoteStatus()

            if interval < maxInterval {
                interval = min(interval + 1, maxInterval)
            }
        }
    }

    @MainActor
    private func refreshMintQuoteStatus(force: Bool = false) async {
        guard let quote = mintQuote, !isPaid, !isMinting, !isCheckingPayment,
              force || !isExpired || quote.paymentMethod == .onchain || quote.mintableAmount > 0 else { return }

        isCheckingPayment = true
        isMinting = quote.mintableAmount > 0 && (force || walletManager.shouldAttemptMintQuote(quoteID: quote.id))
        defer {
            isCheckingPayment = false
            isMinting = false
        }

        // The first status check can itself recover an interrupted CDK saga.
        // Keep it inside reconciliation so its issuance delta and retry deadline
        // are handled before balance updates or receive feedback.
        // Scoped to this quote: the History reload must not walk the block
        // explorer for every other address on each check.
        guard let result = await walletManager.refreshPendingMintQuote(
            quoteId: quote.id,
            force: force,
            observingQuoteID: quote.id
        ), !Task.isCancelled, mintQuote?.id == quote.id else { return }
        if result.hasSettledPayment {
            // A settled refresh is followed by the paid swap in the same
            // update; every body-read change of that update must sit inside
            // the animation or the QR face's exit renders as a cut. The
            // status check may have published wallet state as it returned,
            // so the swap first takes a run-loop pass of its own.
            try? await Task.sleep(for: .milliseconds(1))
            guard !Task.isCancelled, mintQuote?.id == quote.id else { return }
            withAnimation(CashuMotion.reflow) {
                mintQuote = result.quote
                mintRetryStatus = result.retryStatus
            }
        } else {
            mintQuote = result.quote
            mintRetryStatus = result.retryStatus
        }

        if result.quote.paymentMethod == .bolt12 {
            if let amount = reusablePaymentObservation.newlyIssuedAmount(result.quote.amountIssued) {
                await completeReceivedQuote(receivedAmount: amount)
            }
        } else if result.hasSettledPayment {
            await completeReceivedQuote(receivedAmount: result.quote.amountIssued)
        }
    }

    private func retryPendingMintQuote() {
        guard let quote = mintQuote, quote.mintableAmount > 0, !isMinting else { return }
        Task { @MainActor in
            await refreshMintQuoteStatus(force: true)
        }
    }

    /// Present a receipt only after reconciliation confirms ecash was issued.
    @MainActor
    private func completeReceivedQuote(receivedAmount: UInt64? = nil) async {
        guard !isPaid else { return }
        expiryTimer?.invalidate()
        // Every observed change of this update sits inside one animation —
        // the paid flag, the monitor state, and the wallet notification the
        // home screen listens to. Any of them landing outside it turned the
        // QR face's fast exit into a single-frame cut.
        commitReceivePrivacy()
        withAnimation(CashuMotion.reflow) {
            self.receivedAmount = receivedAmount
            isPaid = true
            // Returning to a reusable QR starts monitoring again with the
            // same issuance baseline, so the previous payment cannot replay
            // success.
            monitoredQuoteId = nil

            // Fire the home-screen toast (same notification the NPC mint flow
            // posts from WalletManager) so the user sees the receipt on the
            // home screen after dismiss.
            if let quote = mintQuote,
               let amount = receivedAmount ?? quote.amount,
               amount > 0 {
                walletManager.postReceivedMintNotification(
                    amount: amount,
                    unit: quote.unit,
                    homeHaptic: false
                )
            }
        }

        quoteStatusTask?.cancel()
        onchainObservationTask?.cancel()
    }


}

/// The on-chain sheet's Status row: always mounted, one line, and only its
/// value changes — so a deposit's progress never moves the rows below it or
/// resizes the QR. Each change is announced once (DESIGN.md → On-chain
/// receive status).
struct OnchainDepositStatusRow: View {
    let status: OnchainDepositStatus
    let useBitcoinSymbol: Bool
    /// Offered only once retries need attention: the row gains a trailing
    /// retry glyph and becomes the button, like the Address row's copy glyph.
    var onRetry: (() -> Void)?
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private func value(for status: OnchainDepositStatus) -> (text: String, spoken: String) {
        status.sheetValue { AmountFormatter.satsParts($0, useBitcoinSymbol: useBitcoinSymbol) }
    }

    private var retry: (() -> Void)? {
        status.needsAttention ? onRetry : nil
    }

    /// Inline, so when the value wraps at accessibility sizes the glyph ends
    /// the sentence instead of sitting beside its first line.
    private var retryGlyph: Text {
        Text(Image(systemName: "arrow.clockwise")).font(.footnote).foregroundStyle(.tertiary)
    }

    var body: some View {
        let current = value(for: status)
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 16))
        let row = layout {
            Text("Status")
                .foregroundStyle(.secondary)
            if !stacked {
                Spacer(minLength: 0)
            }
            (retry == nil ? Text(current.text) : Text("\(current.text) ") + retryGlyph)
                .fontWeight(.regular)
                .lineLimit(stacked ? nil : 1)
                .truncationMode(.tail)
                .contentTransition(.opacity)
                .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: current.text)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Always the interactive height, so becoming a button never moves a row.
        .paymentDetailRow(isInteractive: true)
        .contentShape(Rectangle())

        Group {
            if let retry {
                Button(action: retry) { row }
                    .buttonStyle(.detailRow)
                    .accessibilityHint("Tries to add the payment to your wallet again")
            } else {
                row.accessibilityElement(children: .ignore)
            }
        }
        .accessibilityLabel("Status")
        .accessibilityValue(current.spoken)
        .accessibilityIdentifier("cashu.receive.onchain-status")
        .onChange(of: status) { _, newStatus in
            AccessibilityNotification.Announcement(value(for: newStatus).spoken).post()
        }
    }
}

/// What a seen deposit is waiting on, under its amount: a spinning "Pending"
/// and, on its own line, the confirmation count against what the mint asks
/// for. Shared by the Receive sheet and the receipt (see On-chain
/// receive status in DESIGN.md). The count's line keeps its height while empty, so
/// nothing moves when it arrives.
struct OnchainDepositProgress: View {
    let status: OnchainDepositStatus
    let requiredConfirmations: Int?
    private static let spinnerSize: CGFloat = 18
    private static let spinnerGap: CGFloat = 7
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var spoken: String {
        [status.progressLine, status.confirmationLine(required: requiredConfirmations)]
            .compactMap { $0 }
            .joined(separator: ", ")
    }

    var body: some View {
        let line = status.progressLine ?? ""
        let count = status.confirmationLine(required: requiredConfirmations)
        VStack(spacing: 2) {
            Text(line)
                .contentTransition(.opacity)
                // The spinner hangs left of the word, so both lines share one
                // centre. An offset, not an alignment guide: the guide was
                // ignored and the spinner sat on the first letter.
                .overlay(alignment: .leading) {
                    if status.showsProgress {
                        ProgressView()
                            .controlSize(.small)
                            .frame(width: Self.spinnerSize, height: Self.spinnerSize)
                            .offset(x: -(Self.spinnerSize + Self.spinnerGap))
                            .transition(.opacity)
                    }
                }
            Text(count ?? " ")
                .contentTransition(.opacity)
                .opacity(count == nil ? 0 : 1)
        }
        .font(.body)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: line)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: count)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
        .onChange(of: spoken) { _, newValue in
            AccessibilityNotification.Announcement(newValue).post()
        }
    }
}

/// BOLT12 counters are cumulative. Preserve the acknowledged total across
/// receipt dismissal and ignore stale snapshots or already-paid saved offers.
struct ReusableMintPaymentObservation {
    private var quoteID: String?
    private var amountIssued: UInt64 = 0

    mutating func startObserving(quoteID: String, amountIssued: UInt64) {
        guard self.quoteID != quoteID else { return }
        self.quoteID = quoteID
        self.amountIssued = amountIssued
    }

    mutating func newlyIssuedAmount(_ currentAmountIssued: UInt64) -> UInt64? {
        guard currentAmountIssued > amountIssued else { return nil }
        let received = currentAmountIssued - amountIssued
        amountIssued = currentAmountIssued
        return received
    }
}

#if DEBUG
#Preview {
    ReceiveLightningView()
        .environmentObject(WalletManager())
        .environmentObject(PaymentRailRegistry.preview())
}
#endif
