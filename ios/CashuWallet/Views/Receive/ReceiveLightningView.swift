import SwiftUI
import Cdk

struct ReceiveLightningView: View {
    /// Where the view is shown. Receive's sheet asks for the amount, and the
    /// request it makes opens full screen over it, as a new Cashu Request does.
    private enum Host {
        /// Receive's own sheet: the method, the keypad, and what went wrong.
        case sheet
        /// A request just made, with its own stack and close button.
        case fullScreen
        /// A stored request, pushed from a History or Home row on that tab's
        /// stack: Back leaves it.
        case page
    }

    private let host: Host
    /// Leaves Receive from the full screen, the sheet under it included.
    private let onClose: (() -> Void)?
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Environment(WalletHistory.self) private var walletHistory
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @ObservedObject private var npcService = NPCService.shared
    @ObservedObject private var requestStore = CashuRequestStore.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var flow: ReceiveRequestFlow
    /// The request the sheet has just made, open full screen over it.
    @State private var openedRequest: MintQuoteInfo?
    @State private var showMethodPicker = false
    @State private var showLightningAddress = false
    @State private var showMintPicker = false
    /// Reusable BOLT12 offer: the amount picker, from its badge or its Amount row.
    @State private var showReusableAmountPicker = false
    /// Reusable BOLT12 offer: the editor, from its badge or its Description row.
    @State private var showReusableDescriptionEditor = false
    /// VoiceOver Share action for the QR cards: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false
    @State private var qrShareText = ""
    /// The person asked for the address's QR back while a deposit is shown.
    @State private var showsDepositQR = false
    @State private var showUnitPicker = false

    init(
        walletManager: WalletManager,
        quote: MintQuoteInfo? = nil,
        pushed: Bool = false,
        onClose: (() -> Void)? = nil
    ) {
        host = quote == nil ? .sheet : (pushed ? .page : .fullScreen)
        self.onClose = onClose
        _flow = State(initialValue: ReceiveRequestFlow(wallet: walletManager, quote: quote))
    }

    @State private var showTechnicalDetails = false

    private func detailTransaction(for quote: MintQuoteInfo) -> WalletTransaction? {
        walletHistory.transactions.first { $0.quoteId == quote.id || $0.id == quote.id }
    }

    /// The request on screen. The sheet never shows the one it made: it keeps
    /// its face under the request's own page.
    private var shownQuote: MintQuoteInfo? {
        host == .sheet ? nil : flow.quote
    }

    /// The sheet has made its request, and stays as it was behind it.
    private var hasMadeRequest: Bool {
        host == .sheet && flow.quote != nil
    }

    /// The keypad, or the wait for a request that needs no amount.
    private var asksForRequest: Bool {
        flow.step == .input || (hasMadeRequest && flow.failure == nil)
    }

    var body: some View {
        switch host {
        case .page:
            screen
                .accessibilityIdentifier("receive-lightning-screen")
                .activityPageChrome(title: screenTitle)
        case .fullScreen:
            NavigationStack { screen }
                .accessibilityIdentifier("receive-lightning-screen")
                // A page like the pushed one: its buttons keep the fills they
                // had on the sheet, and the QR card its edge on white.
                .environment(\.bottomSheetSurfaceStyle, .compact)
                .environment(\.isActivityPage, true)
                .canvasSheetBackground()
                .accessibilityAction(.escape, close)
        case .sheet:
            NavigationStack { screen }
                .accessibilityIdentifier("receive-lightning-screen")
                .walletSheetSurface(fillsScreen: true)
                .presentationDetents([.large])
                .onChange(of: flow.quote?.id) {
                    withAnimation(CashuMotion.crossFade) { openedRequest = flow.quote }
                }
                .fullScreenCover(item: $openedRequest) { quote in
                    ReceiveLightningView(walletManager: walletManager, quote: quote, onClose: close)
                        .wallet(walletManager)
                }
                .accessibilityAction(.escape, close)
        }
    }

    private func close() {
        if let onClose { onClose() } else { dismiss() }
    }

