import SwiftUI

/// Move ecash from one held mint to another: choose the two mints and an
/// amount, review the fee, transfer. The amount is what arrives; the source
/// pays it plus the network fee.
struct MintTransferView: View {
    /// The mint whose row this was opened from, when it was.
    let openedFromMintURL: String?
    /// A payment waiting on this transfer: Send's can't-pay face opened it to
    /// fund the mint that can pay. A completed transfer offers to go back.
    let pendingPayment: SendAmountDestination?
    let onPayPending: ((SendAmountDestination) -> Void)?

    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @ObservedObject private var settings = SettingsManager.shared
    @ObservedObject private var priceService = PriceService.shared

    @State private var flow: MintTransferFlow
    @State private var picking: MintSelectorDirection?

    init(
        walletManager: WalletManager,
        openedFromMintURL: String? = nil,
        pendingPayment: SendAmountDestination? = nil,
        onPayPending: ((SendAmountDestination) -> Void)? = nil
    ) {
        self.openedFromMintURL = openedFromMintURL
        self.pendingPayment = pendingPayment
        self.onPayPending = onPayPending
        _flow = State(initialValue: MintTransferFlow(wallet: walletManager))
    }

    private var faceTransition: AnyTransition {
        AnyTransition.opacity.combined(with: .leavesInert)
    }

