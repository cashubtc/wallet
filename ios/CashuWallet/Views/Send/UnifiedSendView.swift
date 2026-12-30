import CoreNFC
import SwiftUI

// MARK: - Unified destination-first Send

enum SendPaymentCopy {
    static let unsupportedCashuRequestUnit = String(
        localized: "Cashu Wallet can only pay sat-denominated Cashu Requests.",
        comment: "Warning shown when a Cashu payment request uses a unit the wallet cannot pay."
    )
}

/// The single entry point for sending — one grounded screen modeled on the Family
/// wallet. The title "Send" and a pinned "To [recipient]" pill stay put; only the
/// area below transitions through steps: input → amount keypad → confirm(fee) →
/// sending → sent. A "Send to" field accepts a Lightning address, BOLT11 invoice,
/// BOLT12 offer, on-chain address, or Cashu request; detecting a valid destination
/// advances automatically (paste/scan/recent immediately, hand-typing after a short
/// settle). Every locked destination leaves the compact input via a native sheet
/// handoff: the routed payment sheet is a fixed `.large` modal (the Receive
/// convention — X to abandon, back arrow from confirm to amount), never a detent
/// that stretches in place. A pasted bearer *token* routes out to the
/// Receive-this claim screen.
struct UnifiedSendView: View {
    let onClose: () -> Void
    /// CTA out of the zero-balance empty state — opens the Receive chooser.
    let onReceive: () -> Void
    /// Start the NFC tap-to-pay session (dismisses this sheet first).
    let onContactless: () -> Void
    /// Swap the sheet content to the Create-Ecash flow.
    let onSendEcash: () -> Void
    /// Open the Nearby Bluetooth payment sheet.
    let onNearbyPay: () -> Void
    /// Opens Transfer toward the mint (by URL) that can pay this destination
    /// once funded, carrying the destination so Transfer can hand it back.
    private let onTransferToMint: ((String, SendAmountDestination) -> Void)?
    /// Closes the sheet on the History tab, where an unconfirmed payment resolves.
    private let onViewHistory: (() -> Void)?
    /// True for the routed payment sheet (`initialAmountDestination != nil`):
    /// a fixed `.large` modal wearing the Receive convention's chrome — X to
    /// abandon, back arrow from confirm when an amount step sits behind it.
    /// False for the compact input sheet, which hugs its content and only ever
    /// shows the input faces.
    private let routedPresentation: Bool

    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Environment(WalletBalances.self) private var walletBalances
    /// The payment rails. Send asks their router how a payment is made and
    /// runs the quote it gets back; it never names a rail.
    @EnvironmentObject private var rails: PaymentRailRegistry
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openURL) private var openURL
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared
    @State private var flow: SendFlow
    /// The routed payment under review: its plan, quotes and the review's
    /// choices (docs/product/onchain-wallet.md §7). The flow drives it.
    @StateObject private var route = RoutedPaymentSession()
    /// The "Pay from" source list is open.
    @State private var showingSourceList = false

    /// Whether the routed sheet has its X or back arrow. A failed Cashu Request
    /// and pending ecash keep the X, since neither is sure to offer Done.
    private var showsRoutedLeadingControl: Bool {
        guard let failure = flow.failure else { return statusPhase == nil }
        return failure.recovery != nil || flow.request != nil
    }

    /// Secondary line under an insufficient-balance notice: what's actually here.
    private var insufficientDetail: String? {
        guard let mint = flow.shortMint else { return nil }
        return "You have \(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol)) in \(mint.name)."
    }

    /// The unified error surface for this flow. Insufficient-balance errors carry the
    /// live mint balance as a second line; the recovery action lives in the bottom
    /// CTA (see `meltConfirmBody`), never inside the notice.
    private func failureNotice(_ failure: SendFailure) -> some View {
        InlineNotice(
            message: failure.message.text,
            severity: failure.message.severity,
            detail: failure.showsMintAction ? insufficientDetail : nil
        )
    }

    // Scanner / mint picker / empty state
    @State private var showingScanner = false
    @State private var showingMintPicker = false
    @State private var addMintError: String?
    /// Pushed connect-a-mint step, when the wallet has no mints yet.
    @State private var connectMintRoute: ConnectMintRoute?

    /// Measured height of the compact input-step body (field + methods / empty
    /// states). Drives a content-fit detent so Scan/Ecash/Tap stay thumb-reachable
    /// instead of sitting at the bottom of a `.large` sheet.
    @State private var compactContentHeight: CGFloat = 0
    /// The pushed connect-a-mint step measures into its own store, not into
    /// `compactContentHeight`. Sharing one value cannot survive the pop back:
    /// `contentFitMeasured` only reports on *change*, and the input face settles
    /// back to the height it already had, so nothing fires to undo the pushed
    /// step's height and the sheet stays sized for the step just left.
    @State private var connectMintContentHeight: CGFloat = 0

    /// - Parameters:
    ///   - initialDestination: Pre-fills the destination field on open — used
    ///     when the Receive sheet hands a pasted/scanned *payable* (invoice,
    ///     address, Cashu Request) back to Send. Consumed once, then decoded
    ///     exactly like a paste.
    ///   - onOpenReceiveToken: A pasted bearer *token* is a receive: hand it to
    ///     the shell for the full-screen claim page — this sheet closes first,
    ///     so the claim page's X lands on the wallet, never back on this input.
    ///   - onRoutePayment: Every locked destination leaves the compact input
    ///     sheet and reopens in the dedicated large payment sheet (amount entry,
    ///     or straight to confirm when the destination carries its amount).
    ///     Avoids an in-place detent + keyboard race, and keeps the compact
    ///     sheet from stretching to `.large`.
    ///   - onEditDestination: Present only when this instance started as the
    ///     routed amount sheet.
    init(
        walletManager: WalletManager,
        initialDestination: String? = nil,
        initialAmountDestination: SendAmountDestination? = nil,
        autoAdvanceInitialDestination: Bool = true,
        onClose: @escaping () -> Void,
        onReceive: @escaping () -> Void,
        onContactless: @escaping () -> Void,
        onOpenReceiveToken: @escaping (String) -> Void,
        onSendEcash: @escaping () -> Void,
        onNearbyPay: @escaping () -> Void = {},
        onRoutePayment: @escaping (SendAmountDestination, CashuRequestRouteExplanation?) -> Void,
        onEditDestination: (() -> Void)? = nil,
        onTransferToMint: ((String, SendAmountDestination) -> Void)? = nil,
        onViewHistory: (() -> Void)? = nil,
        initialRouteExplanation: CashuRequestRouteExplanation? = nil
    ) {
        self.onClose = onClose
        self.onReceive = onReceive
        self.onContactless = onContactless
        self.onSendEcash = onSendEcash
        self.onNearbyPay = onNearbyPay
        self.onTransferToMint = onTransferToMint
        self.onViewHistory = onViewHistory

        routedPresentation = initialAmountDestination != nil
        _flow = State(initialValue: SendFlow(
            wallet: walletManager,
            initialDestination: initialDestination,
            initialAmountDestination: initialAmountDestination,
            autoAdvancesInitialDestination: autoAdvanceInitialDestination,
            initialRouteExplanation: initialRouteExplanation,
            routePayment: onRoutePayment,
            openReceiveToken: onOpenReceiveToken,
            editDestination: onEditDestination ?? {}
        ))
    }

    /// Whichever step currently owns the sheet's height — each hugs its own
    /// content, and the resize rides the swap. See `SharedAxis`.
    private var sheetContentHeight: CGFloat {
        connectMintRoute == nil ? compactContentHeight : connectMintContentHeight
    }

    /// The detent owner must change with both the main flow and the nested
    /// connect-mint flow. Keying only on `connectMintRoute` left input → amount
    /// as an uncoordinated height change on physical devices.
    private enum SheetSizingStep: Hashable {
        case send(SendFlow.Face)
        case connectMint(ConnectMintRoute)
    }

    private var sheetSizingStep: SheetSizingStep {
        if let connectMintRoute { return .connectMint(connectMintRoute) }
        return .send(flow.face)
    }

    // MARK: Body

    /// Input step (with balance, or empty states) hugs content. Amount / confirm /
    /// status expand to `.large` so the keypad and pay scaffold have room.
    private var prefersCompactSheet: Bool {
        // The pushed URL step rides the input face's height; only discovery
        // needs the full sheet.
        flow.step == .input && connectMintRoute != .discover
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // The pinned "To" row is shared by the amount AND confirm steps,
                // rendered once up here so the recipient is the swap's fixed
                // anchor: it never travels, fades, or double-renders while the
                // content below it changes. (It used to be re-rendered inside
                // confirm's header, which read as the row escaping upward and
                // reappearing lower down.)
                if let locked = flow.locked, !isScannedCreq, flow.step == .amount || flow.step == .confirm, !flow.isQuotePending {
                    toRow(locked)
                        .padding(.horizontal)
                        .padding(.top, 8)
                        // A plain fade, matching the status faces' own opacity
                        // swap. The row only ever enters/leaves against the
                        // full-screen status (pay → processing, retry → back),
                        // and a move-up exit read as the recipient escaping the
                        // screen while everything else cross-faded in place.
                        // It stops taking touches as Pay fades it out, so it
                        // cannot reopen the recipient under a payment.
                        .transition(AnyTransition.opacity.combined(with: .leavesInert))
                }

                Group {
                    if let recovery = flow.recovery {
                        PendingSendRecoveryView(recovery: recovery, onDone: {
                            // Blocked before paying: back to the confirm step
                            // with the destination and amount kept.
                            if recovery.preventedNewSend {
                                flow.returnToReview()
                            } else {
                                onClose()
                            }
                        }, onWorkingChanged: { flow.recoveryIsWorking($0) })
                    } else if let statusPhase = statusPhase ?? (flow.isQuotePending ? .processing : nil) {
                        // Single branch keeps the status screen's identity stable across
                        // processing → sent → failed, so PaymentStatusView owns the morph.
                        // It and the amount/confirm faces fade through each other:
                        // crossed, "Processing…" sat over the amount as the quote
                        // landed and again as Pay was tapped.
                        statusView(statusPhase)
                            .transition(SharedAxis.fadeThrough)
                    } else if let connectMintRoute {
                        // Swapped in place rather than pushed: the sheet resizes
                        // with the step, and a push lays the arriving page out at
                        // the departing page's height. See `SharedAxis`.
                        connectMintDestination(
                            connectMintRoute,
                            onAdded: { self.connectMintRoute = nil },
                            onHeightChange: { connectMintContentHeight = $0 }
                        )
                        .transition(SharedAxis.transition(forward: true, reduceMotion: reduceMotion))
                    } else {
                        switch flow.step {
                        case .input:
                            // The method rows stop taking touches as a pasted
                            // or scanned destination moves the flow on.
                            inputContent
                                .transition(AnyTransition.opacity.combined(with: .leavesInert))
                        case .amount:
                            if let block = flow.amountlessBlock {
                                amountlessBlockedStep(block)
                                    .transition(SharedAxis.fadeThrough)
                            } else {
                                amountStep
                                    .transition(SharedAxis.fadeThrough)
                            }
                        case .confirm: confirmStep.transition(SharedAxis.fadeThrough)
                        case .sending, .sent, .failed: EmptyView()
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .top)
                // Compact input sizes intrinsically so the detent can hug it; later
                // steps fill the large sheet.
                .frame(maxHeight: prefersCompactSheet ? nil : .infinity, alignment: .top)
            }
            .frame(maxWidth: .infinity, alignment: .top)
            .frame(maxHeight: prefersCompactSheet ? nil : .infinity, alignment: .top)
            .animation(CashuMotion.reflow, value: flow.step)
            .animation(CashuMotion.reflow, value: flow.locked != nil)
            .animation(CashuMotion.reflow, value: flow.amountlessBlock)
            .navigationTitle(connectMintRoute?.navigationTitle ?? (isScannedCreq ? "Pay Cashu Request" : "Send"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if connectMintRoute != nil {
                    ToolbarItem(placement: .topBarLeading) {
                        ConnectMintBackButton {
                            withAnimation(SharedAxis.animation(reduceMotion: reduceMotion)) {
                                connectMintRoute = nil
                            }
                        }
                    }
                } else if routedPresentation, showsRoutedLeadingControl {
                    // Receive-modal chrome: X abandons to the wallet; confirm
                    // reached from the amount step gets a back arrow instead.
                    // The status faces drop the leading control — Done owns
                    // dismissal there, and a swipe stays disabled mid-melt.
                    ToolbarItem(placement: .topBarLeading) {
                        if flow.step == .confirm && flow.canChangeAmount {
                            ConnectMintBackButton { flow.back() }
                        } else {
                            // Takes Back's spot as the amount returns; a
                            // double tap on Back must not close the payment.
                            SheetCloseButton(action: onClose)
                                .disabled(flow.isWorking)
                                .settlesBeforeTaps()
                        }
                    }
                }
            }
            .sheet(isPresented: $showingScanner) {
                ScannerWrapperView(onScanned: { flow.scan($0) })
                    .wallet(walletManager)
                    .canvasSheetBackground()
            }
            .sheet(isPresented: $showingMintPicker) { mintPickerSheet }
            .sheet(isPresented: $showingSourceList) {
                PaymentSourceSheet(direction: .send, options: sendSourceOptions, onPick: { flow.pickSource($0) })
            }
            .sheet(item: Binding(get: { flow.topUp }, set: { if $0 == nil { flow.closeTopUp() } })) { context in
                CashuTopUpInvoiceSheet(context: context, flow: flow)
                .wallet(walletManager)
                .flatBottomSheetSurface()
            }
            .task(id: flow.awaitedQuoteID) { await flow.followSettlement() }
            .onChange(of: flow.destination) { flow.destinationChanged() }
            .onChange(of: flow.mint?.id) { flow.mintChanged() }
            .onChange(of: flow.requestAmount) { flow.repriceRequest() }
            // A mint that was still settling can now pay: its fee has no
            // estimate yet, since the mint could not cover the amount before.
            .onChange(of: flow.needsAcquire) { flow.repriceRequest() }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount)
            .onChange(of: flow.amount.primary) { flow.displayChanged() }
            .onChange(of: route.plan?.selected?.result) { flow.planChanged() }
            .onAppear {
                flow.attach(rails: rails, routing: route)
                flow.start()
            }
            .onDisappear { flow.stopPreparing() }
        }
        .onSheetClosingChange { flow.sheetClosing($0) }
        // Own the sheet chrome so the detent can follow the step: compact for
        // input, `.large` + flat canvas for amount/confirm/status.
        // Keyed on the actual visible face so compact → amount/confirm and the
        // connect-mint steps resize in the same motion as their content swap.
        .contentFitDetent(
            sheetContentHeight,
            enabled: prefersCompactSheet,
            step: sheetSizingStep,
            stepResize: SharedAxis.duration
        )
        // The routed payment sheet wears the Receive convention: the X is the
        // dismiss affordance, so no grabber competes with it.
        .presentationDragIndicator(routedPresentation ? .hidden : .visible)
        // A stray swipe must not tear down the flow while the melt is executing,
        // or while pending ecash is being checked or reclaimed.
        .interactiveDismissDisabled(flow.isPaying)
        .walletSheetSurface(fillsScreen: !prefersCompactSheet)
    }

    // MARK: Input step

    @ViewBuilder
    private var inputContent: some View {
        // Funds outside the mints (on-chain) stay spendable with no mint at all.
        if walletMints.all.isEmpty && !rails.canPayWithoutMint {
            noMintsState
        } else if !walletBalances.hasAny && !rails.hasSpendableFundsOutsideMints {
            noBalanceState
        } else {
            inputForm
        }
    }

    private var inputForm: some View {
        VStack(alignment: .leading, spacing: 0) {
            destinationField
                .padding(.horizontal)
                .padding(.top, 12)

            if let inputHint = flow.inputHint {
                InlineNotice(message: inputHint, severity: .caution)
                    .padding(.horizontal, 20)
                    .padding(.top, 10)
            }

            sendMethodList
                .padding(.horizontal)
                .padding(.top, 24)
        }
        .padding(.bottom, 24)
        .contentFitMeasured { compactContentHeight = $0 }
        .scrollDismissesKeyboard(.interactively)
    }

    // MARK: Send-method actions

    private var sendMethodList: some View {
        let tapAvailable = NFCNDEFReaderSession.readingAvailable
        let nearbyAvailable = BitchatPaymentCoordinator.shared.hasBleHardware

        return VStack(spacing: 12) {
            MethodActionRow(
                icon: "qrcode.viewfinder",
                title: "Scan",
                subtitle: "Scan an invoice, address, or request",
                accessibilityLabel: "Scan. Scan QR code",
                action: openScanner
            )

            MethodActionRow(
                icon: "banknote",
                title: "Ecash",
                subtitle: "Create ecash to share",
                accessibilityLabel: "Ecash. Create ecash"
            ) {
                HapticFeedback.selection()
                onSendEcash()
            }

            MethodActionRow(
                icon: NearbyIcon.systemName,
                title: NearbyCopy.methodTitle,
                subtitle: NearbyCopy.methodSubtitle,
                accessibilityLabel: NearbyCopy.methodAccessibility,
                accessibilityIdentifier: "cashu.send.nearby",
                enabled: nearbyAvailable,
                status: nearbyAvailable ? nil : NearbyCopy.methodUnavailable
            ) {
                HapticFeedback.selection()
                onNearbyPay()
            }

            MethodActionRow(
                icon: "wave.3.right",
                title: "Tap",
                subtitle: "Pay contactlessly with NFC",
                accessibilityLabel: "Tap. Contactless, tap to pay nearby",
                enabled: tapAvailable,
                status: tapAvailable ? nil : "Unavailable"
            ) {
                HapticFeedback.selection()
                onContactless()
            }
        }
    }

    private var destinationField: some View {
        HStack(alignment: .top, spacing: 12) {
            TextField("Address, invoice, or Cashu Request", text: $flow.destination, axis: .vertical)
                .font(.body)
                .lineLimit(1...4)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                // Everything this field takes is plain ASCII, so the keyboard
                // opens on Latin letters whatever the language keyboard in use.
                .keyboardType(.asciiCapable)
                .returnClosesKeyboard($flow.destination)

            if flow.destination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                if UIPasteboard.general.hasStrings {
                    // Shown only while the clipboard holds text. Paste and
                    // Clear trade places in one spot, so each waits out the
                    // swap before it takes a tap.
                    PasteTextLink(onPaste: { flow.paste($0) })
                        .settlesBeforeTaps()
                }
            } else {
                Button {
                    HapticFeedback.selection()
                    flow.destination = ""
                } label: {
                    // Padding expands the hit area; the negative outer padding
                    // cancels the layout growth so the field row keeps its height.
                    Image(systemName: "xmark.circle.fill")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                        .padding(10)
                        .contentShape(Rectangle())
                        .padding(-10)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Clear")
                .settlesBeforeTaps()
            }
        }
        .padding()
        .liquidGlassInput(in: RoundedRectangle(cornerRadius: 12))
    }

    // MARK: Pinned "To" row

    /// The recipient stays pinned above the step swap and remains tappable
    /// to change the destination.
    private func toRow(_ locked: SendAmountDestination) -> some View {
        Button(action: { flow.editRecipient() }) {
            HStack(alignment: .firstTextBaseline, spacing: FlowRowMetrics.gap) {
                Text("To")
                    .cashuText(.textLink)
                    .foregroundStyle(.secondary)
                Text(recipientValue(locked))
                    // Keeps a long Lightning address on one line. Inside
                    // `cashuText`: a role applies its own line limit next to the
                    // text, which would win over one added after it.
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .cashuText(.body)
                    .fontWeight(.medium)
                Spacer(minLength: 0)
            }
            .padding(.vertical, FlowRowMetrics.verticalPadding)
            .frame(minHeight: FlowRowMetrics.minHeight)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(statusPhase != nil)
        .accessibilityLabel("Recipient \(recipientValue(locked))")
        .accessibilityHint("Double-tap to change the recipient")
    }

    /// The source mint accompanies the amount, matching Receive amount entry.
    @ViewBuilder
    private func confirmMintSelector(mint: MintInfo?) -> some View {
        if let mint {
            AmountEntryMintSelector(
                direction: .source,
                mint: mint,
                onChooseMint: flow.canChangeMint ? {
                    HapticFeedback.selection()
                    showingMintPicker = true
                } : nil
            )
            .padding(.horizontal)
        }
    }

    /// The recipient as a fixed 8…6 cut, or a Lightning address whole (Android
    /// parity).
    private func recipientValue(_ locked: SendAmountDestination) -> String {
        switch locked {
        case .melt(let request, _, let decoded):
            return PaymentRequestDecoder.displayRequest(request, result: decoded)
        case .cashuRequest(let summary, _):
            // Mirror the Lightning row: show the opaque request string, truncated. The
            // memo still surfaces in the confirm's dedicated Memo detail row.
            return PaymentRequestDecoder.middleTruncated(summary.encoded)
        }
    }

    // MARK: Amount step

    private var amountStep: some View {
        GeometryReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Spacer(minLength: 0)

                    // A note takes the conversion line under the amount.
                    CurrencyAmountDisplay(
                        entry: flow.amount,
                        primary: $settings.amountDisplayPrimary,
                        isDimmed: flow.amountExceedsBalance,
                        note: amountStepNote,
                        holdsNoteLine: true
                    )
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: amountStepNote)

                    Spacer(minLength: 0)

                    if let creq = flow.request, creq.isSatUnit {
                        creqAmountEntryRows(creq)
                            .padding(.horizontal, NumberPadMetrics.gutter)
                            .padding(.bottom, 8)
                    }

                    // Keep the source selector in the same pre-keypad slot as
                    // Receive. A Bitcoin address shows one line, what the rail
                    // the payment would take can spend (§8); review names it.
                    if flow.isBitcoinDestination {
                        let available = flow.amountRoute?.spendableSat ?? 0
                        AvailableBalanceLine(
                            balance: available,
                            isFindingMax: flow.isFindingMax,
                            onUseMax: available > 0 ? { flow.useMax() } : nil
                        )
                        // Aligned to the number pad below, not the CTA.
                        .padding(.horizontal, NumberPadMetrics.gutter)
                        .padding(.bottom, 8)
                    } else if let mint = flow.mint, !flow.isRequestUnitUnsupported {
                        amountMintRow(mint)
                            // Aligned to the number pad below, not the CTA.
                            .padding(.horizontal, NumberPadMetrics.gutter)
                            .padding(.bottom, 8)
                    }

                    NumberPadAmountInput(entry: Binding(get: { flow.amount }, set: { flow.type($0) }))
                        .padding(.horizontal, NumberPadMetrics.gutter)

                    Button(action: { flow.continueToReview() }) {
                        Text("Continue")
                    }
                    // Quiet tonal fill, matching Android's gray keypad CTA —
                    // the white ink stays reserved for the pay-confirm commit.
                    .flatSheetSecondaryButton()
                    .disabled(
                        flow.amountSats == 0 || flow.amountExceedsBalance
                            || flow.isFindingMax || flow.isRequestUnitUnsupported
                    )
                    // Confirm's Pay and Change Amount take this spot, so
                    // each arriving button waits out the swap.
                    .settlesBeforeTaps()
                    .padding(.horizontal)
                    .padding(.top, 12)
                    .padding(.bottom, 16)
                }
                // The large detent gets the anchored layout. While the sheet is
                // still growing from its compact input detent, the intrinsic
                // content scrolls instead of being compressed into an overlap.
                .frame(minHeight: proxy.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
        }
    }

    private func amountMintRow(_ mint: MintInfo) -> some View {
        let isMelt = flow.request == nil
        return AmountEntryMintSelector(
            direction: .source,
            mint: mint,
            balanceText: AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol),
            // Gated on a spendable balance, matching Send Ecash — this row
            // offered a Max on an empty mint that filled in zero.
            onUseMax: mint.balance > 0 ? { flow.useMax() } : nil,
            isFindingMax: flow.isFindingMax,
            maxHint: isMelt
                ? "Fill the amount with the most this mint can pay after the network fee"
                : AmountEntryMintSelector.grossMaxHint,
            onChooseMint: flow.canChangeMint ? {
                HapticFeedback.selection()
                showingMintPicker = true
            } : nil
        )
    }

    private var amountStepNote: AmountNote? {
        if flow.isRequestUnitUnsupported {
            return AmountNote(text: SendPaymentCopy.unsupportedCashuRequestUnit, severity: .caution)
        }
        if flow.amountExceedsBalance {
            // The source line states the available balance, so repeating
            // it here would add visual noise.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        return flow.maxNotice
    }

    // MARK: Can't-pay step

    /// Confirm's shortfall face in the amount step's place, with the Transfer
    /// that funds a mint able to pay, when one can.
    private func amountlessBlockedStep(_ block: AmountlessMeltBlock) -> some View {
        VStack(spacing: 0) {
            PayFlowScaffold {
                ConfirmCautionFace(
                    message: AmountlessMeltBlock.headline,
                    detail: block.detail(zero: AmountFormatter.sats(0, useBitcoinSymbol: settings.useBitcoinSymbol))
                )
            } details: {
                EmptyView()
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if let title = block.transferActionTitle,
               case .capableMintsEmpty(_, let mintURL?) = block,
               let locked = flow.locked, let onTransferToMint {
                // Quiet tonal, like confirm's Choose Another Mint.
                Button {
                    HapticFeedback.selection()
                    onTransferToMint(mintURL, locked)
                } label: {
                    Text(title)
                }
                .flatSheetSecondaryButton()
                .accessibilityIdentifier("cashu.send.amountless.transfer")
                .padding(.horizontal)
                .padding(.bottom, 16)
            }
        }
    }

    // MARK: Confirm step

    @ViewBuilder
    private var confirmStep: some View {
        switch flow.locked {
        case .melt where flow.isBitcoinDestination:
            bitcoinReview
        case .melt:
            routeConfirmBody
        case .cashuRequest(let summary, _):
            creqConfirmBody(summary)
        case nil:
            EmptyView()
        }
    }

    // MARK: Routing (docs/product/onchain-wallet.md §7)

    /// Savings exists, so a Bitcoin-address review names its source in the
    /// route row (onchain-wallet.md §1). Without it the review is the
    /// Cashu-only one: no route row, and the Mint row chooses the mint.
    private var showsRouteRow: Bool {
        flow.isBitcoinDestination && rails.isOnchainAvailable
    }

    /// The mint whose answer the plan's Spending candidate carries.
    private var evaluatedSpendingMintURL: String? {
        let result = route.plan?.candidates.first { $0.privacy == .private }?.result
        if case .ecashMelt(let melt)? = result?.quote?.payload ?? result?.shortfall?.detail?.payload {
            return melt.mintUrl
        }
        return route.options.mintURL ?? flow.meltMint?.url
    }

    /// "Pay from": each mint that can pay this address, then Savings.
    private var sendSourceOptions: [PaymentSourceOption] {
        guard flow.paymentDestination != nil else { return [] }
        return PaymentSourceList.send(
            plan: route.plan,
            amountSat: flow.knownMeltAmount ?? flow.amountSats,
            spendingMints: flow.meltMints,
            evaluatedMintURL: evaluatedSpendingMintURL,
            savingsCanPay: flow.savingsCanPay,
            savingsSpendableSat: flow.savingsAvailableSat,
            pendingSelection: flow.amountRoute?.selectedRailID == .onchain ? .standard : flow.currentPreference
        )
    }

    /// The route row: the selected source, a chevron when there is another.
    private var routeRow: some View {
        let options = sendSourceOptions
        let fallback = flow.amountRoute?.selectedRailID == .onchain
            ? PaymentSourceCopy.savings
            : PaymentSourceCopy.spendingTitle(flow.meltMint?.name)
        return PaymentRouteRow(
            direction: .send,
            value: PaymentSourceList.selectedTitle(in: options) ?? fallback,
            onOpen: options.count > 1 ? { showingSourceList = true } : nil
        )
    }

    private func reviewContext(for plan: RoutePlan?) -> RailReviewContext {
        let kind = plan?.selected.map(RailReviewKind.init)
            ?? RailReviewKind(railID: flow.amountRoute?.selectedRailID ?? .cashu)
        return RailReviewContext(
            requestedAmount: flow.knownMeltAmount ?? 0,
            sendMaxRailID: plan?.request.sendMaxRailID ?? flow.sendMaxRailID,
            options: route.options,
            isWorking: flow.isWorking,
            isRefreshing: route.isPlanning,
            noteExplainsShortfall: plan?.note == .keepPrivateCannotPay,
            fallbackMint: flow.meltMint,
            mintForURL: mintInfo(url:),
            canChangeMint: flow.canChangeMint,
            onChooseMint: { showingMintPicker = true },
            updateOptions: { flow.updateRouteOptions($0) },
            railKind: kind,
            mintChosenInSourceList: showsRouteRow
        )
    }

    private func mintInfo(url: String) -> MintInfo? {
        walletMints.all.first { $0.url == url }
            ?? (walletMints.active?.url == url ? walletMints.active : nil)
    }

    /// Review for a routed payment (Lightning, Bitcoin address). The plan's
    /// selected quote owns the hero with the status screens' anatomy: the
    /// amount over its rows once priced, a centered glyph and message when
    /// the rail can't pay. Rail-specific rows (mint and fee reserve, fee
    /// speed and coins) come from the rail's own view (`RailReviewPart`).
    @ViewBuilder
    private var routeConfirmBody: some View {
        if let plan = route.plan {
            routeReview(plan)
        } else {
            noRouteBody
        }
    }

    /// Review for a Bitcoin address: one anatomy and height for both rails
    /// (onchain-wallet.md §8). The selected rail fills the values; a pick, a
    /// re-quote or the first plan only change values in place.
    private var bitcoinReview: some View {
        let plan = route.plan
        let candidate = plan?.selected
        let context = reviewContext(for: plan)
        let rows = BitcoinReviewRows.make(
            candidate: candidate,
            pendingRailID: flow.amountRoute?.selectedRailID,
            context: context,
            rails: rails
        )
        let amount = candidate?.result.quote?.amountSat ?? flow.knownMeltAmount ?? 0
        let useSymbol = settings.useBitcoinSymbol
        let planning = plan == nil || route.isPlanning
        let noCandidates = plan?.hasNoCandidates == true
        let failure = flow.reviewFailure
        let note: (text: String, severity: ErrorSeverity)? = plan.flatMap { RouteCopy.note(for: $0, savingsAvailableSat: flow.savingsAvailableSat) }
            ?? (noCandidates ? ("No mint supports \(flow.meltPaymentMethod.displayName) payments.", .caution) : nil)
            ?? rows.problem.map { ($0, candidate?.result.failure != nil ? .error : .caution) }
            ?? failure.map { ($0.message.text, $0.message.severity) }
        let needsRetry = noCandidates || candidate?.result.failure != nil
        let commit: BitcoinAddressReviewBody<AnyView>.Commit
        if needsRetry {
            commit = .init(title: "Try Again", spokenTitle: "Try again", isEnabled: !planning, action: { flow.retryRouteQuote() })
        } else {
            commit = .init(
                title: "Send \(AmountFormatter.sats(amount, useBitcoinSymbol: useSymbol))",
                spokenTitle: "Send \(AmountFormatter.satsParts(amount, useBitcoinSymbol: useSymbol).spoken)",
                isEnabled: plan?.payable == true && !planning && !flow.isWorking,
                action: { flow.pay() }
            )
        }
        return BitcoinAddressReviewBody(
            rows: rows,
            amount: amount,
            amountIsDimmed: plan != nil && !planning && plan?.payable == false,
            isPending: planning,
            isWorking: flow.isWorking,
            note: note,
            commit: commit,
            context: context
        ) {
            AnyView(Group {
                if showsRouteRow { routeRow }
            })
        }
    }

    /// No plan and no quote: a planning failure surfaced as an error.
    private var noRouteBody: some View {
        VStack(spacing: 0) {
            PayFlowScaffold {
                if let failure = flow.reviewFailure {
                    ConfirmCautionFace(message: failure.message.text)
                } else {
                    SpinnerRing()
                }
            } details: {
                EmptyView()
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            Button(action: { flow.retryRouteQuote() }) { Text("Retry Quote") }
                .flatSheetSecondaryButton()
                .padding(.horizontal)
                .padding(.bottom, 16)
        }
    }

    private func routeReview(_ plan: RoutePlan) -> some View {
        let candidate = plan.selected
        let traits = RailReviewTraits.of(candidate)
        let context = reviewContext(for: plan)
        let quote = candidate?.result.quote
        let failure = flow.reviewFailure
        let displayAmount = quote?.amountSat ?? flow.knownMeltAmount ?? 0
        let useSymbol = settings.useBitcoinSymbol
        let payTitle = "\(traits.payVerb) \(AmountFormatter.sats(displayAmount, useBitcoinSymbol: useSymbol))"
        // VoiceOver reads the unit as a word, never a bare ₿.
        let paySpoken = "\(traits.payVerb) \(AmountFormatter.satsParts(displayAmount, useBitcoinSymbol: useSymbol).spoken)"
        let showsRows = quote != nil || traits.keepsRowsWithoutQuote
        let note = RouteCopy.note(for: plan, savingsAvailableSat: flow.savingsAvailableSat)
        return VStack(spacing: 0) {
            PayFlowScaffold(heroBand: traits.compactHero ? .compact : .standard) {
                VStack(spacing: 8) {
                    if let candidate {
                        RailReviewPart(part: .hero, candidate: candidate, context: context)
                        RailReviewPart(part: .heroAccessory, candidate: candidate, context: context)
                    } else {
                        // No rail can take this destination.
                        ConfirmCautionFace(message: "No mint supports \(flow.meltPaymentMethod.displayName) payments.")
                            .transition(.opacity)
                    }
                }
            } details: {
                // The rows in their grouped box. No To row: the pinned To
                // row above already shows the address.
                DetailRowGroup {
                    if showsRows, let explanation = flow.activeRouteExplanation {
                        CashuRequestRouteExplanationRow(explanation: explanation)
                    }
                    if showsRows, let candidate {
                        RailReviewPart(part: .rows, candidate: candidate, context: context)
                    }
                }
                .padding(.top, 16)
                .padding(.horizontal)

                DetailNotes {
                    if let note {
                        InlineNotice(message: note.text, severity: note.severity)
                    }
                    if let candidate {
                        RailReviewPart(part: .notes, candidate: candidate, context: context)
                    }
                    // Post-payment-failure context (Try Again returns here
                    // with the quote intact): the hero stays the amount, so
                    // the message rides inline under the rows.
                    if quote != nil, let failure {
                        failureNotice(failure)
                    }
                }
                .padding(.horizontal)
            } footer: {
                EmptyView()
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            routeFooter(plan, traits: traits, payTitle: payTitle, paySpoken: paySpoken)
                .padding(.horizontal)
                .padding(.bottom, 16)
        }
        .animation(CashuMotion.reflow, value: quote != nil)
        .animation(CashuMotion.reflow, value: plan.selected?.railID)
        .animation(CashuMotion.reflow, value: failure != nil)
    }

    @ViewBuilder
    private func routeFooter(
        _ plan: RoutePlan,
        traits: RailReviewTraits,
        payTitle: String,
        paySpoken: String
    ) -> some View {
        let result = plan.selected?.result
        if plan.hasNoCandidates || result?.failure != nil {
            // Quiet secondary, for transient failures (network, mint down)
            // where pricing again can actually work.
            Button(action: { flow.retryRouteQuote() }) { Text(traits.retryTitle) }
                .flatSheetSecondaryButton()
        } else if result?.shortfall != nil, traits.offersShortfallRecovery, plan.note != .keepPrivateCannotPay {
            // A balance shortfall can never be fixed by re-fetching the same
            // quote. Offer the recovery that actually works:
            if flow.canChangeAmount {
                // re-enter an amount that leaves room for the fee…
                Button(action: { flow.back() }) { Text("Change Amount") }
                    .flatSheetSecondaryButton()
                    .settlesBeforeTaps()
            } else if flow.meltMints.count > 1 {
                // …or, when the invoice fixes the amount, a mint that can
                // cover it (picking re-prices).
                Button(action: {
                    HapticFeedback.selection()
                    showingMintPicker = true
                }) { Text("Choose Another Mint") }
                    .flatSheetSecondaryButton()
            } else {
                // Nothing actionable — the X closes; the ask stays visible
                // on the disabled commit.
                payButton(traits: traits, title: payTitle, spoken: paySpoken, enabled: false)
            }
        } else {
            // Quiet tonal, like the Cashu request's Pay and Transfer's
            // commit; Android's neutral fill is the same.
            payButton(
                traits: traits,
                title: payTitle,
                spoken: paySpoken,
                enabled: plan.payable && !route.isPlanning && !flow.isWorking
            )
        }
    }

    @ViewBuilder
    private func payButton(traits: RailReviewTraits, title: String, spoken: String, enabled: Bool) -> some View {
        let button = Button(action: { flow.pay() }) { Text(title) }
            .flatSheetSecondaryButton()
            .accessibilityLabel(spoken)
            .disabled(!enabled)
            // It arrives where Continue was just tapped.
            .settlesBeforeTaps()
        if let identifier = traits.payButtonIdentifier {
            button.accessibilityIdentifier(identifier)
        } else {
            button
        }
    }

    /// "Check Again" on a payment that may be out: asks about the same
    /// payment, never builds a new one.
    private var recheckCTA: PaymentStatusView.CTA? {
        guard flow.uncertainPayment != nil, let quote = flow.committedQuote else { return nil }
        let traits = RailReviewTraits.of(RailReviewKind(quote))
        return .init(title: flow.isRecheckingPayment ? OnchainSendCopy.checkingAction : traits.checkAgainTitle) {
            HapticFeedback.selection()
            flow.recheckPayment()
        }
    }

    private var explorerCTA: PaymentStatusView.CTA? {
        guard case .sent = flow.step, let url = flow.paymentReceipt?.explorerURL,
              let quote = flow.committedQuote else { return nil }
        let traits = RailReviewTraits.of(RailReviewKind(quote))
        return .init(title: traits.explorerTitle) {
            HapticFeedback.selection()
            openURL(url)
        }
    }

    /// Shared mint detail row (used by both the melt and Cashu-request confirms):
    /// a "From"/"Mint" label, the mint's name, and a chevron when the mint can be
    /// switched. Tapping a switchable row opens the mint picker. No avatar: the
    /// name says which mint, as on every other detail row (and on Android).
    @ViewBuilder
    private func mintDetailRow(label: String, mint: MintInfo, switchable: Bool) -> some View {
        let content = PaymentDetailPair(label: label) {
            Text(mint.name)
                .fontWeight(.regular)
                .foregroundStyle(.primary)
                .truncationMode(.middle)
            if switchable {
                Image(systemName: "chevron.down")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
            }
        }
        .paymentDetailRow(isInteractive: switchable)

        if switchable {
            Button(action: {
                HapticFeedback.selection()
                showingMintPicker = true
            }) {
                content.contentShape(Rectangle())
            }
            .buttonStyle(.detailRow)
            .accessibilityLabel("Pay from \(mint.name)")
            .accessibilityHint("Double-tap to choose a different mint")
        } else {
            content
                .accessibilityElement(children: .combine)
                .accessibilityLabel("\(label): \(mint.name)")
        }
    }

    // MARK: Sending / sent / failed — shared full-screen status

    /// Maps the three terminal steps onto the shared status screen's phase; nil for
    /// the input/amount/confirm steps.
    private var statusPhase: PaymentStatusView.Phase? {
        switch flow.step {
        case .sending: return .processing
        case .sent:    return .success
        case .failed(let failure):
            return .failure(
                message: failure.message.text,
                isCaution: failure.message.severity == .caution,
                isTerminal: flow.isTerminal(failure)
            )
        case .input, .amount, .confirm: return nil
        }
    }

    /// Full-screen processing → success → failure status, preserving the payment
    /// facts as rows. Branches on the locked destination (melt vs Cashu request).
    private func statusView(_ phase: PaymentStatusView.Phase) -> some View {
        var rows: [PaymentStatusView.DetailRow] = []
        let settlementPending = flow.meltResult?.settlement == .pending || flow.settlementPending
        let committedTraits = flow.committedQuote.map { RailReviewTraits.of(RailReviewKind($0)) }
        switch flow.locked {
        case .melt(let request, _, _) where flow.isBitcoinDestination && rails.isOnchainAvailable:
            // With Savings, the same rows for both sources; a Cashu-only
            // wallet keeps the mint's rows below.
            if let quote = flow.committedQuote {
                rows = RailStatusRows.bitcoinRows(
                    for: quote,
                    receipt: flow.paymentReceipt,
                    destination: request,
                    mintForURL: mintInfo(url:),
                    fallbackMint: flow.meltMint,
                    useBitcoinSymbol: settings.useBitcoinSymbol
                )
            }
        case .melt(let request, _, let decoded):
            if let quote = flow.committedQuote {
                rows = RailStatusRows.rows(
                    for: quote,
                    receipt: flow.paymentReceipt,
                    context: RailStatusRows.Context(
                        // The fixed 8…6 cut, as on the review before it.
                        destination: PaymentRequestDecoder.displayRequest(request, result: decoded),
                        methodName: flow.meltPaymentMethod.displayName,
                        routeExplanation: flow.activeRouteExplanation,
                        mintForURL: mintInfo(url:),
                        fallbackMint: flow.meltMint,
                        useBitcoinSymbol: settings.useBitcoinSymbol
                    )
                )
            } else if let quote = flow.meltQuote {
                let summary = MeltPaymentSummary(quote: quote, result: flow.meltResult)
                // Status rows run Method → To → Amount →
                // fee → total → Mint) so both Lightning/on-chain pay screens read alike and the
                // rows stay stable through processing.
                rows.append(.init(label: "Method", value: flow.meltPaymentMethod.displayName))
                if quote.paymentMethod == .onchain {
                    // The fixed 8…6 cut, as on the review before it.
                    rows.append(.init(label: "To", value: PaymentRequestDecoder.displayRequest(request, result: decoded)))
                }
                rows.append(.init(
                    label: "Amount",
                    isAmount: true,
                    value: AmountFormatter.sats(summary.amount, useBitcoinSymbol: settings.useBitcoinSymbol)
                ))
                if let explanation = flow.activeRouteExplanation {
                    rows.append(.init(
                        label: "Route",
                        value: explanation.localizedValue
                    ))
                }
                // A payment that cost nothing has no fee row.
                if !summary.isFree {
                    rows.append(.init(
                        label: "Network fee",
                        value: summary.feeText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
                    ))
                }
                rows.append(.init(
                    label: summary.totalLabel,
                    value: summary.totalText { AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol) }
                ))
                if let mint = flow.heldMint(of: quote) ?? flow.meltMint {
                    rows.append(.init(label: "Mint", value: mint.name))
                }
            }
        case .cashuRequest(let creq, _):
            // Fixed slot order so a late-resolving
            // value (the mint in the acquire path) fills its reserved slot in place
            // instead of inserting mid-list and shoving the rows below down. A
            // payment that cost nothing has no Fees row.
            let amount = flow.receipt.topUp?.amount ?? flow.receipt.amount
            rows.append(.init(
                label: "Amount",
                isAmount: true,
                value: amount.map {
                    AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
                } ?? "",
                isPending: amount == nil
            ))
            rows.append(creqStatusMintRow)
            if let explanation = flow.activeRouteExplanation {
                rows.append(.init(
                    label: "Route",
                    value: explanation.localizedValue
                ))
            }
            if let feeRow = creqStatusFeeRow {
                rows.append(feeRow)
            }
            if let memo = creq.description?.trimmingCharacters(in: .whitespacesAndNewlines), !memo.isEmpty {
                rows.append(.init(label: "Memo", value: memo))
            }
        case nil:
            break
        }
        return PaymentStatusView(
            details: rows,
            phase: phase,
            // An async-accepted (NUT-05) melt — typical for on-chain — isn't settled
            // yet: the mint took the payment and pays out in the background.
            successTitle: flow.isBitcoinDestination
                ? RailStatusRows.bitcoinSentTitle
                : committedTraits?.successTitle ?? (settlementPending ? "Payment Processing" : "Payment Sent"),
            settlementPending: settlementPending
                || (flow.isBitcoinDestination && flow.committedQuote?.railID == .onchain),
            settlementMessage: flow.isBitcoinDestination
                ? (flow.committedQuote?.railID == .onchain ? "Confirming" : "Processing")
                : nil,
            awaitingMint: flow.uncertainPayment != nil || flow.failure?.message.awaitsMintConfirmation == true,
            awaitingTitle: flow.uncertainPayment != nil ? committedTraits?.checkingTitle : nil,
            awaitingCTA: recheckCTA,
            fundsReturned: flow.failure?.message.fundsReturned == true,
            successCTA: explorerCTA,
            onViewHistory: onViewHistory,
            onDone: onClose,
            onRetry: { flow.retryPayment() }
        )
    }

    // MARK: Mint picker (branches on the locked destination)

    @ViewBuilder
    private var mintPickerSheet: some View {
        switch flow.locked {
        case .melt:
            MintSelectorSheet(
                selectedMint: .constant(flow.selectedMint),
                paymentMethod: flow.meltPaymentMethod,
                amountlessBolt11: flow.meltIsAmountlessBolt11,
                minimumAmount: flow.meltMinimumAmount,
                onSelect: { flow.selectMint($0) }
            )
            .wallet(walletManager)
        case .cashuRequest:
            MintSelectorSheet(
                selectedMint: .constant(flow.selectedMint),
                mints: flow.requestMints,
                minimumAmount: flow.requestAmount,
                onSelect: { flow.selectMint($0) }
            )
            .wallet(walletManager)
        case nil:
            EmptyView()
        }
    }

    // MARK: Cashu-request confirm

    /// A request scanned from home (`SendAmountDestination.cashuRequest`).
    private var isScannedCreq: Bool {
        if case .cashuRequest(_, fromScan: true) = flow.locked { return true }
        return false
    }

    private func creqConfirmBody(_ creq: CashuPaymentRequestSummary) -> some View {
        // Shared Pay-flow scaffold so the request facts sit at the same Y as the
        // processing / success screens.
        PayFlowScaffold {
            VStack(spacing: 8) {
                if creq.isSatUnit {
                    CurrencyAmountDisplay(
                        amount: flow.requestAmount ?? 0,
                        primary: $settings.amountDisplayPrimary
                    )
                    confirmMintSelector(mint: creqTopMint(creq))
                } else {
                    creqForeignAmount(creq)
                }
            }
        } details: {
            VStack(spacing: 0) {
                creqRequestDetails(creq)

                DetailNotes {
                    if !creq.isSatUnit {
                        InlineNotice(
                            message: SendPaymentCopy.unsupportedCashuRequestUnit,
                            severity: .caution
                        )
                    }

                    if let failure = flow.reviewFailure {
                        failureNotice(failure)
                    }
                }
            }
            .padding(.horizontal)
            // A fee that turns out to be zero closes its row, and the notes
            // under the box move with it.
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: creqShowsFeesRow)
        } footer: {
            Button(action: { flow.pay() }) {
                Text(creqPayButtonTitle)
            }
            .flatSheetSecondaryButton()
            .disabled(!flow.canPayRequest)
            // Pay sits where Continue and Try Again were: the second tap of a
            // double tap must not pay.
            .settlesBeforeTaps()
            .padding(.horizontal)
            .padding(.bottom, 16)
            .sheet(isPresented: Binding(
                get: { flow.isChoosingTargetMint },
                set: { if !$0 { flow.closeTargetMints() } }
            )) {
                AddMintToPaySheet(mints: flow.request?.mints ?? []) { flow.payThrough($0) }
                .wallet(walletManager)
            }
        }
    }

    /// The amount in the request's own unit, never read out as sats.
    private func creqForeignAmount(_ creq: CashuPaymentRequestSummary) -> some View {
        VStack(spacing: 6) {
            if let amount = creq.amount {
                Text(AmountFormatter.grouped(amount))
                    .cashuAmount(.amountHero, value: Double(amount))
            }
            if let unit = creq.unit {
                Text(unit)
                    .font(.headline)
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func extractMintHost(_ url: String) -> String { URL(string: url)?.host ?? url }

    private var creqPayButtonTitle: String {
        guard flow.needsAcquire else { return "Pay" }
        if flow.acquireAddsNewMint {
            if flow.mustChooseTargetMint { return "Add a mint & pay" }
            return flow.acquireTargetName.map { "Add \($0) & pay" } ?? "Add mint & pay"
        }
        return flow.acquireTargetName.map { "Fund \($0) & pay" } ?? "Fund mint & pay"
    }

    /// The paying mint as a status detail row, always present so its slot is reserved:
    /// the held mint's name; in the acquire path the target host; a spinner only if
    /// neither is known yet.
    private var creqStatusMintRow: PaymentStatusView.DetailRow {
        if let topUp = flow.receipt.topUp {
            return .init(label: "Mint", value: topUp.mintName(in: walletMints.all))
        }
        if let mint = flow.receipt.payingMint ?? flow.requestMint {
            return .init(label: "Mint", value: mint.name)
        }
        if let host = flow.acquireTargetName {
            return .init(label: "Mint", value: host)
        }
        return .init(label: "Mint", value: "", isPending: true)
    }

    /// The swap fee as a status detail row. Nil once the payment is known to
    /// cost nothing; a spinner while the estimate is still being worked out, so
    /// an unknown fee never reads as no fee. A payment that funded its mint first
    /// shows that transfer's fee once it is known, with a spinner while the
    /// transfer runs, since a Lightning transfer nearly always costs something;
    /// an external top-up was paid from another wallet, whose fee this wallet
    /// never sees.
    private var creqStatusFeeRow: PaymentStatusView.DetailRow? {
        if flow.receipt.topUp != nil {
            return .init(label: "Fees", value: "Unavailable")
        }
        if let fundingFee = flow.receipt.fundingFee {
            if fundingFee.isFree { return nil }
            guard let text = fundingFee.text(format: {
                AmountFormatter.sats($0, useBitcoinSymbol: settings.useBitcoinSymbol)
            }) else {
                return .init(label: "Fees", value: "", isPending: true)
            }
            return .init(label: "Fees", value: text)
        }
        switch flow.feeEstimate {
        case .loading:
            return .init(label: "Fees", value: "", isPending: true)
        case .noFee:
            return nil
        case .amount(_, let fee):
            return .init(
                label: "Fees",
                value: AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
            )
        case .unrequested:
            return .init(label: "Fees", value: "—")
        case .unavailable:
            return .init(label: "Fees", value: "Unavailable")
        }
    }

    // creq mint-identity header + detail rows

    private enum CreqMintPresentation {
        case picker(selected: MintInfo)
        case fixed(MintInfo)
        case unavailable(requiredHosts: [String])
    }

    private func creqMintPresentation(_ creq: CashuPaymentRequestSummary) -> CreqMintPresentation {
        guard let selected = flow.requestMint else {
            return .unavailable(requiredHosts: creq.mints.map(extractMintHost))
        }
        if creq.mints.count == 1 { return .fixed(selected) }
        return .picker(selected: selected)
    }

    /// The mint shown in the top header pill — only the switchable `.picker` state, since
    /// that pill is tappable-to-change. A `.fixed` required mint (can't switch) stays a
    /// read-only "Mint" detail row, and the acquire/unavailable states keep their
    /// actionable rows; a plain mint pill can't honestly represent any of those.
    private func creqTopMint(_ creq: CashuPaymentRequestSummary) -> MintInfo? {
        if case .picker(let selected) = creqMintPresentation(creq) { return selected }
        return nil
    }

    private func creqMemo(_ creq: CashuPaymentRequestSummary) -> String? {
        guard let description = creq.description?.trimmingCharacters(in: .whitespacesAndNewlines),
              !description.isEmpty else { return nil }
        return description
    }

    /// Detail rows beneath the amount: the memo and the live fee. The source mint now
    /// lives in the top header pill for the payable states; only the acquire/unavailable
    /// states (no held mint) keep their actionable mint row here. The fee's row
    /// comes and goes with `creqShowsFeesRow`.
    @ViewBuilder
    private func creqRequestDetails(_ creq: CashuPaymentRequestSummary) -> some View {
        if creq.isSatUnit {
            DetailRowGroup {
                if creqTopMint(creq) == nil {
                    creqMintRow(creq)
                }
                if let explanation = flow.requestRouteExplanation {
                    CashuRequestRouteExplanationRow(explanation: explanation)
                }
                if let memo = creqMemo(creq) {
                    PaymentDetailTextRow(label: "Memo", value: memo)
                }
                if creqShowsFeesRow {
                    creqFeesRow
                }
            }
            .padding(.top, 16)
        }
    }

    /// The mint as a detail row: switchable for an any-/multi-mint request, read-only
    /// for a required mint, or a warning when the user holds none of the requested mints.
    @ViewBuilder
    private func creqMintRow(_ creq: CashuPaymentRequestSummary) -> some View {
        switch creqMintPresentation(creq) {
        case .picker(let selected):
            mintDetailRow(label: "From", mint: selected, switchable: true)
        case .fixed(let mint):
            if flow.needsAcquire {
                creqActionableMintRow(host: mint.name, subtitle: "Balance too low — fund to pay")
            } else {
                mintDetailRow(label: "Mint", mint: mint, switchable: false)
            }
        case .unavailable(let hosts):
            // Recoverable: add the required mint and fund it — a neutral action, not a warning.
            if flow.needsAcquire {
                let host = hosts.count == 1 ? (hosts.first ?? "a mint") : "Add a mint"
                let subtitle = hosts.count == 1 ? "Tap Add & pay to fund it" : "This request accepts \(hosts.count) mints"
                creqActionableMintRow(host: host, subtitle: subtitle)
            } else {
                HStack(spacing: 8) {
                    Text("Mint")
                        .foregroundStyle(.orange)
                    Spacer()
                    Text(hosts.isEmpty ? "Add a mint to pay"
                            : (hosts.count == 1 ? hosts[0] : "You hold none of these"))
                        .fontWeight(.regular)
                        .foregroundStyle(.orange)
                        .lineLimit(2)
                        .truncationMode(.middle)
                }
                .paymentDetailRow()
                .accessibilityElement(children: .combine)
            }
        }
    }

    /// The mint row when the request isn't payable from ecash yet but is
    /// recoverable — names the target mint with a quiet "what to do" subtitle,
    /// no alarming color (the CTA does the work).
    private func creqActionableMintRow(host: String, subtitle: String) -> some View {
        PaymentDetailPair(label: "Mint") {
            VStack(alignment: .trailing, spacing: 2) {
                Text(host)
                    .fontWeight(.regular)
                    .foregroundStyle(.primary)
                    .truncationMode(.middle)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .paymentDetailRow()
        .accessibilityElement(children: .combine)
    }

    /// The Fees row is left out only once the payment is known to cost
    /// nothing. While the fee is still being worked out the row holds a
    /// spinner, so an unknown fee never reads as no fee.
    private var creqShowsFeesRow: Bool {
        if flow.needsAcquire { return true }
        switch flow.feeEstimate {
        case .noFee: return false
        case .loading, .amount, .unrequested, .unavailable: return true
        }
    }

    private var creqFeesRow: some View {
        creqFeeRow(label: "Fees")
    }

    private func creqFeeRow(label: String) -> some View {
        PaymentDetailPair(label: label) {
            creqFeeValueText
        }
        .paymentDetailRow()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
        .accessibilityValue(creqFeeAccessibilityValue)
    }

    /// Bare rows over the keypad: the fee as it is typed, and the mint the
    /// request asks for while the wallet holds none it accepts (a held one has
    /// the selector below). The fee holds its row while the estimate loads, so
    /// neither the selector nor the keypad jumps.
    @ViewBuilder
    private func creqAmountEntryRows(_ creq: CashuPaymentRequestSummary) -> some View {
        VStack(spacing: 0) {
            if flow.requestMint == nil {
                let hosts = creq.mints.map(extractMintHost)
                if hosts.isEmpty {
                    creqActionableMintRow(host: "Any mint", subtitle: "Add a mint to pay")
                } else if hosts.count == 1 {
                    creqActionableMintRow(host: hosts[0], subtitle: "Not in your wallet")
                } else {
                    creqActionableMintRow(host: "Multiple mints", subtitle: "You hold none of these")
                }
            }
            creqFeeRow(label: "Estimated fee")
        }
    }

    @ViewBuilder
    private var creqFeeValueText: some View {
        if flow.needsAcquire {
            // Funding the mint routes over Lightning, which always carries a fee;
            // the exact reserve is confirmed during the transfer and in History.
            Text("Network fee").fontWeight(.regular).foregroundStyle(.secondary)
        } else {
            switch flow.feeEstimate {
            case .amount(_, let fee):
                Text(AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol))
                    .fontWeight(.regular)
            case .unrequested:
                Text("—").foregroundStyle(.secondary)
            case .unavailable:
                Text("Unavailable").foregroundStyle(.secondary)
            case .loading:
                ProgressView().controlSize(.mini)
            case .noFee:
                // Only over the keypad; confirm has no row (`creqShowsFeesRow`).
                Text("No fee").fontWeight(.regular)
            }
        }
    }

    private var creqFeeAccessibilityValue: String {
        if flow.needsAcquire { return "Network fee" }
        switch flow.feeEstimate {
        case .unrequested: return "Not yet calculated"
        case .loading: return "Calculating"
        case .noFee: return "No fee"
        case .amount(_, let fee):
            return AmountFormatter.sats(fee, useBitcoinSymbol: settings.useBitcoinSymbol)
        case .unavailable: return "Unavailable"
        }
    }

    // MARK: Input actions

    private func openScanner() {
        HapticFeedback.selection()
        showingScanner = true
    }

    // MARK: Empty states (reproduced from the old send chooser)

    /// Same surface the wallet-home "Add mint" CTA opens, in its Send dress:
    /// the sheet is still titled "Send", so the headline carries why the flow
    /// stalled.
    private var noMintsState: some View {
        ConnectMintPicker(
            context: .send,
            route: $connectMintRoute,
            onAdd: addMint,
            existingURLs: Set(walletMints.all.map(\.url)),
            discoveryAvailable: settings.useWebsockets,
            errorMessage: addMintError,
            onHeightChange: { newHeight in
                // Ignore re-measures from the off-screen picker while a step is
                // pushed — the pushed view reports its own height.
                guard connectMintRoute == nil else { return }
                compactContentHeight = newHeight
            }
        )
    }

    /// An empty wallet, in the shape of Home's "No Activity Yet": the ecash
    /// note from the Ecash rows (what is missing), a title and one line, then
    /// Receive. Receive only moves to another sheet, so it is the quiet filled
    /// button, never the white primary. `.section` keeps intrinsic height so
    /// the sheet hugs it (content-fit detent). Android draws the same face.
    private var noBalanceState: some View {
        VStack(spacing: 0) {
            NativeEmptyState(
                title: "Nothing to Send Yet",
                systemImage: "banknote",
                description: "Receive some ecash before you can send.",
                style: .section
            )
            Button("Receive", action: onReceive)
                .flatSheetSecondaryButton()
                .padding(.horizontal, 20)
        }
        .padding(.bottom, 24)
        .contentFitMeasured { compactContentHeight = $0 }
    }

    private func addMint(_ url: String) {
        addMintError = nil
        Task {
            do {
                try await walletManager.addMint(url: url)
            } catch {
                addMintError = error.userFacingWalletMessage
            }
        }
    }
}