    /// The faces and their toolbar, shared by every host.
    private var screen: some View {
            Group {
                // Every face stops taking touches as it leaves: Copy and Share
                // on the request sit where Done lands when the payment arrives.
                if let failure = flow.failure {
                    requestFailureView(failure)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let receipt = flow.receipt {
                    // Payment received → the same full-screen success the pay/send
                    // flows use, replacing the (now-useless) QR entirely.
                    receiveSuccessView(receipt)
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                } else if let quote = shownQuote {
                    requestDisplayView(quote: quote)
                        .transition(reduceMotion ? AnyTransition.opacity.combined(with: .leavesInert) : .asymmetric(
                            insertion: .move(edge: .trailing).combined(with: .opacity),
                            // Fast exit: when the payment lands, the QR clears
                            // quickly so the success terminal's staged check
                            // owns the moment.
                            removal: AnyTransition.opacity.animation(CashuMotion.crossFade)
                                .combined(with: .leavesInert)
                        ))
                } else if flow.isCreating || hasMadeRequest, flow.isAmountlessOffer || flow.method == .onchain {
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
            .animation(CashuMotion.reflow, value: shownQuote != nil)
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
                if host != .page {
                    ToolbarItem(placement: .cancellationAction) {
                        SheetCloseButton(action: close)
                    }
                }

                if flow.step == .request, let quote = shownQuote {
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
                } else if asksForRequest && availableMethodOptions.count > 1 {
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
                        .disabled(flow.isCreating || hasMadeRequest)
                        // Both reusable options share title + glyph, so the
                        // descriptor is what tells "fixed" from "any amount".
                        .accessibilityLabel("Receive method: \(selectedOption.friendlyTitle), \(selectedOption.friendlyDescriptor)")
                        .accessibilityHint("Opens the receive method picker")
                    }
                }

                // Unit selector — only in the amount-entry state, for a mint that
                // can mint more than one unit (on-chain is amountless, no unit).
                // Declared after the method button so it sits to its right.
                if asksForRequest, flow.method != .onchain,
                   let mint = flow.mint, mint.supportsMultipleMintUnits {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            HapticFeedback.selection()
                            showUnitPicker = true
                        } label: {
                            Text(flow.unit.uppercased())
                                .font(.subheadline.weight(.semibold))
                        }
                        .disabled(flow.isCreating || hasMadeRequest)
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
            .sheet(isPresented: $showMethodPicker) {
                MethodPickerSheet(
                    selectedOption: selectedOption,
                    options: availableMethodOptions,
                    onSelect: { flow.selectMethod($0) }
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
            .onChange(of: flow.quote?.id) { showsDepositQR = false }
            .onChange(of: flow.retryStatus.state) { oldState, newState in
                // On-chain announces through its Status row; the attention
                // notice announces itself.
                guard oldState != newState, flow.quote?.paymentMethod != .onchain,
                      newState == .retryScheduled else { return }
                AccessibilityNotification.Announcement("Payment received. Retrying automatically.").post()
            }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount)
            .onDisappear { flow.close() }
    }

    // MARK: - Computed Properties

    /// Picker rows are derived from the mint's supported payment methods.
    private var availableMethodOptions: [ReceiveMethodOption] {
        ReceiveMethodOption.options(for: flow.methods)
    }

    /// The option mirroring the flow's (method, isAmountless) state —
    /// drives the picker highlight and the nav-bar switcher.
    private var selectedOption: ReceiveMethodOption {
        ReceiveMethodOption.current(method: flow.method, isAmountless: flow.isAmountless)
    }

    private var screenTitle: String {
        let method = flow.failure?.retry.method ?? shownQuote?.paymentMethod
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
                    .disabled(flow.isCreating || hasMadeRequest)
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
            .disabled(!flow.canCreate || hasMadeRequest)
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
    /// between the picker dismissing and the request opening over the sheet. The
    /// spinner goes with the wait: behind the page it would turn unseen.
    private var creatingOverlay: some View {
        let label = flow.method == .onchain ? "Generating address" : "Creating reusable invoice"
        return ZStack {
            if flow.isCreating {
                VStack(spacing: 16) {
                    ProgressView()
                        .controlSize(.large)
                    Text(label)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .transition(.opacity)
            }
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
            PaymentDetailContent { qrSize in
                // Once a deposit is seen its amount takes the QR's place, in
                // the same square, so the rows under it stay where they are.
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

                    VStack(spacing: 0) {
                        reusableInvoiceBadges(for: quote, isCreating: isCreating)
                        DetailRowGroup {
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
                                if let description = reusableInvoiceDescription(for: quote) {
                                    PaymentMetadataRow(label: "Description", value: description) {
                                        showReusableDescriptionEditor = true
                                    }
                                    .disabled(isCreating)
                                    .opacity(isCreating ? 0.5 : 1)
                                }
                            } else if let description = requestStore.intent(forQuoteId: quote.id)?.displayDescription
                                ?? MintQuoteDomain.normalizedOfferDescription(quote.description) {
                                DescriptionDetailRow(description: description)
                            }
                            if quote.paymentMethod == .bolt12 {
                                if !quote.isAmountless, let amount = quote.amount {
                                    PaymentMetadataRow(label: "Amount", value: formatQuoteAmount(amount, unit: quote.unit)) {
                                        showReusableAmountPicker = true
                                    }
                                    .disabled(isCreating)
                                    .opacity(isCreating ? 0.5 : 1)
                                }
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
            }

            Button(action: { primaryAction(for: quote) }) {
                Text(primaryActionTitle(for: quote))
            }
            .flatSheetSecondaryButton()
            .disabled(isCreating)
            // Arrives where the amount's Create button was, and where Done is
            // on a reusable invoice's receipt, so it waits out the swap before
            // taking a tap.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .fixedSize(horizontal: false, vertical: true)
        }
        .navigationDestination(isPresented: $showTechnicalDetails) {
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

    /// What a reusable invoice can still be given, as on the Cashu Request
    /// page: a badge until it is set, then a row.
    @ViewBuilder
    private func reusableInvoiceBadges(for quote: MintQuoteInfo, isCreating: Bool) -> some View {
        let isReusable = quote.paymentMethod == .bolt12
        let addsAmount = isReusable && (quote.isAmountless || quote.amount == nil)
        let addsDescription = isReusable && flow.supportsOfferDescription
            && reusableInvoiceDescription(for: quote) == nil
        if addsAmount || addsDescription {
            DetailBadges {
                if addsAmount {
                    DetailBadge(CashuRequestInspectorCopy.setAmount) { showReusableAmountPicker = true }
                }
                if addsDescription {
                    DetailBadge("Add a description") { showReusableDescriptionEditor = true }
                }
            }
            .disabled(isCreating)
        }
    }

    /// The description its owner wrote, or nil while there is none.
    private func reusableInvoiceDescription(for quote: MintQuoteInfo) -> String? {
        let written = requestStore.intent(forQuoteId: quote.id)?.memo ?? quote.description
        return written?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false ? written : nil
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
            close()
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
                    close()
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
    }

    private func copyRequest(_ request: String) {
        let copiedItem = flow.quote?.paymentMethod == .onchain
            ? "Bitcoin address"
            : "payment request"
        Clipboard.copy(request, confirmation: "Copied \(copiedItem)")
    }
}

#Preview {
    let walletManager = WalletManager()
    ReceiveLightningView(walletManager: walletManager)
        .wallet(walletManager)
}
