import SwiftUI
import UIKit

struct CashuRequestDetailView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var store = CashuRequestStore.shared
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var nostr = NostrService.shared
    @ObservedObject private var bitchatCoordinator = BitchatPaymentCoordinator.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    let onClose: (() -> Void)?
    let showsNavigationHeader: Bool

    @State private var requestId: String
    @State private var showTechnicalDetails = false
    @State private var showMintPicker = false
    @State private var showAmountPicker = false
    @State private var showUnitPicker = false
    @State private var paymentObservation: CashuRequestPaymentObservation
    @State private var regenerationError: String?
    /// Amount of the payment that just landed, for the shared success screen.
    @State private var receivedAmount: UInt64?
    /// That payment, so the receipt names the mint it was credited to.
    @State private var receivedPayment: CashuRequestPayment?
    @State private var showPaymentSuccess = false
    /// Only settle Copy / New Request when returning from the payment receipt
    /// (whose Done sat in the same spot), not on initial presentation.
    @State private var returningFromPaymentSuccess = false
    /// VoiceOver Share action for the QR: ShareLink can't be invoked
    /// imperatively, so the accessibility action presents the share sheet.
    @State private var showShareSheet = false
    /// The receiver's "Matched" beat: the emoji check stays up briefly after
    /// the payer confirms, then the usual receive flow returns.
    @State private var nearbyMatchedShowing = false

    init(request: CashuRequest, onClose: (() -> Void)? = nil, showsNavigationHeader: Bool = true) {
        self._requestId = State(initialValue: request.id)
        self._paymentObservation = State(
            initialValue: CashuRequestPaymentObservation(existingPayments: request.receivedPayments)
        )
        self.onClose = onClose
        self.showsNavigationHeader = showsNavigationHeader
    }

    private var request: CashuRequest? {
        store.request(withId: requestId)
    }

    private var paymentCount: Int {
        request?.receivedPayments.count ?? 0
    }

    private var monitoredQuoteID: String? {
        scenePhase == .active && walletManager.isRuntimeReady && !showPaymentSuccess
            ? request?.quoteId : nil
    }

    private var nearbyTransferActive: Bool {
        bitchatCoordinator.receiveState.phase.isNearbyTransferActive
    }

    private var nearbyOverlayVisible: Bool {
        bitchatCoordinator.receiveState.phase.raisesNearbyOverlay
    }

    /// A payer is checking the emojis with this phone (or has just matched).
    private var nearbyCheckVisible: Bool {
        let phase = bitchatCoordinator.receiveState.phase
        return phase.raisesNearbyCheck || (nearbyMatchedShowing && phase == .connected)
    }

    private var nearbyActivationKey: String {
        guard let request, request.shouldOfferBitchatReceive else { return "none" }
        return [
            request.id,
            request.encoded,
            request.amount.map(String.init) ?? "",
            request.unit,
            request.mints.joined(separator: ","),
            request.memo ?? "",
            walletManager.activeMint?.url ?? "",
        ].joined(separator: "|")
    }

    var body: some View {
        Group {
            if nearbyOverlayVisible {
                nearbyReceiveOverlay
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            } else if nearbyCheckVisible {
                NearbyReceiveEmojiCheckView(
                    state: bitchatCoordinator.receiveState,
                    matched: nearbyMatchedShowing,
                    onStop: { bitchatCoordinator.stopReceiveEmojiCheck() }
                )
                .transition(AnyTransition.opacity.combined(with: .leavesInert))
            } else if showPaymentSuccess {
                // One receipt per payment: a second payment shown after Done
                // mounts a fresh receipt, so its check draws in and the
                // success haptic plays as the first one's did. Its Done lands
                // under the finger that pressed the last one, so it waits out
                // the swap.
                paymentSuccessView
                    .id(receivedPayment?.transactionId)
                    .settlesBeforeTaps()
                    .transition(AnyTransition.opacity.combined(with: .leavesInert))
            } else if let request {
                content(request: request)
                    // Fast exit: when the payment lands, the request face
                    // clears quickly so the success terminal's staged check
                    // owns the moment. Copy and New Request sit where Done
                    // lands, so the face stops taking touches as it goes.
                    .transition(.asymmetric(
                        insertion: .opacity,
                        removal: AnyTransition.opacity.animation(CashuMotion.crossFade)
                            .combined(with: .leavesInert)
                    ))
            } else {
                Text("Request not found")
                    .foregroundStyle(.secondary)
            }
        }
        .animation(CashuMotion.reflow, value: showPaymentSuccess)
        .animation(CashuMotion.reflow, value: nearbyOverlayVisible)
        .animation(CashuMotion.reflow, value: nearbyCheckVisible)
        .onChange(of: bitchatCoordinator.receiveState.phase) { oldPhase, newPhase in
            guard oldPhase == .verifying, newPhase == .connected,
                  bitchatCoordinator.receiveState.verificationMatched
            else {
                if newPhase != .connected { nearbyMatchedShowing = false }
                return
            }
            nearbyMatchedShowing = true
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(NearbyPresentation.receiverMatchedHoldMs))
                nearbyMatchedShowing = false
            }
        }
        .interactiveDismissDisabled(nearbyTransferActive)
        .onChange(of: showPaymentSuccess) { _, shown in
            if shown { returningFromPaymentSuccess = true }
        }
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        .toolbarBackground(.hidden, for: .navigationBar)
        .toolbar {
            if showsNavigationHeader {
                ToolbarItem(placement: .principal) {
                    Text(request?.displayTitle ?? "Cashu Request")
                        .font(.headline)
                }
                ToolbarItem(placement: .cancellationAction) {
                    if !nearbyTransferActive {
                        SheetCloseButton {
                            if let onClose { onClose() } else { dismiss() }
                        }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if let request {
                        ShareLink(item: request.encoded) {
                            Image(systemName: "square.and.arrow.up")
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel("Share request")
                    }
                }
            }
        }
        .sheet(isPresented: $showTechnicalDetails) {
            if let request {
                RequestTechnicalDetailsView(request: request)
                    .presentationDetents([.large])
            }
        }
        .sheet(isPresented: $showMintPicker) {
            CashuRequestMintPickerSheet(
                currentMintUrl: request?.mints.first,
                onSelect: { mintUrl in
                    let mints: [String] = mintUrl.map { [$0] } ?? []
                    regenerate(mints: mints)
                }
            )
            .environmentObject(walletManager)
            .presentationDetents([.medium])
        }
        .sheet(isPresented: $showAmountPicker) {
            CashuRequestAmountPickerSheet(
                currentAmount: request?.amount,
                unit: request?.unit ?? "sat",
                onSelect: { amount in
                    regenerate(amount: amount)
                }
            )
        }
        .sheet(isPresented: $showUnitPicker) {
            if let request, let mint = requestMint(for: request) {
                CashuRequestUnitPickerSheet(
                    units: mint.units,
                    currentUnit: request.unit,
                    onSelect: { unit in regenerate(unit: unit) }
                )
                .presentationDetents([.medium])
            }
        }
        .onChange(of: request?.receivedPayments) {
            presentNextPayment()
        }
        // This screen confirms the request's payments, so home stays quiet.
        .onAppear {
            store.beginWatching(requestId: requestId)
            syncNearbyReceiveActivation()
        }
        .onDisappear {
            store.endWatching(requestId: requestId)
            bitchatCoordinator.deactivateReceive()
        }
        .onChange(of: requestId) { old, new in
            store.endWatching(requestId: old)
            store.beginWatching(requestId: new)
        }
        .onChange(of: nearbyActivationKey) { _, _ in
            syncNearbyReceiveActivation()
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                syncNearbyReceiveActivation()
            case .background:
                if !bitchatCoordinator.receiveState.phase.raisesNearbyOverlay {
                    bitchatCoordinator.deactivateReceive()
                }
            default:
                break
            }
        }
        .onChange(of: showPaymentSuccess) {
            presentNextPayment()
        }
        .task(id: monitoredQuoteID) {
            guard let quoteID = monitoredQuoteID else { return }
            await walletManager.monitorDisplayedMintQuote(quoteID: quoteID, homeHaptic: false)
        }
        .walletSheetSurface(fillsScreen: true)
    }

    /// Keep the current receipt stable; payments arriving during it are picked
    /// up after Done without replaying any previously acknowledged payment.
    private func presentNextPayment() {
        // When the Nearby overlay is already showing this payment, advance our
        // watermark without presenting a second receipt underneath it.
        if nearbyOverlayVisible {
            if let request {
                _ = paymentObservation.newlyLinkedPayment(in: request.receivedPayments)
            }
            return
        }
        guard !showPaymentSuccess, let request,
              let payment = paymentObservation.newlyLinkedPayment(in: request.receivedPayments) else { return }
        receivedAmount = payment.amount
        receivedPayment = payment
        // PaymentStatusView owns the success haptic on appear — don't buzz here.
        showPaymentSuccess = true
    }

    private func syncNearbyReceiveActivation() {
        // Re-arming mid-check would drop the emojis the payer is comparing.
        guard !nearbyOverlayVisible, !nearbyCheckVisible, !showPaymentSuccess, scenePhase == .active else { return }
        guard let request, request.shouldOfferBitchatReceive else {
            bitchatCoordinator.deactivateReceive()
            return
        }
        bitchatCoordinator.activateReceive(
            request: request,
            settlementMint: walletManager.activeMint?.url
        )
    }

    private var nearbyReceiveOverlay: some View {
        let state = bitchatCoordinator.receiveState
        let amountLabel: String? = request.flatMap { currentRequest in
            state.amountReceived.flatMap { amount in
                amount > 0 ? formatAmount(UInt64(amount), unit: currentRequest.unit) : nil
            }
        }
        let mintName = state.settlementMint.map { MintInfo.displayName(for: $0, in: walletManager.mints) }
        return NearbyReceiveOverlayView(
            state: state,
            successAmountLabel: amountLabel,
            successMintName: mintName,
            onSuccessDone: {
                if request?.reusable == true {
                    bitchatCoordinator.clearReceiveResult()
                } else {
                    bitchatCoordinator.deactivateReceive()
                    if let onClose { onClose() } else { dismiss() }
                }
            },
            onRetry: {
                bitchatCoordinator.clearReceiveResult()
            }
        )
    }

    /// The shared success screen (checkmark → title → detail rows → Done).
    private var paymentSuccessView: some View {
        PaymentStatusView(
            details: paymentSuccessRows,
            phase: .success,
            successTitle: "Payment Received!",
            onDone: {
                if request?.reusable == true {
                    showPaymentSuccess = false
                } else if let onClose {
                    onClose()
                } else {
                    dismiss()
                }
            },
            onRetry: {}
        )
    }

    private var paymentSuccessRows: [PaymentStatusView.DetailRow] {
        var rows: [PaymentStatusView.DetailRow] = []
        if let receivedAmount {
            rows.append(.init(
                label: "Amount",
                isAmount: true,
                value: request.map { formatAmount(receivedAmount, unit: $0.unit) }
                    ?? AmountFormatter.sats(receivedAmount, useBitcoinSymbol: settings.useBitcoinSymbol)
            ))
        }
        if let request,
           let mintName = CashuRequestReceiptMint.displayName(
               payment: receivedPayment,
               requestMints: request.mints,
               transactions: walletManager.transactions,
               mints: walletManager.mints
           ) {
            rows.append(.init(label: "Mint", value: mintName))
        }
        return rows
    }

    @ViewBuilder
    private func content(request: CashuRequest) -> some View {
        VStack(spacing: 0) {
            PaymentDetailContent { qrSize in
                requestQRCode(request, size: qrSize)
            } details: {
                VStack(spacing: 16) {
                    if let amount = request.amount, amount > 0 {
                        if request.unit.lowercased() == "sat" {
                            CurrencyAmountDisplay(
                                sats: amount,
                                primary: $settings.amountDisplayPrimary,
                                role: .amountCompact
                            )
                        } else {
                            // Non-sat unit: render in its own currency, no sats flip.
                            AmountLockup(
                                parts: AmountParts.parse(CurrencyAmount(
                                    value: amount,
                                    currency: CurrencyRegistry.currency(forMintUnit: request.unit)
                                ).formatted()),
                                role: .amountCompact,
                                value: Double(amount)
                            )
                        }
                    }

                    if request.shouldOfferBitchatReceive {
                        NearbyReceiveCard(
                            state: bitchatCoordinator.receiveState,
                            fallbackName: bitchatCoordinator.localNickname,
                            permissionDenied: bitchatCoordinator.permissionDenied,
                            onWillEditName: { bitchatCoordinator.refreshIdentityMetadata() },
                            onRename: { bitchatCoordinator.updateLocalNickname($0) },
                            onPermissionAction: {
                                bitchatCoordinator.requestBluetoothAuthorization()
                            }
                        )
                    }

                    deliveryStatus(for: request)

                    VStack(spacing: 0) {
                        let editable = request.rail == .ecash && !nearbyTransferActive
                        if editable {
                            PaymentMetadataRow(label: "Mint", value: mintDisplayValue(for: request),
                                        action: { showMintPicker = true })
                        } else {
                            PaymentMetadataRow(label: "Mint", value: mintDisplayValue(for: request))
                        }
                        if let description = request.displayDescription {
                            DescriptionDetailRow(description: description)
                        }
                        // Only the ecash NUT-18 request can re-mint its Mint /
                        // Amount in place (that's what `regenerate` rebuilds).
                        // A missing stored quote retains this read-only fallback;
                        // available BOLT12 quotes open the shared Receive screen.
                        if editable {
                            PaymentMetadataRow(label: "Amount", value: amountDisplayValue(for: request),
                                        action: { showAmountPicker = true })
                        } else if request.amount == nil {
                            PaymentMetadataRow(label: "Amount", value: amountDisplayValue(for: request))
                        }
                        if editable && unitEditable(for: request) {
                            PaymentMetadataRow(
                                label: "Unit",
                                value: request.unit.uppercased(),
                                action: { showUnitPicker = true }
                            )
                        } else if request.rail == .ecash {
                            PaymentMetadataRow(label: "Unit", value: request.unit.uppercased())
                        }
                        PaymentMetadataRow(
                            label: "Created",
                            value: request.createdAt.formatted(date: .abbreviated, time: .omitted)
                        )
                        if request.totalReceived > 0 {
                            PaymentMetadataRow(
                                label: "Total received",
                                value: formatAmount(request.totalReceived, unit: request.unit)
                            )
                        }
                        PaymentDetailsButton { showTechnicalDetails = true }

                        // New Request failed: said after the rows, by the
                        // actions, as Android places it.
                        DetailNotes {
                            if let regenerationError {
                                InlineNotice(message: regenerationError, severity: .error)
                            }
                        }
                    }
                    .padding(.horizontal, 4)
                }
            }

            let actionLayout = dynamicTypeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(spacing: 12))
                : AnyLayout(HStackLayout(spacing: 12))
            actionLayout {
                Button(action: { copy(request.encoded) }) {
                    Text("Copy")
                }
                .flatSheetSecondaryButton()

                // "New Request" rotates a fresh NUT-18 request; it's meaningless
                // for a quote-backed reusable offer (the offer is the artifact).
                if request.rail == .ecash {
                    Button(action: { regenerate() }) {
                        Text("New Request")
                    }
                    .flatSheetSecondaryButton()
                    .disabled(nearbyTransferActive)
                    .accessibilityHint("Generates a fresh Cashu Request and rotates the QR")
                }
            }
            .multilineTextAlignment(.center)
            // Copy and New Request come back where the receipt's Done was, so
            // they wait out the swap when returning from the receipt.
            .settlesBeforeTaps(when: returningFromPaymentSuccess)
            .padding(.horizontal)
            .padding(.bottom, 16)
        }
    }

    @ViewBuilder
    private func deliveryStatus(for request: CashuRequest) -> some View {
        if paymentCount == 0, request.rail == .ecash,
                  let notice = CashuRequestNostrReadiness.current().deliveryNotice {
            InlineNotice(
                message: notice.message,
                title: notice.title,
                severity: .caution
            )
            .transition(reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.98)))
        }
    }

    private func requestQRCode(_ request: CashuRequest, size: CGFloat) -> some View {
        PaymentCodeCard(
            content: request.encoded, size: size,
            onCopy: { copy(request.encoded) },
            onShare: { showShareSheet = true }
        )
        .accessibilityIdentifier("cashu.history.payment-code")
        .sheet(isPresented: $showShareSheet) {
            ShareSheet(items: [request.encoded])
        }
    }

    // MARK: - Value formatters

    private func mintDisplayValue(for request: CashuRequest) -> String {
        guard let mintUrl = request.mints.first else { return "Any mint" }
        if let mint = walletManager.mints.first(where: { $0.url == mintUrl }) {
            return mint.name
        }
        return URL(string: mintUrl)?.host ?? mintUrl
    }

    private func amountDisplayValue(for request: CashuRequest) -> String {
        guard let amount = request.amount, amount > 0 else { return "Any" }
        return formatAmount(amount, unit: request.unit)
    }

    private func formatAmount(_ amount: UInt64, unit: String) -> String {
        if unit.lowercased() == "sat" {
            return AmountFormatter.sats(amount, useBitcoinSymbol: settings.useBitcoinSymbol)
        }
        return CurrencyAmount(
            value: amount,
            currency: CurrencyRegistry.currency(forMintUnit: unit)
        ).formatted()
    }

    // MARK: - Actions

    private func copy(_ s: String) {
        Clipboard.copy(s, confirmation: "Copied Cashu request")
    }

    /// Amount/mint edits reuse the intent within one currency. Changing unit
    /// starts a new request while preserving the old code and its payments.
    private func regenerate(amount: UInt64?? = nil, unit: String? = nil, mints: [String]? = nil) {
        HapticFeedback.selection()
        guard let existing = request else { return }
        let readiness = CashuRequestNostrReadiness.current()
        guard let configuration = readiness.requestConfiguration else {
            regenerationError = readiness.recoveryMessage
            return
        }
        let nextMints = mints ?? existing.mints
        // Validate the unit against the (possibly newly chosen) mint: keep the
        // requested/existing unit when that mint supports it, else fall back to
        // the mint's default. Covers both explicit unit edits and mint changes.
        let requestedUnit = unit ?? existing.unit
        let nextUnit = walletManager.mints.first { $0.url == nextMints.first }?
            .resolvedUnit(requestedUnit) ?? requestedUnit
        let nextAmount: UInt64?
        switch amount {
        case .some(let inner):
            nextAmount = inner
        case .none:
            // Preserve the fixed amount only while the unit is unchanged — a
            // stored number means different things across units (500 sat is not
            // $5.00), so a unit change resets it to "Any" and the user re-enters
            // in the new unit.
            nextAmount = (nextUnit == existing.unit) ? existing.amount : nil
        }
        do {
            let updated = try store.update(
                id: existing.id, amount: nextAmount, unit: nextUnit, mints: nextMints
            ) { id in
                try PaymentRequestBuilder.build(
                    id: id,
                    amount: nextAmount,
                    unit: nextUnit,
                    mints: nextMints,
                    description: existing.memo,
                    nostrPubkeyHex: configuration.publicKeyHex,
                    relays: configuration.relays
                )
            }
            if let updated, updated.id != requestId {
                paymentObservation = CashuRequestPaymentObservation(existingPayments: updated.receivedPayments)
                requestId = updated.id
            }
            regenerationError = nil
        } catch {
            AppLogger.wallet.error("Could not regenerate request: \(String(describing: error))")
            regenerationError = "Couldn't update the request. Please try again."
        }
    }

    /// The tracked mint backing a request (nil for "any mint" / untracked).
    private func requestMint(for request: CashuRequest) -> MintInfo? {
        guard let mintUrl = request.mints.first else { return nil }
        return walletManager.mints.first { $0.url == mintUrl }
    }

    /// The Unit row is editable only for an ecash request whose mint advertises
    /// more than one unit.
    private func unitEditable(for request: CashuRequest) -> Bool {
        request.rail == .ecash && (requestMint(for: request)?.supportsMultipleUnits ?? false)
    }
}