    var body: some View {
        NavigationStack {
            Group {
                // Two faces of one task cross-fade in place, like Send's
                // amount → confirm → status (DESIGN.md §6 #5, #6). A step
                // change makes all of its state changes inside one
                // `withAnimation`: anything changed outside it in the same
                // update turns the swap into a cut (measured in the simulator).
                // The outgoing face stops taking touches as it starts to go.
                switch flow.step {
                case .entry:
                    entryFace
                        .transition(faceTransition)
                case .review:
                    reviewFace
                        .transition(faceTransition)
                case .transferring, .done, .failed:
                    statusFace
                        .transition(faceTransition)
                }
            }
            .animation(CashuMotion.reflow, value: flow.step)
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle("Transfer")
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    switch flow.step {
                    case .entry:
                        // Takes Back's spot as the amount returns; a double
                        // tap on Back must not close the transfer.
                        SheetCloseButton()
                            .settlesBeforeTaps()
                    case .review:
                        ConnectMintBackButton(action: flow.backToEntry)
                    case .transferring, .done, .failed:
                        // The status face carries its own Done / Try Again.
                        EmptyView()
                    }
                }
            }
            .sheet(item: $picking) { direction in
                mintPicker(for: direction)
            }
            .keepsAmountEntry($flow.typedAmount, as: flow.amount, exact: flow.maxPlan?.amount)
        }
        .accessibilityIdentifier("mints-transfer-screen")
        // A stray swipe must not hide a transfer while money is moving.
        .interactiveDismissDisabled(flow.step == .transferring)
        .walletSheetSurface(fillsScreen: true)
        .onAppear(perform: openRoute)
        .onDisappear(perform: flow.abandonQuotes)
    }

    // MARK: - Mints

    private func openRoute() {
        guard flow.route == nil else { return }
        flow.openRoute(from: openedFromMintURL)
        #if DEBUG
        if let typed = Self.catalogAmount { flow.typedAmount = flow.amount.withRaw(typed) }
        #endif
    }

    #if DEBUG
    /// An amount the debug component catalog opens the sheet with, as if typed,
    /// so a screenshot can show a note under the amount. Nil everywhere else.
    static var catalogAmount: String?
    #endif

    // MARK: - Amount

    /// Keypad edits arrive through this binding; programmatic fills do not.
    private var keypadAmount: Binding<AmountEntry> {
        Binding(get: { flow.amount }, set: { flow.type($0) })
    }

    private func formatSats(_ sats: UInt64) -> String {
        AmountFormatter.sats(sats, useBitcoinSymbol: settings.useBitcoinSymbol)
    }

    // MARK: - Entry face

    @ViewBuilder
    private var entryFace: some View {
        if let sourceMint = flow.sourceMint, let destinationMint = flow.destinationMint {
            if walletMints.all.allSatisfy({ $0.balance == 0 }) {
                NativeEmptyState(
                    title: "Nothing to transfer yet",
                    systemImage: "arrow.left.arrow.right",
                    description: "Receive some ecash before you can move it between mints."
                )
            } else {
                entryContent(source: sourceMint, destination: destinationMint)
            }
        } else {
            NativeEmptyState(
                title: "Add another mint",
                systemImage: "arrow.left.arrow.right",
                description: "A transfer moves ecash between two of your mints."
            )
        }
    }

    private func entryContent(source: MintInfo, destination: MintInfo) -> some View {
        GeometryReader { proxy in
            VStack(spacing: 0) {
                if dynamicTypeSize >= .xxLarge {
                    // From xxLarge the pad takes most of the screen, and even
                    // the compact amount and both mints overrun what is left.
                    // They scroll above the pad rather than being squeezed
                    // until they overlap.
                    ScrollViewReader { scroller in
                        ScrollView {
                            VStack(spacing: 12) {
                                amountDisplay(role: .amountCompact)
                                    .id(Self.amountAnchor)
                                route(source: source, destination: destination, showsDestinationBalance: true)
                            }
                            // Scrolled to its end, the route keeps the fixed
                            // layout's gap above the pad.
                            .padding(.vertical, 8)
                        }
                        .scrollBounceBehavior(.basedOnSize)
                        // A note answers what was just typed or tapped, which
                        // may have left the amount out of view.
                        .onChange(of: amountNote?.text) { _, text in
                            guard text != nil else { return }
                            // Next turn of the run loop: the note is inserted
                            // by this same change and has no frame yet.
                            DispatchQueue.main.async {
                                withAnimation(reduceMotion ? nil : CashuMotion.flip) {
                                    // The note is the news, so its line is the
                                    // one brought to the pad's edge; the amount
                                    // shows above it as room allows.
                                    scroller.scrollTo(Self.amountAnchor, anchor: .bottom)
                                }
                            }
                        }
                    }
                    .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: amountNote)
                } else {
                    // The pad and the two mints are fixed; the amount takes
                    // what is left. On a short screen the destination gives up
                    // its balance line so the amount still has room. A note
                    // takes the conversion line, so it costs the amount no
                    // room unless it wraps, and then the amount steps down a
                    // rung rather than meeting the mints.
                    amountHero
                        // Keeps the amount's lines off the first mint's
                        // caption on a short screen.
                        .padding(.bottom, 8)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        // Keyed to the note alone, as Send's amount is. The
                        // over-balance dimming animates inside the amount
                        // display; keyed to the entry state as well, the fiat
                        // line rolled on the few keystrokes that changed it
                        // (the first digit, crossing the balance) and jumped
                        // on all the others.
                        .animation(reduceMotion ? CashuMotion.crossFade : CashuMotion.flip, value: amountNote)

                    route(source: source, destination: destination, showsDestinationBalance: proxy.size.height >= 600)
                        .padding(.bottom, 8)
                }

                NumberPadAmountInput(entry: keypadAmount)
                    .padding(.horizontal, NumberPadMetrics.gutter)

                Button(action: { flow.review() }) {
                    Text("Continue")
                }
                // Quiet tonal fill, as the review's Transfer is: nothing on
                // this sheet is a payment to someone else.
                .flatSheetSecondaryButton()
                .disabled(flow.entryState != .ready || flow.isFindingMax)
                .accessibilityIdentifier("mints-transfer-continue")
                // The review's Transfer and Change Amount take this spot, so
                // each arriving button waits out the swap.
                .settlesBeforeTaps()
                .padding(.horizontal)
                .padding(.top, 16)
                .padding(.bottom, 16)
            }
        }
        // The amount is offered to a ViewThatFits at three sizes. A size it
        // is not showing still sees the note change, so each announcing it
        // would say it three times; it is said here, once.
        .onChange(of: amountNote, initial: true) { _, note in
            guard let note else { return }
            AmountNoteLine.announce(note)
        }
    }

    private func route(source: MintInfo, destination: MintInfo, showsDestinationBalance: Bool) -> some View {
        MintTransferRouteView(
            source: source,
            destination: destination,
            sourceBalanceText: formatSats(source.balance),
            destinationBalanceText: formatSats(destination.balance),
            sourceProblem: flow.sourceProblem,
            destinationProblem: flow.destinationProblem,
            showsDestinationBalance: showsDestinationBalance,
            isFindingMax: flow.isFindingMax,
            isUsingMax: flow.maxPlan != nil,
            // Gated on a spendable balance: an empty mint has no maximum.
            onUseMax: source.balance > 0 && flow.entryState != .blocked(.sourceCannotSend)
                ? { _ = flow.useMax(reduceMotion: reduceMotion) }
                : nil,
            onChooseSource: flow.canChooseMint ? { choose(.source) } : nil,
            onChooseDestination: flow.canChooseMint ? { choose(.destination) } : nil,
            onSwap: flow.canSwap ? { flow.swap() } : nil
        )
        .padding(.horizontal, NumberPadMetrics.gutter)
    }

    /// The amount steps down the ladder rather than crowding the mints.
    private var amountHero: some View {
        ViewThatFits(in: .vertical) {
            amountDisplay(role: .amountHero)
            amountDisplay(role: .amountConfirm)
            amountDisplay(role: .amountCompact)
        }
    }

    private func amountDisplay(role: CashuTextRole) -> some View {
        CurrencyAmountDisplay(
            entry: flow.amount,
            amount: flow.amountSats,
            primary: $settings.amountDisplayPrimary,
            role: role,
            isDimmed: flow.entryState == .overBalance,
            note: amountNote,
            holdsNoteLine: true,
            // Said once by the entry face, not by each rung.
            announcesNote: false
        )
    }

    private static let amountAnchor = "transfer-amount"

    /// Notes about the amount only. A problem with a mint is said on that
    /// mint's line in the route (`MintTransferFlow.sourceProblem`).
    private var amountNote: AmountNote? {
        if flow.entryState == .overBalance {
            // The source row states what is available, so the note does not
            // repeat it.
            return AmountNote(text: "Insufficient balance", severity: .caution)
        }
        if let notice = flow.entryNotice { return notice }
        if flow.isWholeBalance {
            // The fee is paid from the source on top of the amount, so the
            // whole balance cannot arrive. Said here, not after a quote has
            // been asked for, with the one control that fixes it.
            return AmountNote(text: "Not enough left for the fee. Use Max.", severity: .caution)
        }
        return nil
    }

    // MARK: - Entry actions

    private func choose(_ direction: MintSelectorDirection) {
        HapticFeedback.selection()
        picking = direction
    }

    /// Send's mint picker, so a mint is chosen the same way in both flows.
    /// Every held mint is listed; one that cannot take this end says why on
    /// its own row and does nothing.
    private func mintPicker(for direction: MintSelectorDirection) -> some View {
        return MintSelectorSheet(
            selectedMint: .constant(direction == .source ? flow.sourceMint : flow.destinationMint),
            title: direction == .source ? "Transfer from" : "Transfer to",
            unavailableReason: { candidate in
                switch direction {
                case .source:
                    MintTransferEligibility.canSend(candidate) ? nil : "Can't send over Lightning"
                case .destination:
                    MintTransferEligibility.canReceive(candidate) ? nil : "Can't receive over Lightning"
                }
            },
            onSelect: { flow.choose($0.url, as: direction) }
        )
        .wallet(walletManager)
    }

    // MARK: - Review face

    /// Laid out as the status face is — the button in the scaffold's footer,
    /// the rows in its details block at the same width and inset — so on
    /// commit the rows stay exactly where they are and only the hero and the
    /// button change.
    private var reviewFace: some View {
        // A lapsed plan stands in while its replacement is quoted.
        let shown = flow.plan ?? flow.lapsedPlan
        return PayFlowScaffold {
            VStack(spacing: 8) {
                if let reviewFailure = flow.reviewFailure {
                    ConfirmCautionFace(message: reviewFailure.message, detail: reviewFailure.detail)
                        .transition(.opacity)
                } else if let shown {
                    CurrencyAmountDisplay(amount: shown.amount, primary: $settings.amountDisplayPrimary)
                        .transition(.opacity)
                } else {
                    SpinnerRing()
                        .transition(.opacity)
                }
            }
        } details: {
            if let shown, flow.reviewFailure == nil {
                VStack(spacing: 0) {
                    reviewRows(shown, isRequoting: flow.plan == nil)
                    // Under the rows whose fee it is about, as Send's confirm
                    // places its notice, in the rows' column.
                    DetailNotes {
                        if flow.requoted, flow.plan != nil {
                            InlineNotice(message: MintTransferFlow.requotedNotice, severity: .info)
                        }
                    }
                }
                // PaymentStatusView's details inset.
                .padding(.horizontal)
            }
        } footer: {
            reviewAction(shown: shown)
                // PaymentStatusView's footer inset, so the button holds the
                // place Done takes.
                .padding(.horizontal)
                .padding(.bottom, 16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .animation(CashuMotion.reflow, value: flow.plan != nil)
        .animation(CashuMotion.reflow, value: flow.reviewFailure)
        .animation(CashuMotion.reflow, value: flow.requoted)
    }

    @ViewBuilder
    private func reviewAction(shown: MintTransferPlan?) -> some View {
        if let reviewFailure = flow.reviewFailure {
            if reviewFailure.isShortfall {
                Button(action: flow.backToEntry) { Text("Change Amount") }
                    .flatSheetSecondaryButton()
                    .settlesBeforeTaps()
            } else {
                Button(action: { flow.retryQuote() }) { Text("Retry Quote") }
                    .flatSheetSecondaryButton()
            }
        } else if let shown {
            // Names the amount that arrives. Quiet tonal fill, like
            // Continue: moving between your own mints is no payment. While
            // a lapsed quote is replaced it keeps its place and its words,
            // and waits.
            Button(action: { flow.transfer() }) { Text("Transfer \(formatSats(shown.amount))") }
                .flatSheetSecondaryButton()
                .disabled(flow.plan == nil)
                .accessibilityIdentifier("mints-transfer-commit")
                .settlesBeforeTaps()
        } else {
            // Reserve the button's footprint while the spinner owns the
            // wait — no second spinner in the button.
            Button(action: {}) { Text(verbatim: " ") }
                .glassButton()
                .disabled(true)
                .opacity(0)
                .accessibilityHidden(true)
        }
    }

    /// The rows the status face carries over unchanged while the transfer
    /// runs (`statusRows`): same order, same words, same block.
    private func reviewRows(_ plan: MintTransferPlan, isRequoting: Bool) -> some View {
        // PaymentStatusView's details box.
        DetailRowGroup {
            mintRow(label: "From", mintURL: plan.sourceMintURL)
            mintRow(label: "To", mintURL: plan.destinationMintURL)
            PaymentDetailTextRow(label: "Network fee", value: formatSats(plan.feeUpperBound), isPending: isRequoting, layout: .status)
            PaymentDetailTextRow(label: "Total", value: formatSats(plan.total), isPending: isRequoting, layout: .status)
        }
        // The new quote's values replace the old in place.
        .contentTransition(.opacity)
    }

    private func mintRow(label: String, mintURL: String) -> some View {
        let name = MintInfo.displayName(for: mintURL, in: walletMints.all)
        return PaymentDetailPair(label: label) {
            Text(name)
                .fontWeight(.regular)
                .truncationMode(.middle)
        }
        // The status screen's rows, which take these over in place.
        .paymentDetailRow(layout: .status)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(label): \(name)")
    }

    // MARK: - Status face

    private var phase: PaymentStatusView.Phase {
        switch flow.step {
        case .done:
            .success
        case .failed(let failure):
            .failure(message: failure.message, isCaution: failure.isCaution, isTerminal: failure.isTerminal)
        case .entry, .review, .transferring:
            .processing
        }
    }

    private var outcome: MintTransferOutcome? {
        if case .done(let outcome) = flow.step { return outcome }
        return nil
    }

    private var isSettling: Bool {
        if case .settling = outcome { return true }
        return false
    }

    private var sourceName: String {
        flow.plan.map { MintInfo.displayName(for: $0.sourceMintURL, in: walletMints.all) } ?? "The mint"
    }

    private var destinationName: String {
        flow.plan.map { MintInfo.displayName(for: $0.destinationMintURL, in: walletMints.all) } ?? "The mint"
    }

    /// Where the ecash is while it moves. The user's money is between two
    /// custodians here; the line says which one holds it.
    private var stageMessage: String {
        switch flow.stage {
        case .paying, nil:
            return "Leaving \(sourceName)"
        case .issuing:
            return "Arriving at \(destinationName)"
        }
    }

    private var settlingMessage: String? {
        switch outcome {
        case .settling(.issuance):
            return "\(destinationName) is still issuing your ecash. It will arrive automatically."
        case .settling(.payment):
            return "Still leaving \(sourceName). Your funds are safe."
        case .completed, nil:
            return nil
        }
    }

    private var statusFace: some View {
        PaymentStatusView(
            details: statusRows,
            phase: phase,
            processingTitle: "Transferring…",
            successTitle: isSettling ? "Transfer Processing" : "Transfer Complete",
            failureTitle: "Transfer Failed",
            settlementPending: isSettling,
            settlementMessage: settlingMessage,
            processingMessage: stageMessage,
            // Tonal like Continue and the commit.
            quietRetry: true,
            successCTA: pendingPayment.flatMap { payment in
                onPayPending.map { pay in
                    .init(title: "Pay invoice") {
                        HapticFeedback.selection()
                        pay(payment)
                    }
                }
            },
            onDone: { dismiss() },
            onRetry: { flow.retryTransfer() }
        )
    }

    private var statusRows: [PaymentStatusView.DetailRow] {
        guard let plan = flow.plan else { return [] }
        let from = PaymentStatusView.DetailRow(
            label: "From", value: MintInfo.displayName(for: plan.sourceMintURL, in: walletMints.all)
        )
        let to = PaymentStatusView.DetailRow(
            label: "To", value: MintInfo.displayName(for: plan.destinationMintURL, in: walletMints.all)
        )
        guard phase == .success, case .completed(_, let feePaid) = outcome else {
            // While it runs, fails or settles, the review's rows exactly, so
            // committing changes the face above them and nothing else.
            return [
                from,
                to,
                .init(label: "Network fee", value: formatSats(plan.feeUpperBound)),
                .init(label: "Total", value: formatSats(plan.total)),
            ]
        }
        // A receipt records what happened: the amount moves up into the hero
        // (PaymentStatusView puts the amount row in the slot under the title
        // and drops it from the list), the fee is the one paid, a zero fee is omitted, and the
        // total leaves with the reserve it was counted from.
        var rows = [PaymentStatusView.DetailRow(label: "Amount", isAmount: true, value: formatSats(plan.amount)), from, to]
        if let feePaid {
            if feePaid > 0 { rows.append(.init(label: "Network fee", value: formatSats(feePaid))) }
        } else {
            rows.append(.init(label: "Network fee", value: "Unavailable"))
        }
        return rows
    }
}

extension MintSelectorDirection: Identifiable {
    var id: Self { self }
}