/// Names the mint a request payment was credited to, for its receipt: the
/// mint recorded on the payment, else its transaction's mint once the wallet
/// has loaded it, else the request's only mint. Nil when none says, so the
/// receipt omits the row rather than guessing (a multi-mint or unlocked
/// request can land in any of its mints). A blank URL counts as unknown.
enum CashuRequestReceiptMint {
    static func displayName(
        payment: CashuRequestPayment?,
        requestMints: [String],
        transactions: [WalletTransaction],
        mints: [MintInfo]
    ) -> String? {
        func known(_ url: String?) -> String? {
            guard let url, !url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return url
        }
        let transactionMintUrl = payment.flatMap { payment in
            transactions.first { $0.id == payment.transactionId }?.mintUrl
        }
        let singleRequestMint = requestMints.count == 1 ? requestMints.first : nil
        guard let mintUrl = known(payment?.mintUrl) ?? known(transactionMintUrl) ?? known(singleRequestMint)
        else { return nil }
        return MintInfo.displayName(for: mintUrl, in: mints)
    }
}

/// Tracks the request-specific transaction records that existed when its detail
/// opened and returns only payments linked afterwards. Wallet balance changes
/// are intentionally outside this correlation boundary.
struct CashuRequestPaymentObservation {
    private var observedTransactionIds: Set<String>

    init(existingPayments: [CashuRequestPayment]) {
        observedTransactionIds = Set(existingPayments.map(\.transactionId))
    }

    mutating func newlyLinkedPayment(
        in currentPayments: [CashuRequestPayment]
    ) -> CashuRequestPayment? {
        let payment = currentPayments.last {
            !observedTransactionIds.contains($0.transactionId)
        }
        observedTransactionIds = Set(currentPayments.map(\.transactionId))
        return payment
    }
}
